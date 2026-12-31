package com.enterprise.ai.runtime.api;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.concurrent.ScheduledFuture;
import java.util.function.BiConsumer;

/** Bind the emitter lifecycle before dispatch so early disconnects cancel the same execution. */
@Slf4j
public final class AgentStreamResponse {
    private static final long TIMEOUT_MS = 600_000L;

    private AgentStreamResponse() {
    }

    public static ResponseEntity<SseEmitter> start(AgentStreamExecutor executor, SseHeartbeatSupport heartbeatSupport,
                                                    long intervalMs, String label,
                                                    BiConsumer<SseEmitter, RuntimeAgentExecutionCancellation> run) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        RuntimeAgentExecutionCancellation cancellation = new RuntimeAgentExecutionCancellation();
        ScheduledFuture<?> heartbeat = heartbeatSupport.start(
                emitter, intervalMs, cancellation::cancel);
        Runnable stopHeartbeatAndCancel = () -> {
            heartbeatSupport.stop(heartbeat);
            cancellation.cancel();
        };
        emitter.onCompletion(stopHeartbeatAndCancel);
        emitter.onTimeout(() -> {
            stopHeartbeatAndCancel.run();
            emitter.complete();
        });
        emitter.onError(error -> {
            stopHeartbeatAndCancel.run();
            log.debug("[{}] client stream closed: {}", label, error.getMessage());
        });
        if (!executor.tryStart(() -> {
            try {
                run.accept(emitter, cancellation);
            } finally {
                heartbeatSupport.stop(heartbeat);
            }
        })) {
            stopHeartbeatAndCancel.run();
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .header("X-Accel-Buffering", "no")
                .header("Cache-Control", "no-cache, no-transform")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(emitter);
    }
}
