package dev.agentrelay.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "tool_calls")
public class ToolCallEntity {
    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "node_id", nullable = false, length = 36)
    private String nodeId;

    @Column(name = "call_key", nullable = false, length = 128)
    private String callKey;

    @Column(name = "tool_name", nullable = false, length = 128)
    private String toolName;

    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(nullable = false)
    private boolean idempotent;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ToolCallStatus status;

    @Column(columnDefinition = "TEXT")
    private String result;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    public String getId() { return id; }
    public void setId(String value) { id = value; }
    public String getNodeId() { return nodeId; }
    public void setNodeId(String value) { nodeId = value; }
    public String getCallKey() { return callKey; }
    public void setCallKey(String value) { callKey = value; }
    public String getToolName() { return toolName; }
    public void setToolName(String value) { toolName = value; }
    public String getRequestHash() { return requestHash; }
    public void setRequestHash(String value) { requestHash = value; }
    public boolean isIdempotent() { return idempotent; }
    public void setIdempotent(boolean value) { idempotent = value; }
    public ToolCallStatus getStatus() { return status; }
    public void setStatus(ToolCallStatus value) { status = value; }
    public String getResult() { return result; }
    public void setResult(String value) { result = value; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant value) { createdAt = value; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant value) { completedAt = value; }
}
