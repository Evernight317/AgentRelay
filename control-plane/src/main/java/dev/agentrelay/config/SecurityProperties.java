package dev.agentrelay.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;

@ConfigurationProperties(prefix = "agentrelay.security")
public class SecurityProperties {
    /** API key is the map key; tenant ID is the trusted server-side value. */
    private Map<String, String> apiKeys = new LinkedHashMap<>();
    private String workerToken = "";

    public Map<String, String> getApiKeys() {
        return apiKeys;
    }

    public void setApiKeys(Map<String, String> apiKeys) {
        this.apiKeys = apiKeys;
    }

    public String getWorkerToken() {
        return workerToken;
    }

    public void setWorkerToken(String workerToken) {
        this.workerToken = workerToken;
    }
}
