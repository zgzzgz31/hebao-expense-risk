package com.hebao.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hebao.claim.ClaimMessage;
import com.hebao.config.RabbitConfig;
import com.hebao.recognition.RecognitionService;
import com.rabbitmq.client.GetResponse;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * RabbitMQ 死信队列（q.recognize.dlq）无损查看、白名单原路由重放与清理服务。
 */
@Service
public class DlqManagementService {

    private static final Set<String> ALLOWED_REPLAY_ROUTING_KEYS = Set.of(
            "recognize",
            "recognize.timeout",
            "finance.remind"
    );

    private final RabbitTemplate rabbitTemplate;
    private final AmqpAdmin amqpAdmin;
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redis;
    private final ObjectProvider<RecognitionService> recognitionServiceProvider;

    public DlqManagementService(
            RabbitTemplate rabbitTemplate,
            AmqpAdmin amqpAdmin,
            ObjectMapper objectMapper,
            StringRedisTemplate redis
    ) {
        this(rabbitTemplate, amqpAdmin, objectMapper, redis, null);
    }

    @Autowired
    public DlqManagementService(
            RabbitTemplate rabbitTemplate,
            AmqpAdmin amqpAdmin,
            ObjectMapper objectMapper,
            StringRedisTemplate redis,
            ObjectProvider<RecognitionService> recognitionServiceProvider
    ) {
        this.rabbitTemplate = rabbitTemplate;
        this.amqpAdmin = amqpAdmin;
        this.objectMapper = objectMapper;
        this.redis = redis;
        this.recognitionServiceProvider = recognitionServiceProvider;
    }

    public List<DlqMessageView> peekDlq(int limit) {
        int safeLimit = Math.min(50, Math.max(1, limit));
        return rabbitTemplate.execute(channel -> {
            List<DlqMessageView> result = new ArrayList<>();
            long lastTag = -1L;
            for (int i = 0; i < safeLimit; i++) {
                GetResponse response = channel.basicGet(RabbitConfig.RECOGNIZE_DLQ, false);
                if (response == null) {
                    break;
                }
                lastTag = response.getEnvelope().getDeliveryTag();
                String payload = new String(response.getBody(), StandardCharsets.UTF_8);
                Map<String, Object> headers = response.getProps().getHeaders();
                String error = headerText(headers, "x-exception-message");
                String originRoutingKey = headerText(headers, "x-original-routingKey");
                Long claimId = null;
                String messageId = null;
                try {
                    ClaimMessage parsed = objectMapper.readValue(payload, ClaimMessage.class);
                    claimId = parsed.claimId();
                    messageId = parsed.messageId();
                } catch (Exception ignored) {
                }
                result.add(new DlqMessageView(claimId, messageId, originRoutingKey, error, payload));
            }
            if (lastTag > 0) {
                channel.basicNack(lastTag, true, true);
            }
            return result;
        });
    }

    public int replayAll() {
        Integer count = rabbitTemplate.execute(channel -> {
            int replayed = 0;
            for (int i = 0; i < 100; i++) {
                GetResponse response = channel.basicGet(RabbitConfig.RECOGNIZE_DLQ, false);
                if (response == null) {
                    break;
                }
                long tag = response.getEnvelope().getDeliveryTag();
                String payload = new String(response.getBody(), StandardCharsets.UTF_8);
                Map<String, Object> headers = response.getProps().getHeaders();
                String originRoutingKey = headerText(headers, "x-original-routingKey");
                String targetRoutingKey = (originRoutingKey != null && ALLOWED_REPLAY_ROUTING_KEYS.contains(originRoutingKey))
                        ? originRoutingKey
                        : "recognize";
                ClaimMessage msg = objectMapper.readValue(payload, ClaimMessage.class);
                if (msg.messageId() != null && !msg.messageId().isBlank()) {
                    redis.delete("mq:consumed:" + msg.messageId());
                }
                if ("recognize".equals(targetRoutingKey) && msg.claimId() != null && recognitionServiceProvider != null) {
                    RecognitionService recognitionService = recognitionServiceProvider.getIfAvailable();
                    if (recognitionService != null) {
                        recognitionService.prepareForDlqReplay(msg.claimId());
                    }
                }
                rabbitTemplate.convertAndSend(
                        RabbitConfig.EXCHANGE,
                        targetRoutingKey,
                        msg,
                        new CorrelationData("dlq-replay-" + UUID.randomUUID())
                );
                channel.basicAck(tag, false);
                replayed++;
            }
            return replayed;
        });
        return count == null ? 0 : count;
    }

    public void purge() {
        amqpAdmin.purgeQueue(RabbitConfig.RECOGNIZE_DLQ, false);
    }

    private static String headerText(Map<String, Object> headers, String key) {
        if (headers == null || !headers.containsKey(key) || headers.get(key) == null) {
            return null;
        }
        return String.valueOf(headers.get(key));
    }

    public record DlqMessageView(
            Long claimId,
            String messageId,
            String originRoutingKey,
            String exceptionMessage,
            String payload
    ) {
    }
}
