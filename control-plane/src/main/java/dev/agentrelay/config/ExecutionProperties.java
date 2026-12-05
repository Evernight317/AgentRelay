package dev.agentrelay.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agentrelay.execution")
public class ExecutionProperties {
    private int defaultLeaseSeconds = 30;
    private int maxLeaseSeconds = 120;
    private long recoveryScanDelayMs = 1000;
    private int recoveryBatchSize = 100;
    private int retryBaseDelaySeconds = 1;
    private int retryMaxDelaySeconds = 60;

    public int getDefaultLeaseSeconds() { return defaultLeaseSeconds; }
    public void setDefaultLeaseSeconds(int value) { defaultLeaseSeconds = value; }
    public int getMaxLeaseSeconds() { return maxLeaseSeconds; }
    public void setMaxLeaseSeconds(int value) { maxLeaseSeconds = value; }
    public long getRecoveryScanDelayMs() { return recoveryScanDelayMs; }
    public void setRecoveryScanDelayMs(long value) { recoveryScanDelayMs = value; }
    public int getRecoveryBatchSize() { return recoveryBatchSize; }
    public void setRecoveryBatchSize(int value) { recoveryBatchSize = value; }
    public int getRetryBaseDelaySeconds() { return retryBaseDelaySeconds; }
    public void setRetryBaseDelaySeconds(int value) { retryBaseDelaySeconds = value; }
    public int getRetryMaxDelaySeconds() { return retryMaxDelaySeconds; }
    public void setRetryMaxDelaySeconds(int value) { retryMaxDelaySeconds = value; }
}
