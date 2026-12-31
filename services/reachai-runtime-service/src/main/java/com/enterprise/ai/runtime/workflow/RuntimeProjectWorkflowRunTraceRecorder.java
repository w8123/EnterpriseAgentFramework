package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.runops.RuntimeRunSnapshots;
import com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter;
import com.enterprise.ai.runtime.trace.RuntimeTraceRootService;
import com.enterprise.ai.runtime.trace.WorkflowTraceSanitizer;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionView;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ResolvedTarget;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.castMap;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.firstNonBlank;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.text;

final class RuntimeProjectWorkflowRunTraceRecorder {

    private static final Logger log = LoggerFactory.getLogger(RuntimeProjectWorkflowRunTraceRecorder.class);

    private RuntimeProjectWorkflowRunTraceRecorder() {
    }

    record RunTraceHandle(
            RuntimeTraceRootService.Handle root,
            String traceId,
            String rootSpanId,
            LocalDateTime startedAt,
            String sourceType,
            String executionId,
            String businessKey,
            ResolvedTarget target,
            String tenantId) {
    }

    static RunTraceHandle beginRunTrace(ObjectMapper objectMapper,
                                        RuntimeTraceRootService currentRoots,
                                        RuntimeRunLifecycleService currentLifecycle,
                                        String traceId,
                                        String executionId,
                                        ResolvedTarget target,
                                        WorkflowExecutionIdentity identity,
                                        Map<String, Object> inputMap,
                                        String businessKey) {
        String sourceType = identity != null && identity.isPersonal() ? "PERSONAL_APP"
                : identity != null && identity.source() == WorkflowExecutionIdentity.Source.WORKFLOW_EXTERNAL_API
                ? "WORKFLOW_EXTERNAL_API"
                : "PROJECT_WORKFLOW_API";
        String spanId = "span_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        LocalDateTime now = LocalDateTime.now(Clock.systemUTC());
        RuntimeTraceRootService.Handle root = null;
        if (currentRoots != null) {
            Map<String, Object> startMeta = new LinkedHashMap<>();
            startMeta.put("sourceType", sourceType);
            startMeta.put("executionId", executionId);
            startMeta.put("workflowId", target.workflowId());
            startMeta.put("workflowCode", target.workflowCode());
            startMeta.put("workflowVersionId", target.versionId());
            startMeta.put("workflowVersion", target.versionLabel());
            if (StringUtils.hasText(businessKey)) {
                startMeta.put("businessKey", businessKey);
            }
            root = currentRoots.startBestEffort(RuntimeTraceRootService.Start.builder()
                    .traceId(traceId)
                    .spanId(spanId)
                    .spanType("WORKFLOW")
                    .runtimeType(target.executionEngine())
                    .agentId(target.workflowId())
                    .agentName(target.workflowName())
                    .nodeId(target.workflowId())
                    .projectCode(target.projectCode())
                    .tenantId(identity == null ? null : identity.tenantId())
                    .appId(target.projectCode())
                    .input(inputMap)
                    .metadataJson(safeJson(objectMapper, startMeta))
                    .startedAt(now)
                    .build());
        }
        if (currentLifecycle != null) {
            currentLifecycle.beginPublishedWorkflow(
                    traceId,
                    spanId,
                    identity != null && identity.isPersonal() ? "PERSONAL_APP" : "API",
                    new RuntimeRunSnapshots.PublishedWorkflow(
                            target.workflowId(),
                            target.workflowCode(),
                            target.workflowName(),
                            target.projectId(),
                            target.projectCode(),
                            target.executionEngine(),
                            target.versionId(),
                            target.versionLabel(),
                            target.snapshot().graphSpecJson()),
                    inputMap,
                    identity);
        }
        return new RunTraceHandle(root, traceId, spanId, now, sourceType, executionId, businessKey, target,
                identity == null ? null : identity.tenantId());
    }

    static void finishRunTrace(ObjectMapper objectMapper,
                               RuntimeTraceRootService currentRoots,
                               RuntimeTraceEvidenceWriter evidence,
                               RuntimeRunLifecycleService currentLifecycle,
                               RunTraceHandle trace,
                               ExecutionView view,
                               RuntimeGraphSpecExecutionResult result) {
        if (trace == null || view == null) {
            return;
        }
        LocalDateTime ended = LocalDateTime.now(Clock.systemUTC());
        String spanStatus = spanStatusForView(view);
        boolean runSuccess = "COMPLETED".equals(view.status());
        String runCode = runCodeForView(view);
        String runAnswer = "FAILED".equals(view.status()) || "CANCELLED".equals(view.status())
                ? firstNonBlank(view.errorMessage(), view.answer())
                : view.answer();
        Map<String, Object> rawMeta = result == null || result.metadata() == null ? Map.of() : result.metadata();

        boolean rootUpdated = true;
        if (currentRoots != null && trace.root() != null) {
            Map<String, Object> finishMeta = new LinkedHashMap<>();
            finishMeta.put("workflowResult", WorkflowTraceSanitizer.sanitizeWorkflowResult(rawMeta));
            finishMeta.put("sourceType", trace.sourceType());
            finishMeta.put("executionId", trace.executionId());
            if (StringUtils.hasText(trace.businessKey())) {
                finishMeta.put("businessKey", trace.businessKey());
            }
            rootUpdated = currentRoots.finishBestEffort(trace.root(),
                    new RuntimeTraceRootService.Completion(spanStatus, runCode, runAnswer, ended,
                            safeJson(objectMapper, finishMeta)));
        }
        if (!rootUpdated) {
            return;
        }
        int nodeCount = recordWorkflowNodeEvidence(objectMapper, evidence, trace, rawMeta, runAnswer, ended);
        if (currentLifecycle != null) {
            Map<String, Object> runMeta = new LinkedHashMap<>(rawMeta);
            runMeta.put("sourceType", trace.sourceType());
            runMeta.put("executionId", trace.executionId());
            runMeta.put("workflowId", trace.target().workflowId());
            runMeta.put("workflowVersionId", trace.target().versionId());
            runMeta.put("workflowVersion", trace.target().versionLabel());
            if (StringUtils.hasText(trace.businessKey())) {
                runMeta.put("businessKey", trace.businessKey());
            }
            if (StringUtils.hasText(view.interactionId())) {
                runMeta.put("interactionId", view.interactionId());
            }
            int resolvedNodes = nodeCount > 0 ? nodeCount
                    : (result != null && result.steps() != null ? result.steps().size() : 0);
            currentLifecycle.finishWorkflow(trace.traceId(), runSuccess, runCode, runAnswer, resolvedNodes, runMeta);
        }
    }

    static void finishRunTraceFailure(RuntimeTraceRootService currentRoots,
                                      RuntimeRunLifecycleService currentLifecycle,
                                      RunTraceHandle trace,
                                      String code,
                                      String message) {
        if (trace == null) {
            return;
        }
        LocalDateTime ended = LocalDateTime.now(Clock.systemUTC());
        if (currentRoots != null && trace.root() != null) {
            currentRoots.finishBestEffort(trace.root(),
                    new RuntimeTraceRootService.Completion("FAILED", code, message, ended, null));
        }
        if (currentLifecycle != null) {
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("sourceType", trace.sourceType());
            meta.put("executionId", trace.executionId());
            currentLifecycle.finishWorkflow(trace.traceId(), false, code, message, 0, meta);
        }
    }

    static void finishResumedRunTrace(ObjectMapper objectMapper,
                                      RuntimeTraceRootService currentRoots,
                                      RuntimeRunLifecycleService currentLifecycle,
                                      ExecutionView updated,
                                      Map<String, Object> resumed) {
        if (updated == null || !StringUtils.hasText(updated.traceId())) {
            return;
        }
        LocalDateTime ended = LocalDateTime.now(Clock.systemUTC());
        String spanStatus = spanStatusForView(updated);
        boolean runSuccess = "COMPLETED".equals(updated.status());
        String runCode = runCodeForView(updated);
        String runAnswer = "FAILED".equals(updated.status()) || "CANCELLED".equals(updated.status())
                ? firstNonBlank(updated.errorMessage(), updated.answer())
                : updated.answer();
        Map<String, Object> resumedMeta = resumed != null && resumed.get("metadata") instanceof Map<?, ?> raw
                ? castMap(raw) : Map.of();

        if (currentRoots != null) {
            try {
                RuntimeTraceRootService.Handle resumedRoot = currentRoots.resumeWorkflow(updated.traceId());
                if (resumedRoot != null) {
                    currentRoots.finishBestEffort(resumedRoot, new RuntimeTraceRootService.Completion(
                            spanStatus, runCode, runAnswer, ended,
                            safeJson(objectMapper, Map.of(
                                    "workflowResult", WorkflowTraceSanitizer.sanitizeWorkflowResult(resumedMeta)))));
                }
            } catch (RuntimeException ex) {
                log.warn("Cannot update resumed workflow root span for traceId={}: {}",
                        updated.traceId(), ex.getMessage());
            }
        }
        if (currentLifecycle != null) {
            Map<String, Object> runMeta = new LinkedHashMap<>(resumedMeta);
            runMeta.put("sourceType", "PROJECT_WORKFLOW_API");
            runMeta.put("executionId", updated.executionId());
            if (StringUtils.hasText(updated.businessKey())) {
                runMeta.put("businessKey", updated.businessKey());
            }
            int steps = resumedMeta.get("workflowNodeTraces") instanceof List<?> list ? list.size() : 0;
            currentLifecycle.finishWorkflow(updated.traceId(), runSuccess, runCode, runAnswer, steps, runMeta);
        }
    }

    static void finishCancelledRunTrace(RuntimeTraceRootService currentRoots,
                                        RuntimeRunLifecycleService currentLifecycle,
                                        ExecutionView cancelled,
                                        String sourceType) {
        if (cancelled == null || !StringUtils.hasText(cancelled.traceId())) {
            return;
        }
        LocalDateTime ended = LocalDateTime.now(Clock.systemUTC());
        if (currentRoots != null) {
            try {
                RuntimeTraceRootService.Handle root = currentRoots.resumeWorkflow(cancelled.traceId());
                if (root != null) {
                    currentRoots.finishBestEffort(root, new RuntimeTraceRootService.Completion(
                            "CANCELLED", "RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", ended, null));
                }
            } catch (RuntimeException ex) {
                log.warn("Cannot cancel workflow root span for traceId={}: {}", cancelled.traceId(), ex.getMessage());
            }
        }
        if (currentLifecycle != null) {
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("sourceType", sourceType);
            meta.put("executionId", cancelled.executionId());
            currentLifecycle.finishWorkflow(cancelled.traceId(), false, "RUNTIME_GRAPH_CANCELLED",
                    "Workflow execution cancelled", 0, meta);
        }
    }

    private static int recordWorkflowNodeEvidence(ObjectMapper objectMapper,
                                                  RuntimeTraceEvidenceWriter evidence,
                                                  RunTraceHandle trace,
                                                  Map<String, Object> rawMeta,
                                                  String runAnswer,
                                                  LocalDateTime ended) {
        if (evidence == null || rawMeta == null) {
            return 0;
        }
        Object projected = rawMeta.get("workflowNodeTraces");
        if (!(projected instanceof List<?> nodes)) {
            return 0;
        }
        int recorded = 0;
        for (Object value : nodes) {
            if (!(value instanceof Map<?, ?> raw)) {
                continue;
            }
            Map<String, Object> node = WorkflowTraceSanitizer.sanitizeNodeTrace(raw);
            String nodeId = text(node.get("nodeId"));
            if (!StringUtils.hasText(nodeId)) {
                continue;
            }
            recorded++;
            String status = firstNonBlank(text(node.get("status")), "SUCCESS");
            String toolName = text(node.get("qualifiedName"));
            String failureCode = text(node.get("failureCode"));
            Map<String, Object> metadata = new LinkedHashMap<>(node);
            metadata.put("sourceType", trace.sourceType());
            metadata.put("executionId", trace.executionId());
            metadata.put("workflowId", trace.target().workflowId());
            metadata.put("workflowVersionId", trace.target().versionId());
            metadata.put("workflowVersion", trace.target().versionLabel());
            int latency = node.get("latencyMs") instanceof Number n
                    ? (int) Math.min(Integer.MAX_VALUE, Math.max(0, n.longValue())) : 0;
            try {
                evidence.appendChild(RuntimeTraceEvidenceWriter.ChildSpan.builder()
                        .traceId(trace.traceId())
                        .spanId("span_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20))
                        .parentSpanId(trace.rootSpanId())
                        .spanType("WORKFLOW_NODE")
                        .runtimeType(trace.target().executionEngine())
                        .agentId(trace.target().workflowId())
                        .agentName(trace.target().workflowName())
                        .nodeId(nodeId)
                        .toolName(toolName)
                        .projectCode(trace.target().projectCode())
                        .tenantId(trace.tenantId())
                        .appId(trace.target().projectCode())
                        .status(status)
                        .metadataJson(safeJson(objectMapper, metadata))
                        .errorCode(failureCode)
                        .latencyMs(latency)
                        .startedAt(nodeTime(node.get("startedAt"), ended))
                        .endedAt("WAITING_USER".equals(status) ? null : nodeTime(node.get("endedAt"), ended))
                        .createdAt(ended)
                        .build());
                if ("TOOL".equals(node.get("nodeType")) && StringUtils.hasText(toolName)) {
                    evidence.appendToolCall(RuntimeTraceEvidenceWriter.ToolCall.builder()
                            .traceId(trace.traceId())
                            .agentName(trace.target().workflowName())
                            .intentType(trace.sourceType() + "_NODE")
                            .projectId(trace.target().projectId())
                            .projectCode(trace.target().projectCode())
                            .tenantId(trace.tenantId())
                            .origin(trace.sourceType())
                            .toolName(toolName)
                            .argsJson("{}")
                            .resultSummary(WorkflowTraceSanitizer.sanitizeAnswer(runAnswer))
                            .success("SUCCESS".equals(status) || "BUSINESS_TERMINAL".equals(status))
                            .errorCode(failureCode)
                            .elapsedMs(latency)
                            .retrievalTraceJson(safeJson(objectMapper, metadata))
                            .createTime(ended)
                            .build());
                }
            } catch (RuntimeException ex) {
                log.warn("Cannot persist API/SDK workflow node evidence for traceId={}: {}",
                        trace.traceId(), ex.getClass().getSimpleName());
            }
        }
        return recorded;
    }

    private static String spanStatusForView(ExecutionView view) {
        return switch (view.status()) {
            case "COMPLETED" -> "SUCCESS";
            case "WAITING_INPUT" -> "WAITING_USER";
            case "CANCELLED" -> "CANCELLED";
            default -> "FAILED";
        };
    }

    private static String runCodeForView(ExecutionView view) {
        return switch (view.status()) {
            case "COMPLETED" -> firstNonBlank(view.code(), "RUNTIME_GRAPH_EXECUTED");
            case "WAITING_INPUT" -> WorkflowInteractionCodes.WAITING;
            case "CANCELLED" -> "RUNTIME_GRAPH_CANCELLED";
            default -> firstNonBlank(view.code(), "WORKFLOW_EXECUTION_FAILED");
        };
    }

    private static LocalDateTime nodeTime(Object value, LocalDateTime fallback) {
        return value instanceof Number n
                ? LocalDateTime.ofInstant(Instant.ofEpochMilli(n.longValue()), ZoneOffset.UTC)
                : fallback;
    }

    private static String safeJson(ObjectMapper objectMapper, Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception ignored) {
            return "{}";
        }
    }
}
