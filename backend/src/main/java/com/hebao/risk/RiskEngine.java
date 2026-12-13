package com.hebao.risk;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class RiskEngine {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal TAX_TOLERANCE = new BigDecimal("0.02");

    private final List<RiskRule> stageOneRules = List.of(
            new DuplicateRule(),
            new BuyerRule(),
            new ShortageRule(),
            new LimitRule()
    );

    private final List<RiskRule> stageTwoRules = List.of(
            new IncompleteRule(),
            new SerialRule(),
            new FrequentRule(),
            new LargeAmountRule(),
            new InvoiceDateRule(),
            new TaxMathRule(),
            new VisualTamperRule(),
            new SplitClaimRule(),
            new WeekendExpenseRule()
    );

    public Outcome evaluate(Context context) {
        List<Hit> hits = new ArrayList<>();
        Map<String, Long> ruleDurationsMs = new LinkedHashMap<>();

        for (RiskRule rule : stageOneRules) {
            long start = System.nanoTime();
            List<Hit> ruleHits = rule.evaluate(context);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            ruleDurationsMs.put(rule.code(), elapsedMs);
            hits.addAll(ruleHits);
            if (hasReject(hits)) {
                return Outcome.reject(hits, calculateScore(hits), ruleDurationsMs);
            }
        }

        for (RiskRule rule : stageTwoRules) {
            long start = System.nanoTime();
            List<Hit> ruleHits = rule.evaluate(context);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            ruleDurationsMs.put(rule.code(), elapsedMs);
            hits.addAll(ruleHits);
        }

        if (hasReject(hits)) {
            return Outcome.reject(hits, calculateScore(hits), ruleDurationsMs);
        }
        if (hits.stream().anyMatch(hit -> hit.level() == RiskLevel.MANUAL)) {
            return new Outcome(RiskLevel.MANUAL, calculateScore(hits), List.copyOf(hits), Map.copyOf(ruleDurationsMs));
        }
        return new Outcome(RiskLevel.PASS, 0, List.of(), Map.copyOf(ruleDurationsMs));
    }

    private static boolean hasReject(List<Hit> hits) {
        return hits.stream().anyMatch(hit -> hit.level() == RiskLevel.REJECT);
    }

    private static int calculateScore(List<Hit> hits) {
        int sum = 0;
        for (Hit hit : hits) {
            sum += switch (hit.code()) {
                case "R001" -> 60;
                case "R002", "R003" -> 50;
                case "R004" -> hit.level() == RiskLevel.REJECT ? 50 : 25;
                case "R012" -> hit.level() == RiskLevel.REJECT ? 55 : 30;
                case "R005", "R008", "R013" -> 25;
                case "R014" -> 15;
                default -> 20;
            };
        }
        return Math.min(100, sum);
    }

    public sealed interface RiskRule permits
            DuplicateRule,
            BuyerRule,
            ShortageRule,
            LimitRule,
            SerialRule,
            IncompleteRule,
            FrequentRule,
            LargeAmountRule,
            InvoiceDateRule,
            TaxMathRule,
            VisualTamperRule,
            SplitClaimRule,
            WeekendExpenseRule {
        String code();

        List<Hit> evaluate(Context context);
    }

    public static final class DuplicateRule implements RiskRule {
        @Override
        public String code() {
            return "R001";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            List<Hit> hits = new ArrayList<>();
            Map<String, Integer> seenNo = new HashMap<>();
            Map<String, Integer> seenSha = new HashMap<>();
            for (InvoiceFact invoice : context.invoices()) {
                seenNo.merge(invoice.normalizedNo(), 1, Integer::sum);
                if (!blank(invoice.fileSha256())) {
                    seenSha.merge(invoice.fileSha256(), 1, Integer::sum);
                }
            }
            for (InvoiceFact invoice : context.invoices()) {
                if (seenNo.getOrDefault(invoice.normalizedNo(), 0) > 1) {
                    hits.add(new Hit("R001", RiskLevel.REJECT, "同一张报销单内发票号码重复", invoice.id()));
                    continue;
                }
                if (!blank(invoice.fileSha256()) && seenSha.getOrDefault(invoice.fileSha256(), 0) > 1) {
                    hits.add(new Hit("R001", RiskLevel.REJECT, "同一张报销单内上传了完全相同的发票文件", invoice.id()));
                    continue;
                }
                OccupiedInvoice byNo = context.occupied().stream()
                        .filter(other -> other.normalizedNo() != null && other.normalizedNo().equals(invoice.normalizedNo()))
                        .findFirst()
                        .orElse(null);
                if (byNo != null) {
                    hits.add(new Hit(
                            "R001",
                            RiskLevel.REJECT,
                            "重复报销：该发票已在报销单 " + byNo.claimNo() + " 中使用",
                            invoice.id()
                    ));
                    continue;
                }
                if (!blank(invoice.fileSha256())) {
                    context.occupied().stream()
                            .filter(other -> !blank(other.fileSha256()) && other.fileSha256().equals(invoice.fileSha256()))
                            .findFirst()
                            .ifPresent(other -> hits.add(new Hit(
                                    "R001",
                                    RiskLevel.REJECT,
                                    "重复报销：该发票文件已在报销单 " + other.claimNo() + " 中使用",
                                    invoice.id()
                            )));
                }
            }
            return hits;
        }
    }

    public static final class BuyerRule implements RiskRule {
        @Override
        public String code() {
            return "R002";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            String expectedName = trim(context.buyerName());
            String expectedTaxNo = trim(context.buyerTaxNo());
            List<Hit> hits = new ArrayList<>();
            for (InvoiceFact invoice : context.invoices()) {
                if (invoice.buyerName() != null && !expectedName.equals(trim(invoice.buyerName()))) {
                    hits.add(new Hit("R002", RiskLevel.REJECT, "抬头不一致：购方不是" + expectedName, invoice.id()));
                    continue;
                }
                if (!expectedTaxNo.isEmpty() && !blank(invoice.buyerTaxNo())
                        && !expectedTaxNo.equalsIgnoreCase(trim(invoice.buyerTaxNo()))) {
                    hits.add(new Hit("R002", RiskLevel.REJECT, "购方税号不一致：应为 " + expectedTaxNo, invoice.id()));
                }
            }
            return hits;
        }
    }

    public static final class ShortageRule implements RiskRule {
        @Override
        public String code() {
            return "R003";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            if (context.invoices().stream().anyMatch(invoice -> invoice.total() == null)) {
                return List.of();
            }
            BigDecimal sum = context.invoices().stream()
                    .map(InvoiceFact::total)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (context.claimAmount().compareTo(sum) > 0) {
                return List.of(new Hit("R003", RiskLevel.REJECT, "缺票：报销金额大于发票价税合计", null));
            }
            return List.of();
        }
    }

    public static final class LimitRule implements RiskRule {
        @Override
        public String code() {
            return "R004";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            if (!context.limitRuleEnabled()) {
                return List.of();
            }
            BigDecimal ratio = context.manualRatio() == null ? new BigDecimal("0.20") : context.manualRatio();
            String percent = ratio.multiply(new BigDecimal("100")).stripTrailingZeros().toPlainString();
            List<Hit> hits = new ArrayList<>();

            List<ItemLimitFact> items = context.itemLimits();
            if (items != null && items.size() > 1) {
                BigDecimal combinedLimit = BigDecimal.ZERO;
                boolean hasAnyLimit = false;
                for (ItemLimitFact item : items) {
                    if (item.limitAmount() == null || item.amount() == null) {
                        continue;
                    }
                    hasAnyLimit = true;
                    combinedLimit = combinedLimit.add(item.limitAmount());
                    BigDecimal itemCeiling = item.limitAmount().multiply(BigDecimal.ONE.add(ratio)).setScale(2, RoundingMode.HALF_UP);
                    String typeLabel = blank(item.expenseTypeName()) ? "明细" : item.expenseTypeName();
                    if (item.amount().compareTo(itemCeiling) > 0) {
                        hits.add(new Hit("R004", RiskLevel.REJECT,
                                "费用超标：明细「" + typeLabel + "」超过限额 " + percent + "% 以上", null));
                    } else if (item.amount().compareTo(item.limitAmount()) > 0) {
                        hits.add(new Hit("R004", RiskLevel.MANUAL,
                                "费用超标：明细「" + typeLabel + "」超过限额但未超过 " + percent + "%", null));
                    }
                }
                if (hasAnyLimit) {
                    BigDecimal combinedCeiling = combinedLimit.multiply(BigDecimal.ONE.add(ratio)).setScale(2, RoundingMode.HALF_UP);
                    for (InvoiceFact invoice : context.invoices()) {
                        if (invoice.total() == null || invoice.total().compareTo(combinedLimit) <= 0) {
                            continue;
                        }
                        if (invoice.total().compareTo(combinedCeiling) <= 0) {
                            hits.add(new Hit("R004", RiskLevel.MANUAL, "费用超标：单张发票超过多明细组合限额但未超过 " + percent + "%", invoice.id()));
                        } else {
                            hits.add(new Hit("R004", RiskLevel.REJECT, "费用超标：单张发票超过多明细组合限额 " + percent + "% 以上", invoice.id()));
                        }
                    }
                    if (hits.isEmpty() && context.claimAmount() != null && context.claimAmount().compareTo(combinedLimit) > 0) {
                        if (context.claimAmount().compareTo(combinedCeiling) <= 0) {
                            hits.add(new Hit("R004", RiskLevel.MANUAL, "费用超标：报销总额超过多明细限额之和但未超过 " + percent + "%", null));
                        } else {
                            hits.add(new Hit("R004", RiskLevel.REJECT, "费用超标：报销总额超过多明细限额之和 " + percent + "% 以上", null));
                        }
                    }
                }
                return hits;
            }

            if (context.limitAmount() == null) {
                return List.of();
            }
            BigDecimal ceiling = context.limitAmount().multiply(BigDecimal.ONE.add(ratio)).setScale(2, RoundingMode.HALF_UP);
            for (InvoiceFact invoice : context.invoices()) {
                if (invoice.total() == null || invoice.total().compareTo(context.limitAmount()) <= 0) {
                    continue;
                }
                if (invoice.total().compareTo(ceiling) <= 0) {
                    hits.add(new Hit("R004", RiskLevel.MANUAL, "费用超标：价税合计超过限额但未超过 " + percent + "%", invoice.id()));
                } else {
                    hits.add(new Hit("R004", RiskLevel.REJECT, "费用超标：价税合计超过限额 " + percent + "% 以上", invoice.id()));
                }
            }
            if (hits.isEmpty() && context.claimAmount() != null && context.claimAmount().compareTo(context.limitAmount()) > 0) {
                if (context.claimAmount().compareTo(ceiling) <= 0) {
                    hits.add(new Hit("R004", RiskLevel.MANUAL, "费用超标：报销总额超过限额但未超过 " + percent + "%", null));
                } else {
                    hits.add(new Hit("R004", RiskLevel.REJECT, "费用超标：报销总额超过限额 " + percent + "% 以上", null));
                }
            }
            return hits;
        }
    }

    public static final class IncompleteRule implements RiskRule {
        @Override
        public String code() {
            return "R006";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            boolean requireBuyerTaxNo = !blank(context.buyerTaxNo());
            List<Hit> hits = new ArrayList<>();
            for (InvoiceFact invoice : context.invoices()) {
                boolean missingCore = invoice.total() == null
                        || blank(invoice.invoiceNumber())
                        || invoice.invoiceDate() == null
                        || blank(invoice.buyerName());
                boolean missingBuyerTaxNo = requireBuyerTaxNo && blank(invoice.buyerTaxNo());
                if (missingCore) {
                    hits.add(new Hit("R006", RiskLevel.MANUAL, "字段不完整：购方抬头、购方税号、价税合计、发票号码或开票日期缺失", invoice.id()));
                } else if (missingBuyerTaxNo) {
                    hits.add(new Hit("R006", RiskLevel.MANUAL, "字段不完整：企业报销购方纳税人识别号缺失，请财务人工核验", invoice.id()));
                }
            }
            return hits;
        }
    }

    public static final class SerialRule implements RiskRule {
        @Override
        public String code() {
            return "R005";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            if (!context.serialRuleEnabled()) {
                return List.of();
            }
            int days = context.serialDays() == null ? 3 : context.serialDays();
            List<Hit> hits = new ArrayList<>();
            List<InvoiceFact> candidates = context.invoices();
            for (int i = 0; i < candidates.size(); i++) {
                InvoiceFact invoice = candidates.get(i);
                if (!numeric(invoice.invoiceNumber()) || invoice.invoiceDate() == null || blank(invoice.sellerTaxNo())) {
                    continue;
                }
                for (int j = i + 1; j < candidates.size(); j++) {
                    InvoiceFact peer = candidates.get(j);
                    if (serialPair(invoice, peer.sellerTaxNo(), peer.invoiceNumber(), peer.invoiceDate(), days)) {
                        hits.add(new Hit("R005", RiskLevel.MANUAL, "连号发票：同一报销单内存在相邻号码发票", invoice.id()));
                    }
                }
                for (OccupiedInvoice other : context.occupied()) {
                    if (serialPair(invoice, other.sellerTaxNo(), other.invoiceNumber(), other.invoiceDate(), days)) {
                        hits.add(new Hit("R005", RiskLevel.MANUAL, "连号发票：与报销单 " + other.claimNo() + " 的发票号码相邻", invoice.id()));
                    }
                }
            }
            return hits;
        }
    }

    public static final class FrequentRule implements RiskRule {
        @Override
        public String code() {
            return "R007";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            if (!context.frequentRuleEnabled()) {
                return List.of();
            }
            int limit = context.frequentCount() == null ? 5 : context.frequentCount();
            if (context.recentClaimCount() > limit) {
                return List.of(new Hit("R007", RiskLevel.MANUAL, "频繁报销：滚动周期内提交次数超过 " + limit, null));
            }
            return List.of();
        }
    }

    public static final class LargeAmountRule implements RiskRule {
        @Override
        public String code() {
            return "R008";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            if (!context.largeRuleEnabled() || context.largeAmount() == null) {
                return List.of();
            }
            List<Hit> hits = new ArrayList<>();
            for (InvoiceFact invoice : context.invoices()) {
                if (invoice.total() != null && invoice.total().compareTo(context.largeAmount()) >= 0) {
                    hits.add(new Hit("R008", RiskLevel.MANUAL, "大额发票：价税合计达到 " + context.largeAmount(), invoice.id()));
                }
            }
            if (hits.isEmpty() && context.claimAmount() != null && context.claimAmount().compareTo(context.largeAmount()) >= 0) {
                hits.add(new Hit("R008", RiskLevel.MANUAL, "大额报销：报销总额达到 " + context.largeAmount(), null));
            }
            return hits;
        }
    }

    public static final class InvoiceDateRule implements RiskRule {
        @Override
        public String code() {
            return "R009";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            if (!context.invoiceDateRuleEnabled()) {
                return List.of();
            }
            int maxAgeDays = context.maxInvoiceAgeDays() == null ? 180 : context.maxInvoiceAgeDays();
            LocalDate today = LocalDate.now(SHANGHAI);
            List<Hit> hits = new ArrayList<>();
            for (InvoiceFact invoice : context.invoices()) {
                LocalDate date = invoice.invoiceDate();
                if (date == null) {
                    continue;
                }
                if (date.isAfter(today)) {
                    hits.add(new Hit("R009", RiskLevel.MANUAL, "发票日期异常：开票日期晚于当前日期", invoice.id()));
                } else if (ChronoUnit.DAYS.between(date, today) > maxAgeDays) {
                    hits.add(new Hit("R009", RiskLevel.MANUAL, "发票日期异常：开票日期距今已超过 " + maxAgeDays + " 天", invoice.id()));
                }
            }
            return hits;
        }
    }

    public static final class TaxMathRule implements RiskRule {
        @Override
        public String code() {
            return "R010";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            if (!context.taxMathRuleEnabled()) {
                return List.of();
            }
            List<Hit> hits = new ArrayList<>();
            for (InvoiceFact invoice : context.invoices()) {
                if (invoice.amount() == null || invoice.tax() == null || invoice.total() == null) {
                    continue;
                }
                BigDecimal diff = invoice.amount().add(invoice.tax()).subtract(invoice.total()).abs();
                if (diff.compareTo(TAX_TOLERANCE) > 0) {
                    hits.add(new Hit("R010", RiskLevel.MANUAL, "价税勾稽异常：不含税金额与税额之和不等于价税合计", invoice.id()));
                }
            }
            return hits;
        }
    }

    public static final class VisualTamperRule implements RiskRule {
        @Override
        public String code() {
            return "R012";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            if (!context.tamperRuleEnabled()) {
                return List.of();
            }
            List<Hit> hits = new ArrayList<>();
            for (InvoiceFact invoice : context.invoices()) {
                int score = invoice.tamperRiskScore();
                if (score >= 80) {
                    String note = blank(invoice.tamperNotes()) ? "存在明显 PS 涂改或伪造特征" : invoice.tamperNotes().trim();
                    hits.add(new Hit("R012", RiskLevel.REJECT,
                            "票面视觉防伪高危拦截（风险分 " + score + "）：" + note, invoice.id()));
                } else if (score >= 50) {
                    String note = blank(invoice.tamperNotes()) ? "存在翻拍反光、模糊或局部异常" : invoice.tamperNotes().trim();
                    hits.add(new Hit("R012", RiskLevel.MANUAL,
                            "票面视觉防伪预警（风险分 " + score + "）：" + note, invoice.id()));
                }
            }
            return hits;
        }
    }

    public static final class SplitClaimRule implements RiskRule {
        @Override
        public String code() {
            return "R013";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            if (!context.splitRuleEnabled()) {
                return List.of();
            }
            List<CategorySplitFact> categoryFacts = context.categorySplitFacts();
            if (categoryFacts != null && !categoryFacts.isEmpty()) {
                List<Hit> hits = new ArrayList<>();
                for (CategorySplitFact cat : categoryFacts) {
                    if (cat.limitAmount() == null || cat.currentAmount() == null) {
                        continue;
                    }
                    if (cat.currentAmount().compareTo(cat.limitAmount()) > 0 || cat.priorCount() < 1) {
                        continue;
                    }
                    BigDecimal priorSum = cat.priorSum() == null ? BigDecimal.ZERO : cat.priorSum();
                    BigDecimal combined = priorSum.add(cat.currentAmount());
                    BigDecimal threshold = cat.limitAmount().multiply(new BigDecimal("1.20")).setScale(2, RoundingMode.HALF_UP);
                    if (combined.compareTo(threshold) > 0) {
                        long totalCount = cat.priorCount() + 1;
                        String catLabel = blank(cat.expenseTypeName()) ? "同类目" : "「" + cat.expenseTypeName() + "」类目";
                        hits.add(new Hit(
                                "R013",
                                RiskLevel.MANUAL,
                                "疑似拆单避限：近 7 天" + catLabel + "累计申报 " + totalCount + " 笔均未超限额，合计 ¥"
                                        + combined.setScale(2, RoundingMode.HALF_UP) + " 已超过标准限额 120%",
                                null
                        ));
                    }
                }
                return hits;
            }
            if (context.limitAmount() == null || context.claimAmount() == null) {
                return List.of();
            }
            if (context.claimAmount().compareTo(context.limitAmount()) > 0 || context.recentSameTypeBelowLimitCount() < 1) {
                return List.of();
            }
            BigDecimal priorSum = context.recentSameTypeBelowLimitSum() == null
                    ? BigDecimal.ZERO
                    : context.recentSameTypeBelowLimitSum();
            BigDecimal combined = priorSum.add(context.claimAmount());
            BigDecimal threshold = context.limitAmount().multiply(new BigDecimal("1.20")).setScale(2, RoundingMode.HALF_UP);
            if (combined.compareTo(threshold) > 0) {
                long totalCount = context.recentSameTypeBelowLimitCount() + 1;
                return List.of(new Hit(
                        "R013",
                        RiskLevel.MANUAL,
                        "疑似拆单避限：近 7 天同类目累计申报 " + totalCount + " 笔均未超限额，合计 ¥"
                                + combined.setScale(2, RoundingMode.HALF_UP) + " 已超过标准限额 120%",
                        null
                ));
            }
            return List.of();
        }
    }

    public static final class WeekendExpenseRule implements RiskRule {
        @Override
        public String code() {
            return "R014";
        }

        @Override
        public List<Hit> evaluate(Context context) {
            if (!context.weekendRuleEnabled()) {
                return List.of();
            }
            String typeName = trim(context.expenseTypeName());
            boolean isOfficeLike = typeName.contains("办公") || typeName.contains("招待") || typeName.contains("会议");
            boolean isTravelLike = typeName.contains("差旅") || typeName.contains("住宿") || typeName.contains("交通");
            boolean highNonTravel = !isTravelLike
                    && context.claimAmount() != null
                    && context.claimAmount().compareTo(new BigDecimal("300.00")) >= 0;
            if (!isOfficeLike && !highNonTravel) {
                return List.of();
            }
            List<Hit> hits = new ArrayList<>();
            for (InvoiceFact invoice : context.invoices()) {
                LocalDate date = invoice.invoiceDate();
                if (date == null) {
                    continue;
                }
                DayOfWeek dow = date.getDayOfWeek();
                if (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) {
                    String dayLabel = dow == DayOfWeek.SATURDAY ? "周六" : "周日";
                    hits.add(new Hit(
                            "R014",
                            RiskLevel.MANUAL,
                            "周末异常消费预警：发票开票日期 " + date + "（" + dayLabel + "）非工作日开具，请核实业务真实性",
                            invoice.id()
                    ));
                }
            }
            return hits;
        }
    }

    private static boolean serialPair(InvoiceFact invoice, String sellerTaxNo, String number, LocalDate date, int days) {
        if (!trim(invoice.sellerTaxNo()).equals(trim(sellerTaxNo)) || !numeric(number) || date == null) {
            return false;
        }
        BigDecimal left = new BigDecimal(invoice.invoiceNumber().trim());
        BigDecimal right = new BigDecimal(number.trim());
        if (left.subtract(right).abs().compareTo(BigDecimal.ONE) != 0) {
            return false;
        }
        return Math.abs(ChronoUnit.DAYS.between(invoice.invoiceDate(), date)) <= days;
    }

    private static boolean numeric(String value) {
        return value != null && value.trim().matches("\\d+");
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    public record InvoiceFact(
            Long id,
            String normalizedNo,
            String invoiceNumber,
            LocalDate invoiceDate,
            String sellerTaxNo,
            String buyerName,
            BigDecimal total,
            String fileSha256,
            String buyerTaxNo,
            BigDecimal amount,
            BigDecimal tax,
            int tamperRiskScore,
            String tamperNotes
    ) {
        public InvoiceFact(
                Long id,
                String normalizedNo,
                String invoiceNumber,
                LocalDate invoiceDate,
                String sellerTaxNo,
                String buyerName,
                BigDecimal total,
                String fileSha256,
                String buyerTaxNo,
                BigDecimal amount,
                BigDecimal tax
        ) {
            this(id, normalizedNo, invoiceNumber, invoiceDate, sellerTaxNo, buyerName, total,
                    fileSha256, buyerTaxNo, amount, tax, 0, null);
        }

        public InvoiceFact(
                Long id,
                String normalizedNo,
                String invoiceNumber,
                LocalDate invoiceDate,
                String sellerTaxNo,
                String buyerName,
                BigDecimal total
        ) {
            this(id, normalizedNo, invoiceNumber, invoiceDate, sellerTaxNo, buyerName, total,
                    null, null, null, null, 0, null);
        }
    }

    public record OccupiedInvoice(
            String normalizedNo,
            String claimNo,
            String sellerTaxNo,
            String invoiceNumber,
            LocalDate invoiceDate,
            String fileSha256
    ) {
        public OccupiedInvoice(
                String normalizedNo,
                String claimNo,
                String sellerTaxNo,
                String invoiceNumber,
                LocalDate invoiceDate
        ) {
            this(normalizedNo, claimNo, sellerTaxNo, invoiceNumber, invoiceDate, null);
        }
    }

    public record ItemLimitFact(
            Long expenseTypeId,
            String expenseTypeName,
            BigDecimal amount,
            BigDecimal limitAmount
    ) {
    }

    public record CategorySplitFact(
            Long expenseTypeId,
            String expenseTypeName,
            BigDecimal currentAmount,
            BigDecimal limitAmount,
            long priorCount,
            BigDecimal priorSum
    ) {
    }

    public record Context(
            BigDecimal claimAmount,
            BigDecimal limitAmount,
            String buyerName,
            BigDecimal manualRatio,
            Integer serialDays,
            Integer frequentCount,
            BigDecimal largeAmount,
            boolean limitRuleEnabled,
            boolean serialRuleEnabled,
            boolean frequentRuleEnabled,
            boolean largeRuleEnabled,
            long recentClaimCount,
            List<InvoiceFact> invoices,
            List<OccupiedInvoice> occupied,
            String buyerTaxNo,
            Integer maxInvoiceAgeDays,
            boolean invoiceDateRuleEnabled,
            boolean taxMathRuleEnabled,
            boolean tamperRuleEnabled,
            boolean splitRuleEnabled,
            long recentSameTypeBelowLimitCount,
            BigDecimal recentSameTypeBelowLimitSum,
            boolean weekendRuleEnabled,
            String expenseTypeName,
            List<ItemLimitFact> itemLimits,
            List<CategorySplitFact> categorySplitFacts
    ) {
        public Context(
                BigDecimal claimAmount,
                BigDecimal limitAmount,
                String buyerName,
                BigDecimal manualRatio,
                Integer serialDays,
                Integer frequentCount,
                BigDecimal largeAmount,
                boolean limitRuleEnabled,
                boolean serialRuleEnabled,
                boolean frequentRuleEnabled,
                boolean largeRuleEnabled,
                long recentClaimCount,
                List<InvoiceFact> invoices,
                List<OccupiedInvoice> occupied,
                String buyerTaxNo,
                Integer maxInvoiceAgeDays,
                boolean invoiceDateRuleEnabled,
                boolean taxMathRuleEnabled,
                boolean tamperRuleEnabled,
                boolean splitRuleEnabled,
                long recentSameTypeBelowLimitCount,
                BigDecimal recentSameTypeBelowLimitSum,
                boolean weekendRuleEnabled,
                String expenseTypeName,
                List<ItemLimitFact> itemLimits
        ) {
            this(
                    claimAmount, limitAmount, buyerName, manualRatio, serialDays, frequentCount, largeAmount,
                    limitRuleEnabled, serialRuleEnabled, frequentRuleEnabled, largeRuleEnabled,
                    recentClaimCount, invoices, occupied, buyerTaxNo, maxInvoiceAgeDays,
                    invoiceDateRuleEnabled, taxMathRuleEnabled,
                    tamperRuleEnabled, splitRuleEnabled, recentSameTypeBelowLimitCount, recentSameTypeBelowLimitSum,
                    weekendRuleEnabled, expenseTypeName, itemLimits, List.of()
            );
        }
        public Context(
                BigDecimal claimAmount,
                BigDecimal limitAmount,
                String buyerName,
                BigDecimal manualRatio,
                Integer serialDays,
                Integer frequentCount,
                BigDecimal largeAmount,
                boolean limitRuleEnabled,
                boolean serialRuleEnabled,
                boolean frequentRuleEnabled,
                boolean largeRuleEnabled,
                long recentClaimCount,
                List<InvoiceFact> invoices,
                List<OccupiedInvoice> occupied,
                String buyerTaxNo,
                Integer maxInvoiceAgeDays,
                boolean invoiceDateRuleEnabled,
                boolean taxMathRuleEnabled,
                boolean tamperRuleEnabled,
                boolean splitRuleEnabled,
                long recentSameTypeBelowLimitCount,
                BigDecimal recentSameTypeBelowLimitSum,
                boolean weekendRuleEnabled,
                String expenseTypeName
        ) {
            this(
                    claimAmount, limitAmount, buyerName, manualRatio, serialDays, frequentCount, largeAmount,
                    limitRuleEnabled, serialRuleEnabled, frequentRuleEnabled, largeRuleEnabled,
                    recentClaimCount, invoices, occupied, buyerTaxNo, maxInvoiceAgeDays,
                    invoiceDateRuleEnabled, taxMathRuleEnabled,
                    tamperRuleEnabled, splitRuleEnabled, recentSameTypeBelowLimitCount, recentSameTypeBelowLimitSum,
                    weekendRuleEnabled, expenseTypeName, List.of()
            );
        }

        public Context(
                BigDecimal claimAmount,
                BigDecimal limitAmount,
                String buyerName,
                BigDecimal manualRatio,
                Integer serialDays,
                Integer frequentCount,
                BigDecimal largeAmount,
                boolean limitRuleEnabled,
                boolean serialRuleEnabled,
                boolean frequentRuleEnabled,
                boolean largeRuleEnabled,
                long recentClaimCount,
                List<InvoiceFact> invoices,
                List<OccupiedInvoice> occupied,
                String buyerTaxNo,
                Integer maxInvoiceAgeDays,
                boolean invoiceDateRuleEnabled,
                boolean taxMathRuleEnabled
        ) {
            this(
                    claimAmount, limitAmount, buyerName, manualRatio, serialDays, frequentCount, largeAmount,
                    limitRuleEnabled, serialRuleEnabled, frequentRuleEnabled, largeRuleEnabled,
                    recentClaimCount, invoices, occupied, buyerTaxNo, maxInvoiceAgeDays,
                    invoiceDateRuleEnabled, taxMathRuleEnabled,
                    false, false, 0L, BigDecimal.ZERO, false, "", List.of()
            );
        }

        public Context(
                BigDecimal claimAmount,
                BigDecimal limitAmount,
                String buyerName,
                BigDecimal manualRatio,
                Integer serialDays,
                Integer frequentCount,
                BigDecimal largeAmount,
                boolean limitRuleEnabled,
                boolean serialRuleEnabled,
                boolean frequentRuleEnabled,
                boolean largeRuleEnabled,
                long recentClaimCount,
                List<InvoiceFact> invoices,
                List<OccupiedInvoice> occupied
        ) {
            this(
                    claimAmount, limitAmount, buyerName, manualRatio, serialDays, frequentCount, largeAmount,
                    limitRuleEnabled, serialRuleEnabled, frequentRuleEnabled, largeRuleEnabled,
                    recentClaimCount, invoices, occupied,
                    null, 180, false, false,
                    false, false, 0L, BigDecimal.ZERO, false, "", List.of()
            );
        }
    }

    public record Hit(String code, RiskLevel level, String message, Long invoiceId) {
    }

    public record Outcome(RiskLevel level, int riskScore, List<Hit> hits, Map<String, Long> ruleDurationsMs) {
        public Outcome(RiskLevel level, List<Hit> hits) {
            this(level, 0, hits, Map.of());
        }

        static Outcome reject(List<Hit> hits, int riskScore, Map<String, Long> ruleDurationsMs) {
            return new Outcome(RiskLevel.REJECT, riskScore, List.copyOf(hits), Map.copyOf(ruleDurationsMs));
        }
    }
}
