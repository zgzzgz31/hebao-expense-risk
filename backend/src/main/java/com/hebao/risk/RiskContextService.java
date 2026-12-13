package com.hebao.risk;

import com.hebao.claim.ClaimItem;
import com.hebao.claim.ClaimItemRepository;
import com.hebao.claim.ExpenseClaim;
import com.hebao.claim.ExpenseClaimRepository;
import com.hebao.claim.ExpenseType;
import com.hebao.claim.ExpenseTypeRepository;
import com.hebao.claim.InvoiceRecord;
import com.hebao.claim.InvoiceRecordRepository;
import com.hebao.claim.RuleSetting;
import com.hebao.claim.SystemSetting;
import com.hebao.common.ConfigCacheService;
import com.hebao.common.HebaoMetrics;
import com.hebao.common.TraceIdFilter;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * 统一构造风控上下文、精准索引查询已占用发票、执行 R001-R011 + SpEL 动态规则并生成 MongoDB 审计快照。
 */
@Service
public class RiskContextService {

    private final ConfigCacheService configCacheService;
    private final ExpenseTypeRepository expenseTypeRepository;
    private final ExpenseClaimRepository expenseClaimRepository;
    private final ClaimItemRepository claimItemRepository;
    private final InvoiceRecordRepository invoiceRecordRepository;
    private final SemanticComplianceAnalyzer semanticAnalyzer;
    private final DynamicSpelRuleEvaluator spelEvaluator;
    private final HebaoMetrics hebaoMetrics;
    private final RiskEngine riskEngine = new RiskEngine();

    public RiskContextService(
            ConfigCacheService configCacheService,
            ExpenseTypeRepository expenseTypeRepository,
            ExpenseClaimRepository expenseClaimRepository,
            ClaimItemRepository claimItemRepository,
            InvoiceRecordRepository invoiceRecordRepository,
            SemanticComplianceAnalyzer semanticAnalyzer,
            DynamicSpelRuleEvaluator spelEvaluator,
            HebaoMetrics hebaoMetrics
    ) {
        this.configCacheService = configCacheService;
        this.expenseTypeRepository = expenseTypeRepository;
        this.expenseClaimRepository = expenseClaimRepository;
        this.claimItemRepository = claimItemRepository;
        this.invoiceRecordRepository = invoiceRecordRepository;
        this.semanticAnalyzer = semanticAnalyzer;
        this.spelEvaluator = spelEvaluator;
        this.hebaoMetrics = hebaoMetrics;
    }

    /**
     * 在数据库行锁事务之外预计算 R011 AI 语义合规审查，避免外部 LLM HTTP 调用阻塞 HikariCP 连接池。
     */
    public PrecomputedSemantic precomputeSemanticOutsideTx(
            ExpenseClaim claim,
            List<String> sellerNames
    ) {
        Map<String, RuleSetting> rules = configCacheService.getRuleSettingsMap();
        if (!enabled(rules.get("R011"))) {
            return null;
        }
        String effectiveTypeName = resolveEffectiveTypeName(claim);
        long t0 = System.nanoTime();
        SemanticComplianceAnalyzer.SemanticResult result = semanticAnalyzer.analyze(
                effectiveTypeName,
                claim.getReason(),
                sellerNames == null ? List.of() : sellerNames,
                claim.getClaimAmount()
        );
        return new PrecomputedSemantic(result, (System.nanoTime() - t0) / 1_000_000L);
    }

    public EvaluationResult evaluateClaim(
            ExpenseClaim claim,
            List<InvoiceRecord> invoices,
            boolean useConfirmedFields,
            String trigger
    ) {
        return evaluateClaim(claim, invoices, useConfirmedFields, trigger, null);
    }

    public EvaluationResult evaluateClaim(
            ExpenseClaim claim,
            List<InvoiceRecord> invoices,
            boolean useConfirmedFields,
            String trigger,
            PrecomputedSemantic precomputedSemantic
    ) {
        long start = System.currentTimeMillis();
        Map<String, RuleSetting> rules = configCacheService.getRuleSettingsMap();
        SystemSetting setting = configCacheService.getSystemSetting();
        String buyerName = setting == null ? "" : setting.getBuyerName();
        String buyerTaxNo = setting == null ? "" : setting.getBuyerTaxNo();
        Map<Long, ExpenseType> typesById = new HashMap<>();
        expenseTypeRepository.findAll().forEach(t -> typesById.put(t.getId(), t));
        ExpenseType expenseType = Optional.ofNullable(typesById.get(claim.getExpenseTypeId()))
                .orElseGet(() -> expenseTypeRepository.findById(claim.getExpenseTypeId()).orElseThrow());

        List<ClaimItem> claimItems = claim.getId() == null
                ? List.of()
                : claimItemRepository.findByClaimIdOrderByIdAsc(claim.getId());
        List<RiskEngine.ItemLimitFact> itemLimits = claimItems.stream()
                .map(ci -> {
                    ExpenseType itType = typesById.get(ci.getExpenseTypeId());
                    return new RiskEngine.ItemLimitFact(
                            ci.getExpenseTypeId(),
                            itType == null ? "" : itType.getName(),
                            ci.getAmount(),
                            itType == null ? null : itType.getLimitAmount()
                    );
                })
                .toList();
        String effectiveTypeName = buildEffectiveTypeName(expenseType, claimItems, typesById);

        int serialDays = value(rules.get("R005"), RuleSetting::getSerialDays, 3);
        int frequentDays = value(rules.get("R007"), RuleSetting::getFrequentDays, 7);
        int frequentCount = value(rules.get("R007"), RuleSetting::getFrequentCount, 5);
        int maxAgeDays = value(rules.get("R009"), RuleSetting::getMaxInvoiceAgeDays, 180);
        BigDecimal manualRatio = value(rules.get("R004"), RuleSetting::getManualRatio, new BigDecimal("0.20"));
        BigDecimal largeAmount = value(rules.get("R008"), RuleSetting::getLargeAmount, new BigDecimal("5000.00"));

        List<RiskEngine.InvoiceFact> facts = invoices.stream()
                .map(invoice -> toFact(invoice, useConfirmedFields))
                .toList();
        List<RiskEngine.OccupiedInvoice> occupied = loadOccupiedFacts(claim.getId(), facts, serialDays);
        long recentCount = expenseClaimRepository.countRecent(
                claim.getUserId(),
                Instant.now().minus(frequentDays, ChronoUnit.DAYS)
        );

        long splitCount = 0L;
        BigDecimal splitSum = BigDecimal.ZERO;
        List<RiskEngine.CategorySplitFact> categorySplitFacts = new ArrayList<>();
        if (enabled(rules.get("R013"))) {
            Instant sevenDaysAgo = Instant.now().minus(7, ChronoUnit.DAYS);
            long excludeId = claim.getId() == null ? -1L : claim.getId();
            Map<Long, BigDecimal> currentAmountsByType = new LinkedHashMap<>();
            if (!claimItems.isEmpty()) {
                for (ClaimItem ci : claimItems) {
                    if (ci.getExpenseTypeId() != null && ci.getAmount() != null) {
                        currentAmountsByType.merge(ci.getExpenseTypeId(), ci.getAmount(), BigDecimal::add);
                    }
                }
            } else if (claim.getExpenseTypeId() != null && claim.getClaimAmount() != null) {
                currentAmountsByType.put(claim.getExpenseTypeId(), claim.getClaimAmount());
            }

            for (Map.Entry<Long, BigDecimal> entry : currentAmountsByType.entrySet()) {
                Long catTypeId = entry.getKey();
                BigDecimal currentCatAmt = entry.getValue();
                ExpenseType catType = typesById.get(catTypeId);
                if (catType == null || catType.getLimitAmount() == null) {
                    continue;
                }
                long catPriorCount = 0L;
                BigDecimal catPriorSum = BigDecimal.ZERO;
                if (currentCatAmt.compareTo(catType.getLimitAmount()) <= 0) {
                    List<Object[]> rows = claimItemRepository.countAndSumRecentCategoryBelowLimit(
                            claim.getUserId(),
                            catTypeId,
                            excludeId,
                            sevenDaysAgo,
                            catType.getLimitAmount()
                    );
                    if (!rows.isEmpty() && rows.get(0) != null) {
                        Object[] row = rows.get(0);
                        catPriorCount = row[0] instanceof Number n ? n.longValue() : 0L;
                        catPriorSum = row[1] instanceof BigDecimal bd ? bd : new BigDecimal(String.valueOf(row[1]));
                    }
                }
                categorySplitFacts.add(new RiskEngine.CategorySplitFact(
                        catTypeId,
                        catType.getName(),
                        currentCatAmt,
                        catType.getLimitAmount(),
                        catPriorCount,
                        catPriorSum
                ));
                if (catTypeId.equals(claim.getExpenseTypeId())) {
                    splitCount = catPriorCount;
                    splitSum = catPriorSum;
                }
            }
        }

        RiskEngine.Context context = new RiskEngine.Context(
                claim.getClaimAmount(),
                expenseType.getLimitAmount(),
                buyerName,
                manualRatio,
                serialDays,
                frequentCount,
                largeAmount,
                enabled(rules.get("R004")),
                enabled(rules.get("R005")),
                enabled(rules.get("R007")),
                enabled(rules.get("R008")),
                recentCount,
                facts,
                occupied,
                buyerTaxNo,
                maxAgeDays,
                enabled(rules.get("R009")),
                enabled(rules.get("R010")),
                enabled(rules.get("R012")),
                enabled(rules.get("R013")),
                splitCount,
                splitSum,
                enabled(rules.get("R014")),
                effectiveTypeName,
                itemLimits,
                categorySplitFacts
        );

        RiskEngine.Outcome baseOutcome = riskEngine.evaluate(context);
        List<RiskEngine.Hit> mergedHits = new ArrayList<>(baseOutcome.hits());
        int totalScore = baseOutcome.riskScore();
        Map<String, Long> durations = new LinkedHashMap<>(baseOutcome.ruleDurationsMs());
        String semanticSummary = null;

        if (baseOutcome.level() != RiskLevel.REJECT) {
            if (enabled(rules.get("R011"))) {
                SemanticComplianceAnalyzer.SemanticResult semantic;
                long elapsedR11;
                if (precomputedSemantic != null && precomputedSemantic.result() != null) {
                    semantic = precomputedSemantic.result();
                    elapsedR11 = precomputedSemantic.durationMs();
                } else {
                    long t0 = System.nanoTime();
                    List<String> sellers = invoices.stream()
                            .map(inv -> useConfirmedFields ? inv.effectiveSellerNameValue() : inv.getRecognizedSellerName())
                            .filter(Objects::nonNull)
                            .distinct()
                            .toList();
                    semantic = semanticAnalyzer.analyze(
                            effectiveTypeName, claim.getReason(), sellers, claim.getClaimAmount()
                    );
                    elapsedR11 = (System.nanoTime() - t0) / 1_000_000L;
                }
                durations.put("R011", elapsedR11);
                semanticSummary = semantic.summary();
                if (!semantic.compliant()) {
                    mergedHits.add(new RiskEngine.Hit("R011", RiskLevel.MANUAL, semantic.summary(), null));
                    totalScore = Math.min(100, totalScore + 25);
                }
            }

            long tSpel = System.nanoTime();
            BigDecimal maxInvTotal = facts.stream()
                    .map(RiskEngine.InvoiceFact::total)
                    .filter(Objects::nonNull)
                    .max(BigDecimal::compareTo)
                    .orElse(BigDecimal.ZERO);
            String sellerNamesJoined = invoices.stream()
                    .map(inv -> useConfirmedFields ? inv.effectiveSellerNameValue() : inv.getRecognizedSellerName())
                    .filter(s -> s != null && !s.isBlank())
                    .distinct()
                    .reduce((a, b) -> a + "," + b)
                    .orElse("");
            DynamicSpelRuleEvaluator.EvaluationOutcome customOutcome = spelEvaluator.evaluateAll(
                    new DynamicSpelRuleEvaluator.DynamicRuleFacts(
                            claim.getClaimAmount(),
                            effectiveTypeName,
                            claim.getReason() == null ? "" : claim.getReason(),
                            facts.size(),
                            maxInvTotal,
                            sellerNamesJoined,
                            totalScore
                    )
            );
            durations.put("SPEL", (System.nanoTime() - tSpel) / 1_000_000L);
            if (!customOutcome.hits().isEmpty()) {
                mergedHits.addAll(customOutcome.hits());
                totalScore = Math.min(100, totalScore + customOutcome.extraScore());
            }
        }

        RiskLevel finalLevel = RiskLevel.PASS;
        if (mergedHits.stream().anyMatch(h -> h.level() == RiskLevel.REJECT)) {
            finalLevel = RiskLevel.REJECT;
        } else if (mergedHits.stream().anyMatch(h -> h.level() == RiskLevel.MANUAL)) {
            finalLevel = RiskLevel.MANUAL;
        }
        RiskEngine.Outcome finalOutcome = new RiskEngine.Outcome(
                finalLevel,
                finalLevel == RiskLevel.PASS ? 0 : totalScore,
                List.copyOf(mergedHits),
                Map.copyOf(durations)
        );
        for (RiskEngine.Hit hit : finalOutcome.hits()) {
            hebaoMetrics.recordRiskHit(hit.code(), hit.level().name());
        }

        long durationMs = System.currentTimeMillis() - start;
        RiskAuditSnapshotDocument snapshot = buildSnapshot(
                claim,
                trigger,
                durationMs,
                finalOutcome,
                rules,
                facts,
                buyerName,
                buyerTaxNo,
                expenseType.getLimitAmount()
        );
        return new EvaluationResult(finalOutcome, snapshot, semanticSummary);
    }

    public List<RiskEngine.OccupiedInvoice> loadOccupiedFacts(
            Long claimId,
            List<RiskEngine.InvoiceFact> facts,
            int serialDays
    ) {
        Set<String> normalizedNos = new LinkedHashSet<>();
        Set<String> sha256s = new LinkedHashSet<>();
        Set<String> sellerTaxNos = new LinkedHashSet<>();
        LocalDate minDate = null;
        LocalDate maxDate = null;

        for (RiskEngine.InvoiceFact fact : facts) {
            if (fact.normalizedNo() != null && !fact.normalizedNo().isBlank()) {
                normalizedNos.add(fact.normalizedNo());
            }
            if (fact.fileSha256() != null && !fact.fileSha256().isBlank()) {
                sha256s.add(fact.fileSha256());
            }
            if (fact.sellerTaxNo() != null && !fact.sellerTaxNo().isBlank() && fact.invoiceDate() != null) {
                sellerTaxNos.add(fact.sellerTaxNo().trim());
                LocalDate low = fact.invoiceDate().minusDays(serialDays);
                LocalDate high = fact.invoiceDate().plusDays(serialDays);
                if (minDate == null || low.isBefore(minDate)) {
                    minDate = low;
                }
                if (maxDate == null || high.isAfter(maxDate)) {
                    maxDate = high;
                }
            }
        }

        Map<Long, InvoiceRecord> dedup = new LinkedHashMap<>();
        if (!normalizedNos.isEmpty()) {
            invoiceRecordRepository.findOccupiedByNormalizedNoIn(normalizedNos, claimId)
                    .forEach(item -> dedup.put(item.getId(), item));
        }
        if (!sha256s.isEmpty()) {
            invoiceRecordRepository.findOccupiedByFileSha256In(sha256s, claimId)
                    .forEach(item -> dedup.put(item.getId(), item));
        }
        if (!sellerTaxNos.isEmpty() && minDate != null && maxDate != null) {
            invoiceRecordRepository.findOccupiedForSerial(sellerTaxNos, minDate, maxDate, claimId)
                    .forEach(item -> dedup.put(item.getId(), item));
        }

        if (dedup.isEmpty()) {
            return List.of();
        }

        Set<Long> claimIds = new LinkedHashSet<>();
        dedup.values().forEach(item -> claimIds.add(item.getClaimId()));
        Map<Long, String> claimNos = new HashMap<>();
        expenseClaimRepository.findAllById(claimIds)
                .forEach(claim -> claimNos.put(claim.getId(), claim.getClaimNo()));

        List<RiskEngine.OccupiedInvoice> result = new ArrayList<>(dedup.size());
        for (InvoiceRecord item : dedup.values()) {
            result.add(new RiskEngine.OccupiedInvoice(
                    item.getNormalizedNo(),
                    claimNos.getOrDefault(item.getClaimId(), ""),
                    item.effectiveSellerTaxNo(),
                    item.effectiveNumber(),
                    item.effectiveDate(),
                    item.getFileSha256()
            ));
        }
        return result;
    }

    private static RiskEngine.InvoiceFact toFact(InvoiceRecord invoice, boolean useConfirmedFields) {
        if (useConfirmedFields) {
            return new RiskEngine.InvoiceFact(
                    invoice.getId(),
                    invoice.getNormalizedNo(),
                    invoice.effectiveNumber(),
                    invoice.effectiveDate(),
                    invoice.effectiveSellerTaxNo(),
                    invoice.effectiveBuyerName(),
                    invoice.effectiveTotal(),
                    invoice.getFileSha256(),
                    invoice.effectiveBuyerTaxNo(),
                    invoice.effectiveAmount(),
                    invoice.effectiveTax(),
                    invoice.getTamperRiskScore(),
                    invoice.getTamperNotes()
            );
        }
        return new RiskEngine.InvoiceFact(
                invoice.getId(),
                invoice.normalizedNoOfRecognition(),
                invoice.getRecognizedNumber(),
                invoice.getRecognizedDate(),
                invoice.getRecognizedSellerTaxNo(),
                invoice.getRecognizedBuyerName(),
                invoice.getRecognizedTotal(),
                invoice.getFileSha256(),
                invoice.getRecognizedBuyerTaxNo(),
                invoice.getRecognizedAmount(),
                invoice.getRecognizedTax(),
                invoice.getTamperRiskScore(),
                invoice.getTamperNotes()
        );
    }

    private static RiskAuditSnapshotDocument buildSnapshot(
            ExpenseClaim claim,
            String trigger,
            long durationMs,
            RiskEngine.Outcome outcome,
            Map<String, RuleSetting> rules,
            List<RiskEngine.InvoiceFact> facts,
            String buyerName,
            String buyerTaxNo,
            BigDecimal expenseLimit
    ) {
        Map<String, Object> configSnap = new LinkedHashMap<>();
        configSnap.put("buyerName", buyerName);
        configSnap.put("buyerTaxNo", buyerTaxNo);
        configSnap.put("expenseTypeLimit", expenseLimit);
        rules.forEach((code, rule) -> {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("enabled", rule.isEnabled());
            if (rule.getManualRatio() != null) detail.put("manualRatio", rule.getManualRatio());
            if (rule.getSerialDays() != null) detail.put("serialDays", rule.getSerialDays());
            if (rule.getFrequentDays() != null) detail.put("frequentDays", rule.getFrequentDays());
            if (rule.getFrequentCount() != null) detail.put("frequentCount", rule.getFrequentCount());
            if (rule.getLargeAmount() != null) detail.put("largeAmount", rule.getLargeAmount());
            if (rule.getMaxInvoiceAgeDays() != null) detail.put("maxInvoiceAgeDays", rule.getMaxInvoiceAgeDays());
            configSnap.put(code, detail);
        });

        List<RiskAuditSnapshotDocument.InvoiceFactSnapshot> factSnaps = facts.stream()
                .map(f -> new RiskAuditSnapshotDocument.InvoiceFactSnapshot(
                        f.id(),
                        f.normalizedNo(),
                        f.invoiceNumber(),
                        f.invoiceDate(),
                        f.sellerTaxNo(),
                        f.buyerName(),
                        f.buyerTaxNo(),
                        f.amount(),
                        f.tax(),
                        f.total()
                ))
                .toList();

        List<RiskAuditSnapshotDocument.HitSnapshot> hitSnaps = outcome.hits().stream()
                .map(h -> new RiskAuditSnapshotDocument.HitSnapshot(
                        h.code(), h.level().name(), h.message(), h.invoiceId()
                ))
                .toList();

        return RiskAuditSnapshotDocument.create(
                claim.getId(),
                claim.getClaimNo(),
                trigger,
                MDC.get(TraceIdFilter.MDC_KEY),
                durationMs,
                outcome.level().name(),
                outcome.riskScore(),
                configSnap,
                factSnaps,
                hitSnaps,
                outcome.ruleDurationsMs()
        );
    }

    public static String highestRiskLevel(List<RiskEngine.Hit> hits) {
        if (hits == null || hits.isEmpty()) {
            return null;
        }
        if (hits.stream().anyMatch(hit -> hit.level() == RiskLevel.REJECT)) {
            return RiskLevel.REJECT.name();
        }
        if (hits.stream().anyMatch(hit -> hit.level() == RiskLevel.MANUAL)) {
            return RiskLevel.MANUAL.name();
        }
        return null;
    }

    private static boolean enabled(RuleSetting setting) {
        return setting == null || setting.isEnabled();
    }

    private static <T> T value(RuleSetting setting, Function<RuleSetting, T> getter, T fallback) {
        if (setting == null || getter.apply(setting) == null) {
            return fallback;
        }
        return getter.apply(setting);
    }

    private String resolveEffectiveTypeName(ExpenseClaim claim) {
        Map<Long, ExpenseType> typesById = new HashMap<>();
        expenseTypeRepository.findAll().forEach(t -> typesById.put(t.getId(), t));
        ExpenseType primary = typesById.get(claim.getExpenseTypeId());
        List<ClaimItem> items = claim.getId() == null
                ? List.of()
                : claimItemRepository.findByClaimIdOrderByIdAsc(claim.getId());
        return buildEffectiveTypeName(primary, items, typesById);
    }

    private static String buildEffectiveTypeName(
            ExpenseType primary,
            List<ClaimItem> items,
            Map<Long, ExpenseType> typesById
    ) {
        if (items != null && items.size() > 1) {
            List<String> names = items.stream()
                    .map(ci -> typesById.get(ci.getExpenseTypeId()))
                    .filter(Objects::nonNull)
                    .map(ExpenseType::getName)
                    .filter(n -> n != null && !n.isBlank())
                    .distinct()
                    .toList();
            if (!names.isEmpty()) {
                return String.join("/", names);
            }
        }
        return primary == null ? "" : primary.getName();
    }

    public record PrecomputedSemantic(SemanticComplianceAnalyzer.SemanticResult result, long durationMs) {
    }

    public record EvaluationResult(
            RiskEngine.Outcome outcome,
            RiskAuditSnapshotDocument snapshot,
            String semanticSummary
    ) {
    }
}
