package com.enterprise.ai.control.client.runtime;

import com.enterprise.ai.common.workflow.TraceWorkflowCandidateDrafts;
import com.enterprise.ai.common.resources.SdkAgentDependencies;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

@FeignClient(name = "reachai-runtime-proxy", url = "${services.runtime-service.url:http://localhost:18604}",
        configuration = RuntimeProxyInternalAuthFeignConfig.class)
public interface RuntimeProxyClient {
    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/api-market/connections/list", consumes = "application/json")
    ResponseEntity<Object> marketConnectionsList(
            @RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/api-market/connections/save", consumes = "application/json")
    ResponseEntity<Object> marketConnectionsSave(
            @RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/api-market/connections/options", consumes = "application/json")
    ResponseEntity<Object> marketConnectionsOptions(
            @RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/projects/{projectId}/agent-supervisor/workflow-tools/attach", consumes = "application/json")
    ResponseEntity<Object> attachProjectWorkflowToolSigned(@PathVariable("projectId") Long projectId,
            @RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);
    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/project-agent-config-drafts/context", consumes = "application/json")
    ResponseEntity<Object> projectAgentDraftContext(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/project-agent-config-drafts/versions", consumes = "application/json")
    ResponseEntity<Object> projectAgentConfigVersions(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/project-agent-config-drafts/save", consumes = "application/json")
    ResponseEntity<Object> saveProjectAgentDraft(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/project-agent-config-drafts/publish", consumes = "application/json")
    ResponseEntity<Object> publishProjectAgentDraft(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/workflow-releases/context", consumes = "application/json")
    ResponseEntity<Object> workflowPublicationContext(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/workflow-releases/publish", consumes = "application/json")
    ResponseEntity<Object> publishApprovedWorkflow(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/workflows/studio/read-only-trials", consumes = "application/json")
    ResponseEntity<Object> runReadOnlyWorkflowTrial(@RequestHeader Map<String, String> headers,
                                                    @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/workflows/personal/run", consumes = "application/json")
    ResponseEntity<Object> runPersonalWorkflow(@RequestHeader Map<String, String> headers,
                                               @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/project-workflows/run", consumes = "application/json")
    ResponseEntity<Object> runProjectWorkflow(@RequestHeader Map<String, String> headers,
                                              @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/project-workflows/start", consumes = "application/json")
    ResponseEntity<Object> startProjectWorkflow(@RequestHeader Map<String, String> headers,
                                                @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.GET,
            path = "/internal/runtime/project-workflows/executions/{executionId}")
    ResponseEntity<Object> getProjectWorkflowExecution(@PathVariable("executionId") String executionId,
                                                       @RequestHeader Map<String, String> headers);

    @RequestMapping(method = RequestMethod.GET,
            path = "/internal/runtime/project-workflows/executions/{executionId}/trace")
    ResponseEntity<Object> getProjectWorkflowExecutionTrace(@PathVariable("executionId") String executionId,
                                                            @RequestHeader Map<String, String> headers);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/project-workflows/executions/query", consumes = "application/json")
    ResponseEntity<Object> queryProjectWorkflowExecutions(@RequestHeader Map<String, String> headers,
                                                          @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/project-workflows/executions/{executionId}/signal", consumes = "application/json")
    ResponseEntity<Object> signalProjectWorkflowExecution(@PathVariable("executionId") String executionId,
                                                          @RequestHeader Map<String, String> headers,
                                                          @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/project-workflows/executions/{executionId}/cancel", consumes = "application/json")
    ResponseEntity<Object> cancelProjectWorkflowExecution(@PathVariable("executionId") String executionId,
                                                          @RequestHeader Map<String, String> headers,
                                                          @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.GET,
            path = "/internal/runtime/project-workflows/executions/{executionId}/checkpoints")
    ResponseEntity<Object> listProjectWorkflowCheckpoints(@PathVariable("executionId") String executionId,
                                                          @RequestHeader Map<String, String> headers);

    @RequestMapping(method = RequestMethod.GET,
            path = "/internal/runtime/project-workflows/executions/{executionId}/checkpoints/{checkpointId}")
    ResponseEntity<Object> getProjectWorkflowCheckpoint(@PathVariable("executionId") String executionId,
                                                        @PathVariable("checkpointId") String checkpointId,
                                                        @RequestHeader Map<String, String> headers);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/project-workflows/executions/{executionId}/state", consumes = "application/json")
    ResponseEntity<Object> updateProjectWorkflowExecutionState(@PathVariable("executionId") String executionId,
                                                               @RequestHeader Map<String, String> headers,
                                                               @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/project-workflows/executions/{executionId}/recover", consumes = "application/json")
    ResponseEntity<Object> recoverProjectWorkflowExecution(@PathVariable("executionId") String executionId,
                                                           @RequestHeader Map<String, String> headers,
                                                           @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/project-workflows/executions/{executionId}/feedback", consumes = "application/json")
    ResponseEntity<Object> submitProjectWorkflowFeedback(@PathVariable("executionId") String executionId,
                                                         @RequestHeader Map<String, String> headers,
                                                         @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.GET,
            path = "/internal/runtime/project-workflows/executions/{executionId}/feedback")
    ResponseEntity<Object> listProjectWorkflowFeedback(@PathVariable("executionId") String executionId,
                                                       @RequestHeader Map<String, String> headers);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/project-workflows/executions/{executionId}/spans", consumes = "application/json")
    ResponseEntity<Object> appendProjectWorkflowClientSpans(@PathVariable("executionId") String executionId,
                                                            @RequestHeader Map<String, String> headers,
                                                            @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/external-workflows/{workflowId}/run", consumes = "application/json")
    ResponseEntity<Object> runExternalWorkflow(@PathVariable("workflowId") String workflowId,
                                               @RequestHeader Map<String, String> headers,
                                               @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/external-workflows/{workflowId}/start", consumes = "application/json")
    ResponseEntity<Object> startExternalWorkflow(@PathVariable("workflowId") String workflowId,
                                                 @RequestHeader Map<String, String> headers,
                                                 @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.GET,
            path = "/internal/runtime/external-workflows/{workflowId}/executions/{executionId}")
    ResponseEntity<Object> getExternalWorkflowExecution(@PathVariable("workflowId") String workflowId,
                                                        @PathVariable("executionId") String executionId,
                                                        @RequestHeader Map<String, String> headers);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/external-workflows/{workflowId}/executions/{executionId}/cancel")
    ResponseEntity<Object> cancelExternalWorkflowExecution(@PathVariable("workflowId") String workflowId,
                                                           @PathVariable("executionId") String executionId,
                                                           @RequestHeader Map<String, String> headers);

    @RequestMapping(method = RequestMethod.GET,
            path = "/internal/runtime/external-workflows/{workflowId}/parameters")
    ResponseEntity<Object> getExternalWorkflowParameters(@PathVariable("workflowId") String workflowId,
                                                         @RequestHeader Map<String, String> headers);

    @RequestMapping(method = RequestMethod.GET,
            path = "/internal/runtime/external-workflows/{workflowId}/executions/{executionId}/trace")
    ResponseEntity<Object> getExternalWorkflowExecutionTrace(@PathVariable("workflowId") String workflowId,
                                                             @PathVariable("executionId") String executionId,
                                                             @RequestHeader Map<String, String> headers);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/http-api-connections", consumes = "application/json")
    ResponseEntity<Object> readHttpApiConnection(@RequestHeader Map<String, String> headers,
                                                 @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.PUT, path = "/internal/runtime/http-api-connections", consumes = "application/json")
    ResponseEntity<Object> saveHttpApiConnection(@RequestHeader Map<String, String> headers,
                                                 @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.PUT, path = "/internal/runtime/http-api-connections/project-default",
            consumes = "application/json")
    ResponseEntity<Object> saveHttpApiProjectDefaultConnection(@RequestHeader Map<String, String> headers,
                                                               @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/http-api-connections/override-removals",
            consumes = "application/json")
    ResponseEntity<Object> removeHttpApiConnectionOverride(@RequestHeader Map<String, String> headers,
                                                           @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/http-api-invocations", consumes = "application/json")
    ResponseEntity<Object> invokeHttpApi(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/http-api-invocations/{invocationId}")
    ResponseEntity<Object> getHttpApiInvocation(@PathVariable("invocationId") String invocationId,
                                                @RequestHeader Map<String, String> headers);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/console-capability-invocations",
            consumes = "application/json")
    ResponseEntity<Object> invokeConsoleCapability(
            @org.springframework.web.bind.annotation.RequestHeader Map<String, String> headers,
            @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/console-capability-invocations/{invocationId}")
    ResponseEntity<Object> getConsoleCapabilityInvocation(
            @PathVariable("invocationId") String invocationId,
            @org.springframework.web.bind.annotation.RequestHeader Map<String, String> headers);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/project-removal-impact",
            consumes = "application/json")
    com.fasterxml.jackson.databind.JsonNode projectRemovalImpact(
            @RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/project-module-references",
            consumes = "application/json")
    com.enterprise.ai.common.capability.ProjectModuleCatalog.References projectModuleReferences(
            @RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/capability-references",
            consumes = "application/json")
    Map<String, Object> capabilityReferences(
            @org.springframework.web.bind.annotation.RequestHeader Map<String, String> headers,
            @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/api/runtime/agents/execute")
    ResponseEntity<Map<String, Object>> executeAgent(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/runtime/agents/execute/detailed")
    ResponseEntity<Map<String, Object>> executeAgentDetailed(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runtime/agents/route-evaluation")
    ResponseEntity<Map<String, Object>> routeEvaluation(@RequestParam("days") int days);

    @RequestMapping(method = RequestMethod.GET, path = "/api/traces/{traceId}")
    ResponseEntity<Map<String, Object>> getTrace(@PathVariable("traceId") String traceId);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runops/traces/{traceId}")
    ResponseEntity<Map<String, Object>> runOpsDetail(@PathVariable("traceId") String traceId);

    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/skill-agent-bindings/{skillId}")
    ResponseEntity<List<Map<String, Object>>> listSkillAgentBindings(@PathVariable("skillId") Long skillId);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runops/traces/recent")
    ResponseEntity<List<Map<String, Object>>> runOpsRecent(
                                                     @RequestParam(value = "projectCode", required = false) String projectCode,
                                                     @RequestParam(value = "status", required = false) String status,
                                                     @RequestParam(value = "runType", required = false) String runType,
                                                     @RequestParam(value = "entryType", required = false) String entryType,
                                                     @RequestParam(value = "agentId", required = false) String agentId,
                                                     @RequestParam(value = "userId", required = false) String userId,
                                                     @RequestParam(value = "keyword", required = false) String keyword,
                                                     @RequestParam("limit") int limit,
                                                     @RequestParam("days") int days);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runops/overview")
    ResponseEntity<Map<String, Object>> runOpsOverview(
            @RequestParam(value = "projectCodes", required = false) List<String> projectCodes,
            @RequestParam("days") int days);

    /** 一个对话会话内的全部根运行，供运行中心按轮次展示。 */
    @RequestMapping(method = RequestMethod.GET, path = "/api/runops/traces/recent")
    ResponseEntity<List<Map<String, Object>>> runOpsSessionRuns(@RequestParam("sessionId") String sessionId,
                                                                @RequestParam("limit") int limit,
                                                                @RequestParam("days") int days);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runops/sessions/stats")
    ResponseEntity<List<Map<String, Object>>> runOpsSessionStats(@RequestParam("sessionIds") List<String> sessionIds,
                                                                 @RequestParam("days") int days);

    /** 嵌入式对话按人汇总，供「AI 使用情况」。 */
    @RequestMapping(method = RequestMethod.GET, path = "/api/runops/usage/embed-users")
    ResponseEntity<List<Map<String, Object>>> runOpsEmbedUserUsage(
            @RequestParam(value = "projectCode", required = false) String projectCode,
            @RequestParam("days") int days);

    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/usage/model-references")
    ResponseEntity<List<ModelBinding>> modelReferences();

    record ModelBinding(String kind, String id, String name, String projectCode,
                        List<String> modelIds, boolean complete) {}

    /** 每次调模型的 Token 汇总（按天、人、系统、入口、模型），供「AI 使用情况 · 费用」。 */
    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/usage/model-tokens")
    ResponseEntity<List<Map<String, Object>>> runOpsModelTokens(
            @RequestHeader Map<String, String> headers,
            @RequestParam("asOf") long asOf,
            @RequestParam(value = "projectCode", required = false) String projectCode,
            @RequestParam("days") int days);

    /** 业务系统内助手的回答方式统计（推理 / 固定流程 / 普通对话）。 */
    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/usage/decision-routes")
    ResponseEntity<List<Map<String, Object>>> runOpsDecisionRoutes(
            @RequestHeader Map<String, String> headers,
            @RequestParam(value = "projectCode", required = false) String projectCode,
            @RequestParam("days") int days, @RequestParam("asOf") long asOf);

    /** 审计导出用的业务运行明细（不含对话内容）。 */
    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/usage/audit-runs")
    ResponseEntity<List<Map<String, Object>>> runOpsAuditRuns(
            @RequestHeader Map<String, String> headers,
            @RequestParam("asOf") long asOf,
            @RequestParam(value = "projectCode", required = false) String projectCode,
            @RequestParam("days") int days,
            @RequestParam("limit") int limit);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runops/diagnostics")
    ResponseEntity<Map<String, Object>> runOpsDiagnostics(
                                                          @RequestParam(value = "projectCode", required = false) String projectCode,
                                                          @RequestParam(value = "status", required = false) String status,
                                                          @RequestParam(value = "runType", required = false) String runType,
                                                          @RequestParam(value = "entryType", required = false) String entryType,
                                                          @RequestParam(value = "agentId", required = false) String agentId,
                                                          @RequestParam(value = "userId", required = false) String userId,
                                                          @RequestParam(value = "keyword", required = false) String keyword,
                                                          @RequestParam("limit") int limit,
                                                          @RequestParam("days") int days);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runops/traces/{traceId}/compare/{candidateTraceId}")
    ResponseEntity<Map<String, Object>> runOpsCompare(@PathVariable("traceId") String traceId,
                                                      @PathVariable("candidateTraceId") String candidateTraceId);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows")
    ResponseEntity<Object> listWorkflows(@RequestParam(value = "projectId", required = false) Long projectId,
                                         @RequestParam(value = "projectCode", required = false) String projectCode,
                                         @RequestParam(value = "workflowKind", required = false) String workflowKind,
                                         @RequestParam(value = "definitionAuthority", required = false) String definitionAuthority,
                                         @RequestParam(value = "status", required = false) String status);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/search")
    ResponseEntity<Object> searchWorkflows(@RequestParam(value = "projectId", required = false) Long projectId,
                                           @RequestParam(value = "projectCode", required = false) String projectCode,
                                           @RequestParam(value = "workflowKind", required = false) String workflowKind,
                                           @RequestParam(value = "definitionAuthority", required = false) String definitionAuthority,
                                           @RequestParam(value = "status", required = false) String status,
                                           @RequestParam(value = "keyword", required = false) String keyword,
                                           @RequestParam(value = "current", required = false) Integer current,
                                           @RequestParam(value = "size", required = false) Integer size);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows")
    ResponseEntity<Object> createWorkflow(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/{id}")
    ResponseEntity<Object> getWorkflow(@PathVariable("id") String id);

    @RequestMapping(method = RequestMethod.PUT, path = "/api/workflows/{id}")
    ResponseEntity<Object> updateWorkflow(@PathVariable("id") String id,
                                          @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.PUT, path = "/api/workflows/{id}/sdk-param-overrides")
    ResponseEntity<Object> applySdkParamOverrides(@PathVariable("id") String id,
                                                  @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.DELETE, path = "/api/workflows/{id}")
    ResponseEntity<Object> deleteWorkflow(@PathVariable("id") String id);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/graph-node-types")
    ResponseEntity<Object> graphNodeTypes();


    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/runtime-validation")
    ResponseEntity<Object> validateWorkflowRuntime(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/{id}/working-copy")
    ResponseEntity<Object> workflowWorkingCopy(@PathVariable("id") String id);

    @RequestMapping(method = RequestMethod.PUT, path = "/api/workflows/{id}/working-copy")
    ResponseEntity<Object> saveWorkflowWorkingCopy(@PathVariable("id") String id,
                                                   @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/flow-evolution/sop/save-reviewed-draft")
    ResponseEntity<Object> saveReviewedSopDraft(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/studio/debug-node")
    ResponseEntity<Object> debugWorkflowNode(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/studio/debug-run")
    ResponseEntity<Object> debugWorkflowRun(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/ai-coding/workflows")
    ResponseEntity<Object> createWorkflowAiCodingWorkflow(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST,
            path = TraceWorkflowCandidateDrafts.PATH, consumes = "application/json")
    ResponseEntity<Object> createTraceWorkflowCandidateDraft(
            @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/{workflowId}/ai-coding/context")
    ResponseEntity<Object> workflowAiCodingContext(@PathVariable("workflowId") String workflowId);

    @RequestMapping(method = RequestMethod.PUT, path = "/api/workflows/{workflowId}/ai-coding/resource-bindings")
    ResponseEntity<Object> replaceWorkflowAiCodingResourceBindings(
            @PathVariable("workflowId") String workflowId,
            @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/{workflowId}/ai-coding/validate")
    ResponseEntity<Object> validateWorkflowAiCoding(@PathVariable("workflowId") String workflowId,
                                                    @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/{workflowId}/ai-coding/patch")
    ResponseEntity<Object> patchWorkflowAiCoding(@PathVariable("workflowId") String workflowId,
                                                 @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/{workflowId}/ai-coding/run")
    ResponseEntity<Object> runWorkflowAiCoding(@PathVariable("workflowId") String workflowId,
                                               @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/{workflowId}/ai-coding/versions")
    ResponseEntity<Object> workflowAiCodingVersions(@PathVariable("workflowId") String workflowId);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/{workflowId}/ai-coding/publish")
    ResponseEntity<Object> publishWorkflowAiCoding(@PathVariable("workflowId") String workflowId,
                                                   @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/{workflowId}/ai-coding/runs")
    ResponseEntity<Object> workflowAiCodingRuns(@PathVariable("workflowId") String workflowId,
                                                @RequestParam(value = "limit", required = false) Integer limit,
                                                @RequestParam(value = "days", required = false) Integer days);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/{workflowId}/ai-coding/runs/{traceId}")
    ResponseEntity<Object> workflowAiCodingRunDetail(@PathVariable("workflowId") String workflowId,
                                                     @PathVariable("traceId") String traceId);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/{workflowId}/ai-coding/page-assistant/catalog")
    ResponseEntity<Object> workflowAiCodingPageAssistantCatalog(@PathVariable("workflowId") String workflowId);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/{workflowId}/ai-coding/page-assistant/validate")
    ResponseEntity<Object> validateWorkflowAiCodingPageAssistant(@PathVariable("workflowId") String workflowId,
                                                                 @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/{workflowId}/ai-coding/page-assistant/smoke-test")
    ResponseEntity<Object> smokeTestWorkflowAiCodingPageAssistant(@PathVariable("workflowId") String workflowId,
                                                                  @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/{workflowId}/versions")
    ResponseEntity<Object> listWorkflowVersions(@PathVariable("workflowId") String workflowId);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/{workflowId}/versions/publish", consumes = "application/json")
    ResponseEntity<Object> publishWorkflowVersion(@PathVariable("workflowId") String workflowId,
                                                  @org.springframework.web.bind.annotation.RequestHeader Map<String, String> headers,
                                                  @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/{workflowId}/versions/validate")
    ResponseEntity<Object> validateWorkflowVersion(@PathVariable("workflowId") String workflowId);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/{workflowId}/versions/{versionId}/rollback", consumes = "application/json")
    ResponseEntity<Object> rollbackWorkflowVersion(@PathVariable("workflowId") String workflowId,
                                                   @PathVariable("versionId") Long versionId,
                                                   @org.springframework.web.bind.annotation.RequestHeader Map<String, String> headers,
                                                   @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/workflows/{id}/page-assistant/context", consumes = "application/json")
    ResponseEntity<Object> pageAssistantAttachContextSigned(@PathVariable("id") String id,
            @RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/workflows/{id}/page-assistant/attach", consumes = "application/json")
    ResponseEntity<Object> attachPageAssistantWorkflowToolSigned(@PathVariable("id") String id,
            @RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);






    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/credentials")
    ResponseEntity<Object> listWorkflowCredentials(@RequestParam(value = "projectId", required = false) Long projectId,
                                                   @RequestParam(value = "projectCode", required = false) String projectCode);

    @RequestMapping(method = RequestMethod.POST, path = "/api/workflows/credentials")
    ResponseEntity<Object> createWorkflowCredential(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.PUT, path = "/api/workflows/credentials/{id}")
    ResponseEntity<Object> updateWorkflowCredential(@PathVariable("id") Long id,
                                                    @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.DELETE, path = "/api/workflows/credentials/{id}")
    ResponseEntity<Object> deleteWorkflowCredential(@PathVariable("id") Long id);

    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/workflows/credentials/{id}")
    ResponseEntity<Object> getWorkflowCredentialInternal(@PathVariable("id") Long id);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runtime/evals/v2/readiness")
    ResponseEntity<Map<String, Object>> evalOpsReadiness();

    @RequestMapping(method = RequestMethod.GET, path = "/api/runtime/evals/v2/datasets")
    ResponseEntity<Object> listEvalOpsDatasets(@RequestParam("tenantId") String tenantId,
                                               @RequestParam(value = "targetId", required = false) String targetId,
                                               @RequestParam(value = "targetType", required = false) String targetType);

    @RequestMapping(method = RequestMethod.POST, path = "/api/runtime/evals/v2/datasets")
    ResponseEntity<Object> createEvalOpsDataset(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runtime/evals/v2/datasets/{datasetId}")
    ResponseEntity<Object> getEvalOpsDataset(@PathVariable("datasetId") Long datasetId);

    @RequestMapping(method = RequestMethod.POST, path = "/api/runtime/evals/v2/datasets/{datasetId}/versions")
    ResponseEntity<Object> createEvalOpsDatasetVersion(@PathVariable("datasetId") Long datasetId,
                                                       @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST,
            path = "/api/runtime/evals/v2/datasets/{datasetId}/versions/from-trace")
    ResponseEntity<Object> createEvalOpsDatasetVersionFromTrace(
            @PathVariable("datasetId") Long datasetId,
            @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST,
            path = "/api/runtime/evals/v2/datasets/{datasetId}/versions/from-feedback")
    ResponseEntity<Object> createEvalOpsDatasetVersionFromFeedback(
            @PathVariable("datasetId") Long datasetId,
            @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runtime/evals/v2/dataset-versions/{versionId}")
    ResponseEntity<Object> getEvalOpsDatasetVersion(@PathVariable("versionId") Long versionId);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runtime/evals/v2/evaluator-suites")
    ResponseEntity<Object> listEvalOpsEvaluatorSuites(@RequestParam("tenantId") String tenantId);

    @RequestMapping(method = RequestMethod.POST, path = "/api/runtime/evals/v2/evaluator-suites")
    ResponseEntity<Object> createEvalOpsEvaluatorSuite(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runtime/evals/v2/experiments")
    ResponseEntity<Object> listEvalOpsExperiments(@RequestParam("tenantId") String tenantId,
                                                  @RequestParam(value = "targetId", required = false) String targetId,
                                                  @RequestParam(value = "targetType", required = false) String targetType);

    @RequestMapping(method = RequestMethod.POST, path = "/api/runtime/evals/v2/experiments")
    ResponseEntity<Object> createEvalOpsExperiment(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runtime/evals/v2/experiments/{experimentId}")
    ResponseEntity<Object> getEvalOpsExperiment(@PathVariable("experimentId") Long experimentId);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runtime/evals/v2/experiments/{experimentId}/items")
    ResponseEntity<Object> listEvalOpsExperimentItems(
            @PathVariable("experimentId") Long experimentId,
            @RequestParam(value = "variantId", required = false) Long variantId,
            @RequestParam("page") int page,
            @RequestParam("pageSize") int pageSize);

    @RequestMapping(method = RequestMethod.POST, path = "/api/runtime/evals/v2/experiments/{experimentId}/cancel")
    ResponseEntity<Object> cancelEvalOpsExperiment(@PathVariable("experimentId") Long experimentId);

    @RequestMapping(method = RequestMethod.GET, path = "/api/agents")
    ResponseEntity<Object> listAgents(@RequestParam(value = "projectId", required = false) Long projectId,
                                      @RequestParam(value = "projectCode", required = false) String projectCode);

    @RequestMapping(method = RequestMethod.GET, path = "/api/agents")
    ResponseEntity<Object> listEmbedAgentIdentities(@RequestParam("projectCode") String projectCode,
                                                    @RequestParam("view") String view);

    @RequestMapping(method = RequestMethod.GET, path = "/api/agents/statistics")
    ResponseEntity<Object> getAgentStatistics(
            @RequestParam(value = "projectId", required = false) Long projectId,
            @RequestParam(value = "projectCode", required = false) String projectCode);

    @RequestMapping(method = RequestMethod.POST, path = "/api/agents")
    ResponseEntity<Object> createAgent(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/agents/{id}")
    ResponseEntity<Object> getAgent(@PathVariable("id") String id);

    @RequestMapping(method = RequestMethod.PUT, path = "/api/agents/{id}")
    ResponseEntity<Object> updateAgent(@PathVariable("id") String id,
                                       @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.DELETE, path = "/api/agents/{id}")
    ResponseEntity<Object> deleteAgent(@PathVariable("id") String id);

    @RequestMapping(method = RequestMethod.GET, path = "/api/agents/{agentId}/config-versions")
    ResponseEntity<Object> listAgentConfigVersions(@PathVariable("agentId") String agentId);

    @RequestMapping(method = RequestMethod.GET, path = "/api/agents/{agentId}/config-versions/history")
    ResponseEntity<Object> agentHistory(@PathVariable("agentId") String agentId,
            @RequestParam("page") int page, @RequestParam("size") int size);

    @RequestMapping(method = RequestMethod.GET, path = "/api/agents/{agentId}/config-versions/{versionId}")
    ResponseEntity<Object> agentVersion(@PathVariable("agentId") String agentId, @PathVariable("versionId") Long versionId);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/agent-config-drafts/context", consumes = "application/json")
    ResponseEntity<Object> readAgentDraftContext(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/agent-config-drafts/sdk-dependencies", consumes = "application/json")
    SdkAgentDependencies sdkDependencies(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/agent-config-drafts/versions", consumes = "application/json")
    ResponseEntity<Object> readAgentConfigVersionsForProject(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/agent-config-drafts/save", consumes = "application/json")
    ResponseEntity<Object> saveAgentDraftIfUnchanged(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/agent-config-drafts/copy", consumes = "application/json")
    ResponseEntity<Object> copyAgentDraftIfUnchanged(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/agent-config-drafts/publication-context", consumes = "application/json")
    ResponseEntity<Object> readAgentDraftPublicationContext(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/agent-config-drafts/publish-approved", consumes = "application/json")
    ResponseEntity<Object> publishApprovedAgentDraft(@RequestHeader Map<String, String> headers, @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.GET, path = "/api/agents/{agentId}/workflow-freshness")
    ResponseEntity<Object> getAgentWorkflowFreshness(@PathVariable("agentId") String agentId);

    @RequestMapping(method = RequestMethod.POST, path = "/api/agents/{agentId}/workflow-freshness/publish-latest")
    ResponseEntity<Object> publishLatestAgentWorkflowVersions(@PathVariable("agentId") String agentId,
                                                              @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/agents/{agentId}/knowledge-qa")
    ResponseEntity<Object> attachKnowledgeQaWorkflow(@PathVariable("agentId") String agentId,
                                                     @RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/flow-evolution/experience/list")
    ResponseEntity<Object> listSopExperience(@RequestBody Map<String, Object> scope);

    @RequestMapping(method = RequestMethod.POST, path = "/api/flow-evolution/experience/propose")
    ResponseEntity<Object> proposeSopExperience(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/flow-evolution/experience/review")
    ResponseEntity<Object> reviewSopExperience(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.GET, path = "/api/flow-evolution/overview")
    ResponseEntity<Object> flowEvolutionOverview(@RequestParam(value = "projectCode", required = false) List<String> projectCodes,
                                                 @RequestParam(value = "days", required = false) Integer days,
                                                 @RequestParam(value = "refresh", required = false) Boolean refresh);

    @RequestMapping(method = RequestMethod.POST, path = "/api/flow-evolution/crystallize")
    ResponseEntity<Object> crystallizeFlowEvolution(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.POST, path = "/api/flow-evolution/projects/{projectCode}/sop-samples")
    List<SopSample> sopSamples(@PathVariable("projectCode") String projectCode, @RequestBody Map<String, Object> selection);

    record SopSample(String traceId, long workflowVersionId, String status, long latencyMs, long tokens,
                     boolean changed, Integer listLimit) {}

    @RequestMapping(method = RequestMethod.PUT, path = "/api/flow-evolution/projects/{projectCode}/auto-draft")
    ResponseEntity<Object> updateFlowEvolutionAutoDraft(@PathVariable("projectCode") String projectCode,
                                                         @RequestBody Map<String, Object> body);

    /** 内网地址白名单：平台管理员允许调用的内网主机。 */
    @RequestMapping(method = RequestMethod.GET, path = "/api/platform/http-egress-hosts")
    ResponseEntity<Object> listHttpEgressHosts();

    @RequestMapping(method = RequestMethod.POST, path = "/api/platform/http-egress-hosts")
    ResponseEntity<Object> addHttpEgressHost(@RequestBody Map<String, Object> body);

    @RequestMapping(method = RequestMethod.DELETE, path = "/api/platform/http-egress-hosts/{id}")
    ResponseEntity<Object> removeHttpEgressHost(@PathVariable("id") Long id);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/knowledge-usage")
    ResponseEntity<Object> listKnowledgeUsage(@RequestParam("knowledgeBaseCodes") List<String> knowledgeBaseCodes);

    @RequestMapping(method = RequestMethod.GET, path = "/api/workflows/{workflowId}/agent-references")
    ResponseEntity<Object> listWorkflowAgentReferences(@PathVariable("workflowId") String workflowId);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/debug-sessions", consumes = "application/json")
    ResponseEntity<Object> createRuntimeDebugSession(@RequestHeader Map<String, String> signedHeaders, @RequestBody byte[] body);

    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/debug-sessions/{sessionId}")
    ResponseEntity<Object> getRuntimeDebugSession(@PathVariable("sessionId") String sessionId, @RequestHeader Map<String, String> signedHeaders);

    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/debug-sessions/by-creation-key/{key}")
    ResponseEntity<Object> getRuntimeDebugSessionByCreationKey(@PathVariable("key") String key, @RequestHeader Map<String, String> signedHeaders);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/debug-sessions/{sessionId}/submit", consumes = "application/json")
    ResponseEntity<Object> submitRuntimeDebugSession(@PathVariable("sessionId") String sessionId,
                                                     @RequestHeader Map<String, String> signedHeaders, @RequestBody byte[] body);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/debug-sessions/{sessionId}/cancel")
    ResponseEntity<Object> cancelRuntimeDebugSession(@PathVariable("sessionId") String sessionId, @RequestHeader Map<String, String> signedHeaders);

    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/workflow-approvals/{interactionId}/runner-status")
    ResponseEntity<Map<String, Object>> workflowApprovalRunnerStatus(@PathVariable("interactionId") String interactionId,
                                                                     @RequestParam("sessionId") String sessionId,
                                                                     @RequestParam(value = "userId", required = false) String userId,
                                                                     @RequestParam(value = "appId", required = false) String appId);

    @RequestMapping(method = RequestMethod.POST,
            path = "/internal/runtime/workflow-approvals/{interactionId}/webhook-decision",
            consumes = "application/json")
    ResponseEntity<Object> decideWorkflowApprovalByWebhook(@PathVariable("interactionId") String interactionId,
                                                           @RequestHeader Map<String, String> headers,
                                                           @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.GET, path = "/api/runtime/interactions/human-approvals")
    ResponseEntity<Object> listHumanApprovals(@RequestParam(value = "agentId", required = false) String agentId,
                                              @RequestParam(value = "userId", required = false) String userId,
                                              @RequestParam("limit") int limit);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/registry/projects/{projectCode}/agent-graphs/sync",
            consumes = "application/json")
    ResponseEntity<Object> syncAgentGraphs(@PathVariable("projectCode") String projectCode,
                                           @org.springframework.web.bind.annotation.RequestHeader Map<String, String> headers,
                                           @RequestBody byte[] exactBody);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/registry/projects/{projectCode}/agents/sync",
            consumes = "application/json")
    ResponseEntity<Object> syncAgentDefinitions(@PathVariable("projectCode") String projectCode,
            @org.springframework.web.bind.annotation.RequestHeader Map<String, String> headers, @RequestBody byte[] body);

    @RequestMapping(method = RequestMethod.POST, path = "/internal/runtime/registry/projects/{projectCode}/workflow-run-events",
            consumes = "application/json")
    ResponseEntity<Object> recordSdkWorkflowEvent(@PathVariable("projectCode") String projectCode,
            @org.springframework.web.bind.annotation.RequestHeader Map<String, String> headers, @RequestBody byte[] body);

    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/usage/employee-days")
    ResponseEntity<List<Map<String, Object>>> employeeDays(@RequestHeader Map<String, String> headers,
            @RequestParam(value = "projectCode", required = false) String projectCode,
            @RequestParam("days") int days, @RequestParam("asOf") long asOf);

    @RequestMapping(method = RequestMethod.GET, path = "/internal/runtime/usage/employee-runs")
    ResponseEntity<List<Map<String, Object>>> employeeRuns(@RequestHeader Map<String, String> headers,
            @RequestParam(value = "projectCode", required = false) String projectCode,
            @RequestParam("days") int days, @RequestParam("asOf") long asOf,
            @RequestParam("failures") boolean failures, @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "appId", required = false) String appId, @RequestParam(value = "userId", required = false) String userId,
            @RequestParam(value = "globalId", required = false) String globalId,
            @RequestParam("limit") int limit, @RequestParam("offset") int offset);

}
