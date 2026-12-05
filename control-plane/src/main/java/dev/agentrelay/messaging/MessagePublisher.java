package dev.agentrelay.messaging;

/** Publishes one durable outbox message; implementations must preserve its stable messageId. */
public interface MessagePublisher {
    void publish(OutboxMessage message) throws Exception;
}
