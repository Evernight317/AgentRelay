package dev.agentrelay.service;

import dev.agentrelay.config.ExecutionProperties;
import dev.agentrelay.domain.NodeStatus;
import dev.agentrelay.domain.TaskEntity;
import dev.agentrelay.domain.TaskNodeEntity;
import dev.agentrelay.repository.TaskNodeRepository;
import dev.agentrelay.repository.TaskRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;

@Service
public class RecoveryService {
    private final TaskNodeRepository nodes;
    private final TaskRepository tasks;
    private final DatabaseClock clock;
    private final EventJournal journal;
    private final WorkerService workerService;
    private final ExecutionProperties properties;
    private final Counter retried;
    private final Counter failed;
    private final Counter cancelled;

    public RecoveryService(TaskNodeRepository nodes, TaskRepository tasks, DatabaseClock clock,
                           EventJournal journal, WorkerService workerService, ExecutionProperties properties,
                           MeterRegistry metrics) {
        this.nodes = nodes;
        this.tasks = tasks;
        this.clock = clock;
        this.journal = journal;
        this.workerService = workerService;
        this.properties = properties;
        this.retried = Counter.builder("agentrelay.recovery").tag("outcome", "ready").register(metrics);
        this.failed = Counter.builder("agentrelay.recovery").tag("outcome", "failed").register(metrics);
        this.cancelled = Counter.builder("agentrelay.recovery").tag("outcome", "cancelled").register(metrics);
    }

    @Transactional
    public int recoverBatch() {
        Instant scanTime = clock.now();
        var candidates = nodes.findExpiredCandidates(NodeStatus.LEASED, scanTime,
                PageRequest.of(0, properties.getRecoveryBatchSize()));
        int recovered = 0;
        for (var candidate : candidates) {
            TaskEntity task = tasks.findLockedById(candidate.getTaskId()).orElse(null);
            if (task == null) continue;
            TaskNodeEntity node = nodes.findLockedById(candidate.getNodeId()).orElse(null);
            if (node == null) continue;
            Instant now = clock.now();
            if (node.getStatus() != NodeStatus.LEASED || node.getLeaseExpiresAt() == null
                    || node.getLeaseExpiresAt().isAfter(now)) {
                continue;
            }
            if (task.getStatus().isTerminal()) {
                node.setStatus(NodeStatus.CANCELLED);
                node.setWorkerId(null);
                node.setLeaseExpiresAt(null);
                node.setCompletedAt(now);
                node.setUpdatedAt(now);
                journal.record(task, node, "NODE_CANCELLED", Map.of("reason", "terminal-task"), now);
                cancelled.increment();
                recovered++;
                continue;
            }
            journal.record(task, node, "NODE_LEASE_EXPIRED", Map.of(
                    "workerId", node.getWorkerId() == null ? "" : node.getWorkerId(),
                    "fencingToken", node.getLeaseToken(), "attempt", node.getAttempts()), now);
            workerService.failOrRetry(task, node, "Worker lease expired", true, now);
            if (node.getStatus() == NodeStatus.READY) retried.increment(); else failed.increment();
            recovered++;
        }
        return recovered;
    }
}
