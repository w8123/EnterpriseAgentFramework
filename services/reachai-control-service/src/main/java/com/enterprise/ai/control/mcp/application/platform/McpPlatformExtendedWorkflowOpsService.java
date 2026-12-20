package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedWorkflowOpsPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedWorkflowOpsPort.Operation;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Coordinates Platform MCP operations for Page Copilot provisioning, Activity Insight generation,
 * Business User profile updates, SDK Workflow hot-tuning parameter overrides, Workflow external API
 * key revocation, Agent learned-flow draft generation, Flow Evolution overview, and EvalOps v2
 * evaluator suite creation.
 */
@Service
@RequiredArgsConstructor
public class McpPlatformExtendedWorkflowOpsService {

    public static final String PAGE_COPILOT_STATE_CHANGED = "PAGE_COPILOT_PROVISION_CHANGED";
    public static final String ACTIVITY_INSIGHT_STATE_CHANGED = "ACTIVITY_INSIGHT_STATE_CHANGED";
    public static final String BUSINESS_USER_STATE_CHANGED = "BUSINESS_USER_STATE_CHANGED";
    public static final String WORKFLOW_SDK_PARAM_STATE_CHANGED = "WORKFLOW_SDK_PARAM_CHANGED";
    public static final String WORKFLOW_EXTERNAL_API_KEY_STATE_CHANGED = "WORKFLOW_EXTERNAL_API_KEY_CHANGED";

    private static final String SAFE_ID_PATTERN = "[A-Za-z0-9][A-Za-z0-9_.-]{0,127}";
    private static final String MODEL_ID_PATTERN = "[A-Za-z0-9_.:-]{1,128}";
    private static final Set<String> BUSINESS_USER_FIELDS = Set.of(
            "globalUserId", "displayName", "email", "mobile", "status", "wecomUserId", "feishuUserId");
    private static final Set<String> BUSINESS_USER_NON_BLANK_FIELDS = Set.of(
            "globalUserId", "displayName", "status");
    private static final List<String> API_KEY_SNAPSHOT_FIELDS = List.of(
            "keyId", "workflowId", "name", "secretHint", "rateLimitPerMinute", "expiresAt", "revokedAt", "active");

    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    private final McpPlatformExtendedWorkflowOpsPort port;
    private final PlatformAiApprovalService approvals;
    private final ObjectMapper json;

    // ------------------------------------------------------------------ 1. Page Copilot Provision

    public ResponseEntity<?> requestPageCopilotProvision(ConnectionIdentity actor,
                                                         long projectId,
                                                         String modelInstanceId,
                                                         String invocationId) {
        Map<String, Object> frozen;
        try {
            frozen = snapshotPageCopilot(actor, projectId, modelInstanceId);
        } catch (RuntimeException refused) {
            return refusal(refused, PAGE_COPILOT_STATE_CHANGED);
        }
        frozen.put("invocationId", invocationId);
        return ResponseEntity.ok(approvals.prepare(
                actor,
                PlatformAiApprovalService.PAGE_COPILOT_PROVISION,
                pageCopilotSubject(projectId),
                frozen));
    }

    public ResponseEntity<?> executeApprovedPageCopilotProvision(ConnectionIdentity actor, String approvalId) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.PAGE_COPILOT_PROVISION);
        var frozen = claim.arguments();
        long projectId;
        Map<String, Object> command;
        try {
            projectId = positiveLongValue(frozen.get("projectId"));
            if (!pageCopilotSubject(projectId).equals(claim.subject())) {
                throw changed(PAGE_COPILOT_STATE_CHANGED);
            }
            command = frozen.get("command") == null ? Map.of() : json.convertValue(frozen.get("command"), MAP);
            String modelInstanceId = (String) command.get("modelInstanceId");
            Map<String, Object> latest = snapshotPageCopilot(actor, projectId, modelInstanceId);
            latest.put("invocationId", frozen.get("invocationId"));
            if (!json.valueToTree(latest).equals(json.valueToTree(frozen))) {
                throw changed(PAGE_COPILOT_STATE_CHANGED);
            }
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return refusal(denied, PAGE_COPILOT_STATE_CHANGED);
        }

        ResponseEntity<?> response;
        try {
            response = port.call(actor.session(), Operation.PAGE_COPILOT_PROVISION,
                    String.valueOf(projectId), null, command);
        } catch (ResponseStatusException rejected) {
            if (!rejected.getStatusCode().is4xxClientError()) {
                return unknown(actor, approvalId, Map.of("projectId", projectId),
                        "页面副驾驶开通执行结果未确认，请先用 reachai_agents_list 查看该项目下是否已创建并启用页面副驾驶 Agent，不要直接新建申请重试。");
            }
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PAGE_COPILOT_REJECTED");
            return ResponseEntity.status(rejected.getStatusCode()).build();
        } catch (FeignException remote) {
            if (remote.status() >= 400 && remote.status() < 500) {
                approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PAGE_COPILOT_REJECTED");
                return ResponseEntity.status(remote.status()).build();
            }
            return unknown(actor, approvalId, Map.of("projectId", projectId),
                    "页面副驾驶开通执行结果未确认，请先用 reachai_agents_list 查看该项目下是否已创建并启用页面副驾驶 Agent，不要直接新建申请重试。");
        } catch (IllegalArgumentException rejected) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PAGE_COPILOT_REJECTED");
            return ResponseEntity.badRequest().build();
        } catch (RuntimeException uncertain) {
            return unknown(actor, approvalId, Map.of("projectId", projectId),
                    "页面副驾驶开通执行结果未确认，请先用 reachai_agents_list 查看该项目下是否已创建并启用页面副驾驶 Agent，不要直接新建申请重试。");
        }
        return finalizeApprovedDispatch(actor, approvalId, response,
                "PLATFORM_APPROVAL_PAGE_COPILOT_REJECTED",
                Map.of("projectId", projectId),
                "页面副驾驶开通执行结果未确认，请先用 reachai_agents_list 查看该项目下是否已创建并启用页面副驾驶 Agent，不要直接新建申请重试。");
    }

    private Map<String, Object> snapshotPageCopilot(ConnectionIdentity actor,
                                                    long projectId,
                                                    String rawModelInstanceId) {
        if (projectId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid projectId");
        }
        String modelInstanceId = normalizeOptionalModelId(rawModelInstanceId);
        Map<String, Object> command = new LinkedHashMap<>();
        if (modelInstanceId != null) {
            command.put("modelInstanceId", modelInstanceId);
        }
        ResponseEntity<?> inspectRes = port.call(
                actor.session(), Operation.PAGE_COPILOT_INSPECT, String.valueOf(projectId), null, command);
        JsonNode projectNode = unwrapObjectData(inspectRes);
        long actualProjectId = projectNode.path("projectId").asLong(projectNode.path("id").asLong(0));
        String projectCode = textOrNull(projectNode.get("projectCode"));
        if (actualProjectId != projectId || !StringUtils.hasText(projectCode)) {
            throw changed(PAGE_COPILOT_STATE_CHANGED);
        }

        Map<String, Object> projectState = json.convertValue(projectNode, MAP);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contractVersion", 1);
        result.put("projectId", projectId);
        result.put("projectCode", projectCode);
        result.put("projectState", projectState);
        result.put("command", command);
        return canonicalMap(result, PAGE_COPILOT_STATE_CHANGED);
    }

    private static String pageCopilotSubject(long projectId) {
        return "PAGE_COPILOT:" + projectId;
    }

    // ------------------------------------------------------------------ 2. Activity Insight Generate

    public ResponseEntity<?> requestActivityInsightGenerate(ConnectionIdentity actor,
                                                            String projectCode,
                                                            Integer days,
                                                            String modelInstanceId,
                                                            String invocationId) {
        Map<String, Object> frozen;
        try {
            frozen = snapshotActivityInsight(actor, projectCode, days, modelInstanceId);
        } catch (RuntimeException refused) {
            return refusal(refused, ACTIVITY_INSIGHT_STATE_CHANGED);
        }
        frozen.put("invocationId", invocationId);
        String canonicalProject = (String) frozen.get("projectCode");
        return ResponseEntity.ok(approvals.prepare(
                actor,
                PlatformAiApprovalService.ACTIVITY_INSIGHT_GENERATE,
                activityInsightSubject(canonicalProject),
                frozen));
    }

    public ResponseEntity<?> executeApprovedActivityInsightGenerate(ConnectionIdentity actor, String approvalId) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.ACTIVITY_INSIGHT_GENERATE);
        var frozen = claim.arguments();
        String projectCode;
        Map<String, Object> command;
        try {
            projectCode = (String) frozen.get("projectCode");
            if (!StringUtils.hasText(projectCode) || !activityInsightSubject(projectCode).equals(claim.subject())) {
                throw changed(ACTIVITY_INSIGHT_STATE_CHANGED);
            }
            command = frozen.get("command") == null ? Map.of() : json.convertValue(frozen.get("command"), MAP);
            Integer days = command.get("days") instanceof Number n ? n.intValue() : null;
            String modelInstanceId = (String) command.get("modelInstanceId");
            Map<String, Object> latest = snapshotActivityInsight(actor, projectCode, days, modelInstanceId);
            latest.put("invocationId", frozen.get("invocationId"));
            if (!json.valueToTree(latest).equals(json.valueToTree(frozen))) {
                throw changed(ACTIVITY_INSIGHT_STATE_CHANGED);
            }
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return refusal(denied, ACTIVITY_INSIGHT_STATE_CHANGED);
        }

        ResponseEntity<?> response;
        try {
            response = port.call(actor.session(), Operation.ACTIVITY_INSIGHTS_GENERATE, projectCode, null, command);
        } catch (ResponseStatusException rejected) {
            if (!rejected.getStatusCode().is4xxClientError()) {
                return unknown(actor, approvalId, Map.of("projectCode", projectCode),
                        "主动感知重新归纳结果未确认，请先用 reachai_mcp_usage_activity_insights 查询当前归纳结论，不要直接新建申请重试。");
            }
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_ACTIVITY_INSIGHT_REJECTED");
            return ResponseEntity.status(rejected.getStatusCode()).build();
        } catch (FeignException remote) {
            if (remote.status() >= 400 && remote.status() < 500) {
                approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_ACTIVITY_INSIGHT_REJECTED");
                return ResponseEntity.status(remote.status()).build();
            }
            return unknown(actor, approvalId, Map.of("projectCode", projectCode),
                    "主动感知重新归纳结果未确认，请先用 reachai_mcp_usage_activity_insights 查询当前归纳结论，不要直接新建申请重试。");
        } catch (IllegalArgumentException rejected) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_ACTIVITY_INSIGHT_REJECTED");
            return ResponseEntity.badRequest().build();
        } catch (RuntimeException uncertain) {
            return unknown(actor, approvalId, Map.of("projectCode", projectCode),
                    "主动感知重新归纳结果未确认，请先用 reachai_mcp_usage_activity_insights 查询当前归纳结论，不要直接新建申请重试。");
        }
        return finalizeApprovedDispatch(actor, approvalId, response,
                "PLATFORM_APPROVAL_ACTIVITY_INSIGHT_REJECTED",
                Map.of("projectCode", projectCode),
                "主动感知重新归纳结果未确认，请先用 reachai_mcp_usage_activity_insights 查询当前归纳结论，不要直接新建申请重试。");
    }

    private Map<String, Object> snapshotActivityInsight(ConnectionIdentity actor,
                                                        String rawProjectCode,
                                                        Integer days,
                                                        String rawModelInstanceId) {
        String projectCode = requireSafeId(rawProjectCode, "projectCode");
        if (days != null && (days < 1 || days > 90)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days must be between 1 and 90");
        }
        String modelInstanceId = normalizeOptionalModelId(rawModelInstanceId);
        Map<String, Object> command = new LinkedHashMap<>();
        if (days != null) {
            command.put("days", days);
        }
        if (modelInstanceId != null) {
            command.put("modelInstanceId", modelInstanceId);
        }

        ResponseEntity<?> inspectRes = port.call(
                actor.session(), Operation.ACTIVITY_INSIGHTS_INSPECT, projectCode, null, command);
        JsonNode stateNode = unwrapObjectData(inspectRes);
        String canonicalProject = textOrNull(stateNode.get("projectCode"));
        String effectiveProject = StringUtils.hasText(canonicalProject) ? canonicalProject : projectCode;

        Map<String, Object> state = json.convertValue(stateNode, MAP);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contractVersion", 1);
        result.put("projectCode", effectiveProject);
        result.put("state", state);
        result.put("command", command);
        return canonicalMap(result, ACTIVITY_INSIGHT_STATE_CHANGED);
    }

    private static String activityInsightSubject(String projectCode) {
        return "ACTIVITY_INSIGHT:" + projectCode;
    }

    // ------------------------------------------------------------------ 3. Business User Update

    public ResponseEntity<?> requestBusinessUserUpdate(ConnectionIdentity actor,
                                                       long businessUserId,
                                                       String tenantId,
                                                       Map<String, Object> changes,
                                                       String invocationId) {
        Map<String, Object> frozen;
        try {
            frozen = snapshotBusinessUser(actor, businessUserId, tenantId, changes);
        } catch (RuntimeException refused) {
            return refusal(refused, BUSINESS_USER_STATE_CHANGED);
        }
        frozen.put("invocationId", invocationId);
        return ResponseEntity.ok(approvals.prepare(
                actor,
                PlatformAiApprovalService.BUSINESS_USER_CHANGE,
                businessUserSubject(businessUserId),
                frozen));
    }

    public ResponseEntity<?> executeApprovedBusinessUserUpdate(ConnectionIdentity actor, String approvalId) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.BUSINESS_USER_CHANGE);
        var frozen = claim.arguments();
        long businessUserId;
        String tenantId;
        Map<String, Object> changes;
        try {
            businessUserId = positiveLongValue(frozen.get("businessUserId"));
            if (!businessUserSubject(businessUserId).equals(claim.subject())) {
                throw changed(BUSINESS_USER_STATE_CHANGED);
            }
            tenantId = (String) frozen.get("tenantId");
            changes = json.convertValue(frozen.get("changes"), MAP);
            Map<String, Object> latest = snapshotBusinessUser(actor, businessUserId, tenantId, changes);
            latest.put("invocationId", frozen.get("invocationId"));
            if (!json.valueToTree(latest).equals(json.valueToTree(frozen))) {
                throw changed(BUSINESS_USER_STATE_CHANGED);
            }
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return refusal(denied, BUSINESS_USER_STATE_CHANGED);
        }

        ResponseEntity<?> response;
        try {
            response = port.call(actor.session(), Operation.BUSINESS_USER_UPDATE,
                    String.valueOf(businessUserId), tenantId, changes);
        } catch (ResponseStatusException rejected) {
            if (!rejected.getStatusCode().is4xxClientError()) {
                return unknown(actor, approvalId, Map.of("businessUserId", businessUserId),
                        "业务用户资料修改结果未确认，请先用 reachai_business_users 查询该业务用户当前资料，不要直接新建申请重试。");
            }
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_BUSINESS_USER_REJECTED");
            return ResponseEntity.status(rejected.getStatusCode()).build();
        } catch (FeignException remote) {
            if (remote.status() >= 400 && remote.status() < 500) {
                approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_BUSINESS_USER_REJECTED");
                return ResponseEntity.status(remote.status()).build();
            }
            return unknown(actor, approvalId, Map.of("businessUserId", businessUserId),
                    "业务用户资料修改结果未确认，请先用 reachai_business_users 查询该业务用户当前资料，不要直接新建申请重试。");
        } catch (IllegalArgumentException rejected) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_BUSINESS_USER_REJECTED");
            return ResponseEntity.badRequest().build();
        } catch (RuntimeException uncertain) {
            return unknown(actor, approvalId, Map.of("businessUserId", businessUserId),
                    "业务用户资料修改结果未确认，请先用 reachai_business_users 查询该业务用户当前资料，不要直接新建申请重试。");
        }
        return finalizeApprovedDispatch(actor, approvalId, response,
                "PLATFORM_APPROVAL_BUSINESS_USER_REJECTED",
                Map.of("businessUserId", businessUserId),
                "业务用户资料修改结果未确认，请先用 reachai_business_users 查询该业务用户当前资料，不要直接新建申请重试。");
    }

    private Map<String, Object> snapshotBusinessUser(ConnectionIdentity actor,
                                                     long businessUserId,
                                                     String rawTenantId,
                                                     Map<String, Object> rawChanges) {
        if (businessUserId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid businessUserId");
        }
        String tenantId = StringUtils.hasText(rawTenantId) ? rawTenantId.trim() : "default";
        if (!tenantId.matches(SAFE_ID_PATTERN)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid tenantId");
        }
        Map<String, Object> normalizedChanges = validateBusinessUserChanges(rawChanges);

        ResponseEntity<?> inspectRes = port.call(
                actor.session(), Operation.BUSINESS_USER_INSPECT, String.valueOf(businessUserId), tenantId, Map.of());
        JsonNode userNode = unwrapObjectData(inspectRes);
        if (userNode.path("id").asLong(0) != businessUserId) {
            throw changed(BUSINESS_USER_STATE_CHANGED);
        }
        Map<String, Object> before = json.convertValue(userNode, MAP);
        // Passive employee chat traffic touches lastSeenAt without altering the business user profile.
        before.remove("lastSeenAt");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contractVersion", 1);
        result.put("businessUserId", businessUserId);
        result.put("tenantId", tenantId);
        result.put("before", before);
        result.put("changes", normalizedChanges);
        return canonicalMap(result, BUSINESS_USER_STATE_CHANGED);
    }

    private static Map<String, Object> validateBusinessUserChanges(Map<String, Object> rawChanges) {
        if (rawChanges == null || rawChanges.isEmpty() || !BUSINESS_USER_FIELDS.containsAll(rawChanges.keySet())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid business user changes");
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : rawChanges.entrySet()) {
            String key = entry.getKey();
            Object rawVal = entry.getValue();
            if (!(rawVal instanceof String text) || text.length() > 256) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, key + " must be a string up to 256 chars");
            }
            String trimmed = text.trim();
            if (BUSINESS_USER_NON_BLANK_FIELDS.contains(key) && trimmed.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, key + " must not be blank");
            }
            normalized.put(key, trimmed);
        }
        return normalized;
    }

    private static String businessUserSubject(long businessUserId) {
        return "BUSINESS_USER:" + businessUserId;
    }

    // ------------------------------------------------------------------ 4. Workflow SDK Param Overrides

    public ResponseEntity<?> requestWorkflowSdkParamUpdate(ConnectionIdentity actor,
                                                           String workflowId,
                                                           String baseRevision,
                                                           Map<String, Object> overrides,
                                                           String invocationId) {
        Map<String, Object> frozen;
        try {
            frozen = snapshotWorkflowSdkParams(actor, workflowId, baseRevision, overrides);
        } catch (RuntimeException refused) {
            return refusal(refused, WORKFLOW_SDK_PARAM_STATE_CHANGED);
        }
        frozen.put("invocationId", invocationId);
        String canonicalWorkflowId = (String) frozen.get("workflowId");
        return ResponseEntity.ok(approvals.prepare(
                actor,
                PlatformAiApprovalService.WORKFLOW_PUBLISH,
                workflowSdkParamSubject(canonicalWorkflowId),
                frozen));
    }

    public ResponseEntity<?> executeApprovedWorkflowSdkParamUpdate(ConnectionIdentity actor, String approvalId) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.WORKFLOW_PUBLISH);
        var frozen = claim.arguments();
        String workflowId;
        String baseRevision;
        Map<String, Object> overrides;
        try {
            workflowId = (String) frozen.get("workflowId");
            baseRevision = (String) frozen.get("baseRevision");
            if (!StringUtils.hasText(workflowId) || !workflowSdkParamSubject(workflowId).equals(claim.subject())) {
                throw changed(WORKFLOW_SDK_PARAM_STATE_CHANGED);
            }
            overrides = frozen.get("overrides") == null ? Map.of() : json.convertValue(frozen.get("overrides"), MAP);
            Map<String, Object> latest = snapshotWorkflowSdkParams(actor, workflowId, baseRevision, overrides);
            latest.put("invocationId", frozen.get("invocationId"));
            if (!json.valueToTree(latest).equals(json.valueToTree(frozen))) {
                throw changed(WORKFLOW_SDK_PARAM_STATE_CHANGED);
            }
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return refusal(denied, WORKFLOW_SDK_PARAM_STATE_CHANGED);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("baseRevision", baseRevision);
        payload.put("overrides", overrides);

        ResponseEntity<?> response;
        try {
            response = port.call(actor.session(), Operation.WORKFLOW_SDK_PARAM_UPDATE, workflowId, null, payload);
        } catch (ResponseStatusException rejected) {
            if (!rejected.getStatusCode().is4xxClientError()) {
                return unknown(actor, approvalId, Map.of("workflowId", workflowId),
                        "代码定义 Workflow 参数热调结果未确认，请先用 reachai_workflow_working_copy 查看当前修订与热调参数，不要直接新建申请重试。");
            }
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_SDK_PARAM_REJECTED");
            return ResponseEntity.status(rejected.getStatusCode()).build();
        } catch (FeignException remote) {
            if (remote.status() >= 400 && remote.status() < 500) {
                approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_SDK_PARAM_REJECTED");
                return ResponseEntity.status(remote.status()).build();
            }
            return unknown(actor, approvalId, Map.of("workflowId", workflowId),
                    "代码定义 Workflow 参数热调结果未确认，请先用 reachai_workflow_working_copy 查看当前修订与热调参数，不要直接新建申请重试。");
        } catch (IllegalArgumentException rejected) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_SDK_PARAM_REJECTED");
            return ResponseEntity.badRequest().build();
        } catch (RuntimeException uncertain) {
            return unknown(actor, approvalId, Map.of("workflowId", workflowId),
                    "代码定义 Workflow 参数热调结果未确认，请先用 reachai_workflow_working_copy 查看当前修订与热调参数，不要直接新建申请重试。");
        }
        return finalizeApprovedDispatch(actor, approvalId, response,
                "PLATFORM_APPROVAL_SDK_PARAM_REJECTED",
                Map.of("workflowId", workflowId),
                "代码定义 Workflow 参数热调结果未确认，请先用 reachai_workflow_working_copy 查看当前修订与热调参数，不要直接新建申请重试。");
    }

    private Map<String, Object> snapshotWorkflowSdkParams(ConnectionIdentity actor,
                                                          String rawWorkflowId,
                                                          String rawBaseRevision,
                                                          Map<String, Object> rawOverrides) {
        String workflowId = requireSafeId(rawWorkflowId, "workflowId");
        if (!StringUtils.hasText(rawBaseRevision) || rawBaseRevision.trim().length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "baseRevision is required");
        }
        String baseRevision = rawBaseRevision.trim();
        Map<String, Map<String, Object>> normalizedOverrides = validateSdkOverrides(rawOverrides);

        ResponseEntity<?> inspectRes = port.call(
                actor.session(), Operation.WORKFLOW_SDK_PARAM_INSPECT, workflowId, null, Map.of());
        JsonNode wfNode = unwrapObjectData(inspectRes);
        String actualId = textOrNull(wfNode.get("id"));
        if (actualId == null) {
            actualId = textOrNull(wfNode.get("workflowId"));
        }
        if (!workflowId.equals(actualId)) {
            throw changed(WORKFLOW_SDK_PARAM_STATE_CHANGED);
        }
        String authority = textOrNull(wfNode.get("definitionAuthority"));
        if (!"SDK".equalsIgnoreCase(authority)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅代码定义（SDK）的 Workflow 支持安全参数热调");
        }
        String currentRevision = textOrNull(wfNode.get("revision"));
        if (currentRevision != null && !baseRevision.equals(currentRevision)) {
            throw changed(WORKFLOW_SDK_PARAM_STATE_CHANGED);
        }

        Map<String, Object> beforeOverrides = extractCurrentSdkOverrides(wfNode);
        String graphSpecJson = textOrNull(wfNode.get("graphSpecJson"));
        String graphDigest = graphSpecJson == null ? null : sha256Hex(graphSpecJson);

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("projectId", wfNode.hasNonNull("projectId") ? wfNode.get("projectId").asLong() : null);
        before.put("projectCode", textOrNull(wfNode.get("projectCode")));
        before.put("status", textOrNull(wfNode.get("status")));
        before.put("definitionAuthority", authority);
        before.put("revision", currentRevision != null ? currentRevision : baseRevision);
        before.put("graphDigest", graphDigest);
        before.put("sdkParamOverrides", beforeOverrides);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contractVersion", 1);
        result.put("workflowId", workflowId);
        result.put("baseRevision", baseRevision);
        result.put("before", before);
        result.put("overrides", normalizedOverrides);
        return canonicalMap(result, WORKFLOW_SDK_PARAM_STATE_CHANGED);
    }

    private static Map<String, Map<String, Object>> validateSdkOverrides(Map<String, Object> rawOverrides) {
        if (rawOverrides == null || rawOverrides.size() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "overrides must be a map of at most 128 nodes");
        }
        Map<String, Map<String, Object>> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : rawOverrides.entrySet()) {
            String nodeId = entry.getKey() == null ? "" : entry.getKey().trim();
            if (nodeId.isEmpty() || nodeId.length() > 128 || !(entry.getValue() instanceof Map<?, ?> rawFields)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "each override entry must map a nodeId to an object of parameter fields");
            }
            if (rawFields.size() > 32) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "too many override fields for node " + nodeId);
            }
            Map<String, Object> fields = new LinkedHashMap<>();
            for (Map.Entry<?, ?> field : rawFields.entrySet()) {
                if (!(field.getKey() instanceof String fieldName) || fieldName.isBlank() || fieldName.length() > 64) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid override field name");
                }
                fields.put(fieldName.trim(), field.getValue());
            }
            normalized.put(nodeId, fields);
        }
        return normalized;
    }

    private Map<String, Object> extractCurrentSdkOverrides(JsonNode wfNode) {
        JsonNode extraNode = wfNode.get("extra");
        if (extraNode != null && extraNode.isObject() && extraNode.hasNonNull("sdkParamOverrides")
                && extraNode.get("sdkParamOverrides").isObject()) {
            return json.convertValue(extraNode.get("sdkParamOverrides"), MAP);
        }
        String extraJson = textOrNull(wfNode.get("extraJson"));
        if (StringUtils.hasText(extraJson)) {
            try {
                JsonNode parsed = json.readTree(extraJson);
                if (parsed != null && parsed.isObject() && parsed.hasNonNull("sdkParamOverrides")
                        && parsed.get("sdkParamOverrides").isObject()) {
                    return json.convertValue(parsed.get("sdkParamOverrides"), MAP);
                }
            } catch (Exception ignored) {
                // Malformed historical extraJson falls back to empty overrides map.
            }
        }
        return Map.of();
    }

    private static String workflowSdkParamSubject(String workflowId) {
        return "WORKFLOW_SDK_PARAM:" + workflowId;
    }

    // ------------------------------------------------------------------ 5. Workflow External API Key Revoke

    public ResponseEntity<?> requestWorkflowExternalApiKeyRevoke(ConnectionIdentity actor,
                                                                 String workflowId,
                                                                 String keyId,
                                                                 String invocationId) {
        Map<String, Object> frozen;
        try {
            frozen = snapshotExternalApiKeyRevoke(actor, workflowId, keyId);
        } catch (RuntimeException refused) {
            return refusal(refused, WORKFLOW_EXTERNAL_API_KEY_STATE_CHANGED);
        }
        frozen.put("invocationId", invocationId);
        String canonicalWorkflowId = (String) frozen.get("workflowId");
        String canonicalKeyId = (String) frozen.get("keyId");
        return ResponseEntity.ok(approvals.prepare(
                actor,
                PlatformAiApprovalService.WORKFLOW_EXTERNAL_API_KEY_REVOKE,
                workflowApiKeySubject(canonicalWorkflowId, canonicalKeyId),
                frozen));
    }

    public ResponseEntity<?> executeApprovedWorkflowExternalApiKeyRevoke(ConnectionIdentity actor, String approvalId) {
        var claim = approvals.claim(actor, approvalId, PlatformAiApprovalService.WORKFLOW_EXTERNAL_API_KEY_REVOKE);
        var frozen = claim.arguments();
        String workflowId;
        String keyId;
        try {
            workflowId = (String) frozen.get("workflowId");
            keyId = (String) frozen.get("keyId");
            if (!StringUtils.hasText(workflowId) || !StringUtils.hasText(keyId)
                    || !workflowApiKeySubject(workflowId, keyId).equals(claim.subject())) {
                throw changed(WORKFLOW_EXTERNAL_API_KEY_STATE_CHANGED);
            }
            Map<String, Object> latest = snapshotExternalApiKeyRevoke(actor, workflowId, keyId);
            latest.put("invocationId", frozen.get("invocationId"));
            if (!json.valueToTree(latest).equals(json.valueToTree(frozen))) {
                throw changed(WORKFLOW_EXTERNAL_API_KEY_STATE_CHANGED);
            }
        } catch (RuntimeException denied) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return refusal(denied, WORKFLOW_EXTERNAL_API_KEY_STATE_CHANGED);
        }

        ResponseEntity<?> response;
        try {
            response = port.call(actor.session(), Operation.WORKFLOW_EXTERNAL_API_KEY_REVOKE,
                    workflowId, keyId, Map.of());
        } catch (ResponseStatusException rejected) {
            if (!rejected.getStatusCode().is4xxClientError()) {
                return unknown(actor, approvalId, Map.of("workflowId", workflowId, "keyId", keyId),
                        "对外 API Key 吊销结果未确认，请先用 reachai_workflow_external_api_keys_list 核对该密钥状态，不要直接新建申请重试。");
            }
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_API_KEY_REVOKE_REJECTED");
            return ResponseEntity.status(rejected.getStatusCode()).build();
        } catch (FeignException remote) {
            if (remote.status() >= 400 && remote.status() < 500) {
                approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_API_KEY_REVOKE_REJECTED");
                return ResponseEntity.status(remote.status()).build();
            }
            return unknown(actor, approvalId, Map.of("workflowId", workflowId, "keyId", keyId),
                    "对外 API Key 吊销结果未确认，请先用 reachai_workflow_external_api_keys_list 核对该密钥状态，不要直接新建申请重试。");
        } catch (IllegalArgumentException rejected) {
            approvals.finish(actor, approvalId, "FAILED", "PLATFORM_APPROVAL_API_KEY_REVOKE_REJECTED");
            return ResponseEntity.badRequest().build();
        } catch (RuntimeException uncertain) {
            return unknown(actor, approvalId, Map.of("workflowId", workflowId, "keyId", keyId),
                    "对外 API Key 吊销结果未确认，请先用 reachai_workflow_external_api_keys_list 核对该密钥状态，不要直接新建申请重试。");
        }
        return finalizeApprovedDispatch(actor, approvalId, response,
                "PLATFORM_APPROVAL_API_KEY_REVOKE_REJECTED",
                Map.of("workflowId", workflowId, "keyId", keyId),
                "对外 API Key 吊销结果未确认，请先用 reachai_workflow_external_api_keys_list 核对该密钥状态，不要直接新建申请重试。");
    }

    private Map<String, Object> snapshotExternalApiKeyRevoke(ConnectionIdentity actor,
                                                             String rawWorkflowId,
                                                             String rawKeyId) {
        String workflowId = requireSafeId(rawWorkflowId, "workflowId");
        String keyId = requireSafeId(rawKeyId, "keyId");

        ResponseEntity<?> listRes = port.call(
                actor.session(), Operation.WORKFLOW_EXTERNAL_API_KEYS_INSPECT, workflowId, keyId, Map.of());
        JsonNode keysNode = unwrapData(listRes);
        if (keysNode == null || !keysNode.isArray()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Unable to inspect workflow external API keys");
        }
        JsonNode matched = null;
        for (JsonNode item : keysNode) {
            if (keyId.equals(item.path("keyId").asText())) {
                matched = item;
                break;
            }
        }
        if (matched == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "API Key 不存在");
        }
        JsonNode revokedAt = matched.get("revokedAt");
        if (revokedAt != null && !revokedAt.isNull() && StringUtils.hasText(revokedAt.asText())) {
            throw changed(WORKFLOW_EXTERNAL_API_KEY_STATE_CHANGED);
        }

        // Exclude lastUsedAt so live external requests during review do not cause spurious conflicts.
        Map<String, Object> keySnapshot = new LinkedHashMap<>();
        for (String field : API_KEY_SNAPSHOT_FIELDS) {
            keySnapshot.put(field, matched.has(field) ? json.convertValue(matched.get(field), Object.class) : null);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contractVersion", 1);
        result.put("workflowId", workflowId);
        result.put("keyId", keyId);
        result.put("beforeKey", keySnapshot);
        return canonicalMap(result, WORKFLOW_EXTERNAL_API_KEY_STATE_CHANGED);
    }

    private static String workflowApiKeySubject(String workflowId, String keyId) {
        return "WORKFLOW_API_KEY:" + workflowId + ":" + keyId;
    }

    // ------------------------------------------------------------------ 6. Agent Learned Flow Draft Create

    public ResponseEntity<?> createAgentLearnedFlowDraft(ConnectionIdentity actor,
                                                         String rawAgentId,
                                                         String rawSourceRef) {
        String agentId = requireSafeId(rawAgentId, "agentId");
        if (!StringUtils.hasText(rawSourceRef) || rawSourceRef.trim().length() > 256) {
            throw new IllegalArgumentException("sourceRef is required");
        }
        String sourceRef = rawSourceRef.trim();
        ResponseEntity<?> response;
        try {
            response = port.call(actor.session(), Operation.AGENT_LEARNED_FLOW_DRAFT_CREATE,
                    agentId, null, Map.of("sourceRef", sourceRef));
        } catch (ResponseStatusException definite) {
            if (definite.getStatusCode().is4xxClientError()) {
                throw definite;
            }
            response = null;
        } catch (IllegalArgumentException definite) {
            throw definite;
        } catch (FeignException remote) {
            if (remote.status() >= 400 && remote.status() < 500) {
                throw remote;
            }
            response = null;
        } catch (RuntimeException uncertain) {
            response = null;
        }
        if (response == null || response.getStatusCode().is5xxServerError()) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("status", "UNKNOWN");
            body.put("agentId", agentId);
            body.put("sourceRef", sourceRef);
            body.put("message", "直达流程草稿生成结果未确认，请先用 reachai_workflows_list 或 reachai_agent_learned_flows 查看是否已生成草稿，不要直接重复提交。");
            return ResponseEntity.accepted().body(body);
        }
        return response;
    }

    // ------------------------------------------------------------------ 7. Flow Evolution Overview

    public ResponseEntity<?> flowEvolutionOverview(ConnectionIdentity actor,
                                                   String rawProjectCode,
                                                   Integer days,
                                                   Boolean refresh) {
        Map<String, Object> query = new LinkedHashMap<>();
        String projectCode = null;
        if (StringUtils.hasText(rawProjectCode)) {
            projectCode = requireSafeId(rawProjectCode, "projectCode");
            query.put("projectCode", projectCode);
        }
        if (days != null) {
            if (days < 1 || days > 90) {
                throw new IllegalArgumentException("days must be between 1 and 90");
            }
            query.put("days", days);
        }
        if (refresh != null) {
            query.put("refresh", refresh);
        }
        return port.call(actor.session(), Operation.FLOW_EVOLUTION_OVERVIEW, projectCode, null, query);
    }

    // ------------------------------------------------------------------ 8. EvalOps v2 Evaluator Suite Create

    public ResponseEntity<?> createEvalEvaluatorSuite(ConnectionIdentity actor,
                                                      String rawName,
                                                      Map<String, Object> config) {
        if (!StringUtils.hasText(rawName) || rawName.trim().length() > 128) {
            throw new IllegalArgumentException("name is required and must be at most 128 characters");
        }
        String name = rawName.trim();
        validateEvaluatorSuiteConfig(config);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", name);
        payload.put("config", config);

        ResponseEntity<?> response;
        try {
            response = port.call(actor.session(), Operation.EVAL_EVALUATOR_SUITE_CREATE, null, null, payload);
        } catch (ResponseStatusException definite) {
            if (definite.getStatusCode().is4xxClientError()) {
                throw definite;
            }
            response = null;
        } catch (IllegalArgumentException definite) {
            throw definite;
        } catch (FeignException remote) {
            if (remote.status() >= 400 && remote.status() < 500) {
                throw remote;
            }
            response = null;
        } catch (RuntimeException uncertain) {
            response = null;
        }
        if (response == null || response.getStatusCode().is5xxServerError()) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("status", "UNKNOWN");
            body.put("name", name);
            body.put("message", "裁判套件创建结果未确认，请先用 reachai_eval_evaluator_suites 查看套件列表核对，不要直接重复创建。");
            return ResponseEntity.accepted().body(body);
        }
        return response;
    }

    private static void validateEvaluatorSuiteConfig(Map<String, Object> config) {
        if (config == null || config.isEmpty()) throw new IllegalArgumentException("config is required");
        Object evaluators = config.get("evaluators");
        if (!(evaluators instanceof List<?> list) || list.isEmpty() || list.size() > 32) {
            throw new IllegalArgumentException("config.evaluators must be a non-empty list of at most 32 evaluators");
        }
        Object threshold = config.get("passThreshold");
        if (threshold != null && (!(threshold instanceof Number num)
                || Double.isNaN(num.doubleValue()) || num.doubleValue() < 0.0 || num.doubleValue() > 1.0)) {
            throw new IllegalArgumentException("config.passThreshold must be between 0 and 1");
        }
    }

    private ResponseEntity<?> finalizeApprovedDispatch(ConnectionIdentity actor, String approvalId,
                                                       ResponseEntity<?> response, String rejectedCode,
                                                       Map<String, Object> contextFields, String unknownMessage) {
        if (response != null && response.getStatusCode().is4xxClientError()) {
            approvals.finish(actor, approvalId, "FAILED", rejectedCode);
            return ResponseEntity.status(response.getStatusCode()).body(response.getBody());
        }
        if (response == null || !response.getStatusCode().is2xxSuccessful()) {
            return unknown(actor, approvalId, contextFields, unknownMessage);
        }
        approvals.finish(actor, approvalId, "SUCCEEDED", null);
        return response;
    }

    private ResponseEntity<?> unknown(ConnectionIdentity actor, String approvalId,
                                      Map<String, Object> contextFields, String message) {
        approvals.finish(actor, approvalId, "UNKNOWN", "PLATFORM_APPROVAL_EXECUTION_UNKNOWN");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UNKNOWN");
        body.put("approvalId", approvalId);
        if (contextFields != null) body.putAll(contextFields);
        body.put("message", message);
        return ResponseEntity.accepted().body(body);
    }

    private JsonNode unwrapObjectData(ResponseEntity<?> response) {
        JsonNode node = unwrapData(response);
        if (node == null || !node.isObject()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Unexpected owner response shape");
        }
        return node;
    }

    private JsonNode unwrapData(ResponseEntity<?> response) {
        if (response == null || !response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new ResponseStatusException(response == null ? HttpStatus.SERVICE_UNAVAILABLE : response.getStatusCode());
        }
        Object body = response.getBody();
        if (body instanceof ApiResult<?> api) {
            if (api.getCode() != 200) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, api.getMessage());
            return json.valueToTree(api.getData());
        }
        return json.valueToTree(body);
    }

    private Map<String, Object> canonicalMap(Map<String, Object> raw, String stateChangedCode) {
        try {
            return json.readValue(json.writeValueAsBytes(raw), MAP);
        } catch (Exception invalid) {
            throw changed(stateChangedCode);
        }
    }

    private static String requireSafeId(String raw, String fieldName) {
        if (!StringUtils.hasText(raw) || !raw.trim().matches(SAFE_ID_PATTERN)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid " + fieldName);
        }
        return raw.trim();
    }

    private static String normalizeOptionalModelId(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.trim();
        if (!trimmed.matches(MODEL_ID_PATTERN)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid modelInstanceId");
        return trimmed;
    }

    private static long positiveLongValue(Object raw) {
        if (raw instanceof Number number && number.longValue() > 0) return number.longValue();
        throw new IllegalArgumentException("positive numeric id is required");
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) return null;
        String text = node.asText(null);
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private static String sha256Hex(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static ResponseStatusException changed(String code) {
        return new ResponseStatusException(HttpStatus.CONFLICT, code);
    }

    private static ResponseEntity<?> refusal(RuntimeException failure, String stateChangedCode) {
        int status = failure instanceof ResponseStatusException denied ? denied.getStatusCode().value()
                : failure instanceof FeignException remote && remote.status() > 0 ? remote.status()
                : failure instanceof IllegalArgumentException || failure instanceof ClassCastException
                        || failure instanceof NullPointerException ? 400 : 503;
        return status == 409
                ? ResponseEntity.status(409).body(Map.of("code", stateChangedCode))
                : ResponseEntity.status(status).build();
    }
}
