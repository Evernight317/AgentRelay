package dev.agentrelay.service;

import dev.agentrelay.api.ApiException;
import dev.agentrelay.domain.NodeStatus;
import dev.agentrelay.domain.TaskEntity;
import dev.agentrelay.domain.TaskNodeEntity;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Objects;

@Component
public class LeaseValidator {
    public void requireValid(TaskEntity task, TaskNodeEntity node, String workerId,
                             long fencingToken, Instant databaseNow) {
        if (task.getStatus().isTerminal()) {
            throw ApiException.conflict("Task is finished; the lease is no longer valid");
        }
        if (node.getStatus() != NodeStatus.LEASED
                || node.getLeaseToken() != fencingToken
                || !Objects.equals(node.getWorkerId(), workerId)) {
            throw ApiException.conflict("Worker, fencing token, or node state does not match the active lease");
        }
        if (node.getLeaseExpiresAt() == null || !node.getLeaseExpiresAt().isAfter(databaseNow)) {
            // An expired lease can never be revived by heartbeat or a late submission.
            throw ApiException.conflict("The node lease has expired");
        }
    }
}
