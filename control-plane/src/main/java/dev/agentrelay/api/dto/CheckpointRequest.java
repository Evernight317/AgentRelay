package dev.agentrelay.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record CheckpointRequest(
        @NotBlank @Size(max = 128) String workerId,
        @NotNull @Positive Long fencingToken,
        @NotNull String checkpoint,
        boolean awaitingApproval
) {}
