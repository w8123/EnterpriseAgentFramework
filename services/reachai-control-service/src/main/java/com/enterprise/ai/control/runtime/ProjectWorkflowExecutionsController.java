package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.internalauth.ProjectRequestAuthHeaders;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Signed public Control boundary for business code to execute, stream, inspect, signal/resume,
 * and cancel published Workflows owned by the verified project.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/project-workflows/{projectCode}")
public class ProjectWorkflowExecutionsController {

    private static final int MAX_BODY_BYTES = 262_144;
    private static final String PROJECT_CODE_PATTERN = "[a-z0-9][a-z0-9_-]{0,95}";
    private static final String EXECUTION_ID_PATTERN = "[A-Za-z0-9_-]{4,96}";

    private static final Set<String> RUN_ALLOWED_FIELDS = Set.of(
            "workflowCode", "workflowId", "versionId", "message", "inputs", "timeoutMs", "actorId",
            "idempotencyKey", "businessKey", "callbackUrl", "callbackSecret", "webhookFormat", "conversationId",
            "interruptBefore", "interruptAfter");
    private static final Set<String> QUERY_ALLOWED_FIELDS = Set.of("businessKey", "limit");
    private static final Set<String> SIGNAL_ALLOWED_FIELDS = Set.of(
            "action", "values", "message", "idempotencyKey", "actorId");
    private static final Set<String> STATE_UPDATE_ALLOWED_FIELDS = Set.of(
            "checkpointId", "values", "conversationVariables", "nodeOutputs", "asNode",
            "resumeNodeId", "forkAndRun", "allowSideEffectReplay", "interruptBefore", "interruptAfter", "actorId");
    private static final Set<String> RECOVER_ALLOWED_FIELDS = Set.of(
            "checkpointId", "allowSideEffectReplay", "interruptBefore", "interruptAfter", "actorId");
    private static final Set<String> FEEDBACK_ALLOWED_FIELDS = Set.of(
            "key", "score", "value", "comment", "correction", "source", "actorId");
    private static final Set<String> SPANS_ALLOWED_FIELDS = Set.of("spans");

    private final CapabilityProjectRequestVerificationGateway credentials;
    private final InternalServiceAuthSigner signer;
    private final RuntimeProxyClient runtime;
    private final RuntimeAgentStreamProxy streamProxy;
    private final PlatformAuthAuditService audit;
    private final ObjectMapper json;

    @PostMapping(value = "/run", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<Object>> run(HttpServletRequest request,
                                                 @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request);
        var identity = verify(request, "POST", projectCode, body);
        Map<String, Object> runtimeBody = buildRunPayload(identity, parseAllowedObject(body, RUN_ALLOWED_FIELDS));
        recordAudit(identity, "RUN", String.valueOf(runtimeBody.getOrDefault("workflowCode", runtimeBody.getOrDefault("workflowId", ""))));
        return forwardJson("/internal/runtime/project-workflows/run", "POST", identity, runtimeBody,
                (headers, exactBody) -> runtime.runProjectWorkflow(headers, exactBody));
    }

    @PostMapping(value = "/stream", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> stream(HttpServletRequest request,
                                                        @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request);
        var identity = verify(request, "POST", projectCode, body);
        Map<String, Object> runtimeBody = buildRunPayload(identity, parseAllowedObject(body, RUN_ALLOWED_FIELDS));
        recordAudit(identity, "STREAM", String.valueOf(runtimeBody.getOrDefault("workflowCode", runtimeBody.getOrDefault("workflowId", ""))));
        byte[] exactBody = json.writeValueAsBytes(runtimeBody);
        Map<String, String> signedHeaders = signRuntime("POST", RuntimeAgentStreamProxy.PROJECT_WORKFLOW_STREAM, identity, exactBody);
        StreamingResponseBody stream = outputStream ->
                streamProxy.streamSignedProjectWorkflow(exactBody, signedHeaders, outputStream);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(stream);
    }

    @PostMapping(value = "/start", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<Object>> start(HttpServletRequest request,
                                                   @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request);
        var identity = verify(request, "POST", projectCode, body);
        Map<String, Object> runtimeBody = buildRunPayload(identity, parseAllowedObject(body, RUN_ALLOWED_FIELDS));
        recordAudit(identity, "START", String.valueOf(runtimeBody.getOrDefault("workflowCode", runtimeBody.getOrDefault("workflowId", ""))));
        return forwardJson("/internal/runtime/project-workflows/start", "POST", identity, runtimeBody,
                (headers, exactBody) -> runtime.startProjectWorkflow(headers, exactBody));
    }

    @GetMapping("/executions/{executionId}")
    public ResponseEntity<ApiResult<Object>> getExecution(HttpServletRequest request,
                                                          @PathVariable String projectCode,
                                                          @PathVariable String executionId) {
        String id = validateExecutionId(executionId);
        var identity = verify(request, "GET", projectCode, new byte[0]);
        String path = "/internal/runtime/project-workflows/executions/" + id;
        Map<String, String> headers = signRuntime("GET", path, identity, new byte[0]);
        try {
            ResponseEntity<Object> upstream = runtime.getProjectWorkflowExecution(id, headers);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    @GetMapping("/executions/{executionId}/trace")
    public ResponseEntity<ApiResult<Object>> getExecutionTrace(HttpServletRequest request,
                                                               @PathVariable String projectCode,
                                                               @PathVariable String executionId) {
        String id = validateExecutionId(executionId);
        var identity = verify(request, "GET", projectCode, new byte[0]);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/trace";
        Map<String, String> headers = signRuntime("GET", path, identity, new byte[0]);
        try {
            ResponseEntity<Object> upstream = runtime.getProjectWorkflowExecutionTrace(id, headers);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    @PostMapping(value = "/executions/query", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<Object>> queryExecutions(HttpServletRequest request,
                                                             @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request);
        var identity = verify(request, "POST", projectCode, body);
        JsonNode input = parseAllowedObject(body, QUERY_ALLOWED_FIELDS);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectCode", identity.projectCode());
        copyOptionalText(input, "businessKey", runtimeBody, 128);
        if (!runtimeBody.containsKey("businessKey")) {
            throw invalid("businessKey is required");
        }
        if (input.has("limit") && !input.get("limit").isNull()) {
            if (!input.get("limit").isIntegralNumber() || input.get("limit").intValue() <= 0 || input.get("limit").intValue() > 100) {
                throw invalid("limit must be between 1 and 100");
            }
            runtimeBody.put("limit", input.get("limit").intValue());
        }
        return forwardJson("/internal/runtime/project-workflows/executions/query", "POST", identity, runtimeBody,
                (headers, exactBody) -> runtime.queryProjectWorkflowExecutions(headers, exactBody));
    }

    @PostMapping(value = "/executions/{executionId}/signal", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<Object>> signal(HttpServletRequest request,
                                                    @PathVariable String projectCode,
                                                    @PathVariable String executionId) throws IOException {
        String id = validateExecutionId(executionId);
        byte[] body = readBody(request);
        var identity = verify(request, "POST", projectCode, body);
        JsonNode input = parseAllowedObject(body, SIGNAL_ALLOWED_FIELDS);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectId", identity.projectId());
        runtimeBody.put("projectCode", identity.projectCode());
        copyOptionalText(input, "action", runtimeBody, 64);
        copyOptionalText(input, "message", runtimeBody, 4_000);
        copyOptionalText(input, "idempotencyKey", runtimeBody, 128);
        copyOptionalText(input, "actorId", runtimeBody, 128);
        if (input.has("values") && !input.get("values").isNull()) {
            if (!input.get("values").isObject()) {
                throw invalid("values must be a JSON object");
            }
            runtimeBody.put("values", json.convertValue(input.get("values"), Map.class));
        }
        recordAudit(identity, "SIGNAL", id);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/signal";
        return forwardJson(path, "POST", identity, runtimeBody,
                (headers, exactBody) -> runtime.signalProjectWorkflowExecution(id, headers, exactBody));
    }

    @PostMapping("/executions/{executionId}/cancel")
    public ResponseEntity<ApiResult<Object>> cancel(HttpServletRequest request,
                                                    @PathVariable String projectCode,
                                                    @PathVariable String executionId) throws IOException {
        String id = validateExecutionId(executionId);
        byte[] body = readBody(request);
        var identity = verify(request, "POST", projectCode, body);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectId", identity.projectId());
        runtimeBody.put("projectCode", identity.projectCode());
        recordAudit(identity, "CANCEL", id);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/cancel";
        return forwardJson(path, "POST", identity, runtimeBody,
                (headers, exactBody) -> runtime.cancelProjectWorkflowExecution(id, headers, exactBody));
    }

    @GetMapping("/executions/{executionId}/checkpoints")
    public ResponseEntity<ApiResult<Object>> listCheckpoints(HttpServletRequest request,
                                                             @PathVariable String projectCode,
                                                             @PathVariable String executionId) {
        String id = validateExecutionId(executionId);
        var identity = verify(request, "GET", projectCode, new byte[0]);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/checkpoints";
        Map<String, String> headers = signRuntime("GET", path, identity, new byte[0]);
        try {
            ResponseEntity<Object> upstream = runtime.listProjectWorkflowCheckpoints(id, headers);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    @GetMapping("/executions/{executionId}/checkpoints/{checkpointId}")
    public ResponseEntity<ApiResult<Object>> getCheckpoint(HttpServletRequest request,
                                                           @PathVariable String projectCode,
                                                           @PathVariable String executionId,
                                                           @PathVariable String checkpointId) {
        String id = validateExecutionId(executionId);
        String cpId = validateExecutionId(checkpointId);
        var identity = verify(request, "GET", projectCode, new byte[0]);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/checkpoints/" + cpId;
        Map<String, String> headers = signRuntime("GET", path, identity, new byte[0]);
        try {
            ResponseEntity<Object> upstream = runtime.getProjectWorkflowCheckpoint(id, cpId, headers);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    @PostMapping(value = "/executions/{executionId}/state", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<Object>> updateState(HttpServletRequest request,
                                                         @PathVariable String projectCode,
                                                         @PathVariable String executionId) throws IOException {
        String id = validateExecutionId(executionId);
        byte[] body = readBody(request);
        var identity = verify(request, "POST", projectCode, body);
        JsonNode input = parseAllowedObject(body, STATE_UPDATE_ALLOWED_FIELDS);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectId", identity.projectId());
        runtimeBody.put("projectCode", identity.projectCode());
        copyOptionalText(input, "checkpointId", runtimeBody, 96);
        copyOptionalText(input, "asNode", runtimeBody, 128);
        copyOptionalText(input, "resumeNodeId", runtimeBody, 128);
        copyOptionalText(input, "actorId", runtimeBody, 128);
        copyOptionalObject(input, "values", runtimeBody);
        copyOptionalObject(input, "conversationVariables", runtimeBody);
        copyOptionalObject(input, "nodeOutputs", runtimeBody);
        copyOptionalBoolean(input, "forkAndRun", runtimeBody);
        copyOptionalBoolean(input, "allowSideEffectReplay", runtimeBody);
        copyOptionalStringList(input, "interruptBefore", runtimeBody);
        copyOptionalStringList(input, "interruptAfter", runtimeBody);
        recordAudit(identity, "UPDATE_STATE", id);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/state";
        return forwardJson(path, "POST", identity, runtimeBody,
                (headers, exactBody) -> runtime.updateProjectWorkflowExecutionState(id, headers, exactBody));
    }

    @PostMapping(value = "/executions/{executionId}/recover", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<Object>> recover(HttpServletRequest request,
                                                     @PathVariable String projectCode,
                                                     @PathVariable String executionId) throws IOException {
        String id = validateExecutionId(executionId);
        byte[] body = readBody(request);
        var identity = verify(request, "POST", projectCode, body);
        JsonNode input = body.length == 0 ? json.createObjectNode() : parseAllowedObject(body, RECOVER_ALLOWED_FIELDS);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectId", identity.projectId());
        runtimeBody.put("projectCode", identity.projectCode());
        copyOptionalText(input, "checkpointId", runtimeBody, 96);
        copyOptionalText(input, "actorId", runtimeBody, 128);
        copyOptionalBoolean(input, "allowSideEffectReplay", runtimeBody);
        copyOptionalStringList(input, "interruptBefore", runtimeBody);
        copyOptionalStringList(input, "interruptAfter", runtimeBody);
        recordAudit(identity, "RECOVER", id);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/recover";
        return forwardJson(path, "POST", identity, runtimeBody,
                (headers, exactBody) -> runtime.recoverProjectWorkflowExecution(id, headers, exactBody));
    }

    @PostMapping(value = "/executions/{executionId}/feedback", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<Object>> submitFeedback(HttpServletRequest request,
                                                            @PathVariable String projectCode,
                                                            @PathVariable String executionId) throws IOException {
        String id = validateExecutionId(executionId);
        byte[] body = readBody(request);
        var identity = verify(request, "POST", projectCode, body);
        JsonNode input = parseAllowedObject(body, FEEDBACK_ALLOWED_FIELDS);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectId", identity.projectId());
        runtimeBody.put("projectCode", identity.projectCode());
        copyOptionalText(input, "key", runtimeBody, 64);
        if (!runtimeBody.containsKey("key")) {
            throw invalid("key is required");
        }
        if (input.has("score") && !input.get("score").isNull()) {
            if (!input.get("score").isNumber()) {
                throw invalid("score must be a number");
            }
            runtimeBody.put("score", input.get("score").doubleValue());
        }
        copyOptionalText(input, "value", runtimeBody, 256);
        copyOptionalText(input, "comment", runtimeBody, 2_000);
        copyOptionalText(input, "source", runtimeBody, 32);
        copyOptionalText(input, "actorId", runtimeBody, 128);
        copyOptionalObject(input, "correction", runtimeBody);
        recordAudit(identity, "FEEDBACK", id);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/feedback";
        return forwardJson(path, "POST", identity, runtimeBody,
                (headers, exactBody) -> runtime.submitProjectWorkflowFeedback(id, headers, exactBody));
    }

    @GetMapping("/executions/{executionId}/feedback")
    public ResponseEntity<ApiResult<Object>> listFeedback(HttpServletRequest request,
                                                          @PathVariable String projectCode,
                                                          @PathVariable String executionId) {
        String id = validateExecutionId(executionId);
        var identity = verify(request, "GET", projectCode, new byte[0]);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/feedback";
        Map<String, String> headers = signRuntime("GET", path, identity, new byte[0]);
        try {
            ResponseEntity<Object> upstream = runtime.listProjectWorkflowFeedback(id, headers);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    @PostMapping(value = "/executions/{executionId}/spans", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<Object>> appendClientSpans(HttpServletRequest request,
                                                               @PathVariable String projectCode,
                                                               @PathVariable String executionId) throws IOException {
        String id = validateExecutionId(executionId);
        byte[] body = readBody(request);
        var identity = verify(request, "POST", projectCode, body);
        JsonNode input = parseAllowedObject(body, SPANS_ALLOWED_FIELDS);
        JsonNode spansNode = input.get("spans");
        if (spansNode == null || !spansNode.isArray() || spansNode.isEmpty() || spansNode.size() > 64) {
            throw invalid("spans must be a non-empty JSON array with at most 64 items");
        }
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectId", identity.projectId());
        runtimeBody.put("projectCode", identity.projectCode());
        runtimeBody.put("spans", json.convertValue(spansNode, java.util.List.class));
        String path = "/internal/runtime/project-workflows/executions/" + id + "/spans";
        return forwardJson(path, "POST", identity, runtimeBody,
                (headers, exactBody) -> runtime.appendProjectWorkflowClientSpans(id, headers, exactBody));
    }

    private Map<String, Object> buildRunPayload(CapabilityProjectRequestVerificationGateway.VerifiedProject identity,
                                                JsonNode input) {
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectId", identity.projectId());
        runtimeBody.put("projectCode", identity.projectCode());
        copyOptionalText(input, "workflowCode", runtimeBody, 128);
        copyOptionalText(input, "workflowId", runtimeBody, 128);
        if (!runtimeBody.containsKey("workflowCode") && !runtimeBody.containsKey("workflowId")) {
            throw invalid("workflowCode or workflowId is required");
        }
        if (input.has("versionId") && !input.get("versionId").isNull()) {
            if (!input.get("versionId").isIntegralNumber() || input.get("versionId").longValue() <= 0) {
                throw invalid("versionId must be a positive integer");
            }
            runtimeBody.put("versionId", input.get("versionId").longValue());
        }
        copyOptionalText(input, "message", runtimeBody, 32_000);
        copyOptionalText(input, "actorId", runtimeBody, 128);
        copyOptionalText(input, "idempotencyKey", runtimeBody, 128);
        copyOptionalText(input, "businessKey", runtimeBody, 128);
        copyOptionalText(input, "callbackUrl", runtimeBody, 2_048);
        copyOptionalText(input, "callbackSecret", runtimeBody, 256);
        copyOptionalText(input, "webhookFormat", runtimeBody, 32);
        copyOptionalText(input, "conversationId", runtimeBody, 128);
        if (input.has("timeoutMs") && !input.get("timeoutMs").isNull()) {
            if (!input.get("timeoutMs").isIntegralNumber() || input.get("timeoutMs").longValue() <= 0) {
                throw invalid("timeoutMs must be positive");
            }
            runtimeBody.put("timeoutMs", input.get("timeoutMs").longValue());
        }
        if (input.has("inputs") && !input.get("inputs").isNull()) {
            if (!input.get("inputs").isObject()) {
                throw invalid("inputs must be a JSON object");
            }
            runtimeBody.put("inputs", json.convertValue(input.get("inputs"), Map.class));
        }
        copyOptionalStringList(input, "interruptBefore", runtimeBody);
        copyOptionalStringList(input, "interruptAfter", runtimeBody);
        return runtimeBody;
    }

    private void copyOptionalObject(JsonNode input, String field, Map<String, Object> target) {
        if (!input.has(field) || input.get(field).isNull()) {
            return;
        }
        if (!input.get(field).isObject()) {
            throw invalid(field + " must be a JSON object");
        }
        target.put(field, json.convertValue(input.get(field), Map.class));
    }

    private static void copyOptionalBoolean(JsonNode input, String field, Map<String, Object> target) {
        if (!input.has(field) || input.get(field).isNull()) {
            return;
        }
        if (!input.get(field).isBoolean()) {
            throw invalid(field + " must be a boolean");
        }
        target.put(field, input.get(field).booleanValue());
    }

    private static void copyOptionalStringList(JsonNode input, String field, Map<String, Object> target) {
        if (!input.has(field) || input.get(field).isNull()) {
            return;
        }
        JsonNode arr = input.get(field);
        if (!arr.isArray() || arr.size() > 64) {
            throw invalid(field + " must be a JSON array with at most 64 items");
        }
        java.util.List<String> items = new java.util.ArrayList<>(arr.size());
        for (JsonNode item : arr) {
            if (item == null || !item.isTextual() || item.textValue().trim().isEmpty()
                    || item.textValue().length() > 128) {
                throw invalid("Invalid node id in " + field);
            }
            items.add(item.textValue().trim());
        }
        if (!items.isEmpty()) {
            target.put(field, items);
        }
    }

    @FunctionalInterface
    private interface RuntimeCall {
        ResponseEntity<Object> execute(Map<String, String> headers, byte[] exactBody);
    }

    private ResponseEntity<ApiResult<Object>> forwardJson(String path,
                                                          String method,
                                                          CapabilityProjectRequestVerificationGateway.VerifiedProject identity,
                                                          Map<String, Object> payload,
                                                          RuntimeCall call) throws IOException {
        byte[] exactBody = json.writeValueAsBytes(payload);
        Map<String, String> headers = signRuntime(method, path, identity, exactBody);
        try {
            ResponseEntity<Object> upstream = call.execute(headers, exactBody);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    private ResponseEntity<ApiResult<Object>> mapRuntimeFailure(FeignException ex) {
        int status = ex.status() > 0 ? ex.status() : 502;
        String message = "Workflow execution failed";
        try {
            JsonNode err = json.readTree(ex.contentUTF8());
            if (err != null && err.hasNonNull("message")) {
                message = err.get("message").asText();
            } else if (err != null && err.hasNonNull("code")) {
                message = err.get("code").asText();
            }
        } catch (Exception ignored) {
            // Keep safe message.
        }
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.fail(status, message));
    }

    private Map<String, String> signRuntime(String method,
                                            String path,
                                            CapabilityProjectRequestVerificationGateway.VerifiedProject identity,
                                            byte[] exactBody) {
        return signer.sign(method, path,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL,
                identity.projectCode(),
                "project:" + identity.projectCode(),
                exactBody);
    }

    private CapabilityProjectRequestVerificationGateway.VerifiedProject verify(HttpServletRequest request,
                                                                               String method,
                                                                               String projectCode,
                                                                               byte[] body) {
        String digest = InternalServiceHmac.bodySha256Hex(body);
        if (request.getQueryString() != null
                || projectCode == null
                || !projectCode.matches(PROJECT_CODE_PATTERN)
                || !InternalServiceHmac.digestEqualsConstantTime(digest,
                        request.getHeader(ProjectRequestAuthHeaders.BODY_SHA256))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "project signature is invalid");
        }
        return credentials.verify(new CapabilityProjectRequestVerificationGateway.ProjectRequest(
                projectCode,
                request.getHeader(ProjectRequestAuthHeaders.APP_KEY),
                method,
                request.getRequestURI(),
                request.getHeader(ProjectRequestAuthHeaders.TIMESTAMP),
                request.getHeader(ProjectRequestAuthHeaders.NONCE),
                digest,
                request.getHeader(ProjectRequestAuthHeaders.SIGNATURE)));
    }

    private static byte[] readBody(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        }
        return body;
    }

    private JsonNode parseAllowedObject(byte[] body, Set<String> allowedFields) {
        try {
            JsonNode node = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
            if (node == null || !node.isObject()) {
                throw invalid("JSON object body is required");
            }
            var names = node.fieldNames();
            while (names.hasNext()) {
                if (!allowedFields.contains(names.next())) {
                    throw invalid("Unsupported field in workflow execution request");
                }
            }
            return node;
        } catch (IOException malformed) {
            throw invalid("Malformed JSON request body");
        }
    }

    private static void copyOptionalText(JsonNode input, String field, Map<String, Object> target, int maxLength) {
        if (!input.has(field) || input.get(field).isNull()) {
            return;
        }
        JsonNode node = input.get(field);
        if (!node.isTextual() || node.textValue().length() > maxLength) {
            throw invalid("Invalid field: " + field);
        }
        String text = node.textValue().trim();
        if (!text.isEmpty()) {
            target.put(field, text);
        }
    }

    private static String validateExecutionId(String executionId) {
        if (executionId == null || !executionId.matches(EXECUTION_ID_PATTERN)) {
            throw invalid("Invalid executionId");
        }
        return executionId;
    }

    private void recordAudit(CapabilityProjectRequestVerificationGateway.VerifiedProject identity,
                             String action,
                             String target) {
        audit.record(null, "PROJECT_WORKFLOW_EXECUTION_REQUESTED", action, target, Map.of(
                "projectCode", identity.projectCode(),
                "projectId", identity.projectId(),
                "credentialId", identity.credentialId()));
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
