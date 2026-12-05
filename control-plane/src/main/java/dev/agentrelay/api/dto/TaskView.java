package dev.agentrelay.api.dto;

import dev.agentrelay.domain.TaskStatus;

import java.time.Instant;
import java.util.List;

public record TaskView(
        String id,
        String goal,
        TaskStatus status,
        List<NodeView> nodes,
        long waitingApprovalCount,
        Instant createdAt,
        Instant updatedAt,
        Instant completedAt
) {}
