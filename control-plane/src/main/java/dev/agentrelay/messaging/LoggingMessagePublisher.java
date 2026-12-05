package dev.agentrelay.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "agentrelay.messaging.enabled", havingValue = "false", matchIfMissing = true)
public class LoggingMessagePublisher implements MessagePublisher {
    private static final Logger log = LoggerFactory.getLogger(LoggingMessagePublisher.class);

    @Override
    public void publish(OutboxMessage message) {
        // Returning successfully lets the relay mark the row published in local/noop mode.
        log.debug("Local outbox message {} ({}) acknowledged without MQ", message.messageId(), message.eventType());
    }
}
