package dev.agentrelay.api.dto;

import java.time.Instant;
import java.util.List;

public record ClaimResponse(
        String nodeId,
        String taskId,
        String nodeKey,
        String nodeType,
        String payload,
        List<String> dependencies,
        String checkpoint,
        long fencingToken,
        int attempt,
        int maxAttempts,
        Instant leaseExpiresAt
) {}
