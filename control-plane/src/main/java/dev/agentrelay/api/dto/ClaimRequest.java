package dev.agentrelay.api.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

public record ClaimRequest(
        @NotBlank @Size(max = 128) String workerId,
        @NotEmpty List<@NotBlank @Size(max = 64) String> supportedTypes,
        @Min(1) Integer leaseSeconds
) {}
