package dev.agentrelay.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "task_nodes")
public class TaskNodeEntity {
    @Id
    @Column(length = 36)
    private String id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "task_id", nullable = false)
    private TaskEntity task;

    @Column(name = "node_key", nullable = false, length = 64)
    private String nodeKey;

    @Column(name = "node_type", nullable = false, length = 64)
    private String nodeType;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String payload;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String dependencies;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private NodeStatus status;

    @Column(name = "max_attempts", nullable = false)
    private int maxAttempts;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "available_at", nullable = false)
    private Instant availableAt;

    @Column(name = "lease_token", nullable = false)
    private long leaseToken;

    @Column(name = "worker_id", length = 128)
    private String workerId;

    @Column(name = "lease_expires_at")
    private Instant leaseExpiresAt;

    @Column(columnDefinition = "TEXT")
    private String checkpoint;

    @Column(columnDefinition = "TEXT")
    private String result;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    @Column(name = "approval_comment", columnDefinition = "TEXT")
    private String approvalComment;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    public String getId() { return id; }
    public void setId(String value) { id = value; }
    public TaskEntity getTask() { return task; }
    public void setTask(TaskEntity value) { task = value; }
    public String getNodeKey() { return nodeKey; }
    public void setNodeKey(String value) { nodeKey = value; }
    public String getNodeType() { return nodeType; }
    public void setNodeType(String value) { nodeType = value; }
    public String getPayload() { return payload; }
    public void setPayload(String value) { payload = value; }
    public String getDependencies() { return dependencies; }
    public void setDependencies(String value) { dependencies = value; }
    public NodeStatus getStatus() { return status; }
    public void setStatus(NodeStatus value) { status = value; }
    public int getMaxAttempts() { return maxAttempts; }
    public void setMaxAttempts(int value) { maxAttempts = value; }
    public int getAttempts() { return attempts; }
    public void setAttempts(int value) { attempts = value; }
    public Instant getAvailableAt() { return availableAt; }
    public void setAvailableAt(Instant value) { availableAt = value; }
    public long getLeaseToken() { return leaseToken; }
    public void setLeaseToken(long value) { leaseToken = value; }
    public String getWorkerId() { return workerId; }
    public void setWorkerId(String value) { workerId = value; }
    public Instant getLeaseExpiresAt() { return leaseExpiresAt; }
    public void setLeaseExpiresAt(Instant value) { leaseExpiresAt = value; }
    public String getCheckpoint() { return checkpoint; }
    public void setCheckpoint(String value) { checkpoint = value; }
    public String getResult() { return result; }
    public void setResult(String value) { result = value; }
    public String getLastError() { return lastError; }
    public void setLastError(String value) { lastError = value; }
    public String getApprovalComment() { return approvalComment; }
    public void setApprovalComment(String value) { approvalComment = value; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant value) { createdAt = value; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant value) { updatedAt = value; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant value) { completedAt = value; }
}
