package dev.agentrelay.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Component
public class JsonService {
    private final ObjectMapper objectMapper;
    private final ObjectMapper canonicalMapper;

    public JsonService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.canonicalMapper = objectMapper.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    public String canonical(JsonNode value) {
        return canonicalValue(value);
    }

    public String canonicalValue(Object value) {
        try {
            return canonicalMapper.writeValueAsString(canonicalForm(value));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Value cannot be serialized as JSON", e);
        }
    }

    private Object canonicalForm(Object value) {
        if (value instanceof JsonNode node) {
            if (node.isObject()) {
                Map<String, Object> sorted = new TreeMap<>();
                node.fields().forEachRemaining(field -> sorted.put(field.getKey(), canonicalForm(field.getValue())));
                return sorted;
            }
            if (node.isArray()) {
                List<Object> items = new ArrayList<>();
                node.elements().forEachRemaining(item -> items.add(canonicalForm(item)));
                return items;
            }
            return objectMapper.convertValue(node, Object.class);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            map.forEach((key, item) -> sorted.put(key.toString(), canonicalForm(item)));
            return sorted;
        }
        if (value instanceof Iterable<?> items) {
            List<Object> normalized = new ArrayList<>();
            items.forEach(item -> normalized.add(canonicalForm(item)));
            return normalized;
        }
        return value;
    }

    public String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize persisted JSON payload", e);
        }
    }

    public JsonNode read(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Persisted value is not valid JSON", e);
        }
    }

    public List<String> stringList(String json) {
        try {
            return objectMapper.readValue(json, objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, String.class));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Persisted dependency list is invalid", e);
        }
    }
}
