package dev.agentrelay.service;

import dev.agentrelay.config.ExecutionProperties;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
public class RetryPolicy {
    private final ExecutionProperties properties;

    public RetryPolicy(ExecutionProperties properties) {
        this.properties = properties;
    }

    public Instant nextAvailable(Instant databaseNow, int completedAttempts) {
        int shift = Math.min(16, Math.max(0, completedAttempts - 1));
        long delay = Math.min(properties.getRetryMaxDelaySeconds(),
                (long) properties.getRetryBaseDelaySeconds() << shift);
        return databaseNow.plusSeconds(delay);
    }
}
