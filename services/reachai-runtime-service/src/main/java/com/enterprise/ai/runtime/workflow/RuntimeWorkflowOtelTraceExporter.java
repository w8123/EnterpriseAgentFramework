package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Projects ReachAI Workflow execution traces into standard OpenTelemetry OTLP/HTTP JSON
 * ({@code ExportTraceServiceRequest}) with GenAI semantic convention attributes so traces can be
 * queried via API or pushed to OpenTelemetry Collector / Jaeger / Langfuse.
 */
@Component
public class RuntimeWorkflowOtelTraceExporter {

    private static final Logger log = LoggerFactory.getLogger(RuntimeWorkflowOtelTraceExporter.class);

    private final ObjectMapper objectMapper;
    private final String otlpEndpoint;
    private final String otlpAuthHeader;
    private final HttpClient httpClient;
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "reachai-otel-export");
        t.setDaemon(true);
        return t;
    });

    @Autowired
    public RuntimeWorkflowOtelTraceExporter(
            ObjectMapper objectMapper,
            @Value("${reachai.runtime.otel.otlp-endpoint:}") String otlpEndpoint,
            @Value("${reachai.runtime.otel.otlp-authorization:}") String otlpAuthHeader) {
        this(objectMapper, otlpEndpoint, otlpAuthHeader,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    }

    RuntimeWorkflowOtelTraceExporter(ObjectMapper objectMapper,
                                     String otlpEndpoint,
                                     String otlpAuthHeader,
                                     HttpClient httpClient) {
        this.objectMapper = objectMapper;
        this.otlpEndpoint = otlpEndpoint == null ? "" : otlpEndpoint.trim();
        this.otlpAuthHeader = otlpAuthHeader == null ? "" : otlpAuthHeader.trim();
        this.httpClient = httpClient;
    }

    public Map<String, Object> buildOtlpTrace(RuntimeProjectWorkflowExecutionService.ExecutionView view,
                                              RuntimeGraphSpecExecutionResult result) {
        String traceId = toW3cTraceId(view.traceId());
        String rootSpanId = toW3cSpanId(view.executionId() + ":root");
        long rootStartNs = toUnixNano(view.startedAt(), System.currentTimeMillis());
        long rootEndNs = Math.max(rootStartNs, toUnixNano(view.updatedAt(), System.currentTimeMillis()));

        List<Map<String, Object>> spans = new ArrayList<>();
        List<Map<String, Object>> rootAttrs = new ArrayList<>();
        addStringAttr(rootAttrs, "reachai.execution_id", view.executionId());
        addStringAttr(rootAttrs, "reachai.project.code", view.projectCode());
        addStringAttr(rootAttrs, "reachai.workflow.id", view.workflowId());
        if (StringUtils.hasText(view.workflowCode())) addStringAttr(rootAttrs, "reachai.workflow.code", view.workflowCode());
        if (view.versionId() != null) addIntAttr(rootAttrs, "reachai.workflow.version_id", view.versionId());
        addStringAttr(rootAttrs, "reachai.workflow.status", view.status());
        if (StringUtils.hasText(view.businessKey())) addStringAttr(rootAttrs, "reachai.business_key", view.businessKey());
        if (StringUtils.hasText(view.idempotencyKey())) addStringAttr(rootAttrs, "reachai.idempotency_key", view.idempotencyKey());
        if (StringUtils.hasText(view.code())) addStringAttr(rootAttrs, "reachai.result.code", view.code());

        Map<String, Object> rootSpan = new LinkedHashMap<>();
        rootSpan.put("traceId", traceId);
        rootSpan.put("spanId", rootSpanId);
        rootSpan.put("name", "workflow.run " + (StringUtils.hasText(view.workflowCode()) ? view.workflowCode() : view.workflowId()));
        rootSpan.put("kind", 1); // SPAN_KIND_INTERNAL
        rootSpan.put("startTimeUnixNano", String.valueOf(rootStartNs));
        rootSpan.put("endTimeUnixNano", String.valueOf(rootEndNs));
        rootSpan.put("attributes", rootAttrs);
        rootSpan.put("status", otelStatus("FAILED".equals(view.status()) || "CANCELLED".equals(view.status()),
                view.errorMessage()));
        spans.add(rootSpan);

        if (result != null && result.metadata() != null
                && result.metadata().get("workflowNodeTraces") instanceof List<?> rawTraces) {
            int seq = 0;
            for (Object item : rawTraces) {
                if (!(item instanceof Map<?, ?> traceMap)) continue;
                String nodeId = stringVal(traceMap.get("nodeId"), "node_" + seq);
                String nodeType = stringVal(traceMap.get("nodeType"), "UNKNOWN");
                String status = stringVal(traceMap.get("status"), "SUCCESS");
                long startMs = longVal(traceMap.get("startedAt"), rootStartNs / 1_000_000L);
                long endMs = longVal(traceMap.get("endedAt"), startMs + longVal(traceMap.get("latencyMs"), 0L));
                long startNs = startMs * 1_000_000L;
                long endNs = Math.max(startNs, endMs * 1_000_000L);

                List<Map<String, Object>> attrs = new ArrayList<>();
                addStringAttr(attrs, "reachai.node.id", nodeId);
                addStringAttr(attrs, "reachai.node.type", nodeType);
                addStringAttr(attrs, "reachai.node.status", status);
                if (traceMap.get("latencyMs") instanceof Number elapsed) {
                    addIntAttr(attrs, "reachai.node.elapsed_ms", elapsed.longValue());
                }
                if (traceMap.get("failureCode") != null) {
                    addStringAttr(attrs, "reachai.node.code", String.valueOf(traceMap.get("failureCode")));
                }
                if (Boolean.TRUE.equals(traceMap.get("parallelBranch"))) {
                    addBoolAttr(attrs, "reachai.parallel_branch", true);
                }
                extractGenAiAttributes(attrs, traceMap);

                Map<String, Object> child = new LinkedHashMap<>();
                child.put("traceId", traceId);
                child.put("spanId", toW3cSpanId(view.executionId() + ":" + nodeId + ":" + seq));
                child.put("parentSpanId", rootSpanId);
                child.put("name", "workflow.node." + nodeType + " " + nodeId);
                child.put("kind", 1);
                child.put("startTimeUnixNano", String.valueOf(startNs));
                child.put("endTimeUnixNano", String.valueOf(endNs));
                child.put("attributes", attrs);
                child.put("status", otelStatus("FAILED".equalsIgnoreCase(status), stringVal(traceMap.get("failureReason"), null)));
                spans.add(child);
                seq++;
            }
        }

        List<Map<String, Object>> resourceAttrs = new ArrayList<>();
        addStringAttr(resourceAttrs, "service.name", "reachai-runtime-service");
        addStringAttr(resourceAttrs, "reachai.project.code", view.projectCode());

        Map<String, Object> scopeSpan = new LinkedHashMap<>();
        scopeSpan.put("scope", Map.of("name", "reachai.workflow.engine", "version", "2.0"));
        scopeSpan.put("spans", spans);

        Map<String, Object> resourceSpan = new LinkedHashMap<>();
        resourceSpan.put("resource", Map.of("attributes", resourceAttrs));
        resourceSpan.put("scopeSpans", List.of(scopeSpan));

        return Map.of("resourceSpans", List.of(resourceSpan));
    }

    public String serializeOtlpTrace(Map<String, Object> otlpPayload) {
        if (otlpPayload == null) return null;
        try {
            return objectMapper.writeValueAsString(otlpPayload);
        } catch (Exception ignored) {
            return null;
        }
    }

    public void exportAsyncIfConfigured(Map<String, Object> otlpPayload) {
        if (!StringUtils.hasText(otlpEndpoint) || otlpPayload == null) {
            return;
        }
        executor.submit(() -> pushSync(otlpPayload));
    }

    boolean pushSync(Map<String, Object> otlpPayload) {
        if (!StringUtils.hasText(otlpEndpoint) || otlpPayload == null) {
            return false;
        }
        try {
            String json = objectMapper.writeValueAsString(otlpPayload);
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(otlpEndpoint))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
            if (StringUtils.hasText(otlpAuthHeader)) {
                req.header("Authorization", otlpAuthHeader);
            }
            HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return resp.statusCode() >= 200 && resp.statusCode() < 300;
        } catch (Exception ex) {
            log.debug("OTLP trace export skipped: {}", ex.getMessage());
            return false;
        }
    }

    private static void extractGenAiAttributes(List<Map<String, Object>> attrs, Map<?, ?> traceMap) {
        Object summaryObj = traceMap.get("traceSummary");
        Map<?, ?> summary = summaryObj instanceof Map<?, ?> m ? m : Map.of();
        Object model = traceMap.get("model") != null ? traceMap.get("model") : summary.get("model");
        if (model != null) {
            addStringAttr(attrs, "gen_ai.request.model", String.valueOf(model));
        }
        Object provider = traceMap.get("provider") != null ? traceMap.get("provider") : summary.get("provider");
        if (provider != null) {
            addStringAttr(attrs, "gen_ai.system", String.valueOf(provider));
        }
        Object usageObj = traceMap.get("usage") != null ? traceMap.get("usage") : summary.get("usage");
        if (usageObj instanceof Map<?, ?> usage) {
            if (usage.get("promptTokens") instanceof Number n) addIntAttr(attrs, "gen_ai.usage.input_tokens", n.longValue());
            if (usage.get("completionTokens") instanceof Number n) addIntAttr(attrs, "gen_ai.usage.output_tokens", n.longValue());
            if (usage.get("totalTokens") instanceof Number n) addIntAttr(attrs, "gen_ai.usage.total_tokens", n.longValue());
        }
        Object visionCount = summary.get("visionImageCount");
        if (visionCount instanceof Number n && n.intValue() > 0) {
            addIntAttr(attrs, "reachai.vision.image_count", n.longValue());
        }
    }

    private static Map<String, Object> otelStatus(boolean error, String message) {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("code", error ? 2 : 1); // 1=STATUS_CODE_OK, 2=STATUS_CODE_ERROR
        if (error && StringUtils.hasText(message)) {
            status.put("message", message.length() > 300 ? message.substring(0, 300) : message);
        }
        return status;
    }

    private static void addStringAttr(List<Map<String, Object>> attrs, String key, String value) {
        if (value == null) return;
        attrs.add(Map.of("key", key, "value", Map.of("stringValue", value)));
    }

    private static void addIntAttr(List<Map<String, Object>> attrs, String key, long value) {
        attrs.add(Map.of("key", key, "value", Map.of("intValue", String.valueOf(value))));
    }

    private static void addBoolAttr(List<Map<String, Object>> attrs, String key, boolean value) {
        attrs.add(Map.of("key", key, "value", Map.of("boolValue", value)));
    }

    static String toW3cTraceId(String raw) {
        return hashHex(raw == null ? "trace" : raw, 32);
    }

    static String toW3cSpanId(String raw) {
        return hashHex(raw == null ? "span" : raw, 16);
    }

    private static String hashHex(String input, int length) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, length);
        } catch (Exception ex) {
            return "0".repeat(length);
        }
    }

    private static long toUnixNano(String iso, long fallbackMs) {
        if (StringUtils.hasText(iso)) {
            try {
                Instant inst = Instant.parse(iso);
                return inst.getEpochSecond() * 1_000_000_000L + inst.getNano();
            } catch (Exception ignored) {
                // fallback
            }
        }
        return fallbackMs * 1_000_000L;
    }

    private static String stringVal(Object raw, String fallback) {
        if (raw == null) return fallback;
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? fallback : s;
    }

    private static long longVal(Object raw, long fallback) {
        if (raw instanceof Number n) return n.longValue();
        return fallback;
    }
}
