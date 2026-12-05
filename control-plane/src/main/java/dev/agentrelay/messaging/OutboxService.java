package dev.agentrelay.messaging;

import dev.agentrelay.config.MessagingProperties;
import dev.agentrelay.domain.OutboxEventEntity;
import dev.agentrelay.domain.OutboxStatus;
import dev.agentrelay.repository.OutboxEventRepository;
import dev.agentrelay.service.DatabaseClock;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
public class OutboxService {
    private final OutboxEventRepository outbox;
    private final DatabaseClock clock;
    private final MessagingProperties properties;

    public OutboxService(OutboxEventRepository outbox, DatabaseClock clock, MessagingProperties properties) {
        this.outbox = outbox;
        this.clock = clock;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public List<OutboxMessage> dueMessages() {
        Instant now = clock.now();
        return outbox.findByStatusAndAvailableAtLessThanEqualOrderByCreatedAtAscIdAsc(
                        OutboxStatus.PENDING, now, PageRequest.of(0, properties.getPublishBatchSize()))
                .stream().map(this::message).toList();
    }

    @Transactional
    public void markPublished(String id) {
        Instant now = clock.now();
        outbox.findLockedById(id).ifPresent(message -> {
            if (message.getStatus() == OutboxStatus.PUBLISHED) return;
            message.setStatus(OutboxStatus.PUBLISHED);
            message.setAttempts(message.getAttempts() + 1);
            message.setPublishedAt(now);
            message.setLastError(null);
        });
    }

    @Transactional
    public void markFailed(String id, Exception exception) {
        Instant now = clock.now();
        outbox.findLockedById(id).ifPresent(message -> {
            if (message.getStatus() == OutboxStatus.PUBLISHED) return;
            int attempts = message.getAttempts() + 1;
            message.setAttempts(attempts);
            long delay = Math.min(300, 1L << Math.min(8, Math.max(0, attempts - 1)));
            message.setAvailableAt(now.plusSeconds(delay));
            message.setStatus(OutboxStatus.PENDING);
            String detail = exception.getClass().getSimpleName() + ": " + exception.getMessage();
            message.setLastError(detail.length() > 16000 ? detail.substring(0, 16000) : detail);
        });
    }

    private OutboxMessage message(OutboxEventEntity entity) {
        return new OutboxMessage(entity.getId(), entity.getAggregateId(), entity.getEventType(), entity.getPayload());
    }
}
