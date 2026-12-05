package dev.agentrelay.service;

import dev.agentrelay.domain.NodeStatus;
import dev.agentrelay.domain.TaskEntity;
import dev.agentrelay.domain.TaskNodeEntity;
import dev.agentrelay.domain.TaskStatus;
import dev.agentrelay.repository.TaskNodeRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Task/node terminal transitions; callers must hold the task write lock. */
@Component
public class TaskLifecycle {
    private final TaskNodeRepository nodes;
    private final EventJournal journal;
    private final JsonService json;

    public TaskLifecycle(TaskNodeRepository nodes, EventJournal journal, JsonService json) {
        this.nodes = nodes;
        this.journal = journal;
        this.json = json;
    }

    public void completeIfAllSucceeded(TaskEntity task, TaskNodeEntity completed, Instant now) {
        List<TaskNodeEntity> all = nodes.findByTaskIdOrderByCreatedAtAscIdAsc(task.getId());
        if (!all.isEmpty() && all.stream().allMatch(n -> n.getStatus() == NodeStatus.SUCCEEDED)) {
            task.setStatus(TaskStatus.SUCCEEDED);
            task.setCompletedAt(now);
            journal.record(task, null, "TASK_SUCCEEDED", Map.of(), now);
            return;
        }
        // Only direct dependents can newly unblock; this also covers fan-out/fan-in.
        for (TaskNodeEntity candidate : all) {
            List<String> dependencies = json.stringList(candidate.getDependencies());
            if (candidate.getStatus() == NodeStatus.READY
                    && dependencies.contains(completed.getNodeKey())
                    && dependenciesSucceeded(candidate, all)) {
                journal.record(task, candidate, "NODE_READY",
                        Map.of("attempt", candidate.getAttempts() + 1), now);
            }
        }
    }

    public void failTask(TaskEntity task, Instant now, String reason) {
        if (task.getStatus().isTerminal()) return;
        List<TaskNodeEntity> all = nodes.findByTaskIdOrderByCreatedAtAscIdAsc(task.getId());
        for (TaskNodeEntity node : all) {
            if (!node.getStatus().isTerminal()) {
                node.setStatus(NodeStatus.CANCELLED);
                node.setWorkerId(null);
                node.setLeaseExpiresAt(null);
                node.setCompletedAt(now);
                node.setUpdatedAt(now);
                journal.record(task, node, "NODE_CANCELLED", Map.of("reason", "fail-fast"), now);
            }
        }
        task.setStatus(TaskStatus.FAILED);
        task.setCompletedAt(now);
        journal.record(task, null, "TASK_FAILED", Map.of("reason", reason), now);
    }

    public void cancelTask(TaskEntity task, Instant now) {
        if (task.getStatus() == TaskStatus.CANCELLED) return;
        List<TaskNodeEntity> all = nodes.findByTaskIdOrderByCreatedAtAscIdAsc(task.getId());
        for (TaskNodeEntity node : all) {
            if (!node.getStatus().isTerminal()) {
                node.setStatus(NodeStatus.CANCELLED);
                node.setWorkerId(null);
                node.setLeaseExpiresAt(null);
                node.setCompletedAt(now);
                node.setUpdatedAt(now);
                journal.record(task, node, "NODE_CANCELLED", Map.of("reason", "task-cancelled"), now);
            }
        }
        task.setStatus(TaskStatus.CANCELLED);
        task.setCompletedAt(now);
        journal.record(task, null, "TASK_CANCELLED", Map.of(), now);
    }

    public boolean dependenciesSucceeded(TaskNodeEntity node, List<TaskNodeEntity> all) {
        List<String> dependencies = json.stringList(node.getDependencies());
        return all.stream().filter(n -> dependencies.contains(n.getNodeKey()))
                .count() == dependencies.size()
                && all.stream().filter(n -> dependencies.contains(n.getNodeKey()))
                .allMatch(n -> n.getStatus() == NodeStatus.SUCCEEDED);
    }
}
