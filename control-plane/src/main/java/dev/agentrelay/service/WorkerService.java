package dev.agentrelay.service;

import dev.agentrelay.api.ApiException;
import dev.agentrelay.api.dto.CheckpointRequest;
import dev.agentrelay.api.dto.ClaimRequest;
import dev.agentrelay.api.dto.ClaimResponse;
import dev.agentrelay.api.dto.CompleteNodeRequest;
import dev.agentrelay.api.dto.FailNodeRequest;
import dev.agentrelay.api.dto.HeartbeatRequest;
import dev.agentrelay.api.dto.LeaseView;
import dev.agentrelay.config.ExecutionProperties;
import dev.agentrelay.domain.NodeStatus;
import dev.agentrelay.domain.TaskEntity;
import dev.agentrelay.domain.TaskNodeEntity;
import dev.agentrelay.domain.TaskStatus;
import dev.agentrelay.repository.TaskNodeRepository;
import dev.agentrelay.repository.TaskRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.annotation.Observed;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@Service
public class WorkerService {
    private final TaskNodeRepository nodes;
    private final TaskRepository tasks;
    private final DatabaseClock clock;
    private final ExecutionProperties properties;
    private final JsonService json;
    private final EventJournal journal;
    private final TaskLifecycle lifecycle;
    private final LeaseValidator leases;
    private final RetryPolicy retryPolicy;
    private final Counter claimSucceeded;
    private final Counter claimEmpty;

    public WorkerService(TaskNodeRepository nodes, TaskRepository tasks, DatabaseClock clock,
                         ExecutionProperties properties, JsonService json, EventJournal journal,
                         TaskLifecycle lifecycle, LeaseValidator leases, RetryPolicy retryPolicy,
                         MeterRegistry metrics) {
        this.nodes = nodes;
        this.tasks = tasks;
        this.clock = clock;
        this.properties = properties;
        this.json = json;
        this.journal = journal;
        this.lifecycle = lifecycle;
        this.leases = leases;
        this.retryPolicy = retryPolicy;
        this.claimSucceeded = Counter.builder("agentrelay.claims").tag("outcome", "claimed").register(metrics);
        this.claimEmpty = Counter.builder("agentrelay.claims").tag("outcome", "empty").register(metrics);
    }

    @Observed(name = "agentrelay.nodes.claim", contextualName = "node-claim")
    @Transactional
    public Optional<ClaimResponse> claim(ClaimRequest request) {
        Instant candidateTime = clock.now();
        int leaseSeconds = validLeaseSeconds(request.leaseSeconds());
        String workerId = request.workerId().trim();
        Set<String> types = new LinkedHashSet<>(request.supportedTypes().stream().map(String::trim).toList());
        var candidates = nodes.findClaimCandidates(NodeStatus.READY, candidateTime, types,
                List.of(TaskStatus.PENDING, TaskStatus.RUNNING));
        for (var candidate : candidates) {
            // Stable task -> node lock order prevents competing claims and recovery deadlocks.
            TaskEntity task = tasks.findLockedById(candidate.getTaskId()).orElse(null);
            if (task == null) continue;
            TaskNodeEntity node = nodes.findLockedById(candidate.getNodeId()).orElse(null);
            if (node == null) continue;
            Instant now = clock.now();
            List<TaskNodeEntity> all = nodes.findByTaskIdOrderByCreatedAtAscIdAsc(task.getId());
            if (!(task.getStatus() == TaskStatus.PENDING || task.getStatus() == TaskStatus.RUNNING)
                    || node.getStatus() != NodeStatus.READY
                    || !types.contains(node.getNodeType())
                    || node.getAvailableAt().isAfter(now)
                    || !lifecycle.dependenciesSucceeded(node, all)) {
                continue;
            }
            if (task.getStatus() == TaskStatus.PENDING) {
                task.setStatus(TaskStatus.RUNNING);
                journal.record(task, null, "TASK_RUNNING", Map.of(), now);
            }
            node.setStatus(NodeStatus.LEASED);
            node.setLeaseToken(node.getLeaseToken() + 1);
            node.setAttempts(node.getAttempts() + 1);
            node.setWorkerId(workerId);
            node.setLeaseExpiresAt(now.plusSeconds(leaseSeconds));
            node.setLastError(null);
            node.setCompletedAt(null);
            node.setUpdatedAt(now);
            journal.record(task, node, "NODE_LEASED", Map.of(
                    "workerId", workerId, "fencingToken", node.getLeaseToken(),
                    "attempt", node.getAttempts(), "leaseExpiresAt", node.getLeaseExpiresAt().toString()), now);
            claimSucceeded.increment();
            return Optional.of(new ClaimResponse(node.getId(), task.getId(), node.getNodeKey(), node.getNodeType(),
                    node.getPayload(), json.stringList(node.getDependencies()), node.getCheckpoint(),
                    node.getLeaseToken(), node.getAttempts(), node.getMaxAttempts(), node.getLeaseExpiresAt()));
        }
        claimEmpty.increment();
        return Optional.empty();
    }

    @Transactional
    public LeaseView heartbeat(String nodeId, HeartbeatRequest request) {
        Instant now = clock.now();
        LockedNode locked = lock(nodeId);
        int seconds = validLeaseSeconds(request.leaseSeconds());
        leases.requireValid(locked.task(), locked.node(), request.workerId().trim(), request.fencingToken(), now);
        locked.node().setLeaseExpiresAt(now.plusSeconds(seconds));
        locked.node().setUpdatedAt(now);
        return new LeaseView(nodeId, request.fencingToken(), locked.node().getLeaseExpiresAt());
    }

    @Transactional
    public void checkpoint(String nodeId, CheckpointRequest request) {
        Instant now = clock.now();
        LockedNode locked = lock(nodeId);
        TaskNodeEntity node = locked.node();
        leases.requireValid(locked.task(), node, request.workerId().trim(), request.fencingToken(), now);
        node.setCheckpoint(request.checkpoint());
        node.setUpdatedAt(now);
        if (request.awaitingApproval()) {
            node.setStatus(NodeStatus.WAITING_APPROVAL);
            node.setWorkerId(null);
            node.setLeaseExpiresAt(null);
            journal.record(locked.task(), node, "NODE_WAITING_APPROVAL",
                    Map.of("fencingToken", request.fencingToken()), now);
        } else {
            journal.record(locked.task(), node, "CHECKPOINT_SAVED",
                    Map.of("fencingToken", request.fencingToken()), now);
        }
    }

    @Transactional
    public void complete(String nodeId, CompleteNodeRequest request) {
        Instant now = clock.now();
        LockedNode locked = lock(nodeId);
        TaskNodeEntity node = locked.node();
        if (node.getStatus() == NodeStatus.SUCCEEDED) {
            if (node.getLeaseToken() == request.fencingToken()
                    && Objects.equals(node.getWorkerId(), request.workerId().trim())
                    && Objects.equals(node.getResult(), request.result())) {
                return;
            }
            throw ApiException.conflict("Node was already completed with a different lease or result");
        }
        leases.requireValid(locked.task(), node, request.workerId().trim(), request.fencingToken(), now);
        node.setStatus(NodeStatus.SUCCEEDED);
        node.setResult(request.result());
        node.setLeaseExpiresAt(null);
        node.setCompletedAt(now);
        node.setUpdatedAt(now);
        journal.record(locked.task(), node, "NODE_SUCCEEDED",
                Map.of("fencingToken", request.fencingToken(), "attempt", node.getAttempts()), now);
        lifecycle.completeIfAllSucceeded(locked.task(), node, now);
    }

    @Transactional
    public void fail(String nodeId, FailNodeRequest request) {
        Instant now = clock.now();
        LockedNode locked = lock(nodeId);
        TaskNodeEntity node = locked.node();
        leases.requireValid(locked.task(), node, request.workerId().trim(), request.fencingToken(), now);
        failOrRetry(locked.task(), node, request.error(), request.retryable(), now);
    }

    void failOrRetry(TaskEntity task, TaskNodeEntity node, String error, boolean retryable, Instant now) {
        node.setLastError(error);
        node.setUpdatedAt(now);
        node.setLeaseExpiresAt(null);
        if (retryable && node.getAttempts() < node.getMaxAttempts()) {
            node.setStatus(NodeStatus.READY);
            node.setWorkerId(null);
            node.setAvailableAt(retryPolicy.nextAvailable(now, node.getAttempts()));
            journal.record(task, node, "NODE_RETRY_SCHEDULED", Map.of(
                    "attempt", node.getAttempts(), "error", error,
                    "availableAt", node.getAvailableAt().toString()), now);
            return;
        }
        node.setStatus(NodeStatus.FAILED);
        node.setCompletedAt(now);
        journal.record(task, node, "NODE_FAILED", Map.of(
                "attempt", node.getAttempts(), "error", error), now);
        lifecycle.failTask(task, now, error);
    }

    private int validLeaseSeconds(Integer requested) {
        int seconds = requested == null ? properties.getDefaultLeaseSeconds() : requested;
        if (seconds < 1 || seconds > properties.getMaxLeaseSeconds()) {
            throw ApiException.badRequest("leaseSeconds must be between 1 and " + properties.getMaxLeaseSeconds());
        }
        return seconds;
    }

    private LockedNode lock(String nodeId) {
        String taskId = nodes.findById(nodeId).map(n -> n.getTask().getId())
                .orElseThrow(() -> ApiException.notFound("Node not found"));
        TaskEntity task = tasks.findLockedById(taskId)
                .orElseThrow(() -> ApiException.notFound("Node not found"));
        TaskNodeEntity node = nodes.findLockedById(nodeId)
                .orElseThrow(() -> ApiException.notFound("Node not found"));
        if (!node.getTask().getId().equals(taskId)) throw ApiException.conflict("Node task changed unexpectedly");
        return new LockedNode(task, node);
    }

    private record LockedNode(TaskEntity task, TaskNodeEntity node) {}
}
