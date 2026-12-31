package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecUserInputContract;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionException;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionView;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExternalRunRequest;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ResolvedTarget;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.RunRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

final class RuntimeProjectWorkflowExecutionSupport {

    static final long DEFAULT_TIMEOUT_MS = 120_000L;
    static final long MAX_TIMEOUT_MS = 300_000L;

    private RuntimeProjectWorkflowExecutionSupport() {
    }

    static ResolvedTarget resolvePublishedTarget(RuntimeWorkflowDefinitionMapper workflowMapper,
                                                 RuntimeWorkflowVersionMapper versionMapper,
                                                 RuntimePublishedWorkflowSnapshotQuery snapshotQuery,
                                                 RunRequest request) {
        if (request == null) {
            throw new ExecutionException(400, "WORKFLOW_EXECUTION_INVALID", "Execution request is required");
        }
        String projectCode = requireProjectCode(request.projectCode());
        RuntimeWorkflowDefinitionEntity workflow;
        if (StringUtils.hasText(request.workflowId())) {
            workflow = workflowMapper.selectById(request.workflowId().trim());
        } else if (StringUtils.hasText(request.workflowCode())) {
            String code = request.workflowCode().trim();
            workflow = workflowMapper.selectOne(Wrappers.<RuntimeWorkflowDefinitionEntity>lambdaQuery()
                    .eq(RuntimeWorkflowDefinitionEntity::getProjectCode, projectCode)
                    .eq(RuntimeWorkflowDefinitionEntity::getKeySlug, code)
                    .last("LIMIT 1"));
        } else {
            throw new ExecutionException(400, "WORKFLOW_TARGET_REQUIRED", "workflowCode or workflowId is required");
        }
        if (workflow == null || !projectCode.equals(workflow.getProjectCode())) {
            throw new ExecutionException(404, "WORKFLOW_NOT_FOUND", "Published workflow not found for project");
        }
        if (request.projectId() != null && workflow.getProjectId() != null
                && !request.projectId().equals(workflow.getProjectId())) {
            throw new ExecutionException(403, "WORKFLOW_PROJECT_MISMATCH", "Workflow does not belong to calling project");
        }
        Long versionId = request.versionId();
        String versionLabel = null;
        if (versionId == null || versionId <= 0) {
            List<RuntimeWorkflowVersionEntity> active = versionMapper.listActive(workflow.getId());
            if (active == null || active.isEmpty()) {
                throw new ExecutionException(409, "WORKFLOW_NOT_PUBLISHED",
                        "Workflow has no ACTIVE published version");
            }
            versionId = active.get(0).getId();
            versionLabel = text(active.get(0).getVersion());
        } else {
            RuntimeWorkflowVersionEntity selected = versionMapper.selectById(versionId);
            if (selected != null) {
                versionLabel = text(selected.getVersion());
            }
        }
        RuntimePublishedWorkflowSnapshot snapshot;
        try {
            snapshot = snapshotQuery.resolve(workflow.getId(), versionId);
        } catch (RuntimeException ex) {
            throw new ExecutionException(404, "WORKFLOW_VERSION_NOT_FOUND", ex.getMessage());
        }
        if (StringUtils.hasText(snapshot.projectCode()) && !projectCode.equals(snapshot.projectCode())) {
            throw new ExecutionException(403, "WORKFLOW_PROJECT_MISMATCH", "Published snapshot project mismatch");
        }
        Long resolvedProjectId = request.projectId() != null ? request.projectId()
                : (workflow.getProjectId() != null ? workflow.getProjectId() : snapshot.projectId());
        String workflowCode = StringUtils.hasText(workflow.getKeySlug()) ? workflow.getKeySlug() : workflow.getId();
        String workflowName = StringUtils.hasText(workflow.getName()) ? workflow.getName() : workflowCode;
        String executionEngine = WorkflowSemanticValues.normalizeExecutionEngine(
                StringUtils.hasText(workflow.getExecutionEngine())
                        ? workflow.getExecutionEngine() : WorkflowSemanticValues.ENGINE_GRAPH_SPEC);
        return new ResolvedTarget(resolvedProjectId, projectCode, workflow.getId(), workflowCode, workflowName,
                versionId, firstNonBlank(versionLabel, "v" + versionId), executionEngine, snapshot);
    }

    static ResolvedTarget resolveExternalPublishedTarget(RuntimeWorkflowDefinitionMapper workflowMapper,
                                                         RuntimeWorkflowVersionMapper versionMapper,
                                                         RuntimePublishedWorkflowSnapshotQuery snapshotQuery,
                                                         String verifiedWorkflowId,
                                                         ExternalRunRequest request) {
        String wfId = requireWorkflowId(verifiedWorkflowId);
        RuntimeWorkflowDefinitionEntity workflow = workflowMapper.selectById(wfId);
        if (workflow == null) {
            throw new ExecutionException(404, "WORKFLOW_NOT_FOUND", "Workflow not found");
        }
        Long versionId = request == null ? null : request.versionId();
        String versionLabel = null;
        if (versionId == null || versionId <= 0) {
            List<RuntimeWorkflowVersionEntity> active = versionMapper.listActive(workflow.getId());
            if (active == null || active.isEmpty()) {
                throw new ExecutionException(409, "WORKFLOW_NOT_PUBLISHED",
                        "Workflow has no ACTIVE published version");
            }
            versionId = active.get(0).getId();
            versionLabel = text(active.get(0).getVersion());
        } else {
            RuntimeWorkflowVersionEntity selected = versionMapper.selectById(versionId);
            if (selected != null) {
                versionLabel = text(selected.getVersion());
            }
        }
        RuntimePublishedWorkflowSnapshot snapshot;
        try {
            snapshot = snapshotQuery.resolve(workflow.getId(), versionId);
        } catch (RuntimeException ex) {
            throw new ExecutionException(404, "WORKFLOW_VERSION_NOT_FOUND", ex.getMessage());
        }
        Long resolvedProjectId = workflow.getProjectId() != null ? workflow.getProjectId() : snapshot.projectId();
        String resolvedProjectCode = firstNonBlank(text(workflow.getProjectCode()), text(snapshot.projectCode()));
        String workflowCode = StringUtils.hasText(workflow.getKeySlug()) ? workflow.getKeySlug() : workflow.getId();
        String workflowName = StringUtils.hasText(workflow.getName()) ? workflow.getName() : workflowCode;
        String executionEngine = WorkflowSemanticValues.normalizeExecutionEngine(
                StringUtils.hasText(workflow.getExecutionEngine())
                        ? workflow.getExecutionEngine() : WorkflowSemanticValues.ENGINE_GRAPH_SPEC);
        return new ResolvedTarget(resolvedProjectId, resolvedProjectCode, workflow.getId(), workflowCode,
                workflowName, versionId, firstNonBlank(versionLabel, "v" + versionId), executionEngine, snapshot);
    }

    static Map<String, Object> buildExternalParameters(ResolvedTarget target,
                                                       RuntimeWorkflowDefinitionMapper workflowMapper,
                                                       ObjectMapper objectMapper) {
        RuntimeWorkflowDefinitionEntity workflow = workflowMapper.selectById(target.workflowId());
        List<Map<String, Object>> fieldDescriptors = new ArrayList<>();
        List<GraphSpecUserInputContract.InputField> contractFields = new ArrayList<>();
        String graphJson = target.snapshot() == null ? null : target.snapshot().graphSpecJson();
        if (StringUtils.hasText(graphJson)) {
            try {
                GraphSpec graph = objectMapper.readValue(graphJson, GraphSpec.class);
                if (graph != null && graph.getNodes() != null) {
                    for (GraphSpec.Node node : graph.getNodes()) {
                        if (node == null || !"USER_INPUT".equalsIgnoreCase(node.getType())) {
                            continue;
                        }
                        List<GraphSpecUserInputContract.InputField> parsed =
                                GraphSpecUserInputContract.inputFields(node);
                        contractFields.addAll(parsed);
                        Map<String, Object> flatConfig = node.configOrEmpty();
                        List<?> rawFields = flatConfig.get("fields") instanceof List<?> list ? list : List.of();
                        for (int i = 0; i < parsed.size(); i++) {
                            var field = parsed.get(i);
                            if (!StringUtils.hasText(field.name())) continue;
                            Map<String, Object> rawMap = i < rawFields.size() && rawFields.get(i) instanceof Map<?, ?> m
                                    ? copyStringKeyMap(m) : Map.of();
                            Map<String, Object> descriptor = new LinkedHashMap<>();
                            descriptor.put("name", field.name());
                            descriptor.put("type", field.type());
                            descriptor.put("required", field.required());
                            if (rawMap.get("description") != null
                                    && StringUtils.hasText(String.valueOf(rawMap.get("description")))) {
                                descriptor.put("description", String.valueOf(rawMap.get("description")).trim());
                            }
                            if (field.defaultValue() != null
                                    && StringUtils.hasText(String.valueOf(field.defaultValue()))) {
                                descriptor.put("defaultValue", field.defaultValue());
                            }
                            if (rawMap.get("options") instanceof List<?> opts && !opts.isEmpty()) {
                                descriptor.put("options", opts);
                            }
                            fieldDescriptors.add(descriptor);
                        }
                    }
                }
            } catch (Exception ignored) {
                // Fall back to empty fields when graph snapshot cannot be parsed.
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workflowId", target.workflowId());
        out.put("workflowCode", target.workflowCode());
        out.put("workflowName", target.workflowName());
        if (workflow != null && StringUtils.hasText(workflow.getDescription())) {
            out.put("description", workflow.getDescription());
        }
        if (StringUtils.hasText(target.projectCode())) {
            out.put("projectCode", target.projectCode());
        }
        out.put("versionId", target.versionId());
        out.put("version", target.versionLabel());
        out.put("inputSchema", GraphSpecUserInputContract.inputSchema(contractFields));
        out.put("fields", fieldDescriptors);
        List<Map<String, Object>> convVars =
                extractDeclaredConversationVariables(objectMapper, target.snapshot().graphSpecJson());
        if (!convVars.isEmpty()) {
            out.put("conversationEnabled", true);
            out.put("conversationVariables", convVars);
        } else {
            out.put("conversationEnabled", hasMemoryEnabledLlm(objectMapper, target.snapshot().graphSpecJson()));
        }
        return out;
    }

    static RuntimeGraphSpecExecutionEventSink buildSseEventSink(ObjectMapper objectMapper,
                                                                SseEmitter emitter,
                                                                String executionId) {
        return new RuntimeGraphSpecExecutionEventSink() {
            @Override
            public void onNodeStarted(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                sendSse(objectMapper, emitter, "node.started",
                        safePayload == null ? Map.of("nodeId", nodeId, "nodeType", nodeType) : safePayload);
            }

            @Override
            public void onNodeDelta(String nodeId, String nodeType, String text, Map<String, Object> safePayload) {
                if (text == null || text.isEmpty()) {
                    return;
                }
                Map<String, Object> payload = new LinkedHashMap<>(safePayload == null ? Map.of() : safePayload);
                payload.put("nodeId", nodeId);
                payload.put("nodeType", nodeType);
                payload.put("text", text);
                sendSse(objectMapper, emitter, "node.output.delta", payload);
                if (Boolean.TRUE.equals(payload.get("publicUserOutput"))) {
                    sendSse(objectMapper, emitter, "message.delta", Map.of(
                            "executionId", executionId,
                            "nodeId", nodeId,
                            "nodeType", nodeType,
                            "text", text));
                }
            }

            @Override
            public void onNodeReasoningDelta(String nodeId, String nodeType, String text, Map<String, Object> safePayload) {
                if (text == null || text.isEmpty()) {
                    return;
                }
                Map<String, Object> payload = new LinkedHashMap<>(safePayload == null ? Map.of() : safePayload);
                payload.put("executionId", executionId);
                payload.put("nodeId", nodeId);
                payload.put("nodeType", nodeType);
                payload.put("text", text);
                sendSse(objectMapper, emitter, "node.reasoning.delta", payload);
            }

            @Override
            public void onNodeProgress(String nodeId, String nodeType, Map<String, Object> safePayload) {
                Map<String, Object> payload = new LinkedHashMap<>(safePayload == null ? Map.of() : safePayload);
                payload.put("executionId", executionId);
                payload.put("nodeId", nodeId);
                payload.put("nodeType", nodeType);
                sendSse(objectMapper, emitter, "node.progress", payload);
            }

            @Override
            public void onNodeCompleted(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                sendSse(objectMapper, emitter, "node.completed",
                        safePayload == null ? Map.of("nodeId", nodeId, "nodeType", nodeType) : safePayload);
            }

            @Override
            public void onNodeWaiting(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                sendSse(objectMapper, emitter, "node.waiting",
                        safePayload == null ? Map.of("nodeId", nodeId, "nodeType", nodeType) : safePayload);
            }

            @Override
            public void onNodeFailed(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                sendSse(objectMapper, emitter, "node.failed",
                        safePayload == null ? Map.of("nodeId", nodeId, "nodeType", nodeType) : safePayload);
            }
        };
    }

    static RunRequest toExternalRunRequest(ResolvedTarget target, ExternalRunRequest request) {
        if (request == null) {
            return new RunRequest(target.projectId(), target.projectCode(), target.workflowCode(), target.workflowId(),
                    target.versionId(), null, null, null, null, null, null, null, null, null, null);
        }
        return new RunRequest(target.projectId(), target.projectCode(), target.workflowCode(), target.workflowId(),
                request.versionId(), request.message(), request.inputs(), request.timeoutMs(), null,
                request.idempotencyKey(), request.businessKey(),
                request.callbackUrl(), request.callbackSecret(), request.webhookFormat(), request.conversationId());
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> extractDeclaredConversationVariables(ObjectMapper objectMapper,
                                                                          String graphSpecJson) {
        if (!StringUtils.hasText(graphSpecJson)) return List.of();
        try {
            Map<String, Object> parsed = objectMapper.readValue(graphSpecJson, Map.class);
            if (parsed.get("conversationVariables") instanceof List<?> rawList) {
                List<Map<String, Object>> out = new ArrayList<>();
                for (Object item : rawList) {
                    if (item instanceof Map<?, ?> m) out.add(copyStringKeyMap(m));
                }
                return out;
            }
        } catch (Exception ignored) { }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    static boolean hasMemoryEnabledLlm(ObjectMapper objectMapper, String graphSpecJson) {
        if (!StringUtils.hasText(graphSpecJson)) return false;
        try {
            Map<String, Object> parsed = objectMapper.readValue(graphSpecJson, Map.class);
            if (parsed.get("nodes") instanceof List<?> nodes) {
                for (Object item : nodes) {
                    if (item instanceof Map<?, ?> node && node.get("config") instanceof Map<?, ?> cfg) {
                        Object mem = cfg.get("memoryEnabled");
                        if (Boolean.TRUE.equals(mem) || "true".equalsIgnoreCase(String.valueOf(mem))) {
                            return true;
                        }
                    }
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    static ExecutionView withResolvedProjectCode(RuntimeWorkflowDefinitionMapper workflowMapper,
                                                 ExecutionView view,
                                                 String workflowId) {
        if (view == null || StringUtils.hasText(view.projectCode())) {
            return view;
        }
        RuntimeWorkflowDefinitionEntity wf = workflowMapper.selectById(workflowId);
        if (wf == null || !StringUtils.hasText(wf.getProjectCode())) {
            return view;
        }
        return new ExecutionView(
                view.executionId(), view.traceId(), wf.getProjectCode(), view.workflowId(), view.workflowCode(),
                view.versionId(), view.status(), view.success(), view.waiting(), view.code(), view.answer(),
                view.structuredOutput(), view.nodeId(), view.nodeType(), view.interactionId(), view.uiRequest(),
                view.errorMessage(), view.startedAt(), view.updatedAt(), view.idempotencyKey(), view.businessKey());
    }

    static ExecutionView viewFromDurableSession(String executionId,
                                                String projectCode,
                                                RuntimeWorkflowInteractionSessionService.WaitingSessionSummary summary) {
        String status = switch (String.valueOf(summary.status()).toUpperCase(Locale.ROOT)) {
            case "WAITING_USER", "RESUMING" -> "WAITING_INPUT";
            case "COMPLETED" -> "COMPLETED";
            case "CANCELLED" -> "CANCELLED";
            default -> "FAILED";
        };
        boolean waiting = "WAITING_INPUT".equals(status);
        Map<String, Object> savedResponse = summary.result() != null
                && summary.result().get("response") instanceof Map<?, ?> map
                ? castMap(map) : Map.of();
        String answer = text(savedResponse.get("answer"));
        String code = text(savedResponse.get("code"));
        Object structuredOutput = savedResponse.get("metadata") instanceof Map<?, ?> md ? md.get("structuredOutput") : null;
        return new ExecutionView(
                executionId,
                summary.traceId(),
                projectCode,
                summary.workflowId(),
                null,
                summary.workflowVersionId(),
                status,
                "COMPLETED".equals(status) || waiting,
                waiting,
                code,
                answer,
                structuredOutput,
                summary.nodeId(),
                null,
                waiting ? summary.interactionId() : null,
                waiting ? summary.uiRequest() : null,
                "FAILED".equals(status) ? answer : null,
                null,
                Instant.now().toString());
    }

    static ExecutionView viewFromResumeResponse(String executionId,
                                                String projectCode,
                                                ExecutionView base,
                                                Map<String, Object> resumed) {
        boolean waiting = Boolean.TRUE.equals(resumed.get("waiting"));
        boolean success = Boolean.TRUE.equals(resumed.get("success"));
        String rawStatus = text(resumed.get("status"));
        String status;
        if (waiting || "WAITING_USER".equalsIgnoreCase(rawStatus)) {
            status = "WAITING_INPUT";
        } else if ("CANCELLED".equalsIgnoreCase(rawStatus)
                || "RUNTIME_GRAPH_CANCELLED".equals(text(resumed.get("code")))) {
            status = "CANCELLED";
        } else if (success && ("COMPLETED".equalsIgnoreCase(rawStatus) || rawStatus == null)) {
            status = "COMPLETED";
        } else {
            status = "FAILED";
        }
        Object metadata = resumed.get("metadata");
        Object structuredOutput = metadata instanceof Map<?, ?> md ? md.get("structuredOutput") : null;
        String nextInteractionId = waiting ? text(resumed.get("interactionId")) : null;
        return new ExecutionView(
                executionId,
                firstNonBlank(text(resumed.get("traceId")), base == null ? null : base.traceId()),
                projectCode,
                firstNonBlank(text(resumed.get("workflowId")), base == null ? null : base.workflowId()),
                base == null ? null : base.workflowCode(),
                resumed.get("workflowVersionId") instanceof Number n ? n.longValue()
                        : (base == null ? null : base.versionId()),
                status,
                success,
                waiting,
                text(resumed.get("code")),
                "FAILED".equals(status) ? null : text(resumed.get("answer")),
                structuredOutput,
                firstNonBlank(text(resumed.get("nodeId")), base == null ? null : base.nodeId()),
                text(resumed.get("nodeType")),
                nextInteractionId,
                waiting ? resumed.get("uiRequest") : null,
                "FAILED".equals(status) ? text(resumed.get("answer")) : null,
                base == null ? null : base.startedAt(),
                Instant.now().toString(),
                base == null ? null : base.idempotencyKey(),
                base == null ? null : base.businessKey(),
                base == null ? null : base.conversationId(),
                waiting && base != null ? base.conversationVariables() : null);
    }

    static WorkflowExecutionIdentity projectIdentity(Long projectId, String projectCode) {
        return WorkflowExecutionIdentity.fromProjectWorkflowApi(
                projectCode, projectId, projectCode, "project:" + projectCode);
    }

    static WorkflowExecutionIdentity externalApiIdentity(ResolvedTarget target) {
        String tenant = StringUtils.hasText(target.projectCode()) ? target.projectCode() : "__global__";
        return WorkflowExecutionIdentity.fromWorkflowExternalApi(
                tenant, target.projectId(), target.projectCode(), "wf-api:" + target.workflowId());
    }

    static ExecutionView runningView(String executionId,
                                     String traceId,
                                     ResolvedTarget target,
                                     String startedAt,
                                     String idempotencyKey,
                                     String businessKey) {
        return new ExecutionView(
                executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                target.versionId(), "RUNNING", true, false, "WORKFLOW_EXECUTION_RUNNING",
                null, null, null, null, null, null, null, startedAt, startedAt, idempotencyKey, businessKey);
    }

    static RuntimeWorkflowWebhookDispatcher.CallbackConfig validateAndBuildCallback(
            RuntimeWorkflowWebhookDispatcher webhookDispatcher,
            RunRequest request,
            WorkflowExecutionIdentity identity) {
        String callbackUrl = text(request.callbackUrl());
        String format = RuntimeWorkflowWebhookDispatcher.normalizeFormat(request.webhookFormat());
        if (callbackUrl == null) {
            return null;
        }
        boolean untrustedExternal = identity != null
                && identity.source() == WorkflowExecutionIdentity.Source.WORKFLOW_EXTERNAL_API;
        String callerProjectCode = untrustedExternal ? null : request.projectCode();
        webhookDispatcher.validateCallbackUrl(callbackUrl, callerProjectCode);
        return new RuntimeWorkflowWebhookDispatcher.CallbackConfig(
                callbackUrl, text(request.callbackSecret()), format, callerProjectCode, untrustedExternal);
    }

    static String requestFingerprint(ObjectMapper objectMapper, ResolvedTarget target, RunRequest request) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("workflowId", target.workflowId());
            payload.put("versionId", target.versionId());
            payload.put("message", text(request.message()));
            payload.put("inputs", request.inputs() == null ? Map.of() : request.inputs());
            // Omit absent optional fields so ordinary legacy keys remain reusable.
            if (StringUtils.hasText(request.businessKey())) payload.put("businessKey", text(request.businessKey()));
            if (StringUtils.hasText(request.conversationId())) payload.put("conversationId", text(request.conversationId()));
            if (request.interruptBefore() != null && !request.interruptBefore().isEmpty())
                payload.put("interruptBefore", request.interruptBefore());
            if (request.interruptAfter() != null && !request.interruptAfter().isEmpty())
                payload.put("interruptAfter", request.interruptAfter());
            if (StringUtils.hasText(request.callbackUrl())) {
                payload.put("callbackUrl", text(request.callbackUrl()));
                payload.put("webhookFormat", text(request.webhookFormat()));
                payload.put("callbackSecret", text(request.callbackSecret()));
            }
            if (resolveTimeoutMs(request.timeoutMs()) != DEFAULT_TIMEOUT_MS)
                payload.put("timeoutMs", resolveTimeoutMs(request.timeoutMs()));
            byte[] bytes = objectMapper.writer()
                    .with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .writeValueAsBytes(payload);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception ex) {
            throw new ExecutionException(400, "WORKFLOW_EXECUTION_INVALID", "Cannot fingerprint workflow inputs");
        }
    }

    static long resolveTimeoutMs(Long requested) {
        if (requested == null || requested <= 0) {
            return DEFAULT_TIMEOUT_MS;
        }
        return Math.min(requested, MAX_TIMEOUT_MS);
    }

    static void sendSse(ObjectMapper objectMapper, SseEmitter emitter, String eventName, Object data) {
        try {
            emitter.send(SseEmitter.event()
                    .name(eventName)
                    .data(objectMapper.writeValueAsString(data)));
        } catch (IOException ex) {
            throw new IllegalStateException("SSE send failed for event " + eventName, ex);
        }
    }

    static Integer ttlSeconds(Object uiRequest) {
        if (uiRequest instanceof Map<?, ?> map && map.get("ttlSeconds") instanceof Number n) {
            return n.intValue();
        }
        return 3600;
    }

    static String requireProjectCode(String projectCode) {
        if (!StringUtils.hasText(projectCode) || !projectCode.trim().matches("[a-z0-9][a-z0-9_-]{0,95}")) {
            throw new ExecutionException(400, "PROJECT_CODE_INVALID", "Invalid projectCode");
        }
        return projectCode.trim();
    }

    static String requireWorkflowId(String workflowId) {
        if (!StringUtils.hasText(workflowId) || !workflowId.trim().matches("[A-Za-z0-9._:-]{1,96}")) {
            throw new ExecutionException(400, "WORKFLOW_ID_INVALID", "Invalid workflowId");
        }
        return workflowId.trim();
    }

    static String requireExecutionId(String executionId) {
        if (!StringUtils.hasText(executionId) || !executionId.trim().matches("[A-Za-z0-9_-]{4,96}")) {
            throw new ExecutionException(400, "EXECUTION_ID_INVALID", "Invalid executionId");
        }
        return executionId.trim();
    }

    static String newExecutionId() {
        return "wfe_" + UUID.randomUUID().toString().replace("-", "");
    }

    static String newTraceId() {
        return "trace_" + UUID.randomUUID().toString().replace("-", "");
    }

    static String text(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    static String firstNonBlank(String first, String fallback) {
        return StringUtils.hasText(first) ? first : fallback;
    }

    static Map<String, Object> copyStringKeyMap(Map<?, ?> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            if (k != null) copy.put(String.valueOf(k), v);
        });
        return copy;
    }

    static Map<String, Object> castMap(Map<?, ?> raw) {
        return copyStringKeyMap(raw);
    }
}
