package dev.agentrelay.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agentrelay.messaging")
public class MessagingProperties {
    private boolean enabled;
    private String exchange = "agentrelay.execution";
    private String queue = "agentrelay.node.ready";
    private String routingKey = "node.ready";
    private long publishDelayMs = 1000;
    private int publishBatchSize = 50;
    private long confirmTimeoutSeconds = 10;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean value) { enabled = value; }
    public String getExchange() { return exchange; }
    public void setExchange(String value) { exchange = value; }
    public String getQueue() { return queue; }
    public void setQueue(String value) { queue = value; }
    public String getRoutingKey() { return routingKey; }
    public void setRoutingKey(String value) { routingKey = value; }
    public long getPublishDelayMs() { return publishDelayMs; }
    public void setPublishDelayMs(long value) { publishDelayMs = value; }
    public int getPublishBatchSize() { return publishBatchSize; }
    public void setPublishBatchSize(int value) { publishBatchSize = value; }
    public long getConfirmTimeoutSeconds() { return confirmTimeoutSeconds; }
    public void setConfirmTimeoutSeconds(long value) { confirmTimeoutSeconds = value; }
}
