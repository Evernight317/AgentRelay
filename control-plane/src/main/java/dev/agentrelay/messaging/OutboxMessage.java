package dev.agentrelay.messaging;

public record OutboxMessage(
        String messageId,
        String aggregateId,
        String eventType,
        String payload
) {}
