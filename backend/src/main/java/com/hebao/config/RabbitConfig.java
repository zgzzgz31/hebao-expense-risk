package com.hebao.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hebao.claim.ClaimMessage;
import com.hebao.recognition.RecognitionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.retry.RepublishMessageRecoverer;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.charset.StandardCharsets;

@Configuration
public class RabbitConfig {

    private static final Logger log = LoggerFactory.getLogger(RabbitConfig.class);

    public static final String EXCHANGE = "hebao.claim";
    public static final String RECOGNIZE = "q.recognize";
    public static final String RECOGNIZE_DELAY = "q.recognize.delay";
    public static final String RECOGNIZE_TIMEOUT = "q.recognize.timeout";
    public static final String FINANCE_DELAY = "q.finance.delay";
    public static final String FINANCE_REMIND = "q.finance.remind";

    public static final String DLX_EXCHANGE = "hebao.dlx";
    public static final String RECOGNIZE_DLQ = "q.recognize.dlq";

    @Bean
    public DirectExchange claimExchange() {
        return new DirectExchange(EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange dlxExchange() {
        return new DirectExchange(DLX_EXCHANGE, true, false);
    }

    @Bean
    public Queue recognizeQueue() {
        return QueueBuilder.durable(RECOGNIZE).build();
    }

    @Bean
    public Queue recognizeDelayQueue() {
        return QueueBuilder.durable(RECOGNIZE_DELAY)
                .ttl(120_000)
                .deadLetterExchange(EXCHANGE)
                .deadLetterRoutingKey("recognize.timeout")
                .build();
    }

    @Bean
    public Queue recognizeTimeoutQueue() {
        return QueueBuilder.durable(RECOGNIZE_TIMEOUT).build();
    }

    @Bean
    public Queue financeDelayQueue() {
        return QueueBuilder.durable(FINANCE_DELAY)
                .ttl(86_400_000)
                .deadLetterExchange(EXCHANGE)
                .deadLetterRoutingKey("finance.remind")
                .build();
    }

    @Bean
    public Queue financeRemindQueue() {
        return QueueBuilder.durable(FINANCE_REMIND).build();
    }

    @Bean
    public Queue recognizeDlq() {
        return QueueBuilder.durable(RECOGNIZE_DLQ).build();
    }

    @Bean
    public Binding recognizeBinding(DirectExchange claimExchange, Queue recognizeQueue) {
        return BindingBuilder.bind(recognizeQueue).to(claimExchange).with("recognize");
    }

    @Bean
    public Binding recognizeDelayBinding(DirectExchange claimExchange, Queue recognizeDelayQueue) {
        return BindingBuilder.bind(recognizeDelayQueue).to(claimExchange).with("recognize.delay");
    }

    @Bean
    public Binding recognizeTimeoutBinding(DirectExchange claimExchange, Queue recognizeTimeoutQueue) {
        return BindingBuilder.bind(recognizeTimeoutQueue).to(claimExchange).with("recognize.timeout");
    }

    @Bean
    public Binding financeDelayBinding(DirectExchange claimExchange, Queue financeDelayQueue) {
        return BindingBuilder.bind(financeDelayQueue).to(claimExchange).with("finance.delay");
    }

    @Bean
    public Binding financeRemindBinding(DirectExchange claimExchange, Queue financeRemindQueue) {
        return BindingBuilder.bind(financeRemindQueue).to(claimExchange).with("finance.remind");
    }

    @Bean
    public Binding recognizeDlqBinding(DirectExchange dlxExchange, Queue recognizeDlq) {
        return BindingBuilder.bind(recognizeDlq).to(dlxExchange).with("recognize.dlq");
    }

    @Bean
    public MessageConverter jacksonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    public SmartInitializingSingleton rabbitCallbacksInitializer(RabbitTemplate rabbitTemplate) {
        return () -> {
            rabbitTemplate.setConfirmCallback((correlationData, ack, cause) -> {
                if (!ack) {
                    String id = correlationData == null ? "unknown" : correlationData.getId();
                    log.error("RabbitMQ 消息确认失败 correlationId={} cause={}", id, cause);
                }
            });
            rabbitTemplate.setReturnsCallback(returned -> log.error(
                    "RabbitMQ 消息无法路由 exchange={} routingKey={} replyCode={} replyText={}",
                    returned.getExchange(),
                    returned.getRoutingKey(),
                    returned.getReplyCode(),
                    returned.getReplyText()
            ));
        };
    }

    @Bean
    public SimpleRabbitListenerContainerFactory hebaoListenerContainerFactory(
            ConnectionFactory connectionFactory,
            SimpleRabbitListenerContainerFactoryConfigurer configurer,
            RabbitTemplate rabbitTemplate,
            ObjectMapper objectMapper,
            ObjectProvider<RecognitionService> recognitionServiceProvider
    ) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connectionFactory);
        RepublishMessageRecoverer recoverer = new RepublishMessageRecoverer(rabbitTemplate, DLX_EXCHANGE, "recognize.dlq") {
            @Override
            public void recover(Message message, Throwable cause) {
                super.recover(message, cause);
                try {
                    String payload = new String(message.getBody(), StandardCharsets.UTF_8);
                    ClaimMessage claimMessage = objectMapper.readValue(payload, ClaimMessage.class);
                    RecognitionService svc = recognitionServiceProvider.getIfAvailable();
                    if (svc != null && claimMessage != null && claimMessage.claimId() != null) {
                        svc.onDlqExhausted(claimMessage, cause);
                    }
                } catch (Exception ex) {
                    log.warn("DLQ 兜底回调处理异常: {}", ex.getMessage());
                }
            }
        };
        factory.setAdviceChain(RetryInterceptorBuilder.stateless()
                .maxAttempts(4)
                .backOffOptions(1000L, 2.0, 4000L)
                .recoverer(recoverer)
                .build());
        return factory;
    }
}
