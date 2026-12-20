package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Platform-session-authenticated Console controller for Workflow execution step-level
 * checkpoint inspection, time-travel state patching/forking, crash recovery, OTLP spans,
 * and human execution feedback.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/runops/workflow-executions")
public class ConsoleWorkflowExecutionsController {

    private static final String PROJECT_CODE_PATTERN = "[a-z0-9][a-z0-9_-]{0,95}";
    private static final String EXECUTION_ID_PATTERN = "[A-Za-z0-9_-]{4,96}";

    private final InternalServiceAuthSigner signer;
    private final RuntimeProxyClient runtime;
    private final PlatformAuthAuditService audit;
    private final ObjectMapper json;

    @GetMapping("/{executionId}")
    public ResponseEntity<ApiResult<Object>> getExecution(HttpServletRequest request,
                                                          @PathVariable String executionId,
                                                          @RequestParam String projectCode) {
        String id = requireExecutionId(executionId);
        String proj = requireProjectCode(projectCode);
        PlatformAuthenticatedSession session = requireScoped(request, proj,
                PlatformPermissions.RUNOPS_READ, PlatformPermissions.WORKFLOW_READ);
        String path = "/internal/runtime/project-workflows/executions/" + id;
        return forwardGet(path, proj, session, headers -> runtime.getProjectWorkflowExecution(id, headers));
    }

    @GetMapping("/{executionId}/trace")
    public ResponseEntity<ApiResult<Object>> getExecutionTrace(HttpServletRequest request,
                                                               @PathVariable String executionId,
                                                               @RequestParam String projectCode) {
        String id = requireExecutionId(executionId);
        String proj = requireProjectCode(projectCode);
        PlatformAuthenticatedSession session = requireScoped(request, proj,
                PlatformPermissions.RUNOPS_READ, PlatformPermissions.WORKFLOW_READ);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/trace";
        return forwardGet(path, proj, session, headers -> runtime.getProjectWorkflowExecutionTrace(id, headers));
    }

    @GetMapping("/{executionId}/checkpoints")
    public ResponseEntity<ApiResult<Object>> listCheckpoints(HttpServletRequest request,
                                                             @PathVariable String executionId,
                                                             @RequestParam String projectCode) {
        String id = requireExecutionId(executionId);
        String proj = requireProjectCode(projectCode);
        PlatformAuthenticatedSession session = requireScoped(request, proj,
                PlatformPermissions.RUNOPS_READ, PlatformPermissions.WORKFLOW_READ);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/checkpoints";
        return forwardGet(path, proj, session, headers -> runtime.listProjectWorkflowCheckpoints(id, headers));
    }

    @GetMapping("/{executionId}/checkpoints/{checkpointId}")
    public ResponseEntity<ApiResult<Object>> getCheckpoint(HttpServletRequest request,
                                                           @PathVariable String executionId,
                                                           @PathVariable String checkpointId,
                                                           @RequestParam String projectCode) {
        String id = requireExecutionId(executionId);
        String cpId = requireExecutionId(checkpointId);
        String proj = requireProjectCode(projectCode);
        PlatformAuthenticatedSession session = requireScoped(request, proj,
                PlatformPermissions.RUNOPS_READ, PlatformPermissions.WORKFLOW_READ);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/checkpoints/" + cpId;
        return forwardGet(path, proj, session, headers -> runtime.getProjectWorkflowCheckpoint(id, cpId, headers));
    }

    @PostMapping(value = "/{executionId}/state", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<Object>> updateState(HttpServletRequest request,
                                                         @PathVariable String executionId,
                                                         @RequestBody ConsoleUpdateStateRequest body) throws IOException {
        String id = requireExecutionId(executionId);
        if (body == null) {
            throw invalid("request body is required");
        }
        String proj = requireProjectCode(body.projectCode());
        PlatformAuthenticatedSession session = requireScoped(request, proj,
                PlatformPermissions.RUNOPS_OPERATE, PlatformPermissions.WORKFLOW_WRITE, PlatformPermissions.WORKFLOW_DEBUG);
        String actor = consoleActor(session);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectCode", proj);
        runtimeBody.put("actorId", actor);
        putOptionalText(runtimeBody, "checkpointId", body.checkpointId(), 96);
        putOptionalText(runtimeBody, "asNode", body.asNode(), 128);
        putOptionalText(runtimeBody, "resumeNodeId", body.resumeNodeId(), 128);
        if (body.values() != null) runtimeBody.put("values", body.values());
        if (body.conversationVariables() != null) runtimeBody.put("conversationVariables", body.conversationVariables());
        if (body.nodeOutputs() != null) runtimeBody.put("nodeOutputs", body.nodeOutputs());
        if (body.forkAndRun() != null) runtimeBody.put("forkAndRun", body.forkAndRun());
        if (body.allowSideEffectReplay() != null) runtimeBody.put("allowSideEffectReplay", body.allowSideEffectReplay());
        putOptionalList(runtimeBody, "interruptBefore", body.interruptBefore());
        putOptionalList(runtimeBody, "interruptAfter", body.interruptAfter());
        audit.record(session, "CONSOLE_WORKFLOW_STATE_UPDATED", "WORKFLOW_EXECUTION", proj + ":" + id, Map.of(
                "forkAndRun", Boolean.TRUE.equals(body.forkAndRun()),
                "checkpointId", body.checkpointId() == null ? "" : body.checkpointId()));
        String path = "/internal/runtime/project-workflows/executions/" + id + "/state";
        return forwardPost(path, proj, session, runtimeBody,
                (headers, exactBody) -> runtime.updateProjectWorkflowExecutionState(id, headers, exactBody));
    }

    @PostMapping(value = "/{executionId}/recover", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<Object>> recover(HttpServletRequest request,
                                                     @PathVariable String executionId,
                                                     @RequestBody ConsoleRecoverRequest body) throws IOException {
        String id = requireExecutionId(executionId);
        if (body == null) {
            throw invalid("request body is required");
        }
        String proj = requireProjectCode(body.projectCode());
        PlatformAuthenticatedSession session = requireScoped(request, proj,
                PlatformPermissions.RUNOPS_OPERATE, PlatformPermissions.WORKFLOW_WRITE, PlatformPermissions.WORKFLOW_DEBUG);
        String actor = consoleActor(session);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectCode", proj);
        runtimeBody.put("actorId", actor);
        putOptionalText(runtimeBody, "checkpointId", body.checkpointId(), 96);
        if (body.allowSideEffectReplay() != null) runtimeBody.put("allowSideEffectReplay", body.allowSideEffectReplay());
        putOptionalList(runtimeBody, "interruptBefore", body.interruptBefore());
        putOptionalList(runtimeBody, "interruptAfter", body.interruptAfter());
        audit.record(session, "CONSOLE_WORKFLOW_RECOVERED", "WORKFLOW_EXECUTION", proj + ":" + id, Map.of(
                "checkpointId", body.checkpointId() == null ? "" : body.checkpointId()));
        String path = "/internal/runtime/project-workflows/executions/" + id + "/recover";
        return forwardPost(path, proj, session, runtimeBody,
                (headers, exactBody) -> runtime.recoverProjectWorkflowExecution(id, headers, exactBody));
    }

    @GetMapping("/{executionId}/feedback")
    public ResponseEntity<ApiResult<Object>> listFeedback(HttpServletRequest request,
                                                          @PathVariable String executionId,
                                                          @RequestParam String projectCode) {
        String id = requireExecutionId(executionId);
        String proj = requireProjectCode(projectCode);
        PlatformAuthenticatedSession session = requireScoped(request, proj,
                PlatformPermissions.RUNOPS_READ, PlatformPermissions.WORKFLOW_READ);
        String path = "/internal/runtime/project-workflows/executions/" + id + "/feedback";
        return forwardGet(path, proj, session, headers -> runtime.listProjectWorkflowFeedback(id, headers));
    }

    @PostMapping(value = "/{executionId}/feedback", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<Object>> submitFeedback(HttpServletRequest request,
                                                            @PathVariable String executionId,
                                                            @RequestBody ConsoleFeedbackRequest body) throws IOException {
        String id = requireExecutionId(executionId);
        if (body == null || !StringUtils.hasText(body.key())) {
            throw invalid("feedback key is required");
        }
        String proj = requireProjectCode(body.projectCode());
        PlatformAuthenticatedSession session = requireScoped(request, proj,
                PlatformPermissions.RUNOPS_OPERATE, PlatformPermissions.WORKFLOW_WRITE,
                PlatformPermissions.RUNOPS_READ, PlatformPermissions.WORKFLOW_READ);
        String actor = consoleActor(session);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectCode", proj);
        putOptionalText(runtimeBody, "key", body.key(), 64);
        if (body.score() != null) {
            if (!Double.isFinite(body.score())) {
                throw invalid("score must be a finite number");
            }
            runtimeBody.put("score", body.score());
        }
        putOptionalText(runtimeBody, "value", body.value(), 256);
        putOptionalText(runtimeBody, "comment", body.comment(), 2_000);
        if (body.correction() != null) runtimeBody.put("correction", body.correction());
        runtimeBody.put("source", "HUMAN_REVIEW");
        runtimeBody.put("actorId", actor);
        audit.record(session, "CONSOLE_WORKFLOW_FEEDBACK_RECORDED", "WORKFLOW_EXECUTION", proj + ":" + id, Map.of(
                "key", body.key().trim()));
        String path = "/internal/runtime/project-workflows/executions/" + id + "/feedback";
        return forwardPost(path, proj, session, runtimeBody,
                (headers, exactBody) -> runtime.submitProjectWorkflowFeedback(id, headers, exactBody));
    }

    @FunctionalInterface
    private interface RuntimeGetCall {
        ResponseEntity<Object> execute(Map<String, String> headers);
    }

    @FunctionalInterface
    private interface RuntimePostCall {
        ResponseEntity<Object> execute(Map<String, String> headers, byte[] exactBody);
    }

    private ResponseEntity<ApiResult<Object>> forwardGet(String path,
                                                         String projectCode,
                                                         PlatformAuthenticatedSession session,
                                                         RuntimeGetCall call) {
        Map<String, String> headers = signConsoleRuntime("GET", path, projectCode, session, new byte[0]);
        try {
            ResponseEntity<Object> upstream = call.execute(headers);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    private ResponseEntity<ApiResult<Object>> forwardPost(String path,
                                                          String projectCode,
                                                          PlatformAuthenticatedSession session,
                                                          Map<String, Object> payload,
                                                          RuntimePostCall call) throws IOException {
        byte[] exactBody = json.writeValueAsBytes(payload);
        Map<String, String> headers = signConsoleRuntime("POST", path, projectCode, session, exactBody);
        try {
            ResponseEntity<Object> upstream = call.execute(headers, exactBody);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    private Map<String, String> signConsoleRuntime(String method,
                                                   String path,
                                                   String projectCode,
                                                   PlatformAuthenticatedSession session,
                                                   byte[] exactBody) {
        return signer.sign(method, path,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                projectCode,
                consoleActor(session),
                exactBody);
    }

    private ResponseEntity<ApiResult<Object>> mapRuntimeFailure(FeignException ex) {
        int status = ex.status() > 0 ? ex.status() : 502;
        String message = "Workflow execution governance operation failed";
        try {
            JsonNode err = json.readTree(ex.contentUTF8());
            if (err != null && err.hasNonNull("message")) {
                message = err.get("message").asText();
            } else if (err != null && err.hasNonNull("code")) {
                message = err.get("code").asText();
            }
        } catch (Exception ignored) {
            // Keep safe diagnostic message.
        }
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.fail(status, message));
    }

    private static PlatformAuthenticatedSession requireScoped(HttpServletRequest request,
                                                              String projectCode,
                                                              String... permissions) {
        Object candidate = request == null ? null
                : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        if (!(candidate instanceof PlatformAuthenticatedSession session)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "live ReachAI platform login is required");
        }
        if (session.permissions() != null && session.permissions().contains(PlatformPermissions.ALL)) {
            return session;
        }
        boolean granted = Arrays.stream(permissions)
                .anyMatch(perm -> session.hasResourcePermission(perm, "PROJECT", null, projectCode));
        if (!granted) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "project permission is required for " + projectCode + ": " + String.join(" or ", permissions));
        }
        return session;
    }

    private static String consoleActor(PlatformAuthenticatedSession session) {
        if (session == null || session.user() == null) {
            return "platform:unknown";
        }
        PlatformPrincipal user = session.user();
        String username = StringUtils.hasText(user.getUsername()) ? user.getUsername().trim() : "unknown";
        return "platform:" + user.getId() + ":" + username;
    }

    private static String requireProjectCode(String raw) {
        if (raw == null || !raw.trim().matches(PROJECT_CODE_PATTERN)) {
            throw invalid("Valid projectCode is required");
        }
        return raw.trim();
    }

    private static String requireExecutionId(String raw) {
        if (raw == null || !raw.trim().matches(EXECUTION_ID_PATTERN)) {
            throw invalid("Valid executionId is required");
        }
        return raw.trim();
    }

    private static void putOptionalText(Map<String, Object> target, String key, String raw, int maxLen) {
        if (!StringUtils.hasText(raw)) return;
        String trimmed = raw.trim();
        if (trimmed.length() > maxLen) {
            throw invalid("Field exceeds max length: " + key);
        }
        target.put(key, trimmed);
    }

    private static void putOptionalList(Map<String, Object> target, String key, List<String> raw) {
        if (raw == null || raw.isEmpty()) return;
        if (raw.size() > 64) {
            throw invalid(key + " accepts at most 64 node ids");
        }
        List<String> cleaned = new ArrayList<>();
        for (String item : raw) {
            if (StringUtils.hasText(item)) {
                String trimmed = item.trim();
                if (trimmed.length() > 128) {
                    throw invalid("Invalid node id in " + key);
                }
                cleaned.add(trimmed);
            }
        }
        if (!cleaned.isEmpty()) {
            target.put(key, cleaned);
        }
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    public record ConsoleUpdateStateRequest(
            String projectCode,
            String checkpointId,
            Map<String, Object> values,
            Map<String, Object> conversationVariables,
            Map<String, Object> nodeOutputs,
            String asNode,
            String resumeNodeId,
            Boolean forkAndRun,
            Boolean allowSideEffectReplay,
            List<String> interruptBefore,
            List<String> interruptAfter) {
    }

    public record ConsoleRecoverRequest(
            String projectCode,
            String checkpointId,
            Boolean allowSideEffectReplay,
            List<String> interruptBefore,
            List<String> interruptAfter) {
    }

    public record ConsoleFeedbackRequest(
            String projectCode,
            String key,
            Double score,
            String value,
            String comment,
            Map<String, Object> correction) {
    }
}
