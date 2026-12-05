package dev.agentrelay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.agentrelay.service.RecoveryService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:agentrelay-api;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "spring.datasource.username=agentrelay",
        "spring.datasource.password=agentrelay",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "agentrelay.security.api-keys.dev-api-key=local",
        "agentrelay.security.api-keys.other-api-key=other",
        "agentrelay.security.worker-token=dev-worker-token",
        "agentrelay.messaging.enabled=false",
        "agentrelay.messaging.publish-delay-ms=600000",
        "agentrelay.execution.recovery-scan-delay-ms=600000",
        "management.tracing.sampling.probability=0.0"
})
@AutoConfigureMockMvc
class ControlPlaneIntegrationTest {
    private static final String API = "/api/v1/tasks";
    private static final String HASH_A = "a".repeat(64);
    private static final String HASH_B = "b".repeat(64);

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired RecoveryService recovery;

    private final ExecutorService concurrent = Executors.newFixedThreadPool(8);

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM outbox_events");
        jdbc.update("DELETE FROM tool_calls");
        jdbc.update("DELETE FROM execution_events");
        jdbc.update("DELETE FROM task_nodes");
        jdbc.update("DELETE FROM tasks");
    }

    @AfterEach
    void stopExecutor() {
        concurrent.shutdownNow();
    }

    @Test
    void authenticationAndServerSideTenantIsolation() throws Exception {
        mvc.perform(get(API + "/missing")).andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        mvc.perform(post("/internal/v1/claims").header("X-Worker-Token", "bad")
                        .contentType("application/json").content(claimBody("w", 30)))
                .andExpect(status().isUnauthorized());

        String id = create("{\"goal\":\"tenant test\"}", "dev-api-key", "tenant-key");
        mvc.perform(get(API + "/" + id).header("X-API-Key", "other-api-key"))
                .andExpect(status().isNotFound());
        // A spoofed tenant header has no effect; only the configured API key selects the tenant.
        mvc.perform(get(API + "/" + id).header("X-API-Key", "dev-api-key")
                        .header("X-Tenant-ID", "other"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
    }

    @Test
    void idempotencyUsesNormalizedRequestAndRejectsDifferentBody() throws Exception {
        String first = "{\"goal\":\"  normalized  \",\"nodes\":[{\"key\":\"main\",\"type\":\"demo\",\"payload\":{\"b\":2,\"a\":1}}]}";
        String same = "{\"goal\":\"normalized\",\"nodes\":[{\"dependsOn\":[],\"payload\":{\"a\":1,\"b\":2},\"type\":\"demo\",\"key\":\"main\",\"maxAttempts\":3}]}";
        JsonNode a = createResult(first, "dev-api-key", "same-key", 201);
        JsonNode b = createResult(same, "dev-api-key", "same-key", 200);
        assertThat(b.get("id").asText()).isEqualTo(a.get("id").asText());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks", Long.class)).isEqualTo(1);

        createResult("{\"goal\":\"different\"}", "dev-api-key", "same-key", 409);
        String otherTenant = create("{\"goal\":\"different\"}", "other-api-key", "same-key");
        assertThat(otherTenant).isNotEqualTo(a.get("id").asText());
    }

    @Test
    void omittedNodesCreatesDemoMain() throws Exception {
        String id = create("{\"goal\":\"demo\"}", "dev-api-key", "default-node");
        mvc.perform(get(API + "/" + id).header("X-API-Key", "dev-api-key"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.nodes.length()").value(1))
                .andExpect(jsonPath("$.nodes[0].key").value("main"))
                .andExpect(jsonPath("$.nodes[0].type").value("demo"))
                .andExpect(jsonPath("$.nodes[0].payload.input").value("demo"))
                .andExpect(jsonPath("$.nodes[0].maxAttempts").value(3))
                .andExpect(jsonPath("$.waitingApprovalCount").value(0));
    }

    @Test
    void rejectsInvalidDags() throws Exception {
        createResult("{\"goal\":\"empty\",\"nodes\":[]}", "dev-api-key", "empty", 400);
        createResult("{\"goal\":\"dup\",\"nodes\":[{\"key\":\"a\",\"type\":\"demo\"},{\"key\":\"a\",\"type\":\"demo\"}]}",
                "dev-api-key", "dup", 400);
        createResult("{\"goal\":\"missing\",\"nodes\":[{\"key\":\"a\",\"type\":\"demo\",\"dependsOn\":[\"b\"]}]}",
                "dev-api-key", "missing", 400);
        createResult("{\"goal\":\"cycle\",\"nodes\":[{\"key\":\"a\",\"type\":\"demo\",\"dependsOn\":[\"b\"]},{\"key\":\"b\",\"type\":\"demo\",\"dependsOn\":[\"a\"]}]}",
                "dev-api-key", "cycle", 400);
    }

    @Test
    void concurrentIdempotentCreationProducesOneTask() throws Exception {
        String body = "{\"goal\":\"concurrent create\"}";
        List<MvcResult> results = runConcurrently(8, () -> mvc.perform(post(API)
                .header("X-API-Key", "dev-api-key").header("Idempotency-Key", "concurrent-key")
                .contentType("application/json").content(body)).andReturn());
        Set<String> ids = ConcurrentHashMap.newKeySet();
        for (MvcResult result : results) {
            assertThat(result.getResponse().getStatus()).isIn(200, 201);
            ids.add(json.readTree(result.getResponse().getContentAsString()).get("id").asText());
        }
        assertThat(ids).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks", Long.class)).isEqualTo(1);
    }

    @Test
    void outboxContainsOnlyReadyWakeups() throws Exception {
        create("{\"goal\":\"outbox filter\"}", "dev-api-key", "outbox-filter");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events", Long.class)).isEqualTo(1);
        JsonNode claimed = claim("worker");
        complete(claimed, "worker", "{\"ok\":true}", 204);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT event_type FROM outbox_events", String.class))
                .isEqualTo("NODE_READY");
    }

    @Test
    void dependencyBlocksClaimUntilAllDependenciesSucceed() throws Exception {
        create("{\"goal\":\"chain\",\"nodes\":[{\"key\":\"root\",\"type\":\"demo\"},{\"key\":\"child\",\"type\":\"demo\",\"dependsOn\":[\"root\"]}]}",
                "dev-api-key", "chain");
        JsonNode root = claim("worker-1");
        assertThat(root.get("nodeKey").asText()).isEqualTo("root");
        claimExpectingEmpty("worker-2");
        complete(root, "worker-1", "{\"root\":true}", 204);
        JsonNode child = claim("worker-2");
        assertThat(child.get("nodeKey").asText()).isEqualTo("child");
        assertThat(child.get("dependencies").get(0).asText()).isEqualTo("root");
        complete(child, "worker-2", "{\"child\":true}", 204);
        getTask(root.get("taskId").asText()).andExpect(jsonPath("$.status").value("SUCCEEDED"));
    }

    @Test
    void fixedDagSupportsFanOutAndFanIn() throws Exception {
        create("{\"goal\":\"fan\",\"nodes\":["
                + "{\"key\":\"a\",\"type\":\"demo\"},{\"key\":\"b\",\"type\":\"demo\"},"
                + "{\"key\":\"join\",\"type\":\"demo\",\"dependsOn\":[\"a\",\"b\"]}]}", "dev-api-key", "fan");
        JsonNode first = claim("w1");
        JsonNode second = claim("w2");
        assertThat(Set.of(first.get("nodeKey").asText(), second.get("nodeKey").asText())).containsExactlyInAnyOrder("a", "b");
        complete(first, "w1", "{}", 204);
        claimExpectingEmpty("w3");
        complete(second, "w2", "{}", 204);
        JsonNode join = claim("w3");
        assertThat(join.get("nodeKey").asText()).isEqualTo("join");
    }

    @Test
    void competingWorkersCannotClaimSameNode() throws Exception {
        create("{\"goal\":\"one claim\"}", "dev-api-key", "claim-race");
        List<MvcResult> results = runConcurrently(8, () -> mvc.perform(post("/internal/v1/claims")
                .header("X-Worker-Token", "dev-worker-token").contentType("application/json")
                .content(claimBody("competitor", 30))).andReturn());
        assertThat(results.stream().mapToInt(r -> r.getResponse().getStatus()).filter(s -> s == 200).count()).isEqualTo(1);
        assertThat(results.stream().mapToInt(r -> r.getResponse().getStatus()).filter(s -> s == 204).count()).isEqualTo(7);
    }

    @Test
    void expiredLeaseCannotBeRevivedAndOldTokenLosesAfterRecovery() throws Exception {
        create("{\"goal\":\"recovery\"}", "dev-api-key", "recovery");
        JsonNode old = claim("old-worker");
        expire(old.get("nodeId").asText());
        heartbeat(old, "old-worker", old.get("fencingToken").asLong(), 409);
        assertThat(recovery.recoverBatch()).isEqualTo(1);
        jdbc.update("UPDATE task_nodes SET available_at = DATEADD('SECOND', -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
                old.get("nodeId").asText());
        JsonNode current = claim("new-worker");
        assertThat(current.get("fencingToken").asLong()).isEqualTo(old.get("fencingToken").asLong() + 1);
        complete(old, "old-worker", "{\"late\":true}", 409);
        complete(current, "new-worker", "{\"ok\":true}", 204);
    }

    @Test
    void recoveryFailsPermanentlyAtAttemptBudget() throws Exception {
        String task = create("{\"goal\":\"no retry\",\"nodes\":[{\"key\":\"main\",\"type\":\"demo\",\"maxAttempts\":1}]}",
                "dev-api-key", "recovery-limit");
        JsonNode claimed = claim("worker");
        expire(claimed.get("nodeId").asText());
        assertThat(recovery.recoverBatch()).isEqualTo(1);
        getTask(task).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.nodes[0].status").value("FAILED"));
        claimExpectingEmpty("other");
    }

    @Test
    void retryableFailureHonorsDelayAndMaximumAttempts() throws Exception {
        String task = create("{\"goal\":\"retry\",\"nodes\":[{\"key\":\"main\",\"type\":\"demo\",\"maxAttempts\":2}]}",
                "dev-api-key", "retry-limit");
        JsonNode first = claim("worker");
        fail(first, "worker", true, 204);
        getTask(task).andExpect(jsonPath("$.nodes[0].status").value("READY"))
                .andExpect(jsonPath("$.nodes[0].attempts").value(1));
        claimExpectingEmpty("worker");
        jdbc.update("UPDATE task_nodes SET available_at = DATEADD('SECOND', -1, CURRENT_TIMESTAMP(6)) WHERE id = ?",
                first.get("nodeId").asText());
        JsonNode second = claim("worker");
        assertThat(second.get("fencingToken").asLong()).isGreaterThan(first.get("fencingToken").asLong());
        fail(second, "worker", true, 204);
        getTask(task).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.nodes[0].status").value("FAILED"));
    }

    @Test
    void approvalReleasesLeaseAndRestoresCheckpoint() throws Exception {
        String task = create("{\"goal\":\"approval\"}", "dev-api-key", "approval");
        JsonNode first = claim("worker");
        String node = first.get("nodeId").asText();
        mvc.perform(put("/internal/v1/nodes/" + node + "/checkpoint")
                        .header("X-Worker-Token", "dev-worker-token").contentType("application/json")
                        .content("{\"workerId\":\"worker\",\"fencingToken\":" + first.get("fencingToken").asLong()
                                + ",\"checkpoint\":\"{\\\"step\\\":2}\",\"awaitingApproval\":true}"))
                .andExpect(status().isNoContent());
        getTask(task).andExpect(jsonPath("$.nodes[0].status").value("WAITING_APPROVAL"))
                .andExpect(jsonPath("$.waitingApprovalCount").value(1));
        claimExpectingEmpty("worker");
        heartbeat(first, "worker", first.get("fencingToken").asLong(), 409);
        mvc.perform(post(API + "/" + task + "/nodes/" + node + "/approval")
                        .header("X-API-Key", "dev-api-key").contentType("application/json")
                        .content("{\"approved\":true,\"comment\":\"continue\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.waitingApprovalCount").value(0));
        JsonNode second = claim("worker-2");
        assertThat(second.get("checkpoint").asText()).isEqualTo("{\"step\":2}");
        assertThat(second.get("fencingToken").asLong()).isGreaterThan(first.get("fencingToken").asLong());
    }

    @Test
    void rejectedApprovalFailsTaskFast() throws Exception {
        String task = create("{\"goal\":\"reject\",\"nodes\":[{\"key\":\"main\",\"type\":\"demo\"},{\"key\":\"other\",\"type\":\"other\"}]}",
                "dev-api-key", "reject");
        JsonNode claimed = claim("worker");
        mvc.perform(put("/internal/v1/nodes/" + claimed.get("nodeId").asText() + "/checkpoint")
                .header("X-Worker-Token", "dev-worker-token").contentType("application/json")
                .content("{\"workerId\":\"worker\",\"fencingToken\":1,\"checkpoint\":\"{}\",\"awaitingApproval\":true}"));
        mvc.perform(post(API + "/" + task + "/nodes/" + claimed.get("nodeId").asText() + "/approval")
                        .header("X-API-Key", "dev-api-key").contentType("application/json")
                        .content("{\"approved\":false,\"comment\":\"stop\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.nodes[*].key").value(hasItem("other")))
                .andExpect(jsonPath("$.nodes[*].status").value(hasItem("CANCELLED")));
    }

    @Test
    void cancellationInvalidatesOutstandingToken() throws Exception {
        String task = create("{\"goal\":\"cancel\"}", "dev-api-key", "cancel");
        JsonNode claimed = claim("worker");
        mvc.perform(post(API + "/" + task + "/cancel").header("X-API-Key", "dev-api-key"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.nodes[0].status").value("CANCELLED"));
        complete(claimed, "worker", "{}", 409);
        mvc.perform(post(API + "/" + task + "/cancel").header("X-API-Key", "dev-api-key"))
                .andExpect(status().isOk());
    }

    @Test
    void toolCallsDeduplicateDetectHashChangesAndProtectNonIdempotentCalls() throws Exception {
        create("{\"goal\":\"tools\"}", "dev-api-key", "tools");
        JsonNode claimed = claim("worker");
        String node = claimed.get("nodeId").asText();
        JsonNode prepared = prepareTool(node, "worker", 1, "write", "file.write", HASH_A, true, 200);
        assertThat(prepared.get("shouldExecute").asBoolean()).isTrue();
        JsonNode retry = prepareTool(node, "worker", 1, "write", "file.write", HASH_A, true, 200);
        assertThat(retry.get("shouldExecute").asBoolean()).isTrue();
        assertThat(retry.get("callId").asText()).isEqualTo(prepared.get("callId").asText());
        prepareTool(node, "worker", 1, "write", "file.write", HASH_B, true, 409);

        JsonNode nonIdempotent = prepareTool(node, "worker", 1, "charge", "payment", HASH_A, false, 200);
        assertThat(nonIdempotent.get("shouldExecute").asBoolean()).isTrue();
        JsonNode blocked = prepareTool(node, "worker", 1, "charge", "payment", HASH_A, false, 200);
        assertThat(blocked.get("shouldExecute").asBoolean()).isFalse();

        mvc.perform(post("/internal/v1/tool-calls/" + prepared.get("callId").asText() + "/complete")
                        .header("X-Worker-Token", "dev-worker-token").contentType("application/json")
                        .content(toolCompleteBody(node, "worker", 1, "{\"saved\":true}")))
                .andExpect(status().isNoContent());
        JsonNode cached = prepareTool(node, "worker", 1, "write", "file.write", HASH_A, true, 200);
        assertThat(cached.get("shouldExecute").asBoolean()).isFalse();
        assertThat(cached.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(cached.get("result").asText()).isEqualTo("{\"saved\":true}");
    }

    @Test
    void duplicateCompleteIsIdempotentOnlyForSameTokenAndResult() throws Exception {
        create("{\"goal\":\"complete once\"}", "dev-api-key", "complete-once");
        JsonNode claimed = claim("worker");
        complete(claimed, "worker", "{\"answer\":42}", 204);
        complete(claimed, "worker", "{\"answer\":42}", 204);
        complete(claimed, "worker", "{\"answer\":43}", 409);
    }

    @Test
    void eventsAreOrderedPaginatedAndReplayableOverSse() throws Exception {
        String task = create("{\"goal\":\"events\"}", "dev-api-key", "events");
        mvc.perform(get(API + "/" + task + "/events").header("X-API-Key", "dev-api-key")
                        .param("after", "0").param("limit", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].eventSequence").value(1));
        mvc.perform(get(API + "/" + task + "/events").header("X-API-Key", "dev-api-key")
                        .param("after", "1").param("limit", "50"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].eventSequence").value(2));
        mvc.perform(get(API + "/" + task + "/events").header("X-API-Key", "dev-api-key")
                        .param("after", "-1"))
                .andExpect(status().isBadRequest());

        mvc.perform(post(API + "/" + task + "/cancel").header("X-API-Key", "dev-api-key"))
                .andExpect(status().isOk());
        MvcResult streaming = mvc.perform(get(API + "/" + task + "/stream")
                        .header("X-API-Key", "dev-api-key").header("Last-Event-ID", "1")
                        .accept("text/event-stream"))
                .andExpect(request().asyncStarted()).andReturn();
        MvcResult replay = mvc.perform(asyncDispatch(streaming)).andExpect(status().isOk())
                .andExpect(content().string(containsString("id:2")))
                .andExpect(content().string(containsString("event:NODE_READY")))
                .andExpect(content().string(containsString("event:TASK_CANCELLED")))
                .andExpect(content().string(not(containsString("id:1\n")))).andReturn();
        String body = replay.getResponse().getContentAsString();
        assertThat(body.indexOf("id:2")).isLessThan(body.indexOf("id:3"));
        assertThat(body.indexOf("id:3")).isLessThan(body.indexOf("id:4"));
    }

    private JsonNode createResult(String body, String apiKey, String key, int expected) throws Exception {
        MvcResult result = mvc.perform(post(API).header("X-API-Key", apiKey)
                        .header("Idempotency-Key", key).contentType("application/json").content(body))
                .andExpect(status().is(expected)).andReturn();
        String response = result.getResponse().getContentAsString();
        return response.isEmpty() ? json.nullNode() : json.readTree(response);
    }

    private String create(String body, String apiKey, String key) throws Exception {
        return createResult(body, apiKey, key, 201).get("id").asText();
    }

    private JsonNode claim(String worker) throws Exception {
        MvcResult result = mvc.perform(post("/internal/v1/claims").header("X-Worker-Token", "dev-worker-token")
                        .contentType("application/json").content(claimBody(worker, 30)))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString());
    }

    private void claimExpectingEmpty(String worker) throws Exception {
        mvc.perform(post("/internal/v1/claims").header("X-Worker-Token", "dev-worker-token")
                        .contentType("application/json").content(claimBody(worker, 30)))
                .andExpect(status().isNoContent());
    }

    private org.springframework.test.web.servlet.ResultActions getTask(String id) throws Exception {
        return mvc.perform(get(API + "/" + id).header("X-API-Key", "dev-api-key")).andExpect(status().isOk());
    }

    private void complete(JsonNode claim, String worker, String result, int status) throws Exception {
        mvc.perform(post("/internal/v1/nodes/" + claim.get("nodeId").asText() + "/complete")
                        .header("X-Worker-Token", "dev-worker-token").contentType("application/json")
                        .content("{\"workerId\":\"" + worker + "\",\"fencingToken\":"
                                + claim.get("fencingToken").asLong() + ",\"result\":"
                                + json.writeValueAsString(result) + "}"))
                .andExpect(status().is(status));
    }

    private void fail(JsonNode claim, String worker, boolean retryable, int status) throws Exception {
        mvc.perform(post("/internal/v1/nodes/" + claim.get("nodeId").asText() + "/fail")
                        .header("X-Worker-Token", "dev-worker-token").contentType("application/json")
                        .content("{\"workerId\":\"" + worker + "\",\"fencingToken\":"
                                + claim.get("fencingToken").asLong()
                                + ",\"error\":\"boom\",\"retryable\":" + retryable + "}"))
                .andExpect(status().is(status));
    }

    private void heartbeat(JsonNode claim, String worker, long token, int status) throws Exception {
        mvc.perform(post("/internal/v1/leases/" + claim.get("nodeId").asText() + "/heartbeat")
                        .header("X-Worker-Token", "dev-worker-token").contentType("application/json")
                        .content("{\"workerId\":\"" + worker + "\",\"fencingToken\":" + token + ",\"leaseSeconds\":30}"))
                .andExpect(status().is(status));
    }

    private JsonNode prepareTool(String node, String worker, long token, String callKey, String tool,
                                 String hash, boolean idempotent, int expected) throws Exception {
        MvcResult result = mvc.perform(post("/internal/v1/tool-calls:prepare")
                        .header("X-Worker-Token", "dev-worker-token").contentType("application/json")
                        .content("{\"nodeId\":\"" + node + "\",\"workerId\":\"" + worker + "\",\"fencingToken\":" + token
                                + ",\"callKey\":\"" + callKey + "\",\"toolName\":\"" + tool + "\",\"requestHash\":\""
                                + hash + "\",\"idempotent\":" + idempotent + "}"))
                .andExpect(status().is(expected)).andReturn();
        String body = result.getResponse().getContentAsString();
        return body.isEmpty() ? json.nullNode() : json.readTree(body);
    }

    private void expire(String nodeId) {
        jdbc.update("UPDATE task_nodes SET lease_expires_at = DATEADD('SECOND', -1, CURRENT_TIMESTAMP(6)) WHERE id = ?", nodeId);
    }

    private List<MvcResult> runConcurrently(int count, Callable<MvcResult> operation) throws Exception {
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            futures.add(concurrent.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return operation.call();
            }));
        }
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        List<MvcResult> results = new ArrayList<>();
        for (Future<MvcResult> future : futures) results.add(future.get(20, TimeUnit.SECONDS));
        return results;
    }

    private static String claimBody(String worker, int leaseSeconds) {
        return "{\"workerId\":\"" + worker + "\",\"supportedTypes\":[\"demo\"],\"leaseSeconds\":" + leaseSeconds + "}";
    }

    private static String toolCompleteBody(String node, String worker, long token, String result) {
        return "{\"nodeId\":\"" + node + "\",\"workerId\":\"" + worker + "\",\"fencingToken\":" + token
                + ",\"result\":\"" + result.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
    }
}
