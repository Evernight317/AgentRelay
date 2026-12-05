package dev.agentrelay.api;

import dev.agentrelay.api.dto.ApprovalRequest;
import dev.agentrelay.api.dto.CreateTaskRequest;
import dev.agentrelay.api.dto.EventView;
import dev.agentrelay.api.dto.TaskView;
import dev.agentrelay.service.EventService;
import dev.agentrelay.service.SseStreamService;
import dev.agentrelay.service.TaskCreationResult;
import dev.agentrelay.service.TaskService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

@Validated
@RestController
@RequestMapping("/api/v1/tasks")
public class TaskController {
    private final TaskService tasks;
    private final EventService events;
    private final SseStreamService streams;

    public TaskController(TaskService tasks, EventService events, SseStreamService streams) {
        this.tasks = tasks;
        this.events = events;
        this.streams = streams;
    }

    @PostMapping
    public ResponseEntity<TaskView> create(HttpServletRequest http,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 128) String idempotencyKey,
            @Valid @RequestBody CreateTaskRequest request) {
        TaskCreationResult result = tasks.create(tenant(http), idempotencyKey, request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.task());
    }

    @GetMapping("/{taskId}")
    public TaskView get(HttpServletRequest http, @PathVariable String taskId) {
        return tasks.get(tenant(http), taskId);
    }

    @PostMapping("/{taskId}/cancel")
    public TaskView cancel(HttpServletRequest http, @PathVariable String taskId) {
        return tasks.cancel(tenant(http), taskId);
    }

    @PostMapping("/{taskId}/nodes/{nodeId}/approval")
    public TaskView approve(HttpServletRequest http, @PathVariable String taskId, @PathVariable String nodeId,
                            @Valid @RequestBody ApprovalRequest request) {
        return tasks.approve(tenant(http), taskId, nodeId, request);
    }

    @GetMapping("/{taskId}/events")
    public List<EventView> events(HttpServletRequest http, @PathVariable String taskId,
                                  @RequestParam(defaultValue = "0") long after,
                                  @RequestParam(defaultValue = "100") int limit) {
        return events.list(tenant(http), taskId, after, limit);
    }

    @GetMapping(path = "/{taskId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(HttpServletRequest http, @PathVariable String taskId,
                             @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        long after = parseEventId(lastEventId);
        return streams.stream(tenant(http), taskId, after);
    }

    private static long parseEventId(String value) {
        if (value == null || value.isBlank()) return 0;
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException exception) {
            throw ApiException.badRequest("Last-Event-ID must be an integer");
        }
    }

    private static String tenant(HttpServletRequest request) {
        Object tenant = request.getAttribute(AuthenticationFilter.TENANT_ATTRIBUTE);
        if (tenant == null) throw new ApiException(HttpStatus.UNAUTHORIZED, "Authentication required", "No tenant");
        return tenant.toString();
    }
}
