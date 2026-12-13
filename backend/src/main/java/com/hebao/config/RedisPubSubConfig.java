package com.hebao.config;

import com.hebao.notify.SseNotificationHub;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;

@Configuration
public class RedisPubSubConfig {

    @Bean
    public MessageListener sseRedisMessageListener(SseNotificationHub hub) {
        return (message, pattern) -> {
            if (message != null && message.getBody() != null) {
                hub.onRedisMessage(new String(message.getBody(), StandardCharsets.UTF_8));
            }
        };
    }

    @Bean
    public RedisMessageListenerContainer redisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            MessageListener sseRedisMessageListener
    ) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(sseRedisMessageListener, new ChannelTopic(SseNotificationHub.REDIS_CHANNEL));
        return container;
    }
}
