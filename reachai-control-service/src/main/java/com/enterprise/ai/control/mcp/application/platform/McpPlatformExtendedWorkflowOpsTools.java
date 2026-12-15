package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.*;

/**
 * Platform MCP tools for extended Workflow, Agent, Page Copilot, Activity Insight,
 * Business User, Flow Evolution, and EvalOps v2 Evaluator Suite governance.
 */
final class McpPlatformExtendedWorkflowOpsTools {

    static final List<Tool> TOOLS = List.of(
            new Tool("reachai_page_copilot_request_provision",
                    "申请本人审核一次项目页面副驾驶（Page Copilot Supervisor Agent）开通：核对项目的平台与 Agent 写及发布权限，冻结项目当前状态、页面副驾驶就绪摘要及指定模型参数，本人批准后执行一次。",
                    PlatformPermissions.PLATFORM_WRITE,
                    Map.of("projectId", integer("业务系统项目编号"),
                            "modelInstanceId", text("可选，指定 Supervisor 使用的已启用 LLM 模型实例标识；省略时按平台规则自动选择"),
                            "invocationId", text("本次申请的小写 UUID")),
                    List.of("projectId", "invocationId"),
                    false),
            new Tool("reachai_page_copilot_execute_approved_provision",
                    "执行本人已批准的一次项目页面副驾驶开通；审核期间项目状态或页面副驾驶配置发生变化时拒绝执行。结果未知时先用 reachai_agents_list 核对，不要新建申请重试。",
                    PlatformPermissions.PLATFORM_WRITE,
                    Map.of("approvalId", text("已批准的页面副驾驶开通审批单标识")),
                    List.of("approvalId"),
                    false),
            new Tool("reachai_mcp_usage_activity_request_generate",
                    "申请本人审核一次业务系统主动感知重新归纳：要求项目 MCP Hub 读取与管理权限，冻结项目采集设置、现有归纳结论快照及归纳参数（统计天数与模型），本人批准后触发一次重新归纳。",
                    PlatformPermissions.MCP_HUB_READ,
                    Map.of("projectCode", text("业务系统项目编码"),
                            "days", integer("可选，统计窗口天数 1–90，默认 30"),
                            "modelInstanceId", text("可选，用于生成可读名称与说明的已启用 LLM 模型实例标识"),
                            "invocationId", text("本次申请的小写 UUID")),
                    List.of("projectCode", "invocationId"),
                    false),
            new Tool("reachai_mcp_usage_activity_execute_approved_generate",
                    "执行本人已批准的一次业务系统主动感知重新归纳；审核期间采集设置或现有归纳状态变化时拒绝执行。结果未知时先用 reachai_mcp_usage_activity_insights 查询，不重发。",
                    PlatformPermissions.MCP_HUB_READ,
                    Map.of("approvalId", text("已批准的主动感知重新归纳审批单标识")),
                    List.of("approvalId"),
                    false),
            new Tool("reachai_business_user_request_update",
                    "申请本人审核一次业务用户资料修改：要求全局业务用户读取与管理权限，读取并冻结该业务用户当前资料快照与企微/飞书绑定状态，本人批准后单次更新。",
                    PlatformPermissions.BUSINESS_USER_MANAGE,
                    Map.of("businessUserId", integer("业务用户编号"),
                            "tenantId", text("可选，租户标识，默认 default"),
                            "changes", Map.of("type", "object", "description", "要更新的业务用户资料字段（至少一项）：globalUserId、displayName、email、mobile、status、wecomUserId、feishuUserId"),
                            "invocationId", text("本次申请的小写 UUID")),
                    List.of("businessUserId", "changes", "invocationId"),
                    false),
            new Tool("reachai_business_user_execute_approved_update",
                    "执行本人已批准的一次业务用户资料修改；审核期间该业务用户资料发生变动时拒绝执行。结果未知时先用 reachai_business_users 查询，不重发。",
                    PlatformPermissions.BUSINESS_USER_MANAGE,
                    Map.of("approvalId", text("已批准的业务用户资料修改审批单标识")),
                    List.of("approvalId"),
                    false),
            new Tool("reachai_workflow_sdk_param_request_update",
                    "申请本人审核一次代码定义（SDK）Workflow 的白名单安全参数热调：要求项目 Workflow 读写权限，读取并冻结当前工作副本修订、骨架摘要与现有热调覆盖参数，本人批准后单次更新。",
                    PlatformPermissions.WORKFLOW_WRITE,
                    Map.of("workflowId", text("代码定义（SDK）Workflow 标识"),
                            "baseRevision", text("从 reachai_workflow_working_copy 读取到的当前 revision"),
                            "overrides", Map.of("type", "object", "description", "按节点 ID 组织的白名单热调字段映射（如 {\"llm_1\":{\"temperature\":0.3}}；传空对象 {} 恢复全部代码默认值）"),
                            "invocationId", text("本次申请的小写 UUID")),
                    List.of("workflowId", "baseRevision", "overrides", "invocationId"),
                    false),
            new Tool("reachai_workflow_sdk_param_execute_approved_update",
                    "执行本人已批准的一次代码定义（SDK）Workflow 安全参数热调；审核期间工作副本修订、骨架或热调参数变化时拒绝执行。结果未知时先查看 reachai_workflow_working_copy。",
                    PlatformPermissions.WORKFLOW_WRITE,
                    Map.of("approvalId", text("已批准的 SDK Workflow 参数热调审批单标识")),
                    List.of("approvalId"),
                    false),
            new Tool("reachai_workflow_external_api_key_request_revoke",
                    "申请本人审核一次 Workflow 对外 API Key 吊销：要求项目 Workflow 读与发布权限，核实目标 keyId 存在且尚未吊销并冻结其前缀与限流状态，本人批准后单次吊销。",
                    PlatformPermissions.WORKFLOW_PUBLISH,
                    Map.of("workflowId", text("Workflow 标识"),
                            "keyId", text("要吊销的对外 API Key 标识"),
                            "invocationId", text("本次申请的小写 UUID")),
                    List.of("workflowId", "keyId", "invocationId"),
                    false),
            new Tool("reachai_workflow_external_api_key_execute_approved_revoke",
                    "执行本人已批准的一次 Workflow 对外 API Key 吊销；密钥状态在审核期间发生变化时拒绝执行。结果未知时先用 reachai_workflow_external_api_keys_list 核对。",
                    PlatformPermissions.WORKFLOW_PUBLISH,
                    Map.of("approvalId", text("已批准的对外 API Key 吊销审批单标识")),
                    List.of("approvalId"),
                    false),
            new Tool("reachai_agent_learned_flow_draft_create",
                    "根据 Agent 的高频或待沉淀运行来源生成直达流程 Studio 草稿（仅产出草稿 Workflow，不静默启用线上直达）；按 Agent 所属项目核对 Agent 与 Workflow 写权限。结果未知时先查 Workflow 草稿列表，不要重复提交。",
                    PlatformPermissions.AGENT_WRITE,
                    Map.of("agentId", text("Agent 标识"),
                            "sourceRef", text("直达流程候选或热点来源标识（sourceRef）")),
                    List.of("agentId", "sourceRef"),
                    false),
            new Tool("reachai_flow_evolution_overview",
                    "按当前账号已授权的项目范围读取流程进化热力总览（活跃直达流、待沉淀推理热点、高频错误热点与项目分布，只读）。",
                    PlatformPermissions.AGENT_READ,
                    Map.of("projectCode", text("可选，限定单个项目编码"),
                            "days", integer("可选，统计天数 1–90"),
                            "refresh", Map.of("type", "boolean", "description", "可选，是否刷新统计缓存")),
                    List.of()),
            new Tool("reachai_eval_evaluator_suite_create",
                    "创建 EvalOps v2 不可变裁判套件新版本（支持 RUNTIME_SUCCESS、DETERMINISTIC_ASSERTIONS、LATENCY_BUDGET 与 LLM_JUDGE 组合，要求全局评测权限）。结果未知时先用 reachai_eval_evaluator_suites 查看套件列表，不重发。",
                    PlatformPermissions.AGENT_EVALUATE,
                    Map.of("name", text("裁判套件名称"),
                            "config", Map.of("type", "object", "description", "裁判套件配置，含 passThreshold（0–1）与 evaluators 数组")),
                    List.of("name", "config"),
                    false)
    );

    private static final Set<String> TOOL_NAMES = TOOLS.stream()
            .map(Tool::name)
            .collect(Collectors.toUnmodifiableSet());

    private McpPlatformExtendedWorkflowOpsTools() {
    }

    static boolean supports(String name) {
        return TOOL_NAMES.contains(name);
    }

    static ResponseEntity<?> dispatch(McpPlatformExtendedWorkflowOpsService service,
                                      ConnectionIdentity identity,
                                      String name,
                                      Map<String, Object> arguments) {
        if (service == null) {
            throw new IllegalStateException("扩展工作流与运营治理工具不可用");
        }
        return switch (name) {
            case "reachai_page_copilot_request_provision" -> service.requestPageCopilotProvision(
                    identity,
                    requiredLong(arguments, "projectId"),
                    optionalText(arguments, "modelInstanceId"),
                    invocationId(arguments));
            case "reachai_page_copilot_execute_approved_provision" -> service.executeApprovedPageCopilotProvision(
                    identity,
                    requiredText(arguments, "approvalId"));
            case "reachai_mcp_usage_activity_request_generate" -> {
                Long days = optionalLong(arguments, "days");
                yield service.requestActivityInsightGenerate(
                        identity,
                        requiredText(arguments, "projectCode"),
                        days == null ? null : days.intValue(),
                        optionalText(arguments, "modelInstanceId"),
                        invocationId(arguments));
            }
            case "reachai_mcp_usage_activity_execute_approved_generate" -> service.executeApprovedActivityInsightGenerate(
                    identity,
                    requiredText(arguments, "approvalId"));
            case "reachai_business_user_request_update" -> service.requestBusinessUserUpdate(
                    identity,
                    requiredLong(arguments, "businessUserId"),
                    optionalText(arguments, "tenantId"),
                    requiredObject(arguments, "changes"),
                    invocationId(arguments));
            case "reachai_business_user_execute_approved_update" -> service.executeApprovedBusinessUserUpdate(
                    identity,
                    requiredText(arguments, "approvalId"));
            case "reachai_workflow_sdk_param_request_update" -> service.requestWorkflowSdkParamUpdate(
                    identity,
                    requiredText(arguments, "workflowId"),
                    requiredText(arguments, "baseRevision"),
                    requiredObject(arguments, "overrides"),
                    invocationId(arguments));
            case "reachai_workflow_sdk_param_execute_approved_update" -> service.executeApprovedWorkflowSdkParamUpdate(
                    identity,
                    requiredText(arguments, "approvalId"));
            case "reachai_workflow_external_api_key_request_revoke" -> service.requestWorkflowExternalApiKeyRevoke(
                    identity,
                    requiredText(arguments, "workflowId"),
                    requiredText(arguments, "keyId"),
                    invocationId(arguments));
            case "reachai_workflow_external_api_key_execute_approved_revoke" -> service.executeApprovedWorkflowExternalApiKeyRevoke(
                    identity,
                    requiredText(arguments, "approvalId"));
            case "reachai_agent_learned_flow_draft_create" -> service.createAgentLearnedFlowDraft(
                    identity,
                    requiredText(arguments, "agentId"),
                    requiredText(arguments, "sourceRef"));
            case "reachai_flow_evolution_overview" -> {
                Long days = optionalLong(arguments, "days");
                yield service.flowEvolutionOverview(
                        identity,
                        optionalText(arguments, "projectCode"),
                        days == null ? null : days.intValue(),
                        optionalBoolean(arguments, "refresh"));
            }
            case "reachai_eval_evaluator_suite_create" -> service.createEvalEvaluatorSuite(
                    identity,
                    requiredText(arguments, "name"),
                    requiredObject(arguments, "config"));
            default -> throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform tool");
        };
    }
}
