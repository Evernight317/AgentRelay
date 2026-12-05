package dev.agentrelay.domain;

public enum NodeStatus {
    READY,
    LEASED,
    WAITING_APPROVAL,
    SUCCEEDED,
    FAILED,
    CANCELLED;

    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED;
    }
}
