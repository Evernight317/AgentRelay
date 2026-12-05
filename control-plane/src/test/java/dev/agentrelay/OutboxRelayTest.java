package dev.agentrelay;

import dev.agentrelay.api.dto.CreateTaskRequest;
import dev.agentrelay.domain.OutboxEventEntity;
import dev.agentrelay.domain.OutboxStatus;
import dev.agentrelay.messaging.MessagePublisher;
import dev.agentrelay.messaging.OutboxMessage;
import dev.agentrelay.messaging.OutboxRelay;
import dev.agentrelay.repository.OutboxEventRepository;
import dev.agentrelay.service.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:agentrelay-outbox;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=agentrelay",
        "spring.datasource.password=agentrelay",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "agentrelay.messaging.enabled=false",
        "agentrelay.messaging.publish-delay-ms=600000",
        "agentrelay.execution.recovery-scan-delay-ms=600000",
        "management.tracing.sampling.probability=0.0"
})
class OutboxRelayTest {
    @Autowired TaskService tasks;
    @Autowired OutboxRelay relay;
    @Autowired OutboxEventRepository outbox;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean MessagePublisher publisher;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM outbox_events");
        jdbc.update("DELETE FROM tool_calls");
        jdbc.update("DELETE FROM execution_events");
        jdbc.update("DELETE FROM task_nodes");
        jdbc.update("DELETE FROM tasks");
    }

    @Test
    void failedPublishRetainsRowWithBackoffAndStableIdThenSuccessMarksPublished() throws Exception {
        doThrow(new IOException("broker unavailable")).doNothing().when(publisher).publish(any(OutboxMessage.class));
        tasks.create("local", "outbox-key", new CreateTaskRequest("outbox", null));
        OutboxEventEntity original = outbox.findAll().get(0);
        String stableId = original.getId();

        relay.publishPending();
        OutboxEventEntity failed = outbox.findById(stableId).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(failed.getAttempts()).isEqualTo(1);
        assertThat(failed.getLastError()).contains("broker unavailable");
        assertThat(failed.getAvailableAt()).isAfter(original.getAvailableAt());

        jdbc.update("UPDATE outbox_events SET available_at = DATEADD('SECOND', -1, CURRENT_TIMESTAMP(6)) WHERE id = ?", stableId);
        relay.publishPending();
        OutboxEventEntity published = outbox.findById(stableId).orElseThrow();
        assertThat(published.getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
        assertThat(published.getPublishedAt()).isNotNull();
        assertThat(published.getAttempts()).isEqualTo(2);
        verify(publisher, times(2)).publish(any(OutboxMessage.class));
    }

    @Test
    void successfulPublishUsesOutboxUuidAsMessageId() throws Exception {
        doNothing().when(publisher).publish(any());
        tasks.create("local", "message-id", new CreateTaskRequest("message id", null));
        List<OutboxEventEntity> rows = outbox.findAll();
        assertThat(rows).hasSize(1);
        relay.publishPending();
        org.mockito.ArgumentCaptor<OutboxMessage> captor = org.mockito.ArgumentCaptor.forClass(OutboxMessage.class);
        verify(publisher).publish(captor.capture());
        assertThat(captor.getValue().messageId()).isEqualTo(rows.get(0).getId());
        assertThat(outbox.findById(rows.get(0).getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
    }
}
