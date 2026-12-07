package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.ControlAiCodingAccessGuard;
import com.enterprise.ai.control.agentskill.AgentSkillBindingSnapshotAssembler;
import com.enterprise.ai.control.a2a.application.remoteagent.A2aRemoteBindingSnapshotAssembler;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver;
import com.enterprise.ai.control.identity.PlatformBearerAuthService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@RestController
public class ControlRuntimePublicController {

    /** Runtime-reserved body key for a Control-checked debug config (see RuntimeAgentExecutionService). */
    static final String DEBUG_CONFIG_VERSION_KEY = "__debugConfigVersionId";

    private final RuntimeProxyClient runtimeProxyClient;
    private final ControlAiCodingAccessGuard aiCodingAccessGuard;
    private final RuntimeAgentStreamProxy runtimeAgentStreamProxy;
    private final RuntimeTrustedAgentExecutionGateway trustedExecutionGateway;
    private final PlatformBearerAuthService bearerAuthService;
    private final PersonalMemoryIdentityResolver personalMemoryIdentityResolver;
    private final RuntimeAgentBindingGuard agentBindingGuard;
    private RuntimeManagementAccess runtimeManagementAccess;
    private RuntimeWorkflowReleaseGateway workflowReleaseGateway;
    private RuntimeDebugSessionGateway debugSessionGateway;
    private RuntimeTrustedRunOpsReplayGateway runOpsReplayGateway;
    private RuntimeAgentDraftGateway agentDraftGateway;

    private RuntimePageAssistantAttachmentGateway pageAssistantAttachmentGateway;
    private ControlPageAssistantSmokeGateway pageAssistantSmokeGateway;

    private com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService employeeProtocol;
    private WorkflowExternalApiAccessService workflowExternalApiAccessService;

    @Autowired(required = false)
    void setWorkflowExternalApiAccessService(WorkflowExternalApiAccessService service) {
        this.workflowExternalApiAccessService = service;
    }

    @Autowired(required = false)
    void setEmployeeProtocol(com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService service) {
        this.employeeProtocol = service;
    }

    @Autowired
    void setPageAssistantSmokeGateway(ControlPageAssistantSmokeGateway gateway) {
        this.pageAssistantSmokeGateway = gateway;
    }

    @Autowired
    void setPageAssistantAttachmentGateway(RuntimePageAssistantAttachmentGateway gateway) {
        this.pageAssistantAttachmentGateway = gateway;
    }

    @Autowired
    void setAgentDraftGateway(RuntimeAgentDraftGateway gateway) {
        this.agentDraftGateway = gateway;
    }

    @Autowired
    void setRunOpsReplayGateway(RuntimeTrustedRunOpsReplayGateway gateway) {
        this.runOpsReplayGateway = gateway;
    }

    @Autowired
    void setDebugSessionGateway(RuntimeDebugSessionGateway gateway) {
        this.debugSessionGateway = gateway;
    }

    @Autowired
    void setWorkflowReleaseGateway(RuntimeWorkflowReleaseGateway gateway) {
        this.workflowReleaseGateway = gateway;
    }

    @Autowired(required = false)
    void setA2aRemoteBindingSnapshotAssembler(
            A2aRemoteBindingSnapshotAssembler assembler) {
        agentBindingGuard.setA2aRemoteBindingSnapshotAssembler(assembler);
    }

    @Autowired
    void setRuntimeManagementAccess(RuntimeManagementAccess access) {
        this.runtimeManagementAccess = access;
    }

    ControlRuntimePublicController(RuntimeProxyClient runtimeProxyClient) {
        this(runtimeProxyClient, null, null, null, null, null, null);
    }

    public ControlRuntimePublicController(RuntimeProxyClient runtimeProxyClient,
                                          ControlAiCodingAccessGuard aiCodingAccessGuard) {
        this(runtimeProxyClient, aiCodingAccessGuard, null, null, null, null, null);
    }

    public ControlRuntimePublicController(RuntimeProxyClient runtimeProxyClient,
                                          ControlAiCodingAccessGuard aiCodingAccessGuard,
                                          RuntimeAgentStreamProxy runtimeAgentStreamProxy) {
        this(runtimeProxyClient, aiCodingAccessGuard, runtimeAgentStreamProxy, null, null, null, null);
    }

    public ControlRuntimePublicController(RuntimeProxyClient runtimeProxyClient,
                                          ControlAiCodingAccessGuard aiCodingAccessGuard,
                                          RuntimeAgentStreamProxy runtimeAgentStreamProxy,
                                          RuntimeTrustedAgentExecutionGateway trustedExecutionGateway,
                                          PlatformBearerAuthService bearerAuthService) {
        this(runtimeProxyClient, aiCodingAccessGuard, runtimeAgentStreamProxy,
                trustedExecutionGateway, bearerAuthService, null, null);
    }

    public ControlRuntimePublicController(RuntimeProxyClient runtimeProxyClient,
                                          ControlAiCodingAccessGuard aiCodingAccessGuard,
                                          RuntimeAgentStreamProxy runtimeAgentStreamProxy,
                                          RuntimeTrustedAgentExecutionGateway trustedExecutionGateway,
                                           PlatformBearerAuthService bearerAuthService,
                                           PersonalMemoryIdentityResolver personalMemoryIdentityResolver) {
        this(runtimeProxyClient, aiCodingAccessGuard, runtimeAgentStreamProxy, trustedExecutionGateway,
                bearerAuthService, personalMemoryIdentityResolver, null);
    }

    @Autowired
    public ControlRuntimePublicController(RuntimeProxyClient runtimeProxyClient,
                                          ControlAiCodingAccessGuard aiCodingAccessGuard,
                                          RuntimeAgentStreamProxy runtimeAgentStreamProxy,
                                          RuntimeTrustedAgentExecutionGateway trustedExecutionGateway,
                                          PlatformBearerAuthService bearerAuthService,
                                          PersonalMemoryIdentityResolver personalMemoryIdentityResolver,
                                          AgentSkillBindingSnapshotAssembler agentSkillBindingSnapshotAssembler) {
        this.runtimeProxyClient = runtimeProxyClient;
        this.aiCodingAccessGuard = aiCodingAccessGuard;
        this.runtimeAgentStreamProxy = runtimeAgentStreamProxy;
        this.trustedExecutionGateway = trustedExecutionGateway;
        this.bearerAuthService = bearerAuthService;
        this.personalMemoryIdentityResolver = personalMemoryIdentityResolver;
        this.agentBindingGuard = new RuntimeAgentBindingGuard(runtimeProxyClient, agentSkillBindingSnapshotAssembler);
    }

    private PlatformAuthenticatedSession requireRuntimePermission(String permission) {
        return runtimeManagementAccess == null ? null : runtimeManagementAccess.require(permission);
    }

    private PlatformAuthenticatedSession requireRuntimeProject(
            String permission,
            Long projectId,
            String projectCode) {
        return runtimeManagementAccess == null
                ? null
                : runtimeManagementAccess.requireProject(permission, projectId, projectCode);
    }

    private void requireRuntimeBodyProject(
            PlatformAuthenticatedSession session,
            String permission,
            Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            runtimeManagementAccess.requireBodyProject(session, permission, body);
        }
    }

    private void requireRuntimeResponseProject(
            PlatformAuthenticatedSession session,
            String permission,
            ResponseEntity<?> response) {
        if (runtimeManagementAccess != null) {
            runtimeManagementAccess.requireResponseProject(session, permission, response);
        }
    }

    private void requireWorkflowPayload(
            PlatformAuthenticatedSession session,
            String permission,
            Map<String, Object> body) {
        if (runtimeManagementAccess == null) return;
        String workflowId = normalizedText(body == null ? null : body.get("workflowId"));
        if (StringUtils.hasText(workflowId)) {
            requireRuntimeResponseProject(
                    session, permission, runtimeProxyClient.getWorkflow(workflowId));
            return;
        }
        requireRuntimeBodyProject(session, permission, body);
    }

    private void requireEvalTargetLookup(
            PlatformAuthenticatedSession session,
            String permission,
            String targetId,
            String targetType) {
        if (runtimeManagementAccess == null) return;
        boolean workflowTarget = "WORKFLOW".equalsIgnoreCase(normalizedText(targetType))
                || (!StringUtils.hasText(targetType) && StringUtils.hasText(targetId) && targetId.startsWith("wf_"));
        ResponseEntity<Object> response = workflowTarget
                ? runtimeProxyClient.getWorkflow(targetId)
                : runtimeProxyClient.getAgent(targetId);
        requireRuntimeResponseProject(session, permission, response);
    }

    private void requireEvalTargetPayload(
            PlatformAuthenticatedSession session,
            String permission,
            Map<String, Object> body) {
        if (runtimeManagementAccess == null) return;
        String targetType = normalizedText(body == null ? null : body.get("targetType"));
        String targetId = normalizedText(body == null ? null : body.get("targetId"));
        if (!StringUtils.hasText(targetId)) {
            targetId = normalizedText(body == null ? null
                    : ("WORKFLOW".equalsIgnoreCase(targetType) ? body.get("workflowId") : body.get("agentId")));
        }
        if (StringUtils.hasText(targetId)) {
            requireEvalTargetLookup(session, permission, targetId, targetType);
            return;
        }
        requireRuntimeBodyProject(session, permission, body);
    }

    private void requireAgentPayload(
            PlatformAuthenticatedSession session,
            String permission,
            Map<String, Object> body) {
        if (runtimeManagementAccess == null) return;
        String agentId = normalizedText(body == null ? null : body.get("targetId"));
        if (!StringUtils.hasText(agentId)) {
            agentId = normalizedText(body == null ? null : body.get("agentId"));
        }
        if (StringUtils.hasText(agentId)) {
            requireRuntimeResponseProject(
                    session, permission, runtimeProxyClient.getAgent(agentId));
            return;
        }
        requireRuntimeBodyProject(session, permission, body);
    }

    @PostMapping("/api/runtime/agents/execute")
    public ResponseEntity<Map<String, Object>> executeAgent(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return executeAgentWithServerIdentity(authorization, body, false);
    }

    @PostMapping("/api/runtime/agents/execute/detailed")
    public ResponseEntity<Map<String, Object>> executeAgentDetailed(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return executeAgentWithServerIdentity(authorization, body, true);
    }

    @PostMapping(value = "/api/runtime/agents/execute/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> executeAgentStream(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return executeAgentStreamWithServerIdentity(authorization, body);
    }

    @DeleteMapping("/api/runtime/agents/sessions/{sessionId}")
    public ResponseEntity<Void> clearAgentSession(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String sessionId) {
        Optional<PlatformPrincipal> user = authenticatedAgentUser(authorization);
        if (user.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (trustedExecutionGateway == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        return trustedExecutionGateway.clearTrusted(
                sessionId, "AGENT", "default", trustedAgentUserId(user.get()));
    }

    @GetMapping("/api/runtime/agents/route-evaluation")
    public ResponseEntity<Map<String, Object>> routeEvaluation(
            @RequestParam(defaultValue = "30") int days) {
        requireRuntimeProject(PlatformPermissions.AGENT_EVALUATE, null, null);
        return runtimeProxyClient.routeEvaluation(days);
    }

    @GetMapping("/api/traces/{traceId}")
    public ResponseEntity<Map<String, Object>> getTrace(@PathVariable String traceId) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.RUNOPS_READ);
        ResponseEntity<Map<String, Object>> response = runtimeProxyClient.getTrace(traceId);
        requireRuntimeResponseProject(session, PlatformPermissions.RUNOPS_READ, response);
        return response;
    }

    @GetMapping("/api/traces/recent")
    public ResponseEntity<Map<String, Object>> listRecentTraces(
            @RequestParam(required = false) String userId,
            @RequestParam(defaultValue = "30") int days,
            @RequestParam(defaultValue = "20") int limit) {
        requireRuntimeProject(PlatformPermissions.RUNOPS_READ, null, null);
        return runtimeProxyClient.listRecentTraces(userId, days, limit);
    }

    @GetMapping("/api/runops/traces/{traceId}")
    public ResponseEntity<Map<String, Object>> runOpsDetail(@PathVariable String traceId) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.RUNOPS_READ);
        ResponseEntity<Map<String, Object>> response = runtimeProxyClient.runOpsDetail(traceId);
        requireRuntimeResponseProject(session, PlatformPermissions.RUNOPS_READ, response);
        return response;
    }

    @GetMapping("/api/runops/traces/recent")
    public ResponseEntity<List<Map<String, Object>>> runOpsRecent(
            @RequestParam(required = false) String projectCode,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String runType,
            @RequestParam(required = false) String entryType,
            @RequestParam(required = false) String agentId,
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "7") int days) {
        requireRuntimeProject(PlatformPermissions.RUNOPS_READ, null, projectCode);
        return runtimeProxyClient.runOpsRecent(
                projectCode, status, runType, entryType, agentId, userId, keyword, limit, days);
    }

    /** 业务系统内对话按人汇总（只有计数）；「AI 使用情况」经 Control 内部读取，这里按运行记录权限对外。 */
    @GetMapping("/api/runops/usage/embed-users")
    public ResponseEntity<List<Map<String, Object>>> runOpsEmbedUserUsage(
            @RequestParam(required = false) String projectCode,
            @RequestParam(defaultValue = "30") int days) {
        requireRuntimeProject(PlatformPermissions.RUNOPS_READ, null, projectCode);
        return runtimeProxyClient.runOpsEmbedUserUsage(projectCode, days);
    }

    @GetMapping("/api/runops/diagnostics")
    public ResponseEntity<Map<String, Object>> runOpsDiagnostics(
            @RequestParam(required = false) String projectCode,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String runType,
            @RequestParam(required = false) String entryType,
            @RequestParam(required = false) String agentId,
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "7") int days) {
        requireRuntimeProject(PlatformPermissions.RUNOPS_READ, null, projectCode);
        return runtimeProxyClient.runOpsDiagnostics(
                projectCode, status, runType, entryType, agentId, userId, keyword, limit, days);
    }

    @GetMapping("/api/runops/sessions/stats")
    public ResponseEntity<List<Map<String, Object>>> runOpsSessionStats(
            @RequestParam List<String> sessionIds,
            @RequestParam(defaultValue = "30") int days) {
        // Session ids carry no project; the project-scoped view is /api/runops/conversations.
        requireRuntimeProject(PlatformPermissions.RUNOPS_READ, null, null);
        return runtimeProxyClient.runOpsSessionStats(sessionIds, days);
    }

    @GetMapping("/api/trace-center/guard-decisions")
    public ResponseEntity<Object> listGuardDecisions(
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) String decisionType,
            @RequestParam(required = false) String targetKind,
            @RequestParam(required = false) String targetName,
            @RequestParam(required = false) String decision,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "200") int limit) {
        if (runtimeManagementAccess != null && StringUtils.hasText(traceId)) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.RUNOPS_READ);
            requireRuntimeResponseProject(
                    session,
                    PlatformPermissions.RUNOPS_READ,
                    runtimeProxyClient.runOpsDetail(traceId));
        } else {
            requireRuntimeProject(PlatformPermissions.RUNOPS_READ, null, null);
        }
        return runtimeProxyClient.listGuardDecisions(
                traceId, decisionType, targetKind, targetName, decision, from, to, limit);
    }

    @GetMapping("/api/runops/traces/{traceId}/compare/{candidateTraceId}")
    public ResponseEntity<Map<String, Object>> runOpsCompare(@PathVariable String traceId,
                                                             @PathVariable String candidateTraceId) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.RUNOPS_READ);
            requireRuntimeResponseProject(
                    session, PlatformPermissions.RUNOPS_READ, runtimeProxyClient.runOpsDetail(traceId));
            requireRuntimeResponseProject(
                    session, PlatformPermissions.RUNOPS_READ, runtimeProxyClient.runOpsDetail(candidateTraceId));
        }
        return runtimeProxyClient.runOpsCompare(traceId, candidateTraceId);
    }

    @PostMapping("/api/runops/traces/{traceId}/replay")
    public ResponseEntity<Map<String, Object>> runOpsReplay(@PathVariable String traceId,
                                                            @RequestBody Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.RUNOPS_OPERATE);
            requireRuntimeResponseProject(
                    session, PlatformPermissions.RUNOPS_OPERATE, runtimeProxyClient.runOpsDetail(traceId));
            if (runOpsReplayGateway == null) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Trusted replay gateway is unavailable");
            }
            Map<String, Object> command = new LinkedHashMap<>();
            for (String field : List.of("messageOverride", "sessionId")) {
                if (body != null && body.containsKey(field)) command.put(field, body.get(field));
            }
            command.put("roles", session.roles());
            return runOpsReplayGateway.replay(traceId, command, trustedAgentUserId(session.user()));
        }
        return runtimeProxyClient.runOpsReplay(traceId, body);
    }

    @PostMapping({"/api/v1/agents/{key}/chat", "/gateway/agents/{key}/chat"})
    public ResponseEntity<Object> gatewayAgentChat(@PathVariable String key,
                                                   @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        if (body != null) {
            runtimeBody.putAll(body);
        }
        runtimeBody.put("agentId", key);
        runtimeBody.putIfAbsent("intentHint", "AGENT_GATEWAY_CHAT");
        runtimeBody.putIfAbsent("entryType", "GATEWAY");
        ResponseEntity<Map<String, Object>> response = runtimeProxyClient.executeAgent(runtimeBody);
        return ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .body(response.getBody());
    }

    @GetMapping("/gateway/catalog")
    public ResponseEntity<Object> gatewayCatalog(@RequestParam(required = false) Long projectId) {
        ResponseEntity<Object> response = runtimeProxyClient.listAgents(projectId, null);
        if (!response.getStatusCode().is2xxSuccessful()) {
            return response;
        }
        Map<String, Object> catalog = new LinkedHashMap<>();
        catalog.put("agents", toGatewayAgentItems(response.getBody()));
        catalog.put("capabilities", List.of());
        return ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .body(catalog);
    }

    @GetMapping("/api/workflows")
    public ResponseEntity<Object> listWorkflows(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String projectCode,
            @RequestParam(required = false) String workflowKind,
            @RequestParam(required = false) String definitionAuthority,
            @RequestParam(required = false) String status) {
        requireRuntimeProject(PlatformPermissions.WORKFLOW_READ, projectId, projectCode);
        return runtimeProxyClient.listWorkflows(
                projectId, projectCode, workflowKind, definitionAuthority, status);
    }

    @GetMapping("/api/workflows/search")
    public ResponseEntity<Object> searchWorkflows(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String projectCode,
            @RequestParam(required = false) String workflowKind,
            @RequestParam(required = false) String definitionAuthority,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer current,
            @RequestParam(required = false) Integer size) {
        requireRuntimeProject(PlatformPermissions.WORKFLOW_READ, projectId, projectCode);
        return runtimeProxyClient.searchWorkflows(
                projectId, projectCode, workflowKind, definitionAuthority,
                status, keyword, current, size);
    }

    @PostMapping("/api/workflows")
    public ResponseEntity<Object> createWorkflow(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_WRITE);
        requireRuntimeBodyProject(session, PlatformPermissions.WORKFLOW_WRITE, body);
        return runtimeProxyClient.createWorkflow(body);
    }

    @GetMapping("/api/workflows/{id}")
    public ResponseEntity<Object> getWorkflow(@PathVariable String id) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_READ);
        ResponseEntity<Object> response = runtimeProxyClient.getWorkflow(id);
        requireRuntimeResponseProject(session, PlatformPermissions.WORKFLOW_READ, response);
        return response;
    }

    @PutMapping("/api/workflows/{id}")
    public ResponseEntity<Object> updateWorkflow(@PathVariable String id,
                                                 @RequestBody Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_WRITE);
            ResponseEntity<Object> current = runtimeProxyClient.getWorkflow(id);
            requireRuntimeResponseProject(session, PlatformPermissions.WORKFLOW_WRITE, current);
            if (!current.getStatusCode().is2xxSuccessful()) return current;
            if (body != null && (body.containsKey("projectId") || body.containsKey("projectCode"))) {
                requireRuntimeBodyProject(session, PlatformPermissions.WORKFLOW_WRITE, body);
            }
        }
        return runtimeProxyClient.updateWorkflow(id, body);
    }

    @PutMapping("/api/workflows/{id}/sdk-param-overrides")
    public ResponseEntity<Object> applySdkParamOverrides(@PathVariable String id,
                                                         @RequestBody Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_WRITE);
            ResponseEntity<Object> current = runtimeProxyClient.getWorkflow(id);
            requireRuntimeResponseProject(session, PlatformPermissions.WORKFLOW_WRITE, current);
            if (!current.getStatusCode().is2xxSuccessful()) return current;
        }
        return runtimeProxyClient.applySdkParamOverrides(id, body);
    }

    @DeleteMapping("/api/workflows/{id}")
    public ResponseEntity<Object> deleteWorkflow(@PathVariable String id) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_WRITE);
            ResponseEntity<Object> current = runtimeProxyClient.getWorkflow(id);
            requireRuntimeResponseProject(session, PlatformPermissions.WORKFLOW_WRITE, current);
            if (!current.getStatusCode().is2xxSuccessful()) return current;
        }
        ResponseEntity<Object> response = runtimeProxyClient.deleteWorkflow(id);
        if (response != null && response.getStatusCode().is2xxSuccessful() && workflowExternalApiAccessService != null) {
            workflowExternalApiAccessService.deleteForWorkflow(id);
        }
        return response;
    }

    @GetMapping("/api/workflows/graph-node-types")
    public ResponseEntity<Object> graphNodeTypes() {
        requireRuntimePermission(PlatformPermissions.WORKFLOW_READ);
        return runtimeProxyClient.graphNodeTypes();
    }

    @PostMapping("/api/workflows/runtime-validation")
    public ResponseEntity<Object> validateWorkflowRuntime(@RequestBody Map<String, Object> body) {
        // Validation does not persist anything; read-only roles see the same checks in the read-only Studio.
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_READ);
        requireWorkflowPayload(session, PlatformPermissions.WORKFLOW_READ, body);
        return runtimeProxyClient.validateWorkflowRuntime(body);
    }

    @GetMapping("/api/workflows/{id}/working-copy")
    public ResponseEntity<Object> workflowWorkingCopy(@PathVariable String id) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_READ);
            requireRuntimeResponseProject(
                    session, PlatformPermissions.WORKFLOW_READ, runtimeProxyClient.getWorkflow(id));
        }
        return runtimeProxyClient.workflowWorkingCopy(id);
    }

    @PutMapping("/api/workflows/{id}/working-copy")
    public ResponseEntity<Object> saveWorkflowWorkingCopy(@PathVariable String id,
                                                          @RequestBody Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_WRITE);
            requireRuntimeResponseProject(
                    session, PlatformPermissions.WORKFLOW_WRITE, runtimeProxyClient.getWorkflow(id));
        }
        return runtimeProxyClient.saveWorkflowWorkingCopy(id, body);
    }

    @PostMapping("/api/workflows/studio/debug-node")
    public ResponseEntity<Object> debugWorkflowNode(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_DEBUG);
        requireWorkflowPayload(session, PlatformPermissions.WORKFLOW_DEBUG, body);
        return runtimeProxyClient.debugWorkflowNode(body);
    }

    @PostMapping("/api/workflows/studio/debug-run")
    public ResponseEntity<Object> debugWorkflowRun(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_DEBUG);
        requireWorkflowPayload(session, PlatformPermissions.WORKFLOW_DEBUG, body);
        return runtimeProxyClient.debugWorkflowRun(body);
    }

    @PostMapping("/api/workflows/studio/proposals/generate")
    public ResponseEntity<Object> generateWorkflowProposal(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_WRITE);
        requireWorkflowPayload(session, PlatformPermissions.WORKFLOW_WRITE, body);
        return runtimeProxyClient.generateWorkflowProposal(body);
    }

    @PostMapping("/api/workflows/studio/proposals/edit")
    public ResponseEntity<Object> editWorkflowProposal(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_WRITE);
        requireWorkflowPayload(session, PlatformPermissions.WORKFLOW_WRITE, body);
        return runtimeProxyClient.editWorkflowProposal(body);
    }

    @PostMapping("/api/workflows/ai-coding/workflows")
    public ResponseEntity<Object> createWorkflowAiCodingWorkflow(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = ControlAiCodingAccessGuard.AI_CODING_HEADER, required = false) String aiCodingKey) {
        if (aiCodingAccessGuard != null) {
            aiCodingAccessGuard.requireWorkflowCreateAccess(body, aiCodingKey);
        }
        return runtimeProxyClient.createWorkflowAiCodingWorkflow(body);
    }

    @GetMapping("/api/workflows/{workflowId}/ai-coding/context")
    public ResponseEntity<Object> workflowAiCodingContext(@PathVariable String workflowId) {
        return runtimeProxyClient.workflowAiCodingContext(workflowId);
    }

    @PutMapping("/api/workflows/{workflowId}/ai-coding/resource-bindings")
    public ResponseEntity<Object> replaceWorkflowAiCodingResourceBindings(
            @PathVariable String workflowId,
            @RequestBody Map<String, Object> body) {
        return runtimeProxyClient.replaceWorkflowAiCodingResourceBindings(workflowId, body);
    }

    @PostMapping("/api/workflows/{workflowId}/ai-coding/validate")
    public ResponseEntity<Object> validateWorkflowAiCoding(@PathVariable String workflowId,
                                                           @RequestBody Map<String, Object> body) {
        return runtimeProxyClient.validateWorkflowAiCoding(workflowId, body);
    }

    @PostMapping("/api/workflows/{workflowId}/ai-coding/patch")
    public ResponseEntity<Object> patchWorkflowAiCoding(@PathVariable String workflowId,
                                                        @RequestBody Map<String, Object> body) {
        return runtimeProxyClient.patchWorkflowAiCoding(workflowId, body);
    }

    @PostMapping("/api/workflows/{workflowId}/ai-coding/run")
    public ResponseEntity<Object> runWorkflowAiCoding(@PathVariable String workflowId,
                                                      @RequestBody Map<String, Object> body) {
        return runtimeProxyClient.runWorkflowAiCoding(workflowId, body);
    }

    @GetMapping("/api/workflows/{workflowId}/ai-coding/versions")
    public ResponseEntity<Object> workflowAiCodingVersions(@PathVariable String workflowId) {
        return runtimeProxyClient.workflowAiCodingVersions(workflowId);
    }

    @PostMapping("/api/workflows/{workflowId}/ai-coding/publish")
    public ResponseEntity<Object> publishWorkflowAiCoding(@PathVariable String workflowId,
                                                          @RequestBody Map<String, Object> body) {
        return runtimeProxyClient.publishWorkflowAiCoding(workflowId, body);
    }

    @GetMapping("/api/workflows/{workflowId}/ai-coding/runs")
    public ResponseEntity<Object> workflowAiCodingRuns(@PathVariable String workflowId,
                                                       @RequestParam(required = false) Integer limit,
                                                       @RequestParam(required = false) Integer days) {
        return runtimeProxyClient.workflowAiCodingRuns(workflowId, limit, days);
    }

    @GetMapping("/api/workflows/{workflowId}/ai-coding/runs/{traceId}")
    public ResponseEntity<Object> workflowAiCodingRunDetail(@PathVariable String workflowId,
                                                            @PathVariable String traceId) {
        return runtimeProxyClient.workflowAiCodingRunDetail(workflowId, traceId);
    }

    @GetMapping("/api/workflows/{workflowId}/ai-coding/page-assistant/catalog")
    public ResponseEntity<Object> workflowAiCodingPageAssistantCatalog(@PathVariable String workflowId) {
        return runtimeProxyClient.workflowAiCodingPageAssistantCatalog(workflowId);
    }

    @PostMapping("/api/workflows/{workflowId}/ai-coding/page-assistant/validate")
    public ResponseEntity<Object> validateWorkflowAiCodingPageAssistant(@PathVariable String workflowId,
                                                                        @RequestBody Map<String, Object> body) {
        return runtimeProxyClient.validateWorkflowAiCodingPageAssistant(workflowId, body);
    }

    @PostMapping("/api/workflows/{workflowId}/ai-coding/page-assistant/smoke-test")
    public ResponseEntity<Object> smokeTestWorkflowAiCodingPageAssistant(@PathVariable String workflowId,
                                                                         @RequestBody Map<String, Object> body,
                                                                         @RequestHeader(value = "X-ReachAI-Embed-Token", required = false) String pageToken) {
        if (runtimeManagementAccess == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "workflow authorization is unavailable");
        }
        var actor = requireRuntimePermission(PlatformPermissions.WORKFLOW_DEBUG);
        var workflow = runtimeProxyClient.getWorkflow(workflowId);
        if (workflow == null || !workflow.getStatusCode().is2xxSuccessful()) {
            return workflow == null ? ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build() : workflow;
        }
        requireRuntimeResponseProject(actor, PlatformPermissions.WORKFLOW_DEBUG, workflow);
        if (!StringUtils.hasText(pageToken)) {
            return runtimeProxyClient.smokeTestWorkflowAiCodingPageAssistant(workflowId, body);
        }
        String project = runtimeManagementAccess.projectCode(workflow.getBody());
        if (!StringUtils.hasText(project) || pageAssistantSmokeGateway == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "workflow project or page authorization is unavailable");
        }
        return pageAssistantSmokeGateway.execute(workflowId, project, pageToken, body);
    }

    @GetMapping("/api/workflows/{workflowId}/versions")
    public ResponseEntity<Object> listWorkflowVersions(@PathVariable String workflowId) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_READ);
            requireRuntimeResponseProject(
                    session, PlatformPermissions.WORKFLOW_READ, runtimeProxyClient.getWorkflow(workflowId));
        }
        return runtimeProxyClient.listWorkflowVersions(workflowId);
    }

    @PostMapping("/api/workflows/{workflowId}/versions/publish")
    public ResponseEntity<Object> publishWorkflowVersion(@PathVariable String workflowId,
                                                        @RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_PUBLISH);
        requireRuntimeResponseProject(
                session, PlatformPermissions.WORKFLOW_PUBLISH, runtimeProxyClient.getWorkflow(workflowId));
        return workflowReleaseGateway.publish(workflowId, body, session);
    }

    @PostMapping("/api/workflows/{workflowId}/versions/validate")
    public ResponseEntity<Object> validateWorkflowVersion(@PathVariable String workflowId) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_WRITE);
            requireRuntimeResponseProject(
                    session, PlatformPermissions.WORKFLOW_WRITE, runtimeProxyClient.getWorkflow(workflowId));
        }
        return runtimeProxyClient.validateWorkflowVersion(workflowId);
    }

    @PostMapping("/api/workflows/{workflowId}/versions/{versionId}/rollback")
    public ResponseEntity<Object> rollbackWorkflowVersion(@PathVariable String workflowId,
                                                         @PathVariable Long versionId,
                                                         @RequestBody(required = false) Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_PUBLISH);
        requireRuntimeResponseProject(
                session, PlatformPermissions.WORKFLOW_PUBLISH, runtimeProxyClient.getWorkflow(workflowId));
        return workflowReleaseGateway.rollback(workflowId, versionId, body, session);
    }

    /** Read before syncing: the page copilot target, its revision and whether this Workflow is already attached. */
    @GetMapping("/api/workflows/{id}/page-assistant/attach-context")
    public ResponseEntity<Object> pageAssistantAttachContext(@PathVariable String id) {
        ResponseEntity<Object> response = platformPageAssistantAttachContext(id);
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    ResponseEntity<Object> platformPageAssistantAttachContext(String id) {
        PageAssistantOwner owner = authorizePageAssistant(id);
        return pageAssistantAttachmentGateway.context(id, owner.projectId(), owner.projectCode(), owner.session());
    }

    /** People and AI send the revision they read; the project and publisher come from Control, not the body. */
    @PostMapping("/api/workflows/{id}/page-assistant/attach-tool")
    public ResponseEntity<Object> attachPageAssistantWorkflowTool(@PathVariable String id,
                                                                  @RequestBody Map<String, Object> body) {
        return platformAttachPageAssistant(id, body);
    }

    ResponseEntity<Object> platformAttachPageAssistant(String id, Map<String, Object> body) {
        PageAssistantOwner owner = authorizePageAssistant(id);
        return pageAssistantAttachmentGateway.attach(id, owner.projectId(), owner.projectCode(), body, owner.session());
    }

    private PageAssistantOwner authorizePageAssistant(String id) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_WRITE);
        ResponseEntity<Object> workflow = runtimeProxyClient.getWorkflow(id);
        requireRuntimeResponseProject(session, PlatformPermissions.WORKFLOW_WRITE, workflow);
        if (workflow == null || !(workflow.getBody() instanceof Map<?, ?> view) || !id.equals(view.get("id"))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found");
        }
        Long projectId = view.get("projectId") instanceof Number number ? number.longValue() : null;
        String projectCode = normalizedText(view.get("projectCode"));
        if (!StringUtils.hasText(projectCode)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Page Assistant has no project");
        }
        return new PageAssistantOwner(session, projectId, projectCode);
    }

    private record PageAssistantOwner(PlatformAuthenticatedSession session, Long projectId, String projectCode) { }

    @GetMapping("/api/workflows/credentials")
    public ResponseEntity<Object> listWorkflowCredentials(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String projectCode) {
        requireRuntimeProject(
                PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, projectId, projectCode);
        return runtimeProxyClient.listWorkflowCredentials(projectId, projectCode);
    }

    @PostMapping("/api/workflows/credentials")
    public ResponseEntity<Object> createWorkflowCredential(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(
                PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE);
        requireRuntimeBodyProject(session, PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, body);
        return runtimeProxyClient.createWorkflowCredential(body);
    }

    @PutMapping("/api/workflows/credentials/{id}")
    public ResponseEntity<Object> updateWorkflowCredential(@PathVariable Long id,
                                                          @RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = authorizeExistingWorkflowCredential(id);
        if (session != null && body != null) {
            requireRuntimeBodyProject(session, PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, body);
        }
        return runtimeProxyClient.updateWorkflowCredential(id, body);
    }

    @DeleteMapping("/api/workflows/credentials/{id}")
    public ResponseEntity<Object> deleteWorkflowCredential(@PathVariable Long id) {
        authorizeExistingWorkflowCredential(id);
        return runtimeProxyClient.deleteWorkflowCredential(id);
    }

    private PlatformAuthenticatedSession authorizeExistingWorkflowCredential(Long id) {
        if (runtimeManagementAccess == null) {
            return null;
        }
        PlatformAuthenticatedSession session = requireRuntimePermission(
                PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE);
        ResponseEntity<Object> existing = runtimeProxyClient.getWorkflowCredentialInternal(id);
        if (existing == null || existing.getStatusCode().value() == 404) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow credential not found");
        }
        if (!existing.getStatusCode().is2xxSuccessful() || !(existing.getBody() instanceof Map<?, ?> view)) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Unable to inspect workflow credential scope");
        }
        String scope = normalizedText(view.get("scope"));
        if ("PROJECT".equalsIgnoreCase(scope)) {
            Long projectId = view.get("projectId") instanceof Number number ? number.longValue() : null;
            String projectCode = normalizedText(view.get("projectCode"));
            requireRuntimeProject(PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, projectId, projectCode);
        } else {
            requireRuntimeProject(PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, null, null);
        }
        return session;
    }

    @GetMapping("/api/runtime/evals/v2/readiness")
    public ResponseEntity<Map<String, Object>> evalOpsReadiness() {
        requireRuntimePermission(PlatformPermissions.AGENT_EVALUATE);
        return runtimeProxyClient.evalOpsReadiness();
    }

    public ResponseEntity<Object> listEvalOpsDatasets(String targetId) {
        return listEvalOpsDatasets(targetId, null);
    }

    @GetMapping("/api/runtime/evals/v2/datasets")
    public ResponseEntity<Object> listEvalOpsDatasets(@RequestParam(required = false) String targetId,
                                                      @RequestParam(required = false) String targetType) {
        if (StringUtils.hasText(targetId) && runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_EVALUATE);
            requireEvalTargetLookup(session, PlatformPermissions.AGENT_EVALUATE, targetId, targetType);
        } else {
            requireRuntimeProject(PlatformPermissions.AGENT_EVALUATE, null, null);
        }
        return runtimeProxyClient.listEvalOpsDatasets("default", targetId);
    }

    @PostMapping("/api/runtime/evals/v2/datasets")
    public ResponseEntity<Object> createEvalOpsDataset(HttpServletRequest request,
                                                       @RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_EVALUATE);
        requireEvalTargetPayload(session, PlatformPermissions.AGENT_EVALUATE, body);
        return runtimeProxyClient.createEvalOpsDataset(attestedEvalBody(request, body));
    }

    @GetMapping("/api/runtime/evals/v2/datasets/{datasetId}")
    public ResponseEntity<Object> getEvalOpsDataset(@PathVariable Long datasetId) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_EVALUATE);
        ResponseEntity<Object> response = runtimeProxyClient.getEvalOpsDataset(datasetId);
        requireRuntimeResponseProject(session, PlatformPermissions.AGENT_EVALUATE, response);
        return response;
    }

    @PostMapping("/api/runtime/evals/v2/datasets/{datasetId}/versions")
    public ResponseEntity<Object> createEvalOpsDatasetVersion(
            HttpServletRequest request,
            @PathVariable Long datasetId,
            @RequestBody Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_EVALUATE);
            requireRuntimeResponseProject(
                    session,
                    PlatformPermissions.AGENT_EVALUATE,
                    runtimeProxyClient.getEvalOpsDataset(datasetId));
        }
        return runtimeProxyClient.createEvalOpsDatasetVersion(datasetId, attestedEvalBody(request, body));
    }

    @PostMapping("/api/runtime/evals/v2/datasets/{datasetId}/versions/from-trace")
    public ResponseEntity<Object> createEvalOpsDatasetVersionFromTrace(
            HttpServletRequest request,
            @PathVariable Long datasetId,
            @RequestBody Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_EVALUATE);
            requireRuntimeResponseProject(
                    session,
                    PlatformPermissions.AGENT_EVALUATE,
                    runtimeProxyClient.getEvalOpsDataset(datasetId));
        }
        return runtimeProxyClient.createEvalOpsDatasetVersionFromTrace(datasetId, attestedEvalBody(request, body));
    }

    @GetMapping("/api/runtime/evals/v2/dataset-versions/{versionId}")
    public ResponseEntity<Object> getEvalOpsDatasetVersion(@PathVariable Long versionId) {
        // This response has datasetId but not projectCode and Runtime currently exposes no
        // parent lookup by version id. Fail closed for project-scoped sessions.
        requireRuntimeProject(PlatformPermissions.AGENT_EVALUATE, null, null);
        return runtimeProxyClient.getEvalOpsDatasetVersion(versionId);
    }

    @GetMapping("/api/runtime/evals/v2/evaluator-suites")
    public ResponseEntity<Object> listEvalOpsEvaluatorSuites() {
        requireRuntimeProject(PlatformPermissions.AGENT_EVALUATE, null, null);
        return runtimeProxyClient.listEvalOpsEvaluatorSuites("default");
    }

    @PostMapping("/api/runtime/evals/v2/evaluator-suites")
    public ResponseEntity<Object> createEvalOpsEvaluatorSuite(
            HttpServletRequest request,
            @RequestBody Map<String, Object> body) {
        requireRuntimeProject(PlatformPermissions.AGENT_EVALUATE, null, null);
        return runtimeProxyClient.createEvalOpsEvaluatorSuite(attestedEvalBody(request, body));
    }

    public ResponseEntity<Object> listEvalOpsExperiments(String targetId) {
        return listEvalOpsExperiments(targetId, null);
    }

    @GetMapping("/api/runtime/evals/v2/experiments")
    public ResponseEntity<Object> listEvalOpsExperiments(@RequestParam(required = false) String targetId,
                                                         @RequestParam(required = false) String targetType) {
        if (StringUtils.hasText(targetId) && runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_EVALUATE);
            requireEvalTargetLookup(session, PlatformPermissions.AGENT_EVALUATE, targetId, targetType);
        } else {
            requireRuntimeProject(PlatformPermissions.AGENT_EVALUATE, null, null);
        }
        return runtimeProxyClient.listEvalOpsExperiments("default", targetId);
    }

    @PostMapping("/api/runtime/evals/v2/experiments")
    public ResponseEntity<Object> createEvalOpsExperiment(
            HttpServletRequest request,
            @RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_EVALUATE);
        requireEvalTargetPayload(session, PlatformPermissions.AGENT_EVALUATE, body);
        return runtimeProxyClient.createEvalOpsExperiment(attestedEvalBody(request, body));
    }

    @GetMapping("/api/runtime/evals/v2/experiments/{experimentId}")
    public ResponseEntity<Object> getEvalOpsExperiment(@PathVariable Long experimentId) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_EVALUATE);
        ResponseEntity<Object> response = runtimeProxyClient.getEvalOpsExperiment(experimentId);
        requireRuntimeResponseProject(session, PlatformPermissions.AGENT_EVALUATE, response);
        return response;
    }

    @GetMapping("/api/runtime/evals/v2/experiments/{experimentId}/items")
    public ResponseEntity<Object> listEvalOpsExperimentItems(
            @PathVariable Long experimentId,
            @RequestParam(required = false) Long variantId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int pageSize) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_EVALUATE);
            requireRuntimeResponseProject(
                    session,
                    PlatformPermissions.AGENT_EVALUATE,
                    runtimeProxyClient.getEvalOpsExperiment(experimentId));
        }
        return runtimeProxyClient.listEvalOpsExperimentItems(experimentId, variantId, page, pageSize);
    }

    @PostMapping("/api/runtime/evals/v2/experiments/{experimentId}/cancel")
    public ResponseEntity<Object> cancelEvalOpsExperiment(@PathVariable Long experimentId) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_EVALUATE);
            requireRuntimeResponseProject(
                    session,
                    PlatformPermissions.AGENT_EVALUATE,
                    runtimeProxyClient.getEvalOpsExperiment(experimentId));
        }
        return runtimeProxyClient.cancelEvalOpsExperiment(experimentId);
    }

    @GetMapping("/api/agents")
    public ResponseEntity<Object> listAgents(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String projectCode) {
        requireRuntimeProject(PlatformPermissions.AGENT_READ, projectId, projectCode);
        return runtimeProxyClient.listAgents(projectId, projectCode);
    }

    @GetMapping("/api/agents/statistics")
    public ResponseEntity<Object> getAgentStatistics(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String projectCode) {
        requireRuntimeProject(PlatformPermissions.AGENT_READ, projectId, projectCode);
        return runtimeProxyClient.getAgentStatistics(projectId, projectCode);
    }

    @PostMapping("/api/agents")
    public ResponseEntity<Object> createAgent(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_WRITE);
        requireRuntimeBodyProject(session, PlatformPermissions.AGENT_WRITE, body);
        return runtimeProxyClient.createAgent(body);
    }

    @GetMapping("/api/agents/{id}")
    public ResponseEntity<Object> getAgent(@PathVariable String id) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_READ);
        ResponseEntity<Object> response = runtimeProxyClient.getAgent(id);
        requireRuntimeResponseProject(session, PlatformPermissions.AGENT_READ, response);
        return response;
    }

    @PutMapping("/api/agents/{id}")
    public ResponseEntity<Object> updateAgent(@PathVariable String id,
                                              @RequestBody Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_WRITE);
            ResponseEntity<Object> current = runtimeProxyClient.getAgent(id);
            requireRuntimeResponseProject(session, PlatformPermissions.AGENT_WRITE, current);
            if (!current.getStatusCode().is2xxSuccessful()) return current;
            if (body != null && (body.containsKey("projectId") || body.containsKey("projectCode"))) {
                requireRuntimeBodyProject(session, PlatformPermissions.AGENT_WRITE, body);
            }
        }
        agentBindingGuard.requireProjectMigrationAllowed(id, body);
        return runtimeProxyClient.updateAgent(id, body);
    }

    @DeleteMapping("/api/agents/{id}")
    public ResponseEntity<Object> deleteAgent(@PathVariable String id) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_WRITE);
            ResponseEntity<Object> current = runtimeProxyClient.getAgent(id);
            requireRuntimeResponseProject(session, PlatformPermissions.AGENT_WRITE, current);
            if (!current.getStatusCode().is2xxSuccessful()) return current;
        }
        return runtimeProxyClient.deleteAgent(id);
    }

    @GetMapping("/api/agents/{agentId}/config-versions")
    public ResponseEntity<Object> listAgentConfigVersions(@PathVariable String agentId) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_READ);
            ResponseEntity<Object> current = runtimeProxyClient.getAgent(agentId);
            if (current == null) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            requireRuntimeResponseProject(session, PlatformPermissions.AGENT_READ, current);
            if (!current.getStatusCode().is2xxSuccessful()) return current;
        }
        return runtimeProxyClient.listAgentConfigVersions(agentId);
    }

    /** Internal platform-tool entry; owner and binding facts are derived from the human console chain. */
    ResponseEntity<Object> platformAgentDraftContext(String agentId) {
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_READ);
        return verifyAgentDraftResponse(agentId, owner, agentDraftGateway.context(
                agentId, owner.projectId(), owner.projectCode(), owner.session()));
    }

    ResponseEntity<Object> platformAgentConfigVersions(String agentId) {
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_READ);
        ResponseEntity<Object> response = agentDraftGateway.versions(agentId, owner.projectId(), owner.projectCode(), owner.session());
        if (response == null) return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        if (!response.getStatusCode().is2xxSuccessful()) return response;
        if (!(response.getBody() instanceof Map<?, ?> result) || !agentId.equals(result.get("agentId"))
                || !result.containsKey("projectId") || !result.containsKey("projectCode")
                || result.get("projectId") != null && !(result.get("projectId") instanceof Number)
                || result.get("projectCode") != null && !(result.get("projectCode") instanceof String)
                || !java.util.Objects.equals(owner.projectId(), normalizedLong(result.get("projectId")))
                || !java.util.Objects.equals(owner.projectCode(), normalizedText(result.get("projectCode")))
                || !(result.get("versions") instanceof List<?> versions)) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(versions);
    }

    @GetMapping("/api/agents/{agentId}/config-versions/draft-context")
    public ResponseEntity<Object> agentDraftContext(@PathVariable String agentId) {
        ResponseEntity<Object> response = platformAgentDraftContext(agentId);
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    ResponseEntity<Object> platformAgentPublicationContext(String agentId, Long versionId, String revision) {
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_PUBLISH);
        runtimeManagementAccess.requireProject(owner.session(), PlatformPermissions.AGENT_READ, owner.projectId(), owner.projectCode());
        return verifyAgentDraftResponse(agentId, owner, agentDraftGateway.publicationContext(
                agentId, owner.projectId(), owner.projectCode(), revision, versionId, owner.session()));
    }

    ResponseEntity<Object> platformAgentPublishApproved(HttpServletRequest request, String agentId, Long versionId, String revision,
                                                        Long projectId, String projectCode, Map<String, Long> workflowVersions) {
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_PUBLISH);
        runtimeManagementAccess.requireProject(owner.session(), PlatformPermissions.AGENT_READ, owner.projectId(), owner.projectCode());
        if (!java.util.Objects.equals(projectId, owner.projectId()) || !java.util.Objects.equals(projectCode, owner.projectCode())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("code", "AGENT_DRAFT_CHANGED"));
        }
        agentBindingGuard.revalidateForPublish(request, agentId, versionId);
        return verifyAgentDraftResponse(agentId, owner, agentDraftGateway.publishApproved(
                agentId, projectId, projectCode, revision, versionId, workflowVersions, owner.session()));
    }

    @PutMapping("/api/agents/{agentId}/config-versions/draft-if-unchanged")
    public ResponseEntity<Object> saveAgentDraftIfUnchanged(HttpServletRequest request, @PathVariable String agentId,
                                                             @RequestBody Map<String, Object> body) {
        if (body == null || !body.keySet().equals(java.util.Set.of("baseRevision", "changes"))
                || !(body.get("baseRevision") instanceof String revision) || !revision.matches("[a-f0-9]{64}")
                || !(body.get("changes") instanceof Map<?, ?> raw) || raw.isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "Agent draft revision and changes are required");
        }
        Map<String, Object> changes = new LinkedHashMap<>();
        for (var entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "Agent draft fields must be strings");
            }
            changes.put(key, entry.getValue());
        }
        ResponseEntity<Object> response = platformAgentDraftSave(request, agentId, revision, changes);
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    ResponseEntity<Object> platformAgentDraftSave(HttpServletRequest request, String agentId,
                                                   String revision, Map<String, Object> changes) {
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_WRITE);
        Map<String, Object> attested = agentBindingGuard.assembleDraft(request, agentId, changes);
        return verifyAgentDraftResponse(agentId, owner, agentDraftGateway.save(
                agentId, owner.projectId(), owner.projectCode(), revision, attested, owner.session()));
    }

    @PostMapping("/api/agents/{agentId}/config-versions/{configVersionId}/copy-to-draft-if-unchanged")
    public ResponseEntity<Object> copyAgentDraftIfUnchanged(@PathVariable String agentId,
                                                           @PathVariable Long configVersionId,
                                                           @RequestBody Map<String, Object> body) {
        ResponseEntity<Object> response = platformAgentDraftCopy(agentId, configVersionId, checkedDraftRevision(body));
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    ResponseEntity<Object> platformAgentDraftCopy(String agentId, Long configVersionId, String revision) {
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_WRITE);
        return verifyAgentDraftResponse(agentId, owner, agentDraftGateway.copy(
                agentId, owner.projectId(), owner.projectCode(), revision, configVersionId, owner.session()));
    }

    @PostMapping("/api/agents/{agentId}/config-versions/{configVersionId}/publish-if-unchanged")
    public ResponseEntity<Object> publishAgentDraftIfUnchanged(HttpServletRequest request, @PathVariable String agentId,
                                                              @PathVariable Long configVersionId,
                                                              @RequestBody Map<String, Object> body) {
        String revision = checkedDraftRevision(body);
        AgentDraftOwner owner = authorizeAgentDraft(agentId, PlatformPermissions.AGENT_PUBLISH);
        agentBindingGuard.revalidateForPublish(request, agentId, configVersionId);
        ResponseEntity<Object> response = verifyAgentDraftResponse(agentId, owner, agentDraftGateway.publish(
                agentId, owner.projectId(), owner.projectCode(), revision, configVersionId, owner.session()));
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    private String checkedDraftRevision(Map<String, Object> body) {
        if (body == null || !body.keySet().equals(java.util.Set.of("baseRevision"))
                || !(body.get("baseRevision") instanceof String revision) || !revision.matches("[a-f0-9]{64}")) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "Agent draft revision is required");
        }
        return revision;
    }

    private AgentDraftOwner authorizeAgentDraft(String agentId, String permission) {
        if (runtimeManagementAccess == null || agentDraftGateway == null) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Agent draft service is unavailable");
        }
        PlatformAuthenticatedSession session = requireRuntimePermission(permission);
        ResponseEntity<Object> current = runtimeProxyClient.getAgent(agentId);
        if (current == null) throw new org.springframework.web.server.ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        if (!current.getStatusCode().is2xxSuccessful()) throw new org.springframework.web.server.ResponseStatusException(current.getStatusCode());
        requireRuntimeResponseProject(session, permission, current);
        if (!(current.getBody() instanceof Map<?, ?> agent) || !agentId.equals(agent.get("id"))
                || !agent.containsKey("projectId") || !agent.containsKey("projectCode")
                || agent.get("projectId") != null && !(agent.get("projectId") instanceof Number)
                || agent.get("projectCode") != null && !(agent.get("projectCode") instanceof String)) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_GATEWAY, "Agent owner response is invalid");
        }
        Long projectId = normalizedLong(agent.get("projectId"));
        String projectCode = normalizedText(agent.get("projectCode"));
        return new AgentDraftOwner(session, projectId, projectCode);
    }

    private ResponseEntity<Object> verifyAgentDraftResponse(String agentId, AgentDraftOwner owner, ResponseEntity<Object> response) {
        if (response == null) return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        if (!response.getStatusCode().is2xxSuccessful()) return response;
        if (!(response.getBody() instanceof Map<?, ?> result) || !agentId.equals(result.get("agentId"))
                || !result.containsKey("projectId") || !result.containsKey("projectCode")
                || result.get("projectId") != null && !(result.get("projectId") instanceof Number)
                || result.get("projectCode") != null && !(result.get("projectCode") instanceof String)
                || !java.util.Objects.equals(owner.projectId(), normalizedLong(result.get("projectId")))
                || !java.util.Objects.equals(owner.projectCode(), normalizedText(result.get("projectCode")))
                || !(result.get("revision") instanceof String revision) || !revision.matches("[a-f0-9]{64}")) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }
        return response;
    }

    private record AgentDraftOwner(PlatformAuthenticatedSession session, Long projectId, String projectCode) { }

    @PutMapping("/api/agents/{agentId}/config-versions/draft")
    public ResponseEntity<Object> saveAgentConfigDraft(HttpServletRequest request,
                                                       @PathVariable String agentId,
                                                       @RequestBody Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_WRITE);
            requireRuntimeResponseProject(
                    session, PlatformPermissions.AGENT_WRITE, runtimeProxyClient.getAgent(agentId));
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(com.enterprise.ai.common.agent.AgentDraftProtocol.revisionRequired());
    }

    @PostMapping("/api/agents/{agentId}/config-versions/{configVersionId}/publish")
    public ResponseEntity<Object> publishAgentConfigVersion(HttpServletRequest request,
                                                            @PathVariable String agentId,
                                                            @PathVariable Long configVersionId,
                                                            @RequestBody(required = false) Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_PUBLISH);
            requireRuntimeResponseProject(
                    session, PlatformPermissions.AGENT_PUBLISH, runtimeProxyClient.getAgent(agentId));
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(com.enterprise.ai.common.agent.AgentDraftProtocol.revisionRequired());
    }

    private Map<String, Object> stringKeyMap(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    private String normalizedText(Object value) {
        String text = value == null ? null : String.valueOf(value).trim();
        return StringUtils.hasText(text) ? text : null;
    }

    private Long normalizedLong(Object value) {
        if (value instanceof Number number) return number.longValue();
        try {
            return value == null || !StringUtils.hasText(String.valueOf(value))
                    ? null : Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    @PostMapping("/api/agents/{agentId}/config-versions/{configVersionId}/copy-to-draft")
    public ResponseEntity<Object> copyAgentConfigVersionToDraft(@PathVariable String agentId,
                                                                @PathVariable Long configVersionId) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_WRITE);
            requireRuntimeResponseProject(
                    session, PlatformPermissions.AGENT_WRITE, runtimeProxyClient.getAgent(agentId));
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(com.enterprise.ai.common.agent.AgentDraftProtocol.revisionRequired());
    }

    @GetMapping("/api/agents/{agentId}/workflow-freshness")
    public ResponseEntity<Object> getAgentWorkflowFreshness(@PathVariable String agentId) {
        PlatformAuthenticatedSession session = null;
        if (runtimeManagementAccess != null) {
            session = requireRuntimePermission(PlatformPermissions.AGENT_READ);
            ResponseEntity<Object> agent = runtimeProxyClient.getAgent(agentId);
            if (agent == null) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            requireRuntimeResponseProject(session, PlatformPermissions.AGENT_READ, agent);
            if (!agent.getStatusCode().is2xxSuccessful()) return agent;
        }
        ResponseEntity<Object> freshness = runtimeProxyClient.getAgentWorkflowFreshness(agentId);
        if (runtimeManagementAccess != null && freshness != null && freshness.getStatusCode().is2xxSuccessful()) {
            if (!(freshness.getBody() instanceof Map<?, ?> body) || !agentId.equals(body.get("agentId"))
                    || !body.containsKey("projectId") || !body.containsKey("projectCode")) {
                return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
            }
            requireRuntimeResponseProject(session, PlatformPermissions.AGENT_READ, freshness);
        }
        return freshness;
    }

    /**
     * Publishes a copy of the ACTIVE Agent config with stale Workflow tools moved
     * to their current published versions. Same grant and Skill/A2A attestation
     * as an ordinary Agent publish; Runtime rejects a changed ACTIVE config with 409.
     */
    @PostMapping("/api/agents/{agentId}/workflow-freshness/publish-latest")
    public ResponseEntity<Object> publishLatestAgentWorkflowVersions(HttpServletRequest request,
                                                                     @PathVariable String agentId,
                                                                     @RequestBody(required = false) Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_PUBLISH);
            requireRuntimeResponseProject(
                    session, PlatformPermissions.AGENT_PUBLISH, runtimeProxyClient.getAgent(agentId));
        }
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        Long expected = normalizedLong(body == null ? null : body.get("expectedActiveConfigVersionId"));
        runtimeBody.put("expectedActiveConfigVersionId", expected);
        runtimeBody.put("publishedBy", normalizedText(body == null ? null : body.get("publishedBy")));
        if (expected != null) {
            agentBindingGuard.revalidateForPublish(request, agentId, expected);
        }
        return runtimeProxyClient.publishLatestAgentWorkflowVersions(agentId, runtimeBody);
    }

    /**
     * Knowledge base → Agent in one step: Runtime creates and publishes the template
     * knowledge Q&A Workflow in the Agent's project and publishes the Agent with it.
     * Needs Agent and Workflow publish on that project plus knowledge read; with
     * attachToAgent=false it only prepares the Workflow and needs Agent write instead of publish.
     */
    @PostMapping("/api/agents/{agentId}/knowledge-qa")
    public ResponseEntity<Object> attachKnowledgeQaWorkflow(@PathVariable String agentId,
                                                            @RequestBody Map<String, Object> body) {
        // attachToAgent=false only prepares the Workflow; the config page adds it to the Agent draft.
        boolean attachToAgent = body == null || !Boolean.FALSE.equals(body.get("attachToAgent"));
        if (runtimeManagementAccess != null) {
            String agentPermission = attachToAgent ? PlatformPermissions.AGENT_PUBLISH : PlatformPermissions.AGENT_WRITE;
            PlatformAuthenticatedSession session = requireRuntimePermission(agentPermission);
            ResponseEntity<Object> agent = runtimeProxyClient.getAgent(agentId);
            requireRuntimeResponseProject(session, agentPermission, agent);
            requireRuntimeResponseProject(session, PlatformPermissions.WORKFLOW_PUBLISH, agent);
            requireRuntimePermission(PlatformPermissions.KNOWLEDGE_READ);
        }
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("attachToAgent", attachToAgent);
        runtimeBody.put("knowledgeBaseCode", normalizedText(body == null ? null : body.get("knowledgeBaseCode")));
        runtimeBody.put("knowledgeBaseName", normalizedText(body == null ? null : body.get("knowledgeBaseName")));
        runtimeBody.put("modelInstanceId", normalizedText(body == null ? null : body.get("modelInstanceId")));
        runtimeBody.put("publishedBy", normalizedText(body == null ? null : body.get("publishedBy")));
        return runtimeProxyClient.attachKnowledgeQaWorkflow(agentId, runtimeBody);
    }

    /**
     * Reasoning → fixed flow. Requests this Agent keeps answering by reasoning to one read-only
     * capability; a person can turn one into a direct-flow Workflow draft and then enable it.
     */
    @GetMapping("/api/agents/{agentId}/learned-flows")
    public ResponseEntity<Object> listLearnedFlows(@PathVariable String agentId,
                                                   @RequestParam(required = false) Integer days) {
        requireLearnedFlowAccess(agentId, PlatformPermissions.AGENT_READ, null);
        return runtimeProxyClient.listLearnedFlows(agentId, days);
    }

    /** 待确认流程：所有助手里重复出现、还没变成流程的只读请求。只返回当前用户能看的业务系统。 */
    @GetMapping("/api/learned-flows/pending")
    public ResponseEntity<Object> listPendingLearnedFlows(@RequestParam(required = false) String projectCode,
                                                          @RequestParam(required = false) Integer days) {
        String code = normalizedText(projectCode);
        PlatformAuthenticatedSession session = code == null
                ? requireRuntimePermission(PlatformPermissions.AGENT_READ)
                : requireRuntimeProject(PlatformPermissions.AGENT_READ, null, code);
        ResponseEntity<Object> response = runtimeProxyClient.listPendingLearnedFlows(code, days);
        if (runtimeManagementAccess == null || response == null || !(response.getBody() instanceof Collection<?> rows)) {
            return response;
        }
        List<Object> visible = new ArrayList<>();
        for (Object row : rows) {
            String rowProject = row instanceof Map<?, ?> map ? normalizedText(map.get("projectCode")) : null;
            if (runtimeManagementAccess.allowsProject(session, PlatformPermissions.AGENT_READ, rowProject)) {
                visible.add(row);
            }
        }
        return ResponseEntity.status(response.getStatusCode()).body(visible);
    }

    @PostMapping("/api/agents/{agentId}/learned-flows/draft")
    public ResponseEntity<Object> draftLearnedFlow(@PathVariable String agentId,
                                                   @RequestBody Map<String, Object> body) {
        requireLearnedFlowAccess(agentId, PlatformPermissions.AGENT_WRITE, PlatformPermissions.WORKFLOW_WRITE);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("sourceRef", normalizedText(body == null ? null : body.get("sourceRef")));
        return runtimeProxyClient.draftLearnedFlow(agentId, runtimeBody);
    }

    /** The person's confirmation: publishes the flow and the Agent with it, so it needs both publish rights. */
    @PostMapping("/api/agents/{agentId}/learned-flows/enable")
    public ResponseEntity<Object> enableLearnedFlow(@PathVariable String agentId,
                                                    @RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireLearnedFlowAccess(
                agentId, PlatformPermissions.AGENT_PUBLISH, PlatformPermissions.WORKFLOW_PUBLISH);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("sourceRef", normalizedText(body == null ? null : body.get("sourceRef")));
        String actor = session != null && session.user() != null && StringUtils.hasText(session.user().getUsername())
                ? session.user().getUsername().trim()
                : null;
        if (actor == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "platform session is required");
        }
        runtimeBody.put("publishedBy", actor);
        return runtimeProxyClient.enableLearnedFlow(agentId, runtimeBody);
    }

    /**
     * Wraps accepted HTTP APIs of one project as single-call Workflows (optionally published) so they can
     * be added to the employee publication and used by the assistant.
     */
    @PostMapping("/api/workflows/http-api-flows")
    public ResponseEntity<Object> generateHttpApiFlows(@RequestBody Map<String, Object> body) {
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        Long projectId = safeBody.get("projectId") instanceof Number number ? number.longValue() : null;
        String projectCode = normalizedText(safeBody.get("projectCode"));
        boolean publish = Boolean.TRUE.equals(safeBody.get("publish"));
        PlatformAuthenticatedSession session = requireRuntimeProject(PlatformPermissions.WORKFLOW_WRITE, projectId, projectCode);
        if (session == null || session.user() == null || !StringUtils.hasText(session.user().getUsername())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "platform session is required");
        }
        if (publish) {
            requireRuntimeProject(PlatformPermissions.WORKFLOW_PUBLISH, projectId, projectCode);
        }
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectId", projectId);
        runtimeBody.put("projectCode", projectCode);
        runtimeBody.put("apis", safeBody.get("apis"));
        runtimeBody.put("publish", publish);
        runtimeBody.put("publishedBy", session.user().getUsername().trim());
        return runtimeProxyClient.generateHttpApiFlows(runtimeBody);
    }

    /**
     * 每个业务系统的自动评测汇总：最近几次的通过率、耗时和最近一次没通过的问题。只返回当前用户能评测的系统。
     */
    @GetMapping("/api/runtime/project-evals")
    public ResponseEntity<Map<String, Object>> projectEvalSummary(@RequestParam(required = false) String projectCode) {
        String code = normalizedText(projectCode);
        PlatformAuthenticatedSession session = code == null
                ? requireRuntimePermission(PlatformPermissions.AGENT_EVALUATE)
                : requireRuntimeProject(PlatformPermissions.AGENT_EVALUATE, null, code);
        ResponseEntity<Map<String, Object>> response = runtimeProxyClient.projectEvalSummary(code);
        if (runtimeManagementAccess == null || response == null || response.getBody() == null
                || !(response.getBody().get("projects") instanceof Collection<?> rows)) {
            return response;
        }
        List<Object> visible = new ArrayList<>();
        for (Object row : rows) {
            Object setting = row instanceof Map<?, ?> map ? map.get("setting") : null;
            String rowProject = setting instanceof Map<?, ?> values ? normalizedText(values.get("projectCode")) : null;
            if (runtimeManagementAccess.allowsProject(session, PlatformPermissions.AGENT_EVALUATE, rowProject)) {
                visible.add(row);
            }
        }
        Map<String, Object> body = new LinkedHashMap<>(response.getBody());
        body.put("projects", visible);
        return ResponseEntity.status(response.getStatusCode()).body(body);
    }

    @GetMapping("/api/runtime/project-evals/{projectCode}/setting")
    public ResponseEntity<Object> projectEvalSetting(@PathVariable String projectCode) {
        requireRuntimeProject(PlatformPermissions.AGENT_EVALUATE, null, projectCode);
        return runtimeProxyClient.projectEvalSetting(projectCode);
    }

    /** 选择评测的助手和只读评测账号要能改助手，也要能评测。 */
    @PutMapping("/api/runtime/project-evals/{projectCode}/setting")
    public ResponseEntity<Object> saveProjectEvalSetting(HttpServletRequest request, @PathVariable String projectCode,
                                                         @RequestBody Map<String, Object> body) {
        requireRuntimeProject(PlatformPermissions.AGENT_EVALUATE, null, projectCode);
        requireRuntimeProject(PlatformPermissions.AGENT_WRITE, null, projectCode);
        Map<String, Object> safe = new LinkedHashMap<>();
        Map<String, Object> source = body == null ? Map.of() : body;
        if (Boolean.TRUE.equals(source.get("autoEnableReadonlyFlows"))) {
            // Auto-enabling publishes flows and the assistant with them, the same rights as enabling one by hand.
            requireRuntimeProject(PlatformPermissions.AGENT_PUBLISH, null, projectCode);
            requireRuntimeProject(PlatformPermissions.WORKFLOW_PUBLISH, null, projectCode);
        }
        for (String field : List.of("agentId", "evalUserId", "tenantId", "enabled", "runHour", "questionCount",
                "autoEnableReadonlyFlows")) {
            if (source.containsKey(field)) safe.put(field, source.get(field));
        }
        safe.put("updatedBy", consoleActor(request));
        return runtimeProxyClient.saveProjectEvalSetting(projectCode, safe);
    }

    @PostMapping("/api/runtime/project-evals/{projectCode}/questions")
    public ResponseEntity<Object> generateProjectEvalQuestions(HttpServletRequest request,
                                                               @PathVariable String projectCode) {
        requireRuntimeProject(PlatformPermissions.AGENT_EVALUATE, null, projectCode);
        return runtimeProxyClient.generateProjectEvalQuestions(projectCode, Map.of("actor", consoleActor(request)));
    }

    @PostMapping("/api/runtime/project-evals/{projectCode}/runs")
    public ResponseEntity<Object> runProjectEval(HttpServletRequest request, @PathVariable String projectCode) {
        requireRuntimeProject(PlatformPermissions.AGENT_EVALUATE, null, projectCode);
        return runtimeProxyClient.runProjectEval(projectCode, Map.of("actor", consoleActor(request)));
    }

    /**
     * 给没有员工账号同步过来的系统（只通过 HTTP API 接入的系统）创建平台评测账号，并设为这个系统的评测账号。
     * 这个账号只能调用系统发布给员工的只读能力。
     */
    @PostMapping("/api/runtime/project-evals/{projectCode}/platform-account")
    public ResponseEntity<Object> createProjectEvalPlatformAccount(HttpServletRequest request,
                                                                   @PathVariable String projectCode) {
        requireRuntimeProject(PlatformPermissions.AGENT_EVALUATE, null, projectCode);
        requireRuntimeProject(PlatformPermissions.AGENT_WRITE, null, projectCode);
        if (employeeProtocol == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "员工能力服务不可用");
        }
        String account;
        try {
            account = employeeProtocol.ensurePlatformEvalAccount("default", projectCode);
        } catch (com.enterprise.ai.control.mcp.domain.McpDomainException refused) {
            return ResponseEntity.badRequest().body(Map.of("code", refused.code(), "message", refused.getMessage()));
        }
        Map<String, Object> safe = new LinkedHashMap<>();
        safe.put("evalUserId", account);
        safe.put("tenantId", "");
        safe.put("updatedBy", consoleActor(request));
        return runtimeProxyClient.saveProjectEvalSetting(projectCode, safe);
    }

    /** Intranet hosts the platform may call. Opening the internal network is a platform administrator's decision. */
    @GetMapping("/api/platform/http-egress-hosts")
    public ResponseEntity<Object> listHttpEgressHosts() {
        requireRuntimePermission(PlatformPermissions.PLATFORM_ADMIN);
        return runtimeProxyClient.listHttpEgressHosts();
    }

    @PostMapping("/api/platform/http-egress-hosts")
    public ResponseEntity<Object> addHttpEgressHost(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        requireRuntimePermission(PlatformPermissions.PLATFORM_ADMIN);
        Map<String, Object> safe = new LinkedHashMap<>();
        safe.put("host", body == null ? null : body.get("host"));
        if (body != null && body.get("port") != null) {
            safe.put("port", body.get("port"));
        }
        if (body != null && body.get("projectCode") != null) {
            safe.put("projectCode", body.get("projectCode"));
        }
        safe.put("note", body == null ? null : body.get("note"));
        safe.put("createdBy", consoleActor(request));
        return runtimeProxyClient.addHttpEgressHost(safe);
    }

    @DeleteMapping("/api/platform/http-egress-hosts/{id}")
    public ResponseEntity<Object> removeHttpEgressHost(@PathVariable Long id) {
        requireRuntimePermission(PlatformPermissions.PLATFORM_ADMIN);
        return runtimeProxyClient.removeHttpEgressHost(id);
    }

    private String consoleActor(HttpServletRequest request) {
        Object candidate = request == null ? null
                : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        if (!(candidate instanceof PlatformAuthenticatedSession session) || session.user() == null) {
            return "platform:unknown";
        }
        PlatformPrincipal user = session.user();
        return "platform:" + user.getId() + ":" + (StringUtils.hasText(user.getUsername())
                ? user.getUsername().trim() : "unknown");
    }

    /** 凭据更新后，让这个系统已发布的只读流程用上新凭据；写入流程仍需重新发布。 */
    @PostMapping("/api/workflows/http-api-flows/credential-refresh")
    public ResponseEntity<Object> refreshHttpApiFlowCredential(@RequestBody Map<String, Object> body) {
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        Long projectId = safeBody.get("projectId") instanceof Number number ? number.longValue() : null;
        String projectCode = normalizedText(safeBody.get("projectCode"));
        if (projectId == null || projectCode == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "projectId 和 projectCode 必填");
        }
        requireRuntimeProject(PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, projectId, projectCode);
        requireRuntimeProject(PlatformPermissions.WORKFLOW_PUBLISH, projectId, projectCode);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectId", projectId);
        runtimeBody.put("projectCode", projectCode);
        return runtimeProxyClient.refreshHttpApiFlowCredential(runtimeBody);
    }

    /** 用这个系统助手的模型给 API 起中文名，只返回建议，不创建任何东西。 */
    @PostMapping("/api/workflows/http-api-flows/names")
    public ResponseEntity<Object> suggestHttpApiFlowNames(@RequestBody Map<String, Object> body) {
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        Long projectId = safeBody.get("projectId") instanceof Number number ? number.longValue() : null;
        String projectCode = normalizedText(safeBody.get("projectCode"));
        if (projectCode == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "projectCode 必填");
        }
        requireRuntimeProject(PlatformPermissions.WORKFLOW_WRITE, projectId, projectCode);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projectCode", projectCode);
        runtimeBody.put("apiIds", safeBody.get("apiIds"));
        return runtimeProxyClient.suggestHttpApiFlowNames(runtimeBody);
    }

    private PlatformAuthenticatedSession requireLearnedFlowAccess(String agentId, String agentPermission,
                                                                  String workflowPermission) {
        if (runtimeManagementAccess == null) {
            return null;
        }
        PlatformAuthenticatedSession session = requireRuntimePermission(agentPermission);
        ResponseEntity<Object> agent = runtimeProxyClient.getAgent(agentId);
        requireRuntimeResponseProject(session, agentPermission, agent);
        if (workflowPermission != null) {
            requireRuntimeResponseProject(session, workflowPermission, agent);
        }
        return session;
    }

    /**
     * Workflows retrieving from the given knowledge bases. Workflows and Agents
     * outside the caller's readable projects are withheld and only counted.
     */
    @GetMapping("/api/workflows/knowledge-usage")
    public ResponseEntity<Object> listKnowledgeUsage(@RequestParam List<String> knowledgeBaseCodes) {
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.WORKFLOW_READ);
        ResponseEntity<Object> response = runtimeProxyClient.listKnowledgeUsage(knowledgeBaseCodes);
        if (runtimeManagementAccess == null || response == null || !response.getStatusCode().is2xxSuccessful()
                || !(response.getBody() instanceof Collection<?> usages)) {
            return response;
        }
        List<Object> filtered = new java.util.ArrayList<>();
        for (Object usage : usages) {
            if (!(usage instanceof Map<?, ?> row)) continue;
            Map<String, Object> visibleUsage = stringKeyMap(row);
            List<Object> workflows = new java.util.ArrayList<>();
            int hidden = 0;
            if (row.get("workflows") instanceof Collection<?> rows) {
                for (Object candidate : rows) {
                    if (!(candidate instanceof Map<?, ?> workflow) || !runtimeManagementAccess.allowsProject(
                            session, PlatformPermissions.WORKFLOW_READ, normalizedText(workflow.get("projectCode")))) {
                        hidden++;
                        continue;
                    }
                    Map<String, Object> visibleWorkflow = stringKeyMap(workflow);
                    List<Object> agents = new java.util.ArrayList<>();
                    if (workflow.get("agents") instanceof Collection<?> agentRows) {
                        for (Object agent : agentRows) {
                            if (agent instanceof Map<?, ?> agentRow && runtimeManagementAccess.allowsProject(
                                    session, PlatformPermissions.AGENT_READ, normalizedText(agentRow.get("projectCode")))) {
                                agents.add(agentRow);
                            }
                        }
                    }
                    visibleWorkflow.put("agents", agents);
                    workflows.add(visibleWorkflow);
                }
            }
            visibleUsage.put("workflows", workflows);
            visibleUsage.put("hiddenWorkflowCount", hidden);
            filtered.add(visibleUsage);
        }
        return ResponseEntity.status(response.getStatusCode()).body(filtered);
    }

    /**
     * Agents whose ACTIVE config runs this Workflow. Rows for Agents outside the
     * caller's AGENT_READ projects are withheld and only counted.
     */
    @GetMapping("/api/workflows/{workflowId}/agent-references")
    public ResponseEntity<Object> listWorkflowAgentReferences(@PathVariable String workflowId) {
        PlatformAuthenticatedSession session = null;
        if (runtimeManagementAccess != null) {
            session = requireRuntimePermission(PlatformPermissions.WORKFLOW_READ);
            requireRuntimeResponseProject(
                    session, PlatformPermissions.WORKFLOW_READ, runtimeProxyClient.getWorkflow(workflowId));
        }
        ResponseEntity<Object> response = runtimeProxyClient.listWorkflowAgentReferences(workflowId);
        if (runtimeManagementAccess == null || response == null || !response.getStatusCode().is2xxSuccessful()
                || !(response.getBody() instanceof Map<?, ?> payload)) {
            return response;
        }
        Map<String, Object> filtered = stringKeyMap(payload);
        List<Object> visible = new java.util.ArrayList<>();
        int hidden = 0;
        int stale = 0;
        if (payload.get("agents") instanceof Collection<?> agents) {
            for (Object row : agents) {
                if (row instanceof Map<?, ?> agent && runtimeManagementAccess.allowsProject(
                        session, PlatformPermissions.AGENT_READ, normalizedText(agent.get("projectCode")))) {
                    visible.add(agent);
                    if (Boolean.TRUE.equals(agent.get("stale"))) stale++;
                } else {
                    hidden++;
                }
            }
        }
        filtered.put("agents", visible);
        filtered.put("staleCount", stale);
        filtered.put("hiddenAgentCount", hidden);
        return ResponseEntity.status(response.getStatusCode()).body(filtered);
    }

    @PostMapping("/api/runtime/debug-sessions")
    public ResponseEntity<Object> createRuntimeDebugSession(@RequestBody Map<String, Object> body) {
        return debugSessionGateway.create(body);
    }

    @GetMapping("/api/runtime/debug-sessions/{sessionId}")
    public ResponseEntity<Object> getRuntimeDebugSession(@PathVariable String sessionId) {
        return debugSessionGateway.get(sessionId);
    }

    @GetMapping("/api/runtime/debug-sessions/by-creation-key/{key}")
    public ResponseEntity<Object> getRuntimeDebugSessionByCreationKey(@PathVariable String key) {
        return debugSessionGateway.getByCreationKey(key);
    }

    @PostMapping("/api/runtime/debug-sessions/{sessionId}/submit")
    public ResponseEntity<Object> submitRuntimeDebugSession(@PathVariable String sessionId,
                                                            @RequestBody Map<String, Object> body) {
        return debugSessionGateway.submit(sessionId, body);
    }

    @PostMapping("/api/runtime/debug-sessions/{sessionId}/cancel")
    public ResponseEntity<Object> cancelRuntimeDebugSession(@PathVariable String sessionId) {
        return debugSessionGateway.cancel(sessionId);
    }

    @PostMapping(value = "/api/runtime/debug-sessions/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> createRuntimeDebugSessionStream(
            @RequestBody Map<String, Object> body) {
        return debugSessionGateway.streamCreate(body);
    }

    @PostMapping(value = "/api/runtime/debug-sessions/{sessionId}/submit/stream",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> submitRuntimeDebugSessionStream(
            @PathVariable String sessionId,
            @RequestBody Map<String, Object> body) {
        return debugSessionGateway.streamSubmit(sessionId, body);
    }

    @GetMapping("/api/runtime/interactions/human-approvals")
    public ResponseEntity<Object> listHumanApprovals(@RequestParam(required = false) String agentId,
                                                     @RequestParam(required = false) String userId,
                                                     @RequestParam(defaultValue = "50") int limit) {
        if (StringUtils.hasText(agentId) && runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_DEBUG);
            requireRuntimeResponseProject(
                    session, PlatformPermissions.AGENT_DEBUG, runtimeProxyClient.getAgent(agentId));
        } else {
            requireRuntimeProject(PlatformPermissions.AGENT_DEBUG, null, null);
        }
        return runtimeProxyClient.listHumanApprovals(agentId, userId, limit);
    }

    private Map<String, Object> attestedEvalBody(HttpServletRequest request,
                                                 Map<String, Object> body) {
        Object candidate = request == null ? null
                : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        if (!(candidate instanceof PlatformAuthenticatedSession session) || session.user() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Platform session is required for EvalOps");
        }
        Map<String, Object> safe = body == null ? new LinkedHashMap<>() : new LinkedHashMap<>(body);
        for (String field : List.of(
                "tenantId", "createdBy", "targetSnapshotId", "targetFingerprint",
                "evaluationPolicy", "evalContext", "__runtimeEvalExecutionContext")) {
            safe.remove(field);
        }
        Object variants = safe.get("variants");
        if (variants instanceof Collection<?> values) {
            List<Map<String, Object>> sanitized = new ArrayList<>();
            for (Object value : values) {
                if (!(value instanceof Map<?, ?> raw)) continue;
                Map<String, Object> variant = new LinkedHashMap<>();
                for (String field : List.of("key", "variantKey", "displayName", "role", "configVersionId", "workflowVersionId")) {
                    if (raw.containsKey(field)) variant.put(field, raw.get(field));
                }
                sanitized.add(variant);
            }
            safe.put("variants", sanitized);
        }
        safe.put("tenantId", "default");
        PlatformPrincipal user = session.user();
        String username = StringUtils.hasText(user.getUsername()) ? user.getUsername().trim() : "unknown";
        safe.put("createdBy", "platform:" + user.getId() + ":" + username);
        return safe;
    }

    private static List<Map<String, Object>> toGatewayAgentItems(Object runtimeBody) {
        List<Map<String, Object>> agents = new ArrayList<>();
        for (Object value : extractItems(runtimeBody)) {
            if (!(value instanceof Map<?, ?> source)) {
                continue;
            }
            if (!isGatewayAgentEnabled(source) || !isCatalogVisible(source.get("visibility"))) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", source.get("id"));
            item.put("keySlug", source.get("keySlug"));
            item.put("name", source.get("name"));
            item.put("projectCode", source.get("projectCode"));
            item.put("visibility", source.get("visibility"));
            agents.add(item);
        }
        return agents;
    }

    private static Collection<?> extractItems(Object body) {
        if (body instanceof Collection<?> items) {
            return items;
        }
        if (body instanceof Map<?, ?> map) {
            for (String key : List.of("data", "records", "items", "agents")) {
                Object value = map.get(key);
                if (value instanceof Collection<?> items) {
                    return items;
                }
            }
        }
        return List.of();
    }

    private static boolean isGatewayAgentEnabled(Map<?, ?> agent) {
        Object enabled = agent.get("enabled");
        return enabled == null || Boolean.TRUE.equals(enabled)
                || "true".equalsIgnoreCase(String.valueOf(enabled));
    }

    private static boolean isCatalogVisible(Object visibility) {
        if (visibility == null || String.valueOf(visibility).isBlank()) {
            return true;
        }
        return !"PRIVATE".equalsIgnoreCase(String.valueOf(visibility).trim());
    }

    /**
     * Prefer the server-attested Cookie or Bearer login via the internal Runtime contract.
     * Without a platform login, forward to public Runtime execute with userTrusted=false
     * (body userId is business data only and never becomes ACL identity).
     */
    private ResponseEntity<Map<String, Object>> executeAgentWithServerIdentity(
            String authorization,
            Map<String, Object> body,
            boolean detailed) {
        Map<String, Object> safeBody = body == null ? new LinkedHashMap<>() : new LinkedHashMap<>(body);
        // Never accept client-injected trust envelopes on the public surface.
        safeBody.remove("__workflowExecutionIdentity");
        safeBody.remove("trustedIdentity");
        safeBody.remove("_trustedUserId");

        Optional<PlatformPrincipal> user = authenticatedAgentUser(authorization);
        attestDebugTarget(safeBody, user);
        if (user.isPresent() && trustedExecutionGateway != null) {
            String trustedUserId = trustedAgentUserId(user.get());
            attestPlatformAgentContext(safeBody, trustedUserId);
            ResponseEntity<Map<String, Object>> trusted =
                    trustedExecutionGateway.executeTrusted(safeBody, "AGENT", trustedUserId);
            if (!detailed) {
                return trusted;
            }
            // Detailed public route historically hit /execute/detailed; when identity is trusted,
            // reuse the same result envelope (steps may be absent — acceptable fail-closed tradeoff).
            return trusted;
        }
        if (detailed) {
            return runtimeProxyClient.executeAgentDetailed(safeBody);
        }
        return runtimeProxyClient.executeAgent(safeBody);
    }

    private ResponseEntity<StreamingResponseBody> executeAgentStreamWithServerIdentity(
            String authorization,
            Map<String, Object> body) {
        if (runtimeAgentStreamProxy == null) {
            throw new IllegalStateException("Runtime stream proxy is not configured");
        }
        Map<String, Object> safeBody = body == null ? new LinkedHashMap<>() : new LinkedHashMap<>(body);
        safeBody.remove("__workflowExecutionIdentity");
        safeBody.remove("trustedIdentity");
        safeBody.remove("_trustedUserId");
        Optional<PlatformPrincipal> user = authenticatedAgentUser(authorization);
        attestDebugTarget(safeBody, user);
        StreamingResponseBody stream;
        if (user.isPresent() && trustedExecutionGateway != null) {
            String trustedUserId = trustedAgentUserId(user.get());
            attestPlatformAgentContext(safeBody, trustedUserId);
            stream = outputStream -> trustedExecutionGateway.streamTrusted(
                    safeBody, "AGENT", trustedUserId, outputStream, SseStreamRelay.passthrough());
        } else {
            stream = outputStream -> runtimeAgentStreamProxy.stream(safeBody, outputStream);
        }
        return streamResponse(stream);
    }

    /**
     * A console user may debug an exact Agent config (including the unpublished draft) by sending
     * {@code debugConfigVersionId}. Only after the agent:debug check on the Agent's project is the
     * id forwarded under the Runtime-reserved key; client copies of that key are always dropped.
     */
    private void attestDebugTarget(Map<String, Object> safeBody, Optional<PlatformPrincipal> user) {
        safeBody.remove(DEBUG_CONFIG_VERSION_KEY);
        Object requested = safeBody.remove("debugConfigVersionId");
        Long configVersionId = positiveLong(requested);
        if (configVersionId == null) {
            return;
        }
        if (user.isEmpty() || trustedExecutionGateway == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Debugging a draft requires a console login");
        }
        PlatformAuthenticatedSession session = requireRuntimePermission(PlatformPermissions.AGENT_DEBUG);
        String agentId = normalizedText(safeBody.get("agentId"));
        if (!StringUtils.hasText(agentId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "agentId is required to debug a configuration");
        }
        requireAgentPayload(session, PlatformPermissions.AGENT_DEBUG, safeBody);
        safeBody.put(DEBUG_CONFIG_VERSION_KEY, configVersionId);
    }

    private static Long positiveLong(Object raw) {
        if (raw == null) return null;
        try {
            long value = raw instanceof Number number ? number.longValue() : Long.parseLong(String.valueOf(raw).trim());
            return value > 0 ? value : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private Optional<PlatformPrincipal> authenticatedAgentUser(String authorization) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            Object candidate = attributes.getRequest()
                    .getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
            return candidate instanceof PlatformAuthenticatedSession session
                    ? Optional.ofNullable(session.user()) : Optional.empty();
        }
        // Direct non-MVC callers retain the existing Bearer resolution contract.
        return bearerAuthService == null ? Optional.empty()
                : bearerAuthService.resolveBearerPrincipal(authorization);
    }

    private void attestPlatformAgentContext(Map<String, Object> body, String trustedUserId) {
        List<String> roles = List.of();
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                && attributes.getRequest().getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE)
                    instanceof PlatformAuthenticatedSession session) {
            roles = session.roles();
        }
        // The public platform entry uses the same default tenant as its signed identity.
        // Body and metadata must agree so neither can impersonate a caller's roles or tenant.
        Map<String, Object> attested = Map.of("tenantId", "default", "roles", roles, "userId", trustedUserId);
        body.putAll(attested);
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (body.get("metadata") instanceof Map<?, ?> supplied) {
            supplied.forEach((key, value) -> metadata.put(String.valueOf(key), value));
        }
        metadata.putAll(attested);
        body.put("metadata", metadata);
    }

    private String trustedAgentUserId(PlatformPrincipal user) {
        if (personalMemoryIdentityResolver == null) {
            // Compatibility path for narrow unit tests and legacy direct construction only.
            return String.valueOf(user.getId());
        }
        return personalMemoryIdentityResolver
                .resolveAttestedPlatformPrincipal(user, null, "default")
                .runtimeUserId();
    }

    private ResponseEntity<StreamingResponseBody> streamResponse(StreamingResponseBody stream) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache().noTransform())
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(stream);
    }
}
