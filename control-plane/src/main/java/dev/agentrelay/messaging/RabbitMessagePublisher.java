package dev.agentrelay.messaging;

import dev.agentrelay.config.MessagingProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

@Component
@Profile("rabbit")
@ConditionalOnProperty(name = "agentrelay.messaging.enabled", havingValue = "true")
public class RabbitMessagePublisher implements MessagePublisher {
    private final RabbitTemplate rabbitTemplate;
    private final MessagingProperties properties;

    public RabbitMessagePublisher(RabbitTemplate rabbitTemplate, MessagingProperties properties) {
        this.rabbitTemplate = rabbitTemplate;
        this.properties = properties;
    }

    @Override
    public void publish(OutboxMessage message) throws Exception {
        CorrelationData correlation = new CorrelationData(message.messageId());
        rabbitTemplate.convertAndSend(properties.getExchange(), properties.getRoutingKey(), message.payload(), outgoing -> {
            outgoing.getMessageProperties().setMessageId(message.messageId());
            outgoing.getMessageProperties().setContentType("application/json");
            outgoing.getMessageProperties().setHeader("eventType", message.eventType());
            outgoing.getMessageProperties().setHeader("aggregateId", message.aggregateId());
            return outgoing;
        }, correlation);
        CorrelationData.Confirm confirm = correlation.getFuture()
                .get(properties.getConfirmTimeoutSeconds(), TimeUnit.SECONDS);
        if (!confirm.isAck()) {
            throw new IllegalStateException("RabbitMQ rejected outbox message: " + confirm.getReason());
        }
    }
}
