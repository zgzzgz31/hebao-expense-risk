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
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
public class HebaoMetrics {

    private static final List<String> DEFAULT_EXPENSE_TYPES = List.of("交通", "餐饮", "住宿", "办公");
    private static final List<String> DEFAULT_MODES = List.of("pdf-text", "live-vlm", "mock", "cache:pdf-text", "cache:live-vlm");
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
    private final ExpenseClaimRepository expenseClaimRepository;
    private final RiskHitRepository riskHitRepository;

    public HebaoMetrics(
            MeterRegistry registry,
            OutboxEventRepository outboxEventRepository,
            ExpenseClaimRepository expenseClaimRepository,
            RiskHitRepository riskHitRepository
    ) {
        this.registry = registry;
        this.expenseClaimRepository = expenseClaimRepository;
        this.riskHitRepository = riskHitRepository;
        Gauge.builder("hebao_outbox_pending_count", outboxEventRepository,
                        repo -> repo.countByStatusIn(List.of(OutboxEvent.PENDING, OutboxEvent.SENDING)))
                .description("Pending or sending outbox events awaiting RabbitMQ relay")
                .register(registry);
        Gauge.builder("hebao_claims_persisted_total", expenseClaimRepository, ExpenseClaimRepository::count)
                .description("Total persisted expense claims in MySQL")
                .register(registry);
        Gauge.builder("hebao_risk_hits_persisted_total", riskHitRepository, RiskHitRepository::count)
                .description("Total persisted risk hits in MySQL")
                .register(registry);
    }

    @PostConstruct
    public void preRegisterMeters() {
        for (String type : DEFAULT_EXPENSE_TYPES) {
            Counter.builder("hebao_claims_submitted_total")
                    .tag("expenseType", type)
                    .register(registry);
        }
        DEFAULT_RULE_LEVELS.forEach((code, level) -> Counter.builder("hebao_risk_hits_total")
                .tag("ruleCode", code)
                .tag("level", level)
                .register(registry));
        for (String mode : DEFAULT_MODES) {
            Timer.builder("hebao_recognition_duration_seconds")
                    .tag("mode", mode)
                    .register(registry);
        }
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
        Timer.builder("hebao_recognition_duration_seconds")
                .tag("mode", mode == null ? "unknown" : mode)
                .register(registry)
                .record(Math.max(0L, durationMs), TimeUnit.MILLISECONDS);
    }
}
