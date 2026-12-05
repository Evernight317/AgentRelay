package dev.agentrelay.api.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record HeartbeatRequest(
        @NotBlank @Size(max = 128) String workerId,
        @NotNull @Positive Long fencingToken,
        @NotNull @Min(1) Integer leaseSeconds
) {}
