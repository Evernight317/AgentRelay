package dev.agentrelay.service;

import dev.agentrelay.api.dto.TaskView;

public record TaskCreationResult(TaskView task, boolean created) {}
