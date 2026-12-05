package dev.agentrelay.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OutboxRelay {
    private final OutboxService outbox;
    private final MessagePublisher publisher;
    private final Counter published;
    private final Counter failed;

    public OutboxRelay(OutboxService outbox, MessagePublisher publisher, MeterRegistry metrics) {
        this.outbox = outbox;
        this.publisher = publisher;
        this.published = Counter.builder("agentrelay.outbox").tag("outcome", "published").register(metrics);
        this.failed = Counter.builder("agentrelay.outbox").tag("outcome", "failed").register(metrics);
    }

    /** Deliberately not transactional: network I/O and publisher confirms happen outside DB transactions. */
    @Scheduled(fixedDelayString = "${agentrelay.messaging.publish-delay-ms:1000}")
    public void publishPending() {
        for (OutboxMessage message : outbox.dueMessages()) {
            try {
                publisher.publish(message);
                outbox.markPublished(message.messageId());
                published.increment();
            } catch (Exception exception) {
                outbox.markFailed(message.messageId(), exception);
                failed.increment();
            }
        }
    }
}
