package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.governance.ControlToolAclPlatformOperations;
import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiCallRecords;
import com.enterprise.ai.control.identity.PlatformAiConnectionService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.Tool;
import com.enterprise.ai.control.mcp.application.port.*;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService.McpToolCallResult;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.enterprise.ai.control.mcp.application.platform.McpPlatformPermissionPolicy.APPROVAL_TOOLS;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformPermissionPolicy.OPEN_WORLD_TOOLS;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformPermissionPolicy.READ_ONLY_TRIAL_TOOLS;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformPermissionPolicy.allowed;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.failed;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.fromResponse;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.fromWorkflowTrialResponse;

/** Platform-user MCP tools; employee credentials and platform connections never substitute for each other. */
@Service
@RequiredArgsConstructor
public class McpPlatformProtocolService {

    private static final List<Tool> TOOLS;
    private static final Map<String, Tool> TOOLS_BY_NAME;
    private static final String CATALOG_REVISION;

    static {
        List<Tool> catalog = new ArrayList<>();
        catalog.addAll(McpPlatformGovernanceHubTools.TOOLS);
        catalog.addAll(McpPlatformKnowledgeTools.TOOLS);
        catalog.addAll(McpPlatformCapabilityTools.TOOLS);
        catalog.addAll(McpPlatformIntegrationCodingTools.TOOLS);
        catalog.addAll(McpPlatformModelSkillTools.TOOLS);
        catalog.addAll(McpPlatformRunAutomationEvalTools.TOOLS);
        catalog.addAll(McpPlatformWorkflowAgentTools.TOOLS);
        catalog.addAll(McpPlatformPromptCheckpointStoreTools.TOOLS);
        catalog.addAll(McpPlatformExtendedModelSkillTools.TOOLS);
        catalog.addAll(McpPlatformExtendedWorkflowOpsTools.TOOLS);
        TOOLS = List.copyOf(catalog);

        Map<String, Tool> byName = new LinkedHashMap<>(TOOLS.size() * 2);
        for (Tool tool : TOOLS) {
            byName.put(tool.name(), tool);
        }
        TOOLS_BY_NAME = Collections.unmodifiableMap(byName);
        CATALOG_REVISION = McpPlatformGatewayTools.computeCatalogRevision(TOOLS);
    }

    private static final String PLATFORM_MCP_INSTRUCTIONS = """
            这是 ReachAI 平台管理 MCP 连接，以当前已授权的平台账号身份操作 ReachAI 平台。
            1. 新对话首次确认：如果用户在当前对话中首次提出宽泛需求（例如「帮我建一个 Workflow」「查看我的项目接入情况」「帮我配置智能体或知识库」），且未明确提到 ReachAI、也未粘贴 ReachAI 任务说明或领取码，请先向用户简短确认：「是否要在 ReachAI 平台中为你处理？」——用户也可能打算用其他工具或本地方式处理。用户确认后、已明确提到 ReachAI、或本对话已确认过时，直接执行，不再重复询问。
            2. 永久固定网关工具（免客户端刷新同步服务端最新能力）：
               - 会话起点与体检：先用 reachai_context 查看当前身份、授权项目、目录版本与权限快照同步状态（传 projectCode 可顺带接入体检）。
               - 按需读取指引：确认在 ReachAI 中处理后，执行具体平台任务前先调用 reachai_guide（兼容原 reachai_integration_guide；先省略 topic 读取目录，指定 topic 自动返回操作规范与关联底层工具最新 inputSchema）。
               - 模块目录与检索：用 reachai_catalog 按 10 大业务模块浏览、关键词检索或分页拉取工具，按需用 reachai_tool_schema 查看最新精确契约。
               - 四级安全执行：按工具对应的 executor 分别通过 reachai_read（纯只读）、reachai_trial（外部请求/模型只读试运行）、reachai_write_draft（工作区草稿与安全写入）、reachai_approval（高影响变更 REQUEST → 本人批准 → EXECUTE）调用。
            3. 权限与审核：只使用当前连接可见的平台工具；需要审核的操作仅提交申请，请用户在「待办与审核」中批准，不绕过审核。""";

    final PlatformAiConnectionService connections;
    final McpPlatformReadPort reads;
    final McpPlatformProjectCatalogPort projects;
    final McpPlatformCapabilityReadPort capabilities;
    final McpPlatformCapabilityInvocationPort invocations;
    final McpPlatformKnowledgePort knowledge;
    final McpPlatformWorkflowAuthoringPort authoring;
    final McpPlatformWorkflowTrialPort workflowTrials;
    final McpPlatformAgentAuthoringPort agentAuthoring;
    final McpPlatformAgentReleaseService agentReleases;
    final PlatformAiApprovalService approvals;
    final ObjectMapper objectMapper;
    final PlatformAuthAuditService audit;
    final McpPlatformWorkflowReleaseService workflowReleases;
    final McpPlatformModelCatalogPort models;
    final McpPlatformSkillCatalogPort skills;
    final McpPlatformKnowledgeCatalogPort knowledgeCatalog;
    final McpPlatformKnowledgeSettingsPort knowledgeSettings;
    final McpPlatformKnowledgeSettingsApprovalService knowledgeSettingsApprovals;
    final McpPlatformPageAssistantSyncService pageAssistantSync;
    final McpPlatformWorkflowRollbackService workflowRollbacks;
    final McpPlatformKnowledgeImportService knowledgeImports;
    final McpPlatformSkillGovernanceService skillGovernance;
    final McpPlatformSkillMarketPort skillMarket;
    final McpPlatformBusinessSystemReadPort businessSystems;
    final ControlToolAclPlatformOperations toolAcl;
    final McpPlatformToolAclService toolAclChanges;
    final McpPlatformBusinessSystemChangeService businessSystemChanges;
    final McpPlatformKnowledgeChunkService knowledgeChunks;
    final McpPlatformUploadToolsService uploadTools;
    final McpPlatformSkillCapturePort skillCaptures;
    final McpPlatformModelWritePort modelWrites;
    final McpPlatformModelChangeService modelChanges;
    final McpPlatformModelAccountService modelAccounts;
    final McpPlatformPublicationPort mcpPublications;
    final McpPlatformPublicationService mcpPublicationChanges;
    final McpPlatformAutomationPort automations;
    final McpPlatformAutomationService automationChanges;
    final McpPlatformRunOpsService runOps;
    final McpPlatformAccountService accounts;
    final McpPlatformBusinessIndexService businessIndexes;
    final McpPlatformA2aReadPort a2a;
    final McpPlatformOpsReadPort opsReads;
    final McpPlatformAgentLifecycleService agentLifecycle;
    final McpPlatformHttpConnectionService httpConnections;
    final McpPlatformIdentityMappingService identityMappings;
    final McpPlatformKnowledgeBaseService knowledgeBases;
    final McpPlatformCapabilityReviewService capabilityReviews;
    final McpPlatformMemoryPort memories;
    final PlatformAiCallRecords callRecords;
    final McpPlatformEmbedService embed;
    final McpPlatformApiMarketService apiMarket;
    final McpPlatformCatalogResourceService catalogResources;
    final McpPlatformProjectPagesService projectPages;
    final McpPlatformWorkflowCredentialService workflowCredentials;
    final McpPlatformDebugSessionService debugSessions;
    final McpPlatformHttpApiAcceptService httpApiAccept;
    final McpPlatformSystemStatusService systemStatus;
    final McpPlatformAiCodingService aiCoding;
    final McpPlatformMemoryErasureService memoryErasures;
    final McpPlatformAgentWorkflowService agentWorkflows;
    final McpPlatformPageWorkflowDeliveryService pageWorkflowDeliveries;
    final McpPlatformRunCandidateService runCandidates;
    final McpPlatformIntegrationService integration;

    /** Field-injected so existing positional test construction stays valid; present in every real context. */
    @Autowired(required = false)
    McpPlatformCapabilityRetrofitService capabilityRetrofit;
    @Autowired(required = false)
    McpPlatformOnboardingEnrollmentService onboardingEnrollment;
    @Autowired(required = false)
    ProjectOnboardingMcpService projectOnboarding;
    @Autowired(required = false)
    McpPlatformResourceGrantsReadPort resourceGrants;
    @Autowired(required = false)
    McpPlatformActivityReadPort activityReads;
    @Autowired(required = false)
    McpPlatformOnboardingCheckpointPort onboardingCheckpoint;
    @Autowired(required = false)
    McpPlatformPromptGovernanceService promptGovernance;
    @Autowired(required = false)
    McpPlatformExtendedModelSkillService extendedModelSkills;
    @Autowired(required = false)
    McpPlatformExtendedWorkflowOpsService extendedWorkflowOps;

    McpPlatformExtendedModelSkillService requireExtendedModelSkills() {
        if (extendedModelSkills == null) throw new IllegalStateException("扩展知识库、Skill 与模型工具不可用");
        return extendedModelSkills;
    }

    McpPlatformExtendedWorkflowOpsService requireExtendedWorkflowOps() {
        if (extendedWorkflowOps == null) throw new IllegalStateException("扩展工作流与运营治理工具不可用");
        return extendedWorkflowOps;
    }

    McpPlatformPromptGovernanceService requirePromptGovernance() {
        if (promptGovernance == null) throw new IllegalStateException("提示词与项目实体存储工具不可用");
        return promptGovernance;
    }

    McpPlatformOnboardingCheckpointPort requireOnboardingCheckpoint() {
        if (onboardingCheckpoint == null) throw new IllegalStateException("项目接入检查点工具不可用");
        return onboardingCheckpoint;
    }

    McpPlatformResourceGrantsReadPort requireResourceGrants() {
        if (resourceGrants == null) throw new IllegalStateException("项目资源授权读取不可用");
        return resourceGrants;
    }

    McpPlatformActivityReadPort requireActivityReads() {
        if (activityReads == null) throw new IllegalStateException("主动感知统计读取不可用");
        return activityReads;
    }

    McpPlatformOnboardingEnrollmentService requireOnboardingEnrollment() {
        if (onboardingEnrollment == null) throw new IllegalStateException("首次注册授权不可用");
        return onboardingEnrollment;
    }

    ProjectOnboardingMcpService requireProjectOnboarding() {
        if (projectOnboarding == null) throw new IllegalStateException("项目接入工具不可用");
        return projectOnboarding;
    }

    McpPlatformCapabilityRetrofitService requireRetrofit() {
        if (capabilityRetrofit == null) throw new IllegalStateException("业务能力改造工具不可用");
        return capabilityRetrofit;
    }

    public ConnectionIdentity authenticate(String token) {
        return connections.authenticate(token).orElseThrow(() ->
                new McpDomainException("MCP_CLIENT_UNAUTHORIZED", "platform AI connection is invalid"));
    }

    /** MCP handshake instructions sent to external AI tools on every session initialize. */
    public String instructions(ConnectionIdentity identity) {
        return identity == null ? null : PLATFORM_MCP_INSTRUCTIONS;
    }

    /** Permanent 8-tool MCP tools/list surface exposed over /mcp/platform. */
    public List<Map<String, Object>> protocolTools(ConnectionIdentity identity) {
        return McpPlatformGatewayTools.protocolTools(identity);
    }

    static List<Tool> registeredDomainTools() {
        return TOOLS;
    }

    /** Underlying domain tools authorized for this connection (backing reachai_catalog and unit tests). */
    public List<Map<String, Object>> visibleTools(ConnectionIdentity identity) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Tool tool : TOOLS) {
            if (!allowed(identity, tool)) continue;
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", tool.properties());
            schema.put("required", tool.required());
            schema.put("additionalProperties", false);
            result.add(Map.of("name", tool.name(), "description", tool.description(), "inputSchema", schema,
                    "annotations", Map.of("readOnlyHint", tool.readOnly(), "destructiveHint", !tool.readOnly(),
                            "openWorldHint", OPEN_WORLD_TOOLS.contains(tool.name()))));
        }
        return result;
    }

    /**
     * 「我能办的事」 for a platform account: the tools a new connection created now would see.
     * Distinguish real read-only trials from inspection and platform edits.
     */
    public List<Capability> capabilities(PlatformAuthenticatedSession session) {
        ConnectionIdentity identity = new ConnectionIdentity(null, null, session);
        List<Capability> result = new ArrayList<>();
        for (Tool tool : TOOLS) {
            if (!allowed(identity, tool)) continue;
            boolean approvalRequired = APPROVAL_TOOLS.contains(tool.name());
            CapabilityExecutionMode mode = approvalRequired ? CapabilityExecutionMode.APPROVAL
                    : READ_ONLY_TRIAL_TOOLS.contains(tool.name()) ? CapabilityExecutionMode.READ_ONLY_TRIAL
                    : tool.readOnly() ? CapabilityExecutionMode.READ : CapabilityExecutionMode.PLATFORM_WRITE;
            result.add(new Capability(tool.name(), tool.description(), tool.readOnly(), approvalRequired, mode));
        }
        return result;
    }

    public enum CapabilityExecutionMode { READ, READ_ONLY_TRIAL, PLATFORM_WRITE, APPROVAL }

    public record Capability(String name, String description, boolean readOnly, boolean approvalRequired,
                             CapabilityExecutionMode executionMode) {
    }

    public McpToolCallResult callTool(ConnectionIdentity identity, String name, Map<String, Object> args) {
        if (McpPlatformGatewayTools.isGatewayTool(name)) {
            if (identity == null || identity.session() == null || identity.session().user() == null) {
                throw new McpDomainException("MCP_CLIENT_UNAUTHORIZED", "platform AI connection is invalid");
            }
            return McpPlatformGatewayTools.dispatch(this, identity, name, args, TOOLS, TOOLS_BY_NAME, CATALOG_REVISION);
        }
        return callInnerTool(identity, name, args);
    }

    McpToolCallResult callInnerTool(ConnectionIdentity identity, String name, Map<String, Object> args) {
        Tool tool = name == null ? null : TOOLS_BY_NAME.get(name);
        if (tool == null) {
            throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform tool");
        }
        if (!allowed(identity, tool)) {
            throw new McpDomainException("MCP_TOOL_ACL_DENIED", "platform permission is required");
        }
        Map<String, Object> arguments = args == null ? Map.of() : args;
        if (!tool.properties().keySet().containsAll(arguments.keySet())) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "unexpected tool argument");
        }
        PlatformAuthenticatedSession actor = identity.session();
        if ("reachai_platform_profile".equals(name)) {
            Map<String, Object> profile = new LinkedHashMap<>();
            profile.put("connectionId", identity.connectionId());
            profile.put("toolKind", identity.toolKind());
            profile.put("userId", actor.user().getId());
            profile.put("username", actor.user().getUsername());
            profile.put("roles", actor.roles());
            profile.put("permissionGrants", actor.permissionGrants());
            return new McpToolCallResult(true, profile, null, null, null);
        }
        try {
            ResponseEntity<?> response = dispatchToDomain(identity, name, arguments);
            return "reachai_workflow_trial_read_only".equals(name)
                    ? fromWorkflowTrialResponse(response)
                    : fromResponse(response);
        } catch (ResponseStatusException failure) {
            if (failure.getStatusCode().value() == HttpStatus.FORBIDDEN.value()) {
                throw new McpDomainException("MCP_TOOL_ACL_DENIED", "platform resource permission is required");
            }
            if (failure.getStatusCode().value() == HttpStatus.UNAUTHORIZED.value()) {
                throw new McpDomainException("MCP_CLIENT_UNAUTHORIZED", "platform AI connection is invalid");
            }
            if (failure.getStatusCode().value() == HttpStatus.BAD_REQUEST.value()) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "invalid platform tool arguments");
            }
            return failed(failure.getStatusCode().value());
        } catch (FeignException failure) {
            return failed(failure.status() > 0 ? failure.status() : 502);
        } catch (IllegalArgumentException failure) {
            throw new McpDomainException("MCP_PARAMS_INVALID", safeParamReason(failure.getMessage()));
        }
    }

    private static String safeParamReason(String raw) {
        if (raw == null || raw.isBlank()) return "invalid platform tool arguments";
        String clean = raw.replaceAll("[\\p{Cntrl}&&[^\\t]]", " ").trim();
        String lower = clean.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("bearer ") || lower.contains("secret") || lower.contains("password") || lower.contains("rpi_")) {
            return "invalid platform tool arguments";
        }
        return clean.length() > 240 ? clean.substring(0, 240) : clean;
    }

    private ResponseEntity<?> dispatchToDomain(ConnectionIdentity identity, String name, Map<String, Object> arguments) {
        if (McpPlatformKnowledgeTools.supports(name)) {
            return McpPlatformKnowledgeTools.dispatch(this, identity, name, arguments);
        }
        if (McpPlatformCapabilityTools.supports(name)) {
            return McpPlatformCapabilityTools.dispatch(this, identity, name, arguments);
        }
        if (McpPlatformIntegrationCodingTools.supports(name)) {
            return McpPlatformIntegrationCodingTools.dispatch(this, identity, name, arguments);
        }
        if (McpPlatformWorkflowAgentTools.supports(name)) {
            return McpPlatformWorkflowAgentTools.dispatch(this, identity, name, arguments);
        }
        if (McpPlatformModelSkillTools.supports(name)) {
            return McpPlatformModelSkillTools.dispatch(this, identity, name, arguments);
        }
        if (McpPlatformRunAutomationEvalTools.supports(name)) {
            return McpPlatformRunAutomationEvalTools.dispatch(this, identity, name, arguments);
        }
        if (McpPlatformGovernanceHubTools.supports(name)) {
            return McpPlatformGovernanceHubTools.dispatch(this, identity, name, arguments);
        }
        if (McpPlatformPromptCheckpointStoreTools.supports(name)) {
            return McpPlatformPromptCheckpointStoreTools.dispatch(this, identity, name, arguments);
        }
        if (McpPlatformExtendedModelSkillTools.supports(name)) {
            return McpPlatformExtendedModelSkillTools.dispatch(requireExtendedModelSkills(), identity, name, arguments);
        }
        if (McpPlatformExtendedWorkflowOpsTools.supports(name)) {
            return McpPlatformExtendedWorkflowOpsTools.dispatch(requireExtendedWorkflowOps(), identity, name, arguments);
        }
        throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform tool");
    }

    /** Resolves the effective inner domain tool name for write-intent persistence and call auditing. */
    public String effectiveAuditToolName(String outerName, Map<String, Object> arguments) {
        return McpPlatformGatewayTools.effectiveAuditToolName(outerName, arguments, TOOLS_BY_NAME);
    }

    /** Only metadata is retained: arguments, output, and credential material never enter this audit. */
    public void audit(ConnectionIdentity identity, String method, String toolName, boolean success,
                      String errorCategory, String errorCode, long elapsedMs, String attemptId) {
        if (identity == null || !"tools/call".equals(method)) return;
        Map<String, Object> details = new LinkedHashMap<>();
        if (toolName != null) {
            boolean known = TOOLS_BY_NAME.containsKey(toolName) || McpPlatformGatewayTools.isGatewayTool(toolName);
            details.put("toolName", known ? toolName : "UNKNOWN");
        }
        details.put("toolKind", identity.toolKind());
        details.put("success", success);
        details.put("elapsedMs", elapsedMs);
        if (attemptId != null) details.put("attemptId", attemptId);
        if (errorCategory != null) details.put("errorCategory", errorCategory);
        if (errorCode != null) details.put("errorCode", errorCode);
        audit.record(identity.session(), "PLATFORM_AI_TOOL_CALLED", "PLATFORM_AI_CONNECTION",
                String.valueOf(identity.connectionId()), details);
    }

    /** A mutating call must leave an audit intent before it can reach the owner service. */
    public String recordWriteIntent(ConnectionIdentity identity, String toolName) {
        Tool tool = toolName == null ? null : TOOLS_BY_NAME.get(toolName);
        if (identity == null || tool == null || tool.readOnly()) return null;
        String attemptId = UUID.randomUUID().toString();
        audit.record(identity.session(), "PLATFORM_AI_TOOL_STARTED", "PLATFORM_AI_CONNECTION",
                String.valueOf(identity.connectionId()), Map.of("toolName", tool.name(),
                        "toolKind", identity.toolKind(), "attemptId", attemptId));
        return attemptId;
    }

    public static boolean isSafeWorkflowTrialError(String code) {
        return McpPlatformToolSupport.isSafeWorkflowTrialError(code);
    }
}
