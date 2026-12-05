package dev.agentrelay.api.dto;

import com.fasterxml.jackson.databind.JsonNode;
import dev.agentrelay.domain.NodeStatus;

import java.time.Instant;
import java.util.List;

public record NodeView(
        String id,
        String key,
        String type,
        JsonNode payload,
        List<String> dependsOn,
        NodeStatus status,
        int attempts,
        int maxAttempts,
        String checkpoint,
        String result,
        String lastError,
        String approvalComment,
        Instant availableAt,
        Instant completedAt
) {}
