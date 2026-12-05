package dev.agentrelay.service;

import dev.agentrelay.api.dto.NodeView;
import dev.agentrelay.api.dto.TaskView;
import dev.agentrelay.domain.NodeStatus;
import dev.agentrelay.domain.TaskEntity;
import dev.agentrelay.domain.TaskNodeEntity;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class TaskViewMapper {
    private final JsonService json;

    public TaskViewMapper(JsonService json) {
        this.json = json;
    }

    public TaskView toView(TaskEntity task, List<TaskNodeEntity> nodes) {
        List<NodeView> nodeViews = nodes.stream().map(this::toView).toList();
        long waiting = nodes.stream().filter(n -> n.getStatus() == NodeStatus.WAITING_APPROVAL).count();
        return new TaskView(task.getId(), task.getGoal(), task.getStatus(), nodeViews, waiting,
                task.getCreatedAt(), task.getUpdatedAt(), task.getCompletedAt());
    }

    public NodeView toView(TaskNodeEntity node) {
        return new NodeView(node.getId(), node.getNodeKey(), node.getNodeType(), json.read(node.getPayload()),
                json.stringList(node.getDependencies()), node.getStatus(), node.getAttempts(), node.getMaxAttempts(),
                node.getCheckpoint(), node.getResult(), node.getLastError(), node.getApprovalComment(),
                node.getAvailableAt(), node.getCompletedAt());
    }
}
