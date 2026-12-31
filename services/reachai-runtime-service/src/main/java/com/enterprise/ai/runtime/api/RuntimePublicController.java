package com.enterprise.ai.runtime.api;

import com.enterprise.ai.runtime.route.RuntimeRouteEvaluationService;
import com.enterprise.ai.runtime.route.RuntimeRouteEvaluationView;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.supervisor.RuntimeAgentExecutionService;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsQueryService;
import com.enterprise.ai.runtime.runops.RuntimeSessionRunStatsView;
import com.enterprise.ai.runtime.runops.RuntimeEmbedUserUsageView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsComparisonView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsDiagnosticsView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsDetailView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsOverviewView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsSummaryView;
import com.enterprise.ai.runtime.trace.RuntimeTraceDetailView;
import com.enterprise.ai.runtime.trace.RuntimeTraceQueryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Runtime-owned public API surface for Agent execution, Trace and RunOps.
 * Control exposes the same canonical routes to management and external callers.
 */
@RestController
@Slf4j
public class RuntimePublicController {

    static final long DEFAULT_HEARTBEAT_INTERVAL_MS = 8_000L;

    private final RuntimeTraceQueryService traceQueryService;
    private final RuntimeAgentExecutionService agentExecutionService;
    private final RuntimeRouteEvaluationService routeEvaluationService;
    private final RuntimeRunOpsQueryService runOpsQueryService;
    private final SseHeartbeatSupport heartbeatSupport;
    private final AgentStreamExecutor streamExecutor;
    private final long agentStreamHeartbeatIntervalMs;

    @Autowired
    public RuntimePublicController(RuntimeTraceQueryService traceQueryService,
                                   RuntimeAgentExecutionService agentExecutionService,
                                   RuntimeRouteEvaluationService routeEvaluationService,
                                   RuntimeRunOpsQueryService runOpsQueryService,
                                   SseHeartbeatSupport heartbeatSupport,
                                   @Value("${reachai.runtime.agent-stream.heartbeat-interval-ms:8000}")
                                   long agentStreamHeartbeatIntervalMs, AgentStreamExecutor streamExecutor) {
        this.streamExecutor = streamExecutor;
        this.traceQueryService = traceQueryService;
        this.agentExecutionService = agentExecutionService;
        this.routeEvaluationService = routeEvaluationService;
        this.runOpsQueryService = runOpsQueryService;
        this.heartbeatSupport = heartbeatSupport;
        this.agentStreamHeartbeatIntervalMs = agentStreamHeartbeatIntervalMs > 0
                ? agentStreamHeartbeatIntervalMs
                : DEFAULT_HEARTBEAT_INTERVAL_MS;
    }

    @PostMapping("/api/runtime/agents/execute")
    public ResponseEntity<Map<String, Object>> executeAgent(@RequestBody(required = false) Map<String, Object> body) {
        return AgentExecutionResponse.responseForAgentResult(agentExecutionService.execute(body, false));
    }

    @PostMapping("/api/runtime/agents/execute/detailed")
    public ResponseEntity<Map<String, Object>> executeAgentDetailed(
            @RequestBody(required = false) Map<String, Object> body) {
        return AgentExecutionResponse.responseForAgentResult(agentExecutionService.execute(body, true));
    }

    @PostMapping(value = "/api/runtime/agents/execute/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> executeAgentStream(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> request = body == null ? new LinkedHashMap<>() : new LinkedHashMap<>(body);
        return AgentStreamResponse.start(streamExecutor, heartbeatSupport, agentStreamHeartbeatIntervalMs,
                "AgentStream", (emitter, cancellation) -> streamAgentExecution(emitter, request, cancellation));
    }

    @DeleteMapping("/api/runtime/agents/sessions/{sessionId}")
    public ResponseEntity<Void> clearAgentSession(@PathVariable String sessionId) {
        // Session state is identity-bound. Only Control's HMAC-authenticated
        // /internal/runtime/agents/sessions/{sessionId} contract may clear it.
        return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
    }

    @GetMapping("/api/runtime/agents/route-evaluation")
    public ResponseEntity<RuntimeRouteEvaluationView> routeEvaluation(
            @RequestParam(defaultValue = "30") int days) {
        return ResponseEntity.ok(routeEvaluationService.evaluate(days));
    }

    @GetMapping("/api/traces/{traceId}")
    public ResponseEntity<RuntimeTraceDetailView> getTrace(@PathVariable String traceId) {
        Optional<RuntimeTraceDetailView> detail = traceQueryService.getTraceDetail(traceId);
        return detail.map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/api/runops/traces/{traceId}")
    public ResponseEntity<?> runOpsDetail(@PathVariable String traceId) {
        try {
            RuntimeRunOpsDetailView detail = runOpsQueryService.detail(traceId);
            return ResponseEntity.ok(detail);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(new ApiErrorResponse(ex.getMessage()));
        }
    }

    @GetMapping("/api/runops/traces/recent")
    public ResponseEntity<List<RuntimeRunOpsSummaryView>> runOpsRecent(
            @RequestParam(required = false) String projectCode,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String runType,
            @RequestParam(required = false) String entryType,
            @RequestParam(required = false) String agentId,
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) String sessionId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "7") int days) {
        return ResponseEntity.ok(runOpsQueryService.recent(
                projectCode, status, runType, entryType, agentId, userId, sessionId, keyword, limit, days));
    }

    @GetMapping("/api/runops/overview")
    public ResponseEntity<RuntimeRunOpsOverviewView> runOpsOverview(
            @RequestParam(required = false) List<String> projectCodes,
            @RequestParam(defaultValue = "1") int days) {
        return ResponseEntity.ok(runOpsQueryService.overview(projectCodes, days));
    }

    @GetMapping("/api/runops/sessions/stats")
    public ResponseEntity<List<RuntimeSessionRunStatsView>> runOpsSessionStats(
            @RequestParam List<String> sessionIds,
            @RequestParam(defaultValue = "30") int days) {
        return ResponseEntity.ok(runOpsQueryService.sessionStats(sessionIds, days));
    }

    /** Control 的「AI 使用情况」读取；Nginx 只把 /api/ 转给 Control，这里不直接对外。 */
    @GetMapping("/api/runops/usage/embed-users")
    public ResponseEntity<List<RuntimeEmbedUserUsageView>> runOpsEmbedUserUsage(
            @RequestParam(required = false) String projectCode,
            @RequestParam(defaultValue = "30") int days) {
        return ResponseEntity.ok(runOpsQueryService.embedUserUsage(projectCode, days));
    }

    @GetMapping("/api/runops/diagnostics")
    public ResponseEntity<RuntimeRunOpsDiagnosticsView> runOpsDiagnostics(
            @RequestParam(required = false) String projectCode,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String runType,
            @RequestParam(required = false) String entryType,
            @RequestParam(required = false) String agentId,
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "7") int days) {
        return ResponseEntity.ok(runOpsQueryService.diagnostics(
                projectCode, status, runType, entryType, agentId, userId, keyword, limit, days));
    }

    @GetMapping("/api/runops/traces/{traceId}/compare/{candidateTraceId}")
    public ResponseEntity<?> runOpsCompare(@PathVariable String traceId,
                                           @PathVariable String candidateTraceId) {
        try {
            RuntimeRunOpsComparisonView comparison = runOpsQueryService.compare(traceId, candidateTraceId);
            return ResponseEntity.ok(comparison);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(new ApiErrorResponse(ex.getMessage()));
        }
    }

    public record ApiErrorResponse(String message) {
    }

    private void streamAgentExecution(SseEmitter emitter,
                                      Map<String, Object> request,
                                      RuntimeAgentExecutionCancellation cancellation) {
        try {
            Map<String, Object> started = new LinkedHashMap<>();
            putIfPresent(started, "agentId", request.get("agentId"));
            putIfPresent(started, "sessionId", request.get("sessionId"));
            sendEvent(emitter, "execution.started", started, cancellation);
            if (cancellation.isCancelled()) {
                return;
            }

            Map<String, Object> result = agentExecutionService.execute(
                    request,
                    true,
                    (event, data) -> sendEvent(emitter, event, data, cancellation),
                    cancellation);
            if (cancellation.isCancelled()) {
                return;
            }
            AgentExecutionResponse.emitTerminal(result, request, true,
                    (event, data) -> sendEvent(emitter, event, data, cancellation));
            if (!cancellation.isCancelled()) emitter.complete();
        } catch (Exception ex) {
            if (cancellation.isCancelled()) {
                return;
            }
            log.warn("[AgentStream] execution failed", ex);
            try {
                sendEvent(emitter, "execution.error", Map.of(
                        "code", "AGENT_STREAM_FAILED",
                        "message", rootMessage(ex)), cancellation);
                if (!cancellation.isCancelled()) {
                    emitter.complete();
                }
            } catch (Exception sendError) {
                cancellation.cancel();
                emitter.completeWithError(ex);
            }
        }
    }

    private void sendEvent(SseEmitter emitter,
                           String event,
                           Object data,
                           RuntimeAgentExecutionCancellation cancellation) {
        if (cancellation != null && cancellation.isCancelled()) {
            return;
        }
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().name(event).data(data));
            }
        } catch (IOException ex) {
            if (cancellation != null) {
                cancellation.cancel();
            }
            throw new IllegalStateException("Agent stream client disconnected", ex);
        }
    }

    private void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) target.put(key, value);
    }

    private String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) current = current.getCause();
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

}
