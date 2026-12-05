package dev.agentrelay.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record FailNodeRequest(
        @NotBlank @Size(max = 128) String workerId,
        @NotNull @Positive Long fencingToken,
        @NotBlank @Size(max = 10000) String error,
        boolean retryable
) {}
