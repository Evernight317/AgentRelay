package dev.agentrelay.service;

import dev.agentrelay.domain.ExecutionEventEntity;
import dev.agentrelay.domain.OutboxEventEntity;
import dev.agentrelay.domain.OutboxStatus;
import dev.agentrelay.domain.TaskEntity;
import dev.agentrelay.domain.TaskNodeEntity;
import dev.agentrelay.repository.ExecutionEventRepository;
import dev.agentrelay.repository.OutboxEventRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Allocates ordered event IDs while the caller holds the task's database write lock. */
@Component
public class EventJournal {
    private final ExecutionEventRepository events;
    private final OutboxEventRepository outbox;
    private final JsonService json;

    public EventJournal(ExecutionEventRepository events, OutboxEventRepository outbox, JsonService json) {
        this.events = events;
        this.outbox = outbox;
        this.json = json;
    }

    public ExecutionEventEntity record(TaskEntity task, TaskNodeEntity node, String type,
                                       Map<String, ?> details, Instant now) {
        long sequence = task.getNextEventSequence();
        task.setNextEventSequence(sequence + 1);
        task.setUpdatedAt(now);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", task.getId());
        payload.put("eventSequence", sequence);
        payload.put("eventType", type);
        if (node != null) {
            payload.put("nodeId", node.getId());
            payload.put("nodeKey", node.getNodeKey());
            payload.put("nodeStatus", node.getStatus().name());
        }
        payload.put("taskStatus", task.getStatus().name());
        if (details != null) payload.putAll(details);
        String encoded = json.write(payload);

        ExecutionEventEntity event = new ExecutionEventEntity();
        event.setId(Ids.newId());
        event.setTaskId(task.getId());
        event.setNodeId(node == null ? null : node.getId());
        event.setEventSequence(sequence);
        event.setEventType(type);
        event.setPayload(encoded);
        event.setCreatedAt(now);
        events.save(event);

        // Only newly claimable nodes need a wake-up hint. Checkpoint/complete
        // events remain durable in execution_events without flooding the queue.
        // Outbox rows share the state transaction, but no MQ call is made here.
        if (node != null && "NODE_READY".equals(type)) {
            OutboxEventEntity message = new OutboxEventEntity();
            message.setId(Ids.newId());
            message.setAggregateId(node.getId());
            message.setEventType(type);
            message.setPayload(encoded);
            message.setStatus(OutboxStatus.PENDING);
            message.setAttempts(0);
            message.setAvailableAt(now);
            message.setCreatedAt(now);
            outbox.save(message);
        }
        return event;
    }
}
