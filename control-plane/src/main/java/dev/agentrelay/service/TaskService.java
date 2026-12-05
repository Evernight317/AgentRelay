package dev.agentrelay.service;

import dev.agentrelay.api.ApiException;
import dev.agentrelay.api.dto.ApprovalRequest;
import dev.agentrelay.api.dto.CreateTaskRequest;
import dev.agentrelay.api.dto.TaskView;
import dev.agentrelay.domain.NodeStatus;
import dev.agentrelay.domain.TaskEntity;
import dev.agentrelay.domain.TaskNodeEntity;
import dev.agentrelay.domain.TaskStatus;
import dev.agentrelay.repository.TaskNodeRepository;
import dev.agentrelay.repository.TaskRepository;
import io.micrometer.observation.annotation.Observed;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;

@Service
public class TaskService {
    private final TaskCreationService creation;
    private final TaskRepository tasks;
    private final TaskNodeRepository nodes;
    private final DatabaseClock clock;
    private final EventJournal journal;
    private final TaskLifecycle lifecycle;
    private final TaskViewMapper views;

    public TaskService(TaskCreationService creation, TaskRepository tasks, TaskNodeRepository nodes,
                       DatabaseClock clock, EventJournal journal, TaskLifecycle lifecycle, TaskViewMapper views) {
        this.creation = creation;
        this.tasks = tasks;
        this.nodes = nodes;
        this.clock = clock;
        this.journal = journal;
        this.lifecycle = lifecycle;
        this.views = views;
    }

    /** The unique constraint resolves races; the losing transaction reads the committed winner. */
    @Observed(name = "agentrelay.tasks.create", contextualName = "task-create")
    public TaskCreationResult create(String tenant, String idempotencyKey, CreateTaskRequest request) {
        TaskCreationService.NormalizedRequest normalized = creation.normalizeAndValidate(request);
        String key = idempotencyKey.trim();
        try {
            return creation.create(tenant, key, normalized.requestHash(), normalized.nodes(), normalized.goal());
        } catch (DataIntegrityViolationException exception) {
            TaskEntity winner = creation.findAfterConcurrentInsert(tenant, key, normalized.requestHash());
            if (winner == null) throw exception;
            return new TaskCreationResult(view(winner), false);
        }
    }

    @Transactional(readOnly = true)
    public TaskView get(String tenant, String taskId) {
        return view(findVisible(tenant, taskId));
    }

    @Transactional
    public TaskView cancel(String tenant, String taskId) {
        Instant now = clock.now();
        TaskEntity task = lockVisible(tenant, taskId);
        if (task.getStatus() == TaskStatus.CANCELLED) return view(task);
        if (task.getStatus().isTerminal()) throw ApiException.conflict("A finished task cannot be cancelled");
        lifecycle.cancelTask(task, now);
        return view(task);
    }

    @Transactional
    public TaskView approve(String tenant, String taskId, String nodeId, ApprovalRequest request) {
        Instant now = clock.now();
        TaskEntity task = lockVisible(tenant, taskId);
        TaskNodeEntity node = nodes.findLockedById(nodeId)
                .filter(n -> n.getTask().getId().equals(taskId))
                .orElseThrow(() -> ApiException.notFound("Node not found in this task"));
        if (task.getStatus().isTerminal()) throw ApiException.conflict("Task is already finished");
        if (node.getStatus() != NodeStatus.WAITING_APPROVAL) {
            throw ApiException.conflict("Node is not waiting for approval");
        }
        node.setApprovalComment(request.comment());
        node.setWorkerId(null);
        node.setLeaseExpiresAt(null);
        node.setUpdatedAt(now);
        if (request.approved()) {
            node.setStatus(NodeStatus.READY);
            node.setAvailableAt(now);
            journal.record(task, node, "NODE_APPROVED", Map.of(), now);
            journal.record(task, node, "NODE_READY", Map.of("attempt", node.getAttempts() + 1), now);
        } else {
            node.setStatus(NodeStatus.FAILED);
            node.setLastError("Approval rejected" + (request.comment() == null ? "" : ": " + request.comment()));
            node.setCompletedAt(now);
            journal.record(task, node, "NODE_FAILED", Map.of("reason", "approval-rejected"), now);
            lifecycle.failTask(task, now, "approval-rejected");
        }
        return view(task);
    }

    private TaskEntity findVisible(String tenant, String id) {
        return tasks.findByIdAndTenantId(id, tenant)
                .orElseThrow(() -> ApiException.notFound("Task not found"));
    }

    private TaskEntity lockVisible(String tenant, String id) {
        TaskEntity task = tasks.findLockedById(id)
                .orElseThrow(() -> ApiException.notFound("Task not found"));
        if (!task.getTenantId().equals(tenant)) throw ApiException.notFound("Task not found");
        return task;
    }

    private TaskView view(TaskEntity task) {
        return views.toView(task, nodes.findByTaskIdOrderByCreatedAtAscIdAsc(task.getId()));
    }
}
