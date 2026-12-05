package dev.agentrelay.api.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ApprovalRequest(@NotNull Boolean approved, @Size(max = 4000) String comment) {}
