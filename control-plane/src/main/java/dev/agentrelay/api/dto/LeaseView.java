package dev.agentrelay.api.dto;

import java.time.Instant;

public record LeaseView(String nodeId, long fencingToken, Instant leaseExpiresAt) {}
