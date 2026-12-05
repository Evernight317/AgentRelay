package dev.agentrelay.api.dto;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

public record NodeDefinitionRequest(
        @NotBlank @Size(max = 64) String key,
        @NotBlank @Size(max = 64) String type,
        JsonNode payload,
        List<@NotBlank @Size(max = 64) String> dependsOn,
        @Min(1) @Max(100) Integer maxAttempts
) {}
