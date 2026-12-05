package dev.agentrelay.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

public record CreateTaskRequest(
        @NotBlank @Size(max = 60000) String goal,
        List<@Valid NodeDefinitionRequest> nodes
) {}
