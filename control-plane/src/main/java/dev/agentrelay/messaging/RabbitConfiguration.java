package dev.agentrelay.messaging;

import dev.agentrelay.config.MessagingProperties;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("rabbit")
public class RabbitConfiguration {
    @Bean
    TopicExchange executionExchange(MessagingProperties properties) {
        return new TopicExchange(properties.getExchange(), true, false);
    }

    @Bean
    Queue executionQueue(MessagingProperties properties) {
        return new Queue(properties.getQueue(), true);
    }

    @Bean
    Binding executionBinding(Queue executionQueue, TopicExchange executionExchange, MessagingProperties properties) {
        return BindingBuilder.bind(executionQueue).to(executionExchange).with(properties.getRoutingKey());
    }
}
