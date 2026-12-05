CREATE TABLE tasks (
    id VARCHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    goal TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    next_event_sequence BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    completed_at TIMESTAMP(6),
    CONSTRAINT uk_tasks_tenant_idempotency UNIQUE (tenant_id, idempotency_key)
);

CREATE TABLE task_nodes (
    id VARCHAR(36) PRIMARY KEY,
    task_id VARCHAR(36) NOT NULL,
    node_key VARCHAR(64) NOT NULL,
    node_type VARCHAR(64) NOT NULL,
    payload TEXT NOT NULL,
    dependencies TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    max_attempts INT NOT NULL,
    attempts INT NOT NULL,
    available_at TIMESTAMP(6) NOT NULL,
    lease_token BIGINT NOT NULL,
    worker_id VARCHAR(128),
    lease_expires_at TIMESTAMP(6),
    checkpoint TEXT,
    result TEXT,
    last_error TEXT,
    approval_comment TEXT,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    completed_at TIMESTAMP(6),
    CONSTRAINT uk_task_nodes_key UNIQUE (task_id, node_key),
    CONSTRAINT fk_task_nodes_task FOREIGN KEY (task_id) REFERENCES tasks(id)
);
CREATE INDEX idx_task_nodes_claim ON task_nodes(status, available_at);
CREATE INDEX idx_task_nodes_recovery ON task_nodes(status, lease_expires_at);

CREATE TABLE execution_events (
    id VARCHAR(36) PRIMARY KEY,
    task_id VARCHAR(36) NOT NULL,
    node_id VARCHAR(36),
    event_sequence BIGINT NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    payload TEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_execution_events_sequence UNIQUE (task_id, event_sequence),
    CONSTRAINT fk_execution_events_task FOREIGN KEY (task_id) REFERENCES tasks(id),
    CONSTRAINT fk_execution_events_node FOREIGN KEY (node_id) REFERENCES task_nodes(id)
);
CREATE INDEX idx_execution_events_replay ON execution_events(task_id, event_sequence);

CREATE TABLE outbox_events (
    id VARCHAR(36) PRIMARY KEY,
    aggregate_id VARCHAR(36) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    payload TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    attempts INT NOT NULL,
    available_at TIMESTAMP(6) NOT NULL,
    last_error TEXT,
    created_at TIMESTAMP(6) NOT NULL,
    published_at TIMESTAMP(6),
    CONSTRAINT fk_outbox_events_node FOREIGN KEY (aggregate_id) REFERENCES task_nodes(id)
);
CREATE INDEX idx_outbox_events_poll ON outbox_events(status, available_at);

CREATE TABLE tool_calls (
    id VARCHAR(36) PRIMARY KEY,
    node_id VARCHAR(36) NOT NULL,
    call_key VARCHAR(128) NOT NULL,
    tool_name VARCHAR(128) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    result TEXT,
    created_at TIMESTAMP(6) NOT NULL,
    completed_at TIMESTAMP(6),
    CONSTRAINT uk_tool_calls_logical_call UNIQUE (node_id, call_key),
    CONSTRAINT fk_tool_calls_node FOREIGN KEY (node_id) REFERENCES task_nodes(id)
);
