package dev.agentrelay.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.agentrelay.api.ApiException;
import dev.agentrelay.api.dto.CreateTaskRequest;
import dev.agentrelay.api.dto.NodeDefinitionRequest;
import dev.agentrelay.api.dto.TaskView;
import dev.agentrelay.domain.NodeStatus;
import dev.agentrelay.domain.TaskEntity;
import dev.agentrelay.domain.TaskNodeEntity;
import dev.agentrelay.domain.TaskStatus;
import dev.agentrelay.repository.TaskNodeRepository;
import dev.agentrelay.repository.TaskRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class TaskCreationService {
    private final TaskRepository tasks;
    private final TaskNodeRepository nodes;
    private final DatabaseClock clock;
    private final JsonService json;
    private final EventJournal journal;
    private final TaskViewMapper views;

    public TaskCreationService(TaskRepository tasks, TaskNodeRepository nodes, DatabaseClock clock,
                               JsonService json, EventJournal journal, TaskViewMapper views) {
        this.tasks = tasks;
        this.nodes = nodes;
        this.clock = clock;
        this.json = json;
        this.journal = journal;
        this.views = views;
    }

    @Transactional
    public TaskCreationResult create(String tenant, String idempotencyKey,
                                     String requestHash, List<NormalizedNode> definitions, String goal) {
        var existing = tasks.findByTenantIdAndIdempotencyKey(tenant, idempotencyKey);
        if (existing.isPresent()) {
            TaskEntity task = existing.get();
            ensureSameRequest(task, requestHash);
            return new TaskCreationResult(view(task), false);
        }

        Instant now = clock.now();
        TaskEntity task = new TaskEntity();
        task.setId(Ids.newId());
        task.setTenantId(tenant);
        task.setIdempotencyKey(idempotencyKey);
        task.setRequestHash(requestHash);
        task.setGoal(goal);
        task.setStatus(TaskStatus.PENDING);
        task.setNextEventSequence(1);
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        task = tasks.saveAndFlush(task);

        List<TaskNodeEntity> persisted = new ArrayList<>();
        for (NormalizedNode definition : definitions) {
            TaskNodeEntity node = new TaskNodeEntity();
            node.setId(Ids.newId());
            node.setTask(task);
            node.setNodeKey(definition.key());
            node.setNodeType(definition.type());
            node.setPayload(json.canonical(definition.payload()));
            node.setDependencies(json.write(definition.dependsOn()));
            node.setStatus(NodeStatus.READY);
            node.setMaxAttempts(definition.maxAttempts());
            node.setAttempts(0);
            node.setAvailableAt(now);
            node.setLeaseToken(0);
            node.setCreatedAt(now);
            node.setUpdatedAt(now);
            persisted.add(node);
        }
        persisted = nodes.saveAll(persisted);
        // Event/outbox foreign keys must never rely on Hibernate's unrelated-entity insert ordering.
        nodes.flush();

        journal.record(task, null, "TASK_CREATED",
                Map.of("goal", goal, "nodeCount", persisted.size()), now);
        for (TaskNodeEntity node : persisted) {
            if (node.getDependencies().equals("[]")) {
                journal.record(task, node, "NODE_READY", Map.of("attempt", 1), now);
            }
        }
        return new TaskCreationResult(views.toView(task, persisted), true);
    }

    public TaskEntity findAfterConcurrentInsert(String tenant, String key, String requestHash) {
        TaskEntity task = tasks.findByTenantIdAndIdempotencyKey(tenant, key).orElse(null);
        if (task != null) ensureSameRequest(task, requestHash);
        return task;
    }

    public NormalizedRequest normalizeAndValidate(CreateTaskRequest request) {
        String goal = request.goal().trim();
        List<NodeDefinitionRequest> supplied = request.nodes();
        if (supplied == null) {
            supplied = List.of(new NodeDefinitionRequest("main", "demo",
                    JsonNodeFactory.instance.objectNode().put("input", goal), List.of(), 3));
        }
        if (supplied.isEmpty()) throw ApiException.badRequest("A DAG must contain at least one node");

        List<NormalizedNode> normalized = new ArrayList<>();
        Set<String> keys = new LinkedHashSet<>();
        for (NodeDefinitionRequest input : supplied) {
            String key = input.key().trim();
            String type = input.type().trim();
            if (!keys.add(key)) throw ApiException.badRequest("Duplicate node key: " + key);
            List<String> dependencies = input.dependsOn() == null ? List.of() : input.dependsOn().stream()
                    .map(String::trim).distinct().sorted().toList();
            JsonNode payload = input.payload() == null ? JsonNodeFactory.instance.objectNode() : input.payload();
            normalized.add(new NormalizedNode(key, type, payload, dependencies,
                    input.maxAttempts() == null ? 3 : input.maxAttempts()));
        }
        normalized.sort(Comparator.comparing(NormalizedNode::key));
        validateDag(normalized);

        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("goal", goal);
        canonical.put("nodes", normalized.stream().map(n -> {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("key", n.key());
            value.put("type", n.type());
            value.put("payload", n.payload());
            value.put("dependsOn", n.dependsOn());
            value.put("maxAttempts", n.maxAttempts());
            return value;
        }).toList());
        return new NormalizedRequest(goal, sha256(json.canonicalValue(canonical)), normalized);
    }

    private void validateDag(List<NormalizedNode> definitions) {
        Map<String, NormalizedNode> byKey = new HashMap<>();
        definitions.forEach(n -> byKey.put(n.key(), n));
        Map<String, Integer> indegree = new HashMap<>();
        Map<String, List<String>> outgoing = new HashMap<>();
        definitions.forEach(n -> {
            indegree.put(n.key(), 0);
            outgoing.put(n.key(), new ArrayList<>());
        });
        for (NormalizedNode node : definitions) {
            for (String dependency : node.dependsOn()) {
                if (!byKey.containsKey(dependency)) {
                    throw ApiException.badRequest("Node " + node.key() + " depends on unknown key " + dependency);
                }
                indegree.compute(node.key(), (ignored, value) -> value + 1);
                outgoing.get(dependency).add(node.key());
            }
        }
        ArrayDeque<String> ready = new ArrayDeque<>(definitions.stream()
                .filter(n -> n.dependsOn().isEmpty()).map(NormalizedNode::key).sorted().toList());
        int visited = 0;
        while (!ready.isEmpty()) {
            String key = ready.removeFirst();
            visited++;
            for (String next : outgoing.get(key)) {
                if (indegree.compute(next, (ignored, value) -> value - 1) == 0) ready.addLast(next);
            }
        }
        if (visited != definitions.size()) throw ApiException.badRequest("DAG contains a dependency cycle");
    }

    private void ensureSameRequest(TaskEntity task, String hash) {
        if (!MessageDigest.isEqual(task.getRequestHash().getBytes(StandardCharsets.UTF_8),
                hash.getBytes(StandardCharsets.UTF_8))) {
            throw ApiException.conflict("Idempotency-Key was already used for a different request");
        }
    }

    private TaskView view(TaskEntity task) {
        return views.toView(task, nodes.findByTaskIdOrderByCreatedAtAscIdAsc(task.getId()));
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public record NormalizedNode(String key, String type, JsonNode payload,
                                 List<String> dependsOn, int maxAttempts) {}
    public record NormalizedRequest(String goal, String requestHash, List<NormalizedNode> nodes) {}
}
