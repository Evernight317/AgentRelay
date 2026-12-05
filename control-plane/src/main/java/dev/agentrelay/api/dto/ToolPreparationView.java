package dev.agentrelay.api.dto;

import dev.agentrelay.domain.ToolCallStatus;

public record ToolPreparationView(
        String callId,
        boolean shouldExecute,
        ToolCallStatus status,
        String result
) {}
