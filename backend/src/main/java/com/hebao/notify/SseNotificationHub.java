package com.hebao.notify;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 基于 SSE + Redis Pub/Sub 跨实例广播的实时事件推送中心，支持无状态多节点水平扩展。
 */
@Service
public class SseNotificationHub {

    public static final String REDIS_CHANNEL = "hebao:sse:broadcast";
    private static final String DISCONNECT_EVENT = "__DISCONNECT__";
    private static final Logger log = LoggerFactory.getLogger(SseNotificationHub.class);
    private static final long TIMEOUT_MS = 30 * 60 * 1000L;
    static final int MAX_CONNECTIONS_PER_USER = 5;

    private final Map<Long, CopyOnWriteArrayList<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    public SseNotificationHub(StringRedisTemplate redis, ObjectMapper objectMapper) {
        this.redis = redis;
        this.objectMapper = objectMapper;
    }

    public SseEmitter connect(Long userId) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        emitters.compute(userId, (uid, existing) -> {
            CopyOnWriteArrayList<SseEmitter> list = existing == null ? new CopyOnWriteArrayList<>() : existing;
            while (list.size() >= MAX_CONNECTIONS_PER_USER) {
                SseEmitter evicted = list.remove(0);
                try {
                    evicted.complete();
                } catch (RuntimeException ignored) {
                }
            }
            list.add(emitter);
            return list;
        });
        Runnable cleanup = () -> remove(userId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ignored -> cleanup.run());
        try {
            emitter.send(SseEmitter.event()
                    .name("CONNECTED")
                    .data(Map.of("userId", userId, "connectedAt", Instant.now().toString())));
        } catch (IOException | RuntimeException exception) {
            remove(userId, emitter);
        }
        return emitter;
    }

    public void pushToUser(Long userId, String eventName, Object payload) {
        if (userId == null) {
            return;
        }
        try {
            String message = objectMapper.writeValueAsString(new BroadcastEnvelope(userId, eventName, payload));
            Long receivers = redis.convertAndSend(REDIS_CHANNEL, message);
            if (receivers == null || receivers == 0L) {
                deliverLocally(userId, eventName, payload);
            }
        } catch (Exception exception) {
            log.debug("Redis Pub/Sub 广播 SSE 降级为本机直推: {}", exception.getMessage());
            deliverLocally(userId, eventName, payload);
        }
    }

    public void pushToUsers(Collection<Long> userIds, String eventName, Object payload) {
        if (userIds == null) {
            return;
        }
        for (Long userId : userIds) {
            pushToUser(userId, eventName, payload);
        }
    }

    public void disconnectUser(Long userId) {
        if (userId == null) {
            return;
        }
        try {
            String message = objectMapper.writeValueAsString(new BroadcastEnvelope(userId, DISCONNECT_EVENT, null));
            Long receivers = redis.convertAndSend(REDIS_CHANNEL, message);
            if (receivers == null || receivers == 0L) {
                disconnectLocally(userId);
            }
        } catch (Exception exception) {
            disconnectLocally(userId);
        }
    }

    public void disconnectLocally(Long userId) {
        if (userId == null) {
            return;
        }
        List<SseEmitter> list = emitters.remove(userId);
        if (list == null) {
            return;
        }
        for (SseEmitter emitter : list) {
            try {
                emitter.complete();
            } catch (RuntimeException ignored) {
            }
        }
    }

    public void onRedisMessage(String rawMessage) {
        if (rawMessage == null || rawMessage.isBlank()) {
            return;
        }
        try {
            BroadcastEnvelope envelope = objectMapper.readValue(rawMessage, BroadcastEnvelope.class);
            if (DISCONNECT_EVENT.equals(envelope.eventName())) {
                disconnectLocally(envelope.userId());
                return;
            }
            deliverLocally(envelope.userId(), envelope.eventName(), envelope.payload());
        } catch (Exception exception) {
            log.debug("解析跨实例 SSE 广播消息失败: {}", exception.getMessage());
        }
    }

    public void deliverLocally(Long userId, String eventName, Object payload) {
        if (userId == null) {
            return;
        }
        List<SseEmitter> list = emitters.get(userId);
        if (list == null || list.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : list) {
            try {
                emitter.send(SseEmitter.event().name(eventName).data(payload));
            } catch (IOException | RuntimeException exception) {
                remove(userId, emitter);
            }
        }
    }

    @Scheduled(fixedRate = 25000)
    public void heartbeat() {
        emitters.forEach((userId, list) -> {
            for (SseEmitter emitter : list) {
                try {
                    emitter.send(SseEmitter.event().name("PING").data("ok"));
                } catch (IOException | RuntimeException exception) {
                    remove(userId, emitter);
                }
            }
        });
    }

    private void remove(Long userId, SseEmitter emitter) {
        emitters.computeIfPresent(userId, (uid, list) -> {
            list.remove(emitter);
            return list.isEmpty() ? null : list;
        });
    }

    public record BroadcastEnvelope(Long userId, String eventName, Object payload) {
    }
}
