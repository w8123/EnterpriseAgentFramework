package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.agent.AgentDraftProtocol;
import com.enterprise.ai.control.a2a.application.remoteagent.A2aRemoteBindingSnapshotAssembler;
import com.enterprise.ai.control.agentskill.AgentSkillBindingSnapshotAssembler;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.ControlAiCodingAccessGuard;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformBearerAuthService;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.util.List;
import java.util.Map;

import static com.enterprise.ai.control.runtime.ControlRuntimeExecutionAndEvalSupport.attestedEvalBody;
import static com.enterprise.ai.control.runtime.ControlRuntimeExecutionAndEvalSupport.consoleActor;
import static com.enterprise.ai.control.runtime.ControlRuntimeExecutionAndEvalSupport.requireEvalTargetPayload;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.requireLearnedFlowAccess;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.requireRuntimeBodyProject;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.requireRuntimePermission;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.requireRuntimeProject;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.requireRuntimeResponseProject;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.requireWorkflowPayload;

@RestController
public class ControlRuntimePublicController {

    /** Runtime-reserved body key for a Control-checked debug config (see RuntimeAgentExecutionService). */
    static final String DEBUG_CONFIG_VERSION_KEY = "__debugConfigVersionId";

    final RuntimeProxyClient runtimeProxyClient;
    final ControlAiCodingAccessGuard aiCodingAccessGuard;
    final RuntimeAgentStreamProxy runtimeAgentStreamProxy;
    final RuntimeTrustedAgentExecutionGateway trustedExecutionGateway;
    final PlatformBearerAuthService bearerAuthService;
    final PersonalMemoryIdentityResolver personalMemoryIdentityResolver;
    final RuntimeAgentBindingGuard agentBindingGuard;
    RuntimeManagementAccess runtimeManagementAccess;
    RuntimeWorkflowReleaseGateway workflowReleaseGateway;
    RuntimeDebugSessionGateway debugSessionGateway;
    RuntimeTrustedRunOpsReplayGateway runOpsReplayGateway;
    RuntimeAgentDraftGateway agentDraftGateway;
    RuntimePageAssistantAttachmentGateway pageAssistantAttachmentGateway;
    ControlPageAssistantSmokeGateway pageAssistantSmokeGateway;
    McpEmployeeProtocolService employeeProtocol;
    WorkflowExternalApiAccessService workflowExternalApiAccessService;

    @Autowired(required = false)
    void setWorkflowExternalApiAccessService(WorkflowExternalApiAccessService service) {
        this.workflowExternalApiAccessService = service;
    }

    @Autowired(required = false)
    void setEmployeeProtocol(McpEmployeeProtocolService service) {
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
    void setA2aRemoteBindingSnapshotAssembler(A2aRemoteBindingSnapshotAssembler assembler) {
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

    @PostMapping("/api/runtime/agents/execute")
    public ResponseEntity<Map<String, Object>> executeAgent(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return ControlRuntimeExecutionAndEvalSupport.executeAgentWithServerIdentity(this, authorization, body, false);
    }

    @PostMapping("/api/runtime/agents/execute/detailed")
    public ResponseEntity<Map<String, Object>> executeAgentDetailed(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return ControlRuntimeExecutionAndEvalSupport.executeAgentWithServerIdentity(this, authorization, body, true);
    }

    @PostMapping(value = "/api/runtime/agents/execute/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> executeAgentStream(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody Map<String, Object> body) {
        return ControlRuntimeExecutionAndEvalSupport.executeAgentStreamWithServerIdentity(this, authorization, body);
    }

    @DeleteMapping("/api/runtime/agents/sessions/{sessionId}")
    public ResponseEntity<Void> clearAgentSession(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable String sessionId) {
        return ControlRuntimeExecutionAndEvalSupport.clearAgentSession(this, authorization, sessionId);
    }

    @GetMapping("/api/runtime/agents/route-evaluation")
    public ResponseEntity<Map<String, Object>> routeEvaluation(
            @RequestParam(defaultValue = "30") int days) {
        requireRuntimeProject(this, PlatformPermissions.AGENT_EVALUATE, null, null);
        return runtimeProxyClient.routeEvaluation(days);
    }

    @GetMapping("/api/traces/{traceId}")
    public ResponseEntity<Map<String, Object>> getTrace(@PathVariable String traceId) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.RUNOPS_READ);
        ResponseEntity<Map<String, Object>> response = runtimeProxyClient.getTrace(traceId);
        requireRuntimeResponseProject(this, session, PlatformPermissions.RUNOPS_READ, response);
        return response;
    }

    @GetMapping("/api/traces/recent")
    public ResponseEntity<Map<String, Object>> listRecentTraces(
            @RequestParam(required = false) String userId,
            @RequestParam(defaultValue = "30") int days,
            @RequestParam(defaultValue = "20") int limit) {
        requireRuntimeProject(this, PlatformPermissions.RUNOPS_READ, null, null);
        return runtimeProxyClient.listRecentTraces(userId, days, limit);
    }

    @GetMapping("/api/runops/traces/{traceId}")
    public ResponseEntity<Map<String, Object>> runOpsDetail(@PathVariable String traceId) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.RUNOPS_READ);
        ResponseEntity<Map<String, Object>> response = runtimeProxyClient.runOpsDetail(traceId);
        requireRuntimeResponseProject(this, session, PlatformPermissions.RUNOPS_READ, response);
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
        requireRuntimeProject(this, PlatformPermissions.RUNOPS_READ, null, projectCode);
        return runtimeProxyClient.runOpsRecent(
                projectCode, status, runType, entryType, agentId, userId, keyword, limit, days);
    }

    /** 业务系统内对话按人汇总（只有计数）；「AI 使用情况」经 Control 内部读取，这里按运行记录权限对外。 */
    @GetMapping("/api/runops/usage/embed-users")
    public ResponseEntity<List<Map<String, Object>>> runOpsEmbedUserUsage(
            @RequestParam(required = false) String projectCode,
            @RequestParam(defaultValue = "30") int days) {
        requireRuntimeProject(this, PlatformPermissions.RUNOPS_READ, null, projectCode);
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
        requireRuntimeProject(this, PlatformPermissions.RUNOPS_READ, null, projectCode);
        return runtimeProxyClient.runOpsDiagnostics(
                projectCode, status, runType, entryType, agentId, userId, keyword, limit, days);
    }

    @GetMapping("/api/runops/sessions/stats")
    public ResponseEntity<List<Map<String, Object>>> runOpsSessionStats(
            @RequestParam List<String> sessionIds,
            @RequestParam(defaultValue = "30") int days) {
        requireRuntimeProject(this, PlatformPermissions.RUNOPS_READ, null, null);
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
        return ControlRuntimeExecutionAndEvalSupport.listGuardDecisions(
                this, traceId, decisionType, targetKind, targetName, decision, from, to, limit);
    }

    @GetMapping("/api/runops/traces/{traceId}/compare/{candidateTraceId}")
    public ResponseEntity<Map<String, Object>> runOpsCompare(@PathVariable String traceId,
                                                             @PathVariable String candidateTraceId) {
        return ControlRuntimeExecutionAndEvalSupport.runOpsCompare(this, traceId, candidateTraceId);
    }

    @PostMapping("/api/runops/traces/{traceId}/replay")
    public ResponseEntity<Map<String, Object>> runOpsReplay(@PathVariable String traceId,
                                                            @RequestBody Map<String, Object> body) {
        return ControlRuntimeExecutionAndEvalSupport.runOpsReplay(this, traceId, body);
    }

    @PostMapping({"/api/v1/agents/{key}/chat", "/gateway/agents/{key}/chat"})
    public ResponseEntity<Object> gatewayAgentChat(@PathVariable String key,
                                                   @RequestBody(required = false) Map<String, Object> body) {
        return ControlRuntimeExecutionAndEvalSupport.gatewayAgentChat(this, key, body);
    }

    @GetMapping("/gateway/catalog")
    public ResponseEntity<Object> gatewayCatalog(@RequestParam(required = false) Long projectId) {
        return ControlRuntimeExecutionAndEvalSupport.gatewayCatalog(this, projectId);
    }

    @GetMapping("/api/workflows")
    public ResponseEntity<Object> listWorkflows(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String projectCode,
            @RequestParam(required = false) String workflowKind,
            @RequestParam(required = false) String definitionAuthority,
            @RequestParam(required = false) String status) {
        requireRuntimeProject(this, PlatformPermissions.WORKFLOW_READ, projectId, projectCode);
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
        requireRuntimeProject(this, PlatformPermissions.WORKFLOW_READ, projectId, projectCode);
        return runtimeProxyClient.searchWorkflows(
                projectId, projectCode, workflowKind, definitionAuthority,
                status, keyword, current, size);
    }

    @PostMapping("/api/workflows")
    public ResponseEntity<Object> createWorkflow(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.WORKFLOW_WRITE);
        requireRuntimeBodyProject(this, session, PlatformPermissions.WORKFLOW_WRITE, body);
        return runtimeProxyClient.createWorkflow(body);
    }

    @GetMapping("/api/workflows/{id}")
    public ResponseEntity<Object> getWorkflow(@PathVariable String id) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.WORKFLOW_READ);
        ResponseEntity<Object> response = runtimeProxyClient.getWorkflow(id);
        requireRuntimeResponseProject(this, session, PlatformPermissions.WORKFLOW_READ, response);
        return response;
    }

    @PutMapping("/api/workflows/{id}")
    public ResponseEntity<Object> updateWorkflow(@PathVariable String id,
                                                 @RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.updateWorkflow(this, id, body);
    }

    @PutMapping("/api/workflows/{id}/sdk-param-overrides")
    public ResponseEntity<Object> applySdkParamOverrides(@PathVariable String id,
                                                         @RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.applySdkParamOverrides(this, id, body);
    }

    @DeleteMapping("/api/workflows/{id}")
    public ResponseEntity<Object> deleteWorkflow(@PathVariable String id) {
        return ControlRuntimeGovernanceSupport.deleteWorkflow(this, id);
    }

    @GetMapping("/api/workflows/graph-node-types")
    public ResponseEntity<Object> graphNodeTypes() {
        requireRuntimePermission(this, PlatformPermissions.WORKFLOW_READ);
        return runtimeProxyClient.graphNodeTypes();
    }

    @PostMapping("/api/workflows/runtime-validation")
    public ResponseEntity<Object> validateWorkflowRuntime(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.WORKFLOW_READ);
        requireWorkflowPayload(this, session, PlatformPermissions.WORKFLOW_READ, body);
        return runtimeProxyClient.validateWorkflowRuntime(body);
    }

    @GetMapping("/api/workflows/{id}/working-copy")
    public ResponseEntity<Object> workflowWorkingCopy(@PathVariable String id) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.WORKFLOW_READ);
            requireRuntimeResponseProject(
                    this, session, PlatformPermissions.WORKFLOW_READ, runtimeProxyClient.getWorkflow(id));
        }
        return runtimeProxyClient.workflowWorkingCopy(id);
    }

    @PutMapping("/api/workflows/{id}/working-copy")
    public ResponseEntity<Object> saveWorkflowWorkingCopy(@PathVariable String id,
                                                          @RequestBody Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.WORKFLOW_WRITE);
            requireRuntimeResponseProject(
                    this, session, PlatformPermissions.WORKFLOW_WRITE, runtimeProxyClient.getWorkflow(id));
        }
        return runtimeProxyClient.saveWorkflowWorkingCopy(id, body);
    }

    @PostMapping("/api/workflows/studio/debug-node")
    public ResponseEntity<Object> debugWorkflowNode(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.WORKFLOW_DEBUG);
        requireWorkflowPayload(this, session, PlatformPermissions.WORKFLOW_DEBUG, body);
        return runtimeProxyClient.debugWorkflowNode(body);
    }

    @PostMapping("/api/workflows/studio/debug-run")
    public ResponseEntity<Object> debugWorkflowRun(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.WORKFLOW_DEBUG);
        requireWorkflowPayload(this, session, PlatformPermissions.WORKFLOW_DEBUG, body);
        return runtimeProxyClient.debugWorkflowRun(body);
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
    public ResponseEntity<Object> smokeTestWorkflowAiCodingPageAssistant(
            @PathVariable String workflowId,
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-ReachAI-Embed-Token", required = false) String pageToken) {
        return ControlRuntimeGovernanceSupport.smokeTestWorkflowAiCodingPageAssistant(this, workflowId, body, pageToken);
    }

    @GetMapping("/api/workflows/{workflowId}/versions")
    public ResponseEntity<Object> listWorkflowVersions(@PathVariable String workflowId) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.WORKFLOW_READ);
            requireRuntimeResponseProject(
                    this, session, PlatformPermissions.WORKFLOW_READ, runtimeProxyClient.getWorkflow(workflowId));
        }
        return runtimeProxyClient.listWorkflowVersions(workflowId);
    }

    @PostMapping("/api/workflows/{workflowId}/versions/publish")
    public ResponseEntity<Object> publishWorkflowVersion(@PathVariable String workflowId,
                                                         @RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.WORKFLOW_PUBLISH);
        requireRuntimeResponseProject(
                this, session, PlatformPermissions.WORKFLOW_PUBLISH, runtimeProxyClient.getWorkflow(workflowId));
        return workflowReleaseGateway.publish(workflowId, body, session);
    }

    @PostMapping("/api/workflows/{workflowId}/versions/validate")
    public ResponseEntity<Object> validateWorkflowVersion(@PathVariable String workflowId) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.WORKFLOW_WRITE);
            requireRuntimeResponseProject(
                    this, session, PlatformPermissions.WORKFLOW_WRITE, runtimeProxyClient.getWorkflow(workflowId));
        }
        return runtimeProxyClient.validateWorkflowVersion(workflowId);
    }

    @PostMapping("/api/workflows/{workflowId}/versions/{versionId}/rollback")
    public ResponseEntity<Object> rollbackWorkflowVersion(@PathVariable String workflowId,
                                                          @PathVariable Long versionId,
                                                          @RequestBody(required = false) Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.WORKFLOW_PUBLISH);
        requireRuntimeResponseProject(
                this, session, PlatformPermissions.WORKFLOW_PUBLISH, runtimeProxyClient.getWorkflow(workflowId));
        return workflowReleaseGateway.rollback(workflowId, versionId, body, session);
    }

    /** Read before syncing: the page copilot target, its revision and whether this Workflow is already attached. */
    @GetMapping("/api/workflows/{id}/page-assistant/attach-context")
    public ResponseEntity<Object> pageAssistantAttachContext(@PathVariable String id) {
        ResponseEntity<Object> response = platformPageAssistantAttachContext(id);
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    ResponseEntity<Object> platformPageAssistantAttachContext(String id) {
        return ControlRuntimeGovernanceSupport.platformPageAssistantAttachContext(this, id);
    }

    /** People and AI send the revision they read; the project and publisher come from Control, not the body. */
    @PostMapping("/api/workflows/{id}/page-assistant/attach-tool")
    public ResponseEntity<Object> attachPageAssistantWorkflowTool(@PathVariable String id,
                                                                  @RequestBody Map<String, Object> body) {
        return platformAttachPageAssistant(id, body);
    }

    ResponseEntity<Object> platformAttachPageAssistant(String id, Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.platformAttachPageAssistant(this, id, body);
    }

    @GetMapping("/api/workflows/credentials")
    public ResponseEntity<Object> listWorkflowCredentials(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String projectCode) {
        requireRuntimeProject(this, PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, projectId, projectCode);
        return runtimeProxyClient.listWorkflowCredentials(projectId, projectCode);
    }

    @PostMapping("/api/workflows/credentials")
    public ResponseEntity<Object> createWorkflowCredential(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(
                this, PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE);
        requireRuntimeBodyProject(this, session, PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, body);
        return runtimeProxyClient.createWorkflowCredential(body);
    }

    @PutMapping("/api/workflows/credentials/{id}")
    public ResponseEntity<Object> updateWorkflowCredential(@PathVariable Long id,
                                                           @RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.updateWorkflowCredential(this, id, body);
    }

    @DeleteMapping("/api/workflows/credentials/{id}")
    public ResponseEntity<Object> deleteWorkflowCredential(@PathVariable Long id) {
        return ControlRuntimeGovernanceSupport.deleteWorkflowCredential(this, id);
    }

    @GetMapping("/api/runtime/evals/v2/readiness")
    public ResponseEntity<Map<String, Object>> evalOpsReadiness() {
        requireRuntimePermission(this, PlatformPermissions.AGENT_EVALUATE);
        return runtimeProxyClient.evalOpsReadiness();
    }

    public ResponseEntity<Object> listEvalOpsDatasets(String targetId) {
        return listEvalOpsDatasets(targetId, null);
    }

    @GetMapping("/api/runtime/evals/v2/datasets")
    public ResponseEntity<Object> listEvalOpsDatasets(@RequestParam(required = false) String targetId,
                                                      @RequestParam(required = false) String targetType) {
        return ControlRuntimeExecutionAndEvalSupport.listEvalOpsDatasets(this, targetId, targetType);
    }

    @PostMapping("/api/runtime/evals/v2/datasets")
    public ResponseEntity<Object> createEvalOpsDataset(HttpServletRequest request,
                                                       @RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_EVALUATE);
        requireEvalTargetPayload(this, session, PlatformPermissions.AGENT_EVALUATE, body);
        return runtimeProxyClient.createEvalOpsDataset(attestedEvalBody(request, body));
    }

    @GetMapping("/api/runtime/evals/v2/datasets/{datasetId}")
    public ResponseEntity<Object> getEvalOpsDataset(@PathVariable Long datasetId) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_EVALUATE);
        ResponseEntity<Object> response = runtimeProxyClient.getEvalOpsDataset(datasetId);
        requireRuntimeResponseProject(this, session, PlatformPermissions.AGENT_EVALUATE, response);
        return response;
    }

    @PostMapping("/api/runtime/evals/v2/datasets/{datasetId}/versions")
    public ResponseEntity<Object> createEvalOpsDatasetVersion(
            HttpServletRequest request,
            @PathVariable Long datasetId,
            @RequestBody Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_EVALUATE);
            requireRuntimeResponseProject(
                    this, session, PlatformPermissions.AGENT_EVALUATE, runtimeProxyClient.getEvalOpsDataset(datasetId));
        }
        return runtimeProxyClient.createEvalOpsDatasetVersion(datasetId, attestedEvalBody(request, body));
    }

    @PostMapping("/api/runtime/evals/v2/datasets/{datasetId}/versions/from-trace")
    public ResponseEntity<Object> createEvalOpsDatasetVersionFromTrace(
            HttpServletRequest request,
            @PathVariable Long datasetId,
            @RequestBody Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_EVALUATE);
            requireRuntimeResponseProject(
                    this, session, PlatformPermissions.AGENT_EVALUATE, runtimeProxyClient.getEvalOpsDataset(datasetId));
        }
        return runtimeProxyClient.createEvalOpsDatasetVersionFromTrace(datasetId, attestedEvalBody(request, body));
    }

    @GetMapping("/api/runtime/evals/v2/dataset-versions/{versionId}")
    public ResponseEntity<Object> getEvalOpsDatasetVersion(@PathVariable Long versionId) {
        requireRuntimeProject(this, PlatformPermissions.AGENT_EVALUATE, null, null);
        return runtimeProxyClient.getEvalOpsDatasetVersion(versionId);
    }

    @GetMapping("/api/runtime/evals/v2/evaluator-suites")
    public ResponseEntity<Object> listEvalOpsEvaluatorSuites() {
        requireRuntimeProject(this, PlatformPermissions.AGENT_EVALUATE, null, null);
        return runtimeProxyClient.listEvalOpsEvaluatorSuites("default");
    }

    @PostMapping("/api/runtime/evals/v2/evaluator-suites")
    public ResponseEntity<Object> createEvalOpsEvaluatorSuite(
            HttpServletRequest request,
            @RequestBody Map<String, Object> body) {
        requireRuntimeProject(this, PlatformPermissions.AGENT_EVALUATE, null, null);
        return runtimeProxyClient.createEvalOpsEvaluatorSuite(attestedEvalBody(request, body));
    }

    public ResponseEntity<Object> listEvalOpsExperiments(String targetId) {
        return listEvalOpsExperiments(targetId, null);
    }

    @GetMapping("/api/runtime/evals/v2/experiments")
    public ResponseEntity<Object> listEvalOpsExperiments(@RequestParam(required = false) String targetId,
                                                         @RequestParam(required = false) String targetType) {
        return ControlRuntimeExecutionAndEvalSupport.listEvalOpsExperiments(this, targetId, targetType);
    }

    @PostMapping("/api/runtime/evals/v2/experiments")
    public ResponseEntity<Object> createEvalOpsExperiment(
            HttpServletRequest request,
            @RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_EVALUATE);
        requireEvalTargetPayload(this, session, PlatformPermissions.AGENT_EVALUATE, body);
        return runtimeProxyClient.createEvalOpsExperiment(attestedEvalBody(request, body));
    }

    @GetMapping("/api/runtime/evals/v2/experiments/{experimentId}")
    public ResponseEntity<Object> getEvalOpsExperiment(@PathVariable Long experimentId) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_EVALUATE);
        ResponseEntity<Object> response = runtimeProxyClient.getEvalOpsExperiment(experimentId);
        requireRuntimeResponseProject(this, session, PlatformPermissions.AGENT_EVALUATE, response);
        return response;
    }

    @GetMapping("/api/runtime/evals/v2/experiments/{experimentId}/items")
    public ResponseEntity<Object> listEvalOpsExperimentItems(
            @PathVariable Long experimentId,
            @RequestParam(required = false) Long variantId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int pageSize) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_EVALUATE);
            requireRuntimeResponseProject(
                    this, session, PlatformPermissions.AGENT_EVALUATE, runtimeProxyClient.getEvalOpsExperiment(experimentId));
        }
        return runtimeProxyClient.listEvalOpsExperimentItems(experimentId, variantId, page, pageSize);
    }

    @PostMapping("/api/runtime/evals/v2/experiments/{experimentId}/cancel")
    public ResponseEntity<Object> cancelEvalOpsExperiment(@PathVariable Long experimentId) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_EVALUATE);
            requireRuntimeResponseProject(
                    this, session, PlatformPermissions.AGENT_EVALUATE, runtimeProxyClient.getEvalOpsExperiment(experimentId));
        }
        return runtimeProxyClient.cancelEvalOpsExperiment(experimentId);
    }

    @GetMapping("/api/agents")
    public ResponseEntity<Object> listAgents(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String projectCode) {
        requireRuntimeProject(this, PlatformPermissions.AGENT_READ, projectId, projectCode);
        return runtimeProxyClient.listAgents(projectId, projectCode);
    }

    @GetMapping("/api/agents/statistics")
    public ResponseEntity<Object> getAgentStatistics(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String projectCode) {
        requireRuntimeProject(this, PlatformPermissions.AGENT_READ, projectId, projectCode);
        return runtimeProxyClient.getAgentStatistics(projectId, projectCode);
    }

    @PostMapping("/api/agents")
    public ResponseEntity<Object> createAgent(@RequestBody Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_WRITE);
        requireRuntimeBodyProject(this, session, PlatformPermissions.AGENT_WRITE, body);
        return runtimeProxyClient.createAgent(body);
    }

    @GetMapping("/api/agents/{id}")
    public ResponseEntity<Object> getAgent(@PathVariable String id) {
        PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_READ);
        ResponseEntity<Object> response = runtimeProxyClient.getAgent(id);
        requireRuntimeResponseProject(this, session, PlatformPermissions.AGENT_READ, response);
        return response;
    }

    @PutMapping("/api/agents/{id}")
    public ResponseEntity<Object> updateAgent(@PathVariable String id,
                                              @RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.updateAgent(this, id, body);
    }

    @DeleteMapping("/api/agents/{id}")
    public ResponseEntity<Object> deleteAgent(@PathVariable String id) {
        return ControlRuntimeGovernanceSupport.deleteAgent(this, id);
    }

    @GetMapping("/api/agents/{agentId}/config-versions")
    public ResponseEntity<Object> listAgentConfigVersions(@PathVariable String agentId) {
        return ControlRuntimeGovernanceSupport.listAgentConfigVersions(this, agentId);
    }

    /** Internal platform-tool entry; owner and binding facts are derived from the human console chain. */
    ResponseEntity<Object> platformAgentDraftContext(String agentId) {
        return ControlRuntimeGovernanceSupport.platformAgentDraftContext(this, agentId);
    }

    ResponseEntity<Object> platformAgentConfigVersions(String agentId) {
        return ControlRuntimeGovernanceSupport.platformAgentConfigVersions(this, agentId);
    }

    @GetMapping("/api/agents/{agentId}/config-versions/draft-context")
    public ResponseEntity<Object> agentDraftContext(@PathVariable String agentId) {
        ResponseEntity<Object> response = platformAgentDraftContext(agentId);
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    ResponseEntity<Object> platformAgentPublicationContext(String agentId, Long versionId, String revision) {
        return ControlRuntimeGovernanceSupport.platformAgentPublicationContext(this, agentId, versionId, revision);
    }

    ResponseEntity<Object> platformAgentPublishApproved(HttpServletRequest request, String agentId, Long versionId,
                                                        String revision, Long projectId, String projectCode,
                                                        Map<String, Long> workflowVersions) {
        return ControlRuntimeGovernanceSupport.platformAgentPublishApproved(
                this, request, agentId, versionId, revision, projectId, projectCode, workflowVersions);
    }

    @PutMapping("/api/agents/{agentId}/config-versions/draft-if-unchanged")
    public ResponseEntity<Object> saveAgentDraftIfUnchanged(HttpServletRequest request,
                                                            @PathVariable String agentId,
                                                            @RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.saveAgentDraftIfUnchanged(this, request, agentId, body);
    }

    ResponseEntity<Object> platformAgentDraftSave(HttpServletRequest request, String agentId,
                                                  String revision, Map<String, Object> changes) {
        return ControlRuntimeGovernanceSupport.platformAgentDraftSave(this, request, agentId, revision, changes);
    }

    @PostMapping("/api/agents/{agentId}/config-versions/{configVersionId}/copy-to-draft-if-unchanged")
    public ResponseEntity<Object> copyAgentDraftIfUnchanged(@PathVariable String agentId,
                                                            @PathVariable Long configVersionId,
                                                            @RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.copyAgentDraftIfUnchanged(this, agentId, configVersionId, body);
    }

    ResponseEntity<Object> platformAgentDraftCopy(String agentId, Long configVersionId, String revision) {
        return ControlRuntimeGovernanceSupport.platformAgentDraftCopy(this, agentId, configVersionId, revision);
    }

    @PostMapping("/api/agents/{agentId}/config-versions/{configVersionId}/publish-if-unchanged")
    public ResponseEntity<Object> publishAgentDraftIfUnchanged(HttpServletRequest request,
                                                               @PathVariable String agentId,
                                                               @PathVariable Long configVersionId,
                                                               @RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.publishAgentDraftIfUnchanged(
                this, request, agentId, configVersionId, body);
    }

    @PutMapping("/api/agents/{agentId}/config-versions/draft")
    public ResponseEntity<Object> saveAgentConfigDraft(HttpServletRequest request,
                                                       @PathVariable String agentId,
                                                       @RequestBody Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_WRITE);
            requireRuntimeResponseProject(
                    this, session, PlatformPermissions.AGENT_WRITE, runtimeProxyClient.getAgent(agentId));
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(AgentDraftProtocol.revisionRequired());
    }

    @PostMapping("/api/agents/{agentId}/config-versions/{configVersionId}/publish")
    public ResponseEntity<Object> publishAgentConfigVersion(HttpServletRequest request,
                                                            @PathVariable String agentId,
                                                            @PathVariable Long configVersionId,
                                                            @RequestBody(required = false) Map<String, Object> body) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_PUBLISH);
            requireRuntimeResponseProject(
                    this, session, PlatformPermissions.AGENT_PUBLISH, runtimeProxyClient.getAgent(agentId));
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(AgentDraftProtocol.revisionRequired());
    }

    @PostMapping("/api/agents/{agentId}/config-versions/{configVersionId}/copy-to-draft")
    public ResponseEntity<Object> copyAgentConfigVersionToDraft(@PathVariable String agentId,
                                                                @PathVariable Long configVersionId) {
        if (runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_WRITE);
            requireRuntimeResponseProject(
                    this, session, PlatformPermissions.AGENT_WRITE, runtimeProxyClient.getAgent(agentId));
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(AgentDraftProtocol.revisionRequired());
    }

    @GetMapping("/api/agents/{agentId}/workflow-freshness")
    public ResponseEntity<Object> getAgentWorkflowFreshness(@PathVariable String agentId) {
        return ControlRuntimeGovernanceSupport.getAgentWorkflowFreshness(this, agentId);
    }

    @PostMapping("/api/agents/{agentId}/workflow-freshness/publish-latest")
    public ResponseEntity<Object> publishLatestAgentWorkflowVersions(
            HttpServletRequest request,
            @PathVariable String agentId,
            @RequestBody(required = false) Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.publishLatestAgentWorkflowVersions(this, request, agentId, body);
    }

    @PostMapping("/api/agents/{agentId}/knowledge-qa")
    public ResponseEntity<Object> attachKnowledgeQaWorkflow(@PathVariable String agentId,
                                                            @RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.attachKnowledgeQaWorkflow(this, agentId, body);
    }

    @GetMapping("/api/agents/{agentId}/learned-flows")
    public ResponseEntity<Object> listLearnedFlows(@PathVariable String agentId,
                                                   @RequestParam(required = false) Integer days) {
        requireLearnedFlowAccess(this, agentId, PlatformPermissions.AGENT_READ, null);
        return runtimeProxyClient.listLearnedFlows(agentId, days);
    }

    @GetMapping("/api/learned-flows/pending")
    public ResponseEntity<Object> listPendingLearnedFlows(@RequestParam(required = false) String projectCode,
                                                          @RequestParam(required = false) Integer days) {
        return ControlRuntimeGovernanceSupport.listPendingLearnedFlows(this, projectCode, days);
    }

    @PostMapping("/api/agents/{agentId}/learned-flows/draft")
    public ResponseEntity<Object> draftLearnedFlow(@PathVariable String agentId,
                                                   @RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.draftLearnedFlow(this, agentId, body);
    }

    @PostMapping("/api/agents/{agentId}/learned-flows/enable")
    public ResponseEntity<Object> enableLearnedFlow(@PathVariable String agentId,
                                                    @RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.enableLearnedFlow(this, agentId, body);
    }

    @GetMapping("/api/flow-evolution/overview")
    public ResponseEntity<Object> flowEvolutionOverview(@RequestParam(required = false) String projectCode,
                                                        @RequestParam(required = false) Integer days,
                                                        @RequestParam(required = false) Boolean refresh) {
        return ControlRuntimeGovernanceSupport.flowEvolutionOverview(this, projectCode, days, refresh);
    }

    @PostMapping("/api/flow-evolution/crystallize")
    public ResponseEntity<Object> crystallizeFlowEvolution(@RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.crystallizeFlowEvolution(this, body);
    }

    @PutMapping("/api/flow-evolution/projects/{projectCode}/auto-enable")
    public ResponseEntity<Object> updateFlowEvolutionAutoEnable(HttpServletRequest request,
                                                                @PathVariable String projectCode,
                                                                @RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.updateFlowEvolutionAutoEnable(this, request, projectCode, body);
    }

    @PostMapping("/api/workflows/http-api-flows")
    public ResponseEntity<Object> generateHttpApiFlows(@RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.generateHttpApiFlows(this, body);
    }

    @GetMapping("/api/runtime/project-evals")
    public ResponseEntity<Map<String, Object>> projectEvalSummary(@RequestParam(required = false) String projectCode) {
        return ControlRuntimeExecutionAndEvalSupport.projectEvalSummary(this, projectCode);
    }

    @GetMapping("/api/runtime/project-evals/{projectCode}/setting")
    public ResponseEntity<Object> projectEvalSetting(@PathVariable String projectCode) {
        requireRuntimeProject(this, PlatformPermissions.AGENT_EVALUATE, null, projectCode);
        return runtimeProxyClient.projectEvalSetting(projectCode);
    }

    @PutMapping("/api/runtime/project-evals/{projectCode}/setting")
    public ResponseEntity<Object> saveProjectEvalSetting(HttpServletRequest request,
                                                         @PathVariable String projectCode,
                                                         @RequestBody Map<String, Object> body) {
        return ControlRuntimeExecutionAndEvalSupport.saveProjectEvalSetting(this, request, projectCode, body);
    }

    @PostMapping("/api/runtime/project-evals/{projectCode}/questions")
    public ResponseEntity<Object> generateProjectEvalQuestions(HttpServletRequest request,
                                                               @PathVariable String projectCode) {
        requireRuntimeProject(this, PlatformPermissions.AGENT_EVALUATE, null, projectCode);
        return runtimeProxyClient.generateProjectEvalQuestions(projectCode, Map.of("actor", consoleActor(request)));
    }

    @PostMapping("/api/runtime/project-evals/{projectCode}/runs")
    public ResponseEntity<Object> runProjectEval(HttpServletRequest request, @PathVariable String projectCode) {
        requireRuntimeProject(this, PlatformPermissions.AGENT_EVALUATE, null, projectCode);
        return runtimeProxyClient.runProjectEval(projectCode, Map.of("actor", consoleActor(request)));
    }

    @PostMapping("/api/runtime/project-evals/{projectCode}/platform-account")
    public ResponseEntity<Object> createProjectEvalPlatformAccount(HttpServletRequest request,
                                                                   @PathVariable String projectCode) {
        return ControlRuntimeExecutionAndEvalSupport.createProjectEvalPlatformAccount(this, request, projectCode);
    }

    @GetMapping("/api/platform/http-egress-hosts")
    public ResponseEntity<Object> listHttpEgressHosts() {
        requireRuntimePermission(this, PlatformPermissions.PLATFORM_ADMIN);
        return runtimeProxyClient.listHttpEgressHosts();
    }

    @PostMapping("/api/platform/http-egress-hosts")
    public ResponseEntity<Object> addHttpEgressHost(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.addHttpEgressHost(this, request, body);
    }

    @DeleteMapping("/api/platform/http-egress-hosts/{id}")
    public ResponseEntity<Object> removeHttpEgressHost(@PathVariable Long id) {
        requireRuntimePermission(this, PlatformPermissions.PLATFORM_ADMIN);
        return runtimeProxyClient.removeHttpEgressHost(id);
    }

    @PostMapping("/api/workflows/http-api-flows/credential-refresh")
    public ResponseEntity<Object> refreshHttpApiFlowCredential(@RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.refreshHttpApiFlowCredential(this, body);
    }

    @PostMapping("/api/workflows/http-api-flows/names")
    public ResponseEntity<Object> suggestHttpApiFlowNames(@RequestBody Map<String, Object> body) {
        return ControlRuntimeGovernanceSupport.suggestHttpApiFlowNames(this, body);
    }

    @GetMapping("/api/workflows/knowledge-usage")
    public ResponseEntity<Object> listKnowledgeUsage(@RequestParam List<String> knowledgeBaseCodes) {
        return ControlRuntimeGovernanceSupport.listKnowledgeUsage(this, knowledgeBaseCodes);
    }

    @GetMapping("/api/workflows/{workflowId}/agent-references")
    public ResponseEntity<Object> listWorkflowAgentReferences(@PathVariable String workflowId) {
        return ControlRuntimeGovernanceSupport.listWorkflowAgentReferences(this, workflowId);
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
            PlatformAuthenticatedSession session = requireRuntimePermission(this, PlatformPermissions.AGENT_DEBUG);
            requireRuntimeResponseProject(
                    this, session, PlatformPermissions.AGENT_DEBUG, runtimeProxyClient.getAgent(agentId));
        } else {
            requireRuntimeProject(this, PlatformPermissions.AGENT_DEBUG, null, null);
        }
        return runtimeProxyClient.listHumanApprovals(agentId, userId, limit);
    }
}
