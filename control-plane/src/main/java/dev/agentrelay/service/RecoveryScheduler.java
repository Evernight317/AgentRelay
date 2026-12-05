package dev.agentrelay.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RecoveryScheduler {
    private final RecoveryService recovery;

    public RecoveryScheduler(RecoveryService recovery) {
        this.recovery = recovery;
    }

    @Scheduled(fixedDelayString = "${agentrelay.execution.recovery-scan-delay-ms:1000}")
    public void scan() {
        recovery.recoverBatch();
    }
}
