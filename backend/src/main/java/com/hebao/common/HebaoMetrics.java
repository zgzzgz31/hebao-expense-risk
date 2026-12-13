package com.hebao.common;

import com.hebao.claim.ExpenseClaimRepository;
import com.hebao.claim.RiskHitRepository;
import com.hebao.outbox.OutboxEvent;
import com.hebao.outbox.OutboxEventRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class HebaoMetrics {

    private static final Logger log = LoggerFactory.getLogger(HebaoMetrics.class);
    private static final List<String> DEFAULT_EXPENSE_TYPES = List.of("交通", "餐饮", "住宿", "办公");
    private static final List<String> DEFAULT_MODES = List.of(
            "pdf-text",
            "pdf+vlm-verify",
            "live-vlm",
            "mock",
            "cache:pdf-text",
            "cache:pdf+vlm-verify",
            "cache:live-vlm"
    );
    private static final Map<String, String> DEFAULT_RULE_LEVELS = Map.ofEntries(
            Map.entry("R001", "REJECT"),
            Map.entry("R002", "REJECT"),
            Map.entry("R003", "REJECT"),
            Map.entry("R004", "MANUAL"),
            Map.entry("R005", "MANUAL"),
            Map.entry("R006", "MANUAL"),
            Map.entry("R007", "MANUAL"),
            Map.entry("R008", "MANUAL"),
            Map.entry("R009", "MANUAL"),
            Map.entry("R010", "MANUAL"),
            Map.entry("R011", "MANUAL"),
            Map.entry("R012", "MANUAL"),
            Map.entry("R013", "MANUAL"),
            Map.entry("R014", "MANUAL")
    );

    private final MeterRegistry registry;
    private final OutboxEventRepository outboxEventRepository;
    private final ExpenseClaimRepository expenseClaimRepository;
    private final RiskHitRepository riskHitRepository;

    private final AtomicLong outboxPendingCount = new AtomicLong(0L);
    private final AtomicLong claimsPersistedCount = new AtomicLong(0L);
    private final AtomicLong riskHitsPersistedCount = new AtomicLong(0L);
    private final Map<String, AtomicLong> persistedRuleHitCounts = new ConcurrentHashMap<>();

    public HebaoMetrics(
            MeterRegistry registry,
            OutboxEventRepository outboxEventRepository,
            ExpenseClaimRepository expenseClaimRepository,
            RiskHitRepository riskHitRepository
    ) {
        this.registry = registry;
        this.outboxEventRepository = outboxEventRepository;
        this.expenseClaimRepository = expenseClaimRepository;
        this.riskHitRepository = riskHitRepository;

        Gauge.builder("hebao_outbox_pending_count", outboxPendingCount, AtomicLong::get)
                .description("Pending or sending outbox events awaiting RabbitMQ relay")
                .register(registry);
        Gauge.builder("hebao_claims_persisted", claimsPersistedCount, AtomicLong::get)
                .description("Persisted expense claims count in MySQL")
                .register(registry);
        Gauge.builder("hebao_risk_hits_persisted", riskHitsPersistedCount, AtomicLong::get)
                .description("Persisted risk hits count in MySQL")
                .register(registry);
    }

    @PostConstruct
    public void preRegisterMeters() {
        for (String type : DEFAULT_EXPENSE_TYPES) {
            Counter.builder("hebao_claims_submitted_total")
                    .tag("expenseType", type)
                    .register(registry);
        }
        DEFAULT_RULE_LEVELS.forEach((code, level) -> {
            Counter.builder("hebao_risk_hits_total")
                    .tag("ruleCode", code)
                    .tag("level", level)
                    .register(registry);
            ensurePersistedRuleGauge(code, level);
        });
        for (String mode : DEFAULT_MODES) {
            Timer.builder("hebao.recognition.duration")
                    .tag("mode", mode)
                    .register(registry);
        }
        refreshPersistedGauges();
    }

    @Scheduled(fixedDelay = 15000)
    public void refreshPersistedGauges() {
        try {
            outboxPendingCount.set(outboxEventRepository.countByStatusIn(List.of(OutboxEvent.PENDING, OutboxEvent.SENDING)));
            claimsPersistedCount.set(expenseClaimRepository.count());
            riskHitsPersistedCount.set(riskHitRepository.count());

            Map<String, Long> latestByRule = new HashMap<>();
            for (Object[] row : riskHitRepository.countByRuleCodeAndLevel()) {
                String code = String.valueOf(row[0]);
                String level = String.valueOf(row[1]);
                long cnt = ((Number) row[2]).longValue();
                String key = code + "|" + level;
                latestByRule.put(key, cnt);
                ensurePersistedRuleGauge(code, level).set(cnt);
            }
            persistedRuleHitCounts.forEach((key, holder) -> {
                if (!latestByRule.containsKey(key)) {
                    holder.set(0L);
                }
            });
        } catch (Exception exception) {
            log.debug("定时刷新持久化 Prometheus 指标缓存失败: {}", exception.getMessage());
        }
    }

    private AtomicLong ensurePersistedRuleGauge(String ruleCode, String level) {
        String key = ruleCode + "|" + level;
        return persistedRuleHitCounts.computeIfAbsent(key, ignored -> {
            AtomicLong holder = new AtomicLong(0L);
            Gauge.builder("hebao_risk_hits_persisted_by_rule", holder, AtomicLong::get)
                    .tag("ruleCode", ruleCode)
                    .tag("level", level)
                    .description("Persisted risk hits grouped by ruleCode and level")
                    .register(registry);
            return holder;
        });
    }

    public void recordSubmitted(String expenseType) {
        Counter.builder("hebao_claims_submitted_total")
                .tag("expenseType", expenseType == null ? "unknown" : expenseType)
                .register(registry)
                .increment();
    }

    public void recordStatusTransition(String status) {
        Counter.builder("hebao_claims_status_transition_total")
                .tag("status", status == null ? "unknown" : status)
                .register(registry)
                .increment();
    }

    public void recordRiskHit(String ruleCode, String level) {
        Counter.builder("hebao_risk_hits_total")
                .tag("ruleCode", ruleCode == null ? "unknown" : ruleCode)
                .tag("level", level == null ? "unknown" : level)
                .register(registry)
                .increment();
    }

    public void recordRecognitionDuration(String mode, long durationMs) {
        Timer.builder("hebao.recognition.duration")
                .tag("mode", mode == null ? "unknown" : mode)
                .register(registry)
                .record(Math.max(0L, durationMs), TimeUnit.MILLISECONDS);
    }
}
