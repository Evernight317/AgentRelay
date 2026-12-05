package dev.agentrelay.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record ToolPrepareRequest(
        @NotBlank @Size(max = 36) String nodeId,
        @NotBlank @Size(max = 128) String workerId,
        @NotNull @Positive Long fencingToken,
        @NotBlank @Size(max = 128) String callKey,
        @NotBlank @Size(max = 128) String toolName,
        @NotBlank @Pattern(regexp = "[0-9a-fA-F]{64}") String requestHash,
        boolean idempotent
) {}
