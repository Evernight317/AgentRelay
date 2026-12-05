package dev.agentrelay.service;

import dev.agentrelay.api.ApiException;
import dev.agentrelay.api.dto.EventView;
import jakarta.annotation.PreDestroy;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class SseStreamService {
    private final EventService events;
    private final ScheduledExecutorService executor = Executors.newScheduledThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "agentrelay-sse-poll");
        thread.setDaemon(true);
        return thread;
    });

    public SseStreamService(EventService events) {
        this.events = events;
    }

    public SseEmitter stream(String tenant, String taskId, long after) {
        if (after < 0) throw ApiException.badRequest("Last-Event-ID must be >= 0");
        events.ensureVisible(tenant, taskId);
        SseEmitter emitter = new SseEmitter(30_000L);
        AtomicBoolean stopped = new AtomicBoolean();
        AtomicReference<ScheduledFuture<?>> future = new AtomicReference<>();
        Runnable stop = () -> {
            stopped.set(true);
            ScheduledFuture<?> scheduled = future.get();
            if (scheduled != null) scheduled.cancel(false);
        };
        emitter.onCompletion(stop);
        emitter.onTimeout(stop);

        class Poll implements Runnable {
            private long cursor = after;

            @Override
            public void run() {
                if (stopped.get()) return;
                try {
                    EventService.EventPoll batch = events.poll(tenant, taskId, cursor, 100);
                    for (EventView event : batch.events()) {
                        emitter.send(SseEmitter.event()
                                .id(Long.toString(event.eventSequence()))
                                .name(event.eventType())
                                .data(event.payload(), MediaType.APPLICATION_JSON));
                        cursor = event.eventSequence();
                    }
                    if (batch.terminal() && batch.events().isEmpty()) {
                        emitter.complete();
                        return;
                    }
                    if (batch.events().isEmpty()) {
                        emitter.send(SseEmitter.event().comment("keep-alive"));
                    }
                    if (!stopped.get()) {
                        future.set(executor.schedule(this, 500, TimeUnit.MILLISECONDS));
                    }
                } catch (IOException | IllegalStateException exception) {
                    stopped.set(true);
                    emitter.complete();
                } catch (Exception exception) {
                    stopped.set(true);
                    emitter.completeWithError(exception);
                }
            }
        }
        future.set(executor.schedule(new Poll(), 0, TimeUnit.MILLISECONDS));
        return emitter;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
