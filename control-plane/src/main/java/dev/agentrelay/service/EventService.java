package dev.agentrelay.service;

import dev.agentrelay.api.ApiException;
import dev.agentrelay.api.dto.EventView;
import dev.agentrelay.domain.ExecutionEventEntity;
import dev.agentrelay.domain.TaskEntity;
import dev.agentrelay.domain.TaskStatus;
import dev.agentrelay.repository.ExecutionEventRepository;
import dev.agentrelay.repository.TaskRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class EventService {
    private final ExecutionEventRepository events;
    private final TaskRepository tasks;
    private final JsonService json;

    public EventService(ExecutionEventRepository events, TaskRepository tasks, JsonService json) {
        this.events = events;
        this.tasks = tasks;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<EventView> list(String tenant, String taskId, long after, int limit) {
        validateCursor(after, limit);
        visible(tenant, taskId);
        return read(taskId, after, limit);
    }

    @Transactional(readOnly = true)
    public EventPoll poll(String tenant, String taskId, long after, int limit) {
        validateCursor(after, limit);
        TaskEntity task = visible(tenant, taskId);
        return new EventPoll(read(taskId, after, limit), task.getStatus());
    }

    @Transactional(readOnly = true)
    public void ensureVisible(String tenant, String taskId) {
        visible(tenant, taskId);
    }

    private TaskEntity visible(String tenant, String taskId) {
        return tasks.findByIdAndTenantId(taskId, tenant)
                .orElseThrow(() -> ApiException.notFound("Task not found"));
    }

    private List<EventView> read(String taskId, long after, int limit) {
        return events.findByTaskIdAndEventSequenceGreaterThanOrderByEventSequenceAsc(
                        taskId, after, PageRequest.of(0, limit))
                .stream().map(this::view).toList();
    }

    private EventView view(ExecutionEventEntity event) {
        return new EventView(event.getId(), event.getEventSequence(), event.getEventType(), event.getNodeId(),
                json.read(event.getPayload()), event.getCreatedAt());
    }

    private static void validateCursor(long after, int limit) {
        if (after < 0) throw ApiException.badRequest("after must be >= 0");
        if (limit < 1 || limit > 500) throw ApiException.badRequest("limit must be between 1 and 500");
    }

    public record EventPoll(List<EventView> events, TaskStatus taskStatus) {
        public boolean terminal() { return taskStatus.isTerminal(); }
    }
}
