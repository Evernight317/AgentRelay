package dev.agentrelay.api.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;

public record EventView(
        String id,
        long eventSequence,
        String eventType,
        String nodeId,
        JsonNode payload,
        Instant createdAt
) {}
