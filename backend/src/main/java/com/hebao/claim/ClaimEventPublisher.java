package com.hebao.claim;

import com.hebao.config.RabbitConfig;
import com.hebao.outbox.OutboxRelayService;
import org.springframework.stereotype.Component;

@Component
public class ClaimEventPublisher {

    private final OutboxRelayService outboxRelayService;

    public ClaimEventPublisher(OutboxRelayService outboxRelayService) {
        this.outboxRelayService = outboxRelayService;
    }

    public void publishRecognize(Long claimId) {
        outboxRelayService.enqueue(
                "CLAIM",
                claimId,
                RabbitConfig.EXCHANGE,
                "recognize",
                ClaimMessage.of(claimId, "RECOGNIZE")
        );
        outboxRelayService.enqueue(
                "CLAIM",
                claimId,
                RabbitConfig.EXCHANGE,
                "recognize.delay",
                ClaimMessage.of(claimId, "RECOGNIZE_TIMEOUT")
        );
    }

    public void publishFinanceRemind(Long claimId) {
        outboxRelayService.enqueue(
                "CLAIM",
                claimId,
                RabbitConfig.EXCHANGE,
                "finance.delay",
                ClaimMessage.of(claimId, "FINANCE_REMIND")
        );
    }
}
