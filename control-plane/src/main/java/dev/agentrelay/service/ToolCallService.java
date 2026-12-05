package dev.agentrelay.service;

import dev.agentrelay.api.ApiException;
import dev.agentrelay.api.dto.ToolCompleteRequest;
import dev.agentrelay.api.dto.ToolPreparationView;
import dev.agentrelay.api.dto.ToolPrepareRequest;
import dev.agentrelay.domain.TaskEntity;
import dev.agentrelay.domain.TaskNodeEntity;
import dev.agentrelay.domain.ToolCallEntity;
import dev.agentrelay.domain.ToolCallStatus;
import dev.agentrelay.repository.TaskNodeRepository;
import dev.agentrelay.repository.TaskRepository;
import dev.agentrelay.repository.ToolCallRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@Service
public class ToolCallService {
    private final ToolCallRepository calls;
    private final TaskNodeRepository nodes;
    private final TaskRepository tasks;
    private final DatabaseClock clock;
    private final LeaseValidator leases;
    private final EventJournal journal;

    public ToolCallService(ToolCallRepository calls, TaskNodeRepository nodes, TaskRepository tasks,
                           DatabaseClock clock, LeaseValidator leases, EventJournal journal) {
        this.calls = calls;
        this.nodes = nodes;
        this.tasks = tasks;
        this.clock = clock;
        this.leases = leases;
        this.journal = journal;
    }

    @Transactional
    public ToolPreparationView prepare(ToolPrepareRequest request) {
        Instant now = clock.now();
        LockedNode locked = lock(request.nodeId());
        leases.requireValid(locked.task(), locked.node(), request.workerId().trim(), request.fencingToken(), now);
        String callKey = request.callKey().trim();
        String hash = request.requestHash().toLowerCase(Locale.ROOT);
        ToolCallEntity call = calls.findByNodeIdAndCallKey(request.nodeId(), callKey).orElse(null);
        if (call != null) {
            if (!call.getRequestHash().equals(hash) || !call.getToolName().equals(request.toolName().trim())) {
                throw ApiException.conflict("The logical tool call was already registered with different input");
            }
            if (call.getStatus() == ToolCallStatus.SUCCEEDED) {
                return new ToolPreparationView(call.getId(), false, call.getStatus(), call.getResult());
            }
            // A non-idempotent UNKNOWN/RUNNING call needs external reconciliation, not blind replay.
            if (!call.isIdempotent()) {
                return new ToolPreparationView(call.getId(), false, call.getStatus(), call.getResult());
            }
            call.setStatus(ToolCallStatus.RUNNING);
            return new ToolPreparationView(call.getId(), true, call.getStatus(), null);
        }

        call = new ToolCallEntity();
        call.setId(Ids.newId());
        call.setNodeId(request.nodeId());
        call.setCallKey(callKey);
        call.setToolName(request.toolName().trim());
        call.setRequestHash(hash);
        call.setIdempotent(request.idempotent());
        call.setStatus(request.idempotent() ? ToolCallStatus.RUNNING : ToolCallStatus.UNKNOWN);
        call.setCreatedAt(now);
        calls.save(call);
        return new ToolPreparationView(call.getId(), true, call.getStatus(), null);
    }

    @Transactional
    public void complete(String callId, ToolCompleteRequest request) {
        Instant now = clock.now();
        ToolCallEntity visible = calls.findById(callId)
                .filter(c -> c.getNodeId().equals(request.nodeId()))
                .orElseThrow(() -> ApiException.notFound("Tool call not found"));
        LockedNode locked = lock(visible.getNodeId());
        ToolCallEntity call = calls.findLockedById(callId)
                .filter(c -> c.getNodeId().equals(request.nodeId()))
                .orElseThrow(() -> ApiException.notFound("Tool call not found"));
        leases.requireValid(locked.task(), locked.node(), request.workerId().trim(), request.fencingToken(), now);
        if (call.getStatus() == ToolCallStatus.SUCCEEDED) {
            if (Objects.equals(call.getResult(), request.result())) return;
            throw ApiException.conflict("Tool call was already completed with a different result");
        }
        call.setStatus(ToolCallStatus.SUCCEEDED);
        call.setResult(request.result());
        call.setCompletedAt(now);
        journal.record(locked.task(), locked.node(), "TOOL_CALL_SUCCEEDED", Map.of(
                "callId", call.getId(), "callKey", call.getCallKey(), "toolName", call.getToolName()), now);
    }

    private LockedNode lock(String nodeId) {
        String taskId = nodes.findById(nodeId).map(n -> n.getTask().getId())
                .orElseThrow(() -> ApiException.notFound("Node not found"));
        TaskEntity task = tasks.findLockedById(taskId)
                .orElseThrow(() -> ApiException.notFound("Node not found"));
        TaskNodeEntity node = nodes.findLockedById(nodeId)
                .orElseThrow(() -> ApiException.notFound("Node not found"));
        return new LockedNode(task, node);
    }

    private record LockedNode(TaskEntity task, TaskNodeEntity node) {}
}
