package dev.agentrelay.api;

import dev.agentrelay.api.dto.CheckpointRequest;
import dev.agentrelay.api.dto.ClaimRequest;
import dev.agentrelay.api.dto.ClaimResponse;
import dev.agentrelay.api.dto.CompleteNodeRequest;
import dev.agentrelay.api.dto.FailNodeRequest;
import dev.agentrelay.api.dto.HeartbeatRequest;
import dev.agentrelay.api.dto.LeaseView;
import dev.agentrelay.api.dto.ToolCompleteRequest;
import dev.agentrelay.api.dto.ToolPreparationView;
import dev.agentrelay.api.dto.ToolPrepareRequest;
import dev.agentrelay.service.ToolCallService;
import dev.agentrelay.service.WorkerService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/v1")
public class WorkerController {
    private final WorkerService workers;
    private final ToolCallService tools;

    public WorkerController(WorkerService workers, ToolCallService tools) {
        this.workers = workers;
        this.tools = tools;
    }

    @PostMapping("/claims")
    public ResponseEntity<ClaimResponse> claim(@Valid @RequestBody ClaimRequest request) {
        return workers.claim(request).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/leases/{nodeId}/heartbeat")
    public LeaseView heartbeat(@PathVariable String nodeId, @Valid @RequestBody HeartbeatRequest request) {
        return workers.heartbeat(nodeId, request);
    }

    @PutMapping("/nodes/{nodeId}/checkpoint")
    public ResponseEntity<Void> checkpoint(@PathVariable String nodeId,
                                           @Valid @RequestBody CheckpointRequest request) {
        workers.checkpoint(nodeId, request);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/nodes/{nodeId}/complete")
    public ResponseEntity<Void> complete(@PathVariable String nodeId,
                                         @Valid @RequestBody CompleteNodeRequest request) {
        workers.complete(nodeId, request);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/nodes/{nodeId}/fail")
    public ResponseEntity<Void> fail(@PathVariable String nodeId, @Valid @RequestBody FailNodeRequest request) {
        workers.fail(nodeId, request);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/tool-calls:prepare")
    public ToolPreparationView prepareTool(@Valid @RequestBody ToolPrepareRequest request) {
        return tools.prepare(request);
    }

    @PostMapping("/tool-calls/{callId}/complete")
    public ResponseEntity<Void> completeTool(@PathVariable String callId,
                                             @Valid @RequestBody ToolCompleteRequest request) {
        tools.complete(callId, request);
        return ResponseEntity.noContent().build();
    }
}
