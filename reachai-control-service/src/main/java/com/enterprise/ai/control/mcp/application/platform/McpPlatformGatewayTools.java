package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.Tool;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService.McpToolCallResult;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.enterprise.ai.control.mcp.application.platform.McpPlatformPermissionPolicy.APPROVAL_TOOLS;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformPermissionPolicy.READ_ONLY_TRIAL_TOOLS;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformPermissionPolicy.allowed;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.boundedInt;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.integer;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.nonNegativeInt;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.objectArgument;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.optionalBoolean;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.optionalText;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.requiredText;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.stringList;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.text;

/**
 * Permanent 8-tool Platform MCP gateway surface exposed to external AI clients (TRAE, Cursor,
 * WorkBuddy, Codex, Claude Code). Client {@code tools/list} caches stay stable across server
 * upgrades while all 346+ underlying domain tools remain dynamically discoverable and self-healing.
 */
final class McpPlatformGatewayTools {

    static final String CONTEXT = "reachai_context";
    static final String GUIDE = "reachai_guide";
    static final String CATALOG = "reachai_catalog";
    static final String TOOL_SCHEMA = "reachai_tool_schema";
    static final String READ = "reachai_read";
    static final String TRIAL = "reachai_trial";
    static final String WRITE_DRAFT = "reachai_write_draft";
    static final String APPROVAL = "reachai_approval";

    private static final Set<String> GATEWAY_TOOL_NAMES = Set.of(
            CONTEXT, GUIDE, CATALOG, TOOL_SCHEMA, READ, TRIAL, WRITE_DRAFT, APPROVAL);

    private static final Set<String> EXTRA_TRIAL_TOOLS = Set.of(
            "reachai_model_test", "reachai_model_test_draft", "reachai_model_test_connection_model",
            "reachai_model_provider_account_models", "reachai_model_provider_discover_draft",
            "reachai_knowledge_retrieval_test", "reachai_skill_market_probe");

    private static final Set<String> APPROVAL_QUERY_TOOLS = Set.of(
            "reachai_platform_approval_status", "reachai_platform_approvals_list");

    /** Legacy or renamed tool aliases mapped to current inner tool names for seamless upgrades. */
    private static final Map<String, String> TOOL_ALIASES = Map.of(
            CONTEXT, "reachai_platform_profile",
            GUIDE, "reachai_integration_guide");

    private static final Pattern GUIDE_TOOL_PATTERN = Pattern.compile("\\breachai_[a-z][a-z0-9_]+\\b");

    enum GatewayMode {
        READ(McpPlatformGatewayTools.READ),
        TRIAL(McpPlatformGatewayTools.TRIAL),
        WRITE_DRAFT(McpPlatformGatewayTools.WRITE_DRAFT),
        APPROVAL(McpPlatformGatewayTools.APPROVAL);

        private final String executor;

        GatewayMode(String executor) {
            this.executor = executor;
        }

        String executor() {
            return executor;
        }
    }

    record ModuleDef(String code, String title, String description) {
    }

    static final List<ModuleDef> MODULES = List.of(
            new ModuleDef("project_onboarding", "项目对接与 AI 编程",
                    "首次接入、SDK 注册实例、嵌入对话、页面工作台、AI Coding 任务、AI 改造记录与接入体检"),
            new ModuleDef("capability_api", "业务系统与能力接口",
                    "业务系统设置、业务方法、HTTP API、API 关系图与 API 市场"),
            new ModuleDef("workflow", "工作流编排与调试",
                    "Workflow 草稿、结构化 Patch、发布前校验、只读试运行、凭据与页面流程交付"),
            new ModuleDef("agent", "智能体配置与发布",
                    "Agent 身份、草稿配置、知识问答挂载、学习流、版本新鲜度与发布生命周期"),
            new ModuleDef("skill", "标准 Skill 与市场",
                    "Skill 目录、ZIP 探查导入、外部市场导入、运行经验沉淀与版本评审发布"),
            new ModuleDef("knowledge_index", "知识库与业务索引",
                    "知识库设置、大文件上传与导入任务、切片治理、检索测试与业务索引"),
            new ModuleDef("model", "模型中心与供应商",
                    "模型模板、供应商账号、模型实例、连通性探测、目录同步与价格查询"),
            new ModuleDef("mcp_a2a", "MCP 开放与 A2A 互联",
                    "MCP 服务发布与修订、调用日志与用量洞察、员工接入与写审批查看、A2A 互联诊断"),
            new ModuleDef("run_eval_automation", "运行诊断、评测与自动化",
                    "运行中心会话与 Trace 诊断、对比重放、评测数据集与实验、定时自动化"),
            new ModuleDef("governance_me", "权限、账号与个人空间",
                    "Tool ACL 规则、平台账号角色、身份映射、合规记忆擦除、本人记忆与本人连接审批"));

    private static final Map<String, ModuleDef> MODULES_BY_CODE;
    private static final List<Map<String, Object>> PROTOCOL_DESCRIPTORS;

    static {
        Map<String, ModuleDef> byCode = new LinkedHashMap<>();
        for (ModuleDef module : MODULES) {
            byCode.put(module.code(), module);
        }
        MODULES_BY_CODE = Map.copyOf(byCode);
        PROTOCOL_DESCRIPTORS = List.copyOf(buildProtocolDescriptors());
    }

    private McpPlatformGatewayTools() {
    }

    static boolean isGatewayTool(String name) {
        return name != null && GATEWAY_TOOL_NAMES.contains(name);
    }

    /** Fixed 8-tool MCP tools/list surface; never requires client cache refresh when inner tools evolve. */
    static List<Map<String, Object>> protocolTools(ConnectionIdentity identity) {
        return identity == null ? List.of() : PROTOCOL_DESCRIPTORS;
    }

    private static List<Map<String, Object>> buildProtocolDescriptors() {
        List<Map<String, Object>> tools = new ArrayList<>(8);
        tools.add(descriptor(CONTEXT,
                "会话起点：查看当前平台身份、角色权限、可访问项目摘要、目录版本与权限快照同步状态；传 projectCode 可顺带执行项目接入体检。",
                Map.of("projectCode", text("可选，项目编码；传入时顺带返回接入体检摘要"),
                        "includeProjects", Map.of("type", "boolean", "description", "是否列出可访问项目，默认 true")),
                List.of(), true, false, false));
        tools.add(descriptor(GUIDE,
                "场景引导与操作规范：省略 topic 返回全部场景目录（可用 goal 筛选）；指定 topic 返回步骤规范并自动附带该场景底层工具的最新 inputSchema。",
                Map.of("topic", text("场景主题编码，如 workflow-draft、project-onboarding、capability-retrofit；省略则列出目录"),
                        "goal", text("可选，按目标关键词筛选推荐主题"),
                        "projectCode", text("可选，项目编码，自动填入指南"),
                        "includeSchemas", Map.of("type", "boolean", "description", "是否附带关联工具最新 inputSchema，默认 true")),
                List.of(), true, false, false));
        tools.add(descriptor(CATALOG,
                "平台能力目录（10 大业务模块）：不传参查看模块总览；传 module 拉取模块工具（传 all 分页拉全量）；传 query 检索工具；少量命中自动附带 inputSchema。",
                Map.of("module", text("模块编码（如 project_onboarding、capability_api、workflow、agent、skill、knowledge_index、model、mcp_a2a、run_eval_automation、governance_me 或 all）"),
                        "query", text("搜索关键词（匹配工具名与中文说明）"),
                        "mode", text("按执行模式过滤：READ、TRIAL、WRITE_DRAFT、APPROVAL"),
                        "includeSchemas", Map.of("type", "boolean", "description", "是否附带 inputSchema（默认命中 ≤8 条自动附带）"),
                        "offset", integer("分页偏移，从 0 开始"),
                        "limit", integer("每页数量，1–100，默认 50")),
                List.of(), true, false, false));
        tools.add(descriptor(TOOL_SCHEMA,
                "查看 1–20 个底层工具在服务端当前最新的完整 inputSchema、必填字段、对应执行器与审批配对工具。",
                Map.of("names", Map.of("type", "array", "minItems", 1, "maxItems", 20,
                        "items", Map.of("type", "string"), "description", "底层工具名称列表")),
                List.of("names"), true, false, false));
        tools.add(descriptor(READ,
                "执行纯平台只读查询类底层工具（READ 模式，无副作用、不触发外部请求）。",
                Map.of("tool", text("底层只读工具名，如 reachai_projects_list、reachai_workflow_working_copy"),
                        "arguments", Map.of("type", "object", "description", "传给该底层工具的参数对象")),
                List.of("tool"), true, false, false));
        tools.add(descriptor(TRIAL,
                "执行外部请求/模型连通与沙箱只读试运行类底层工具（TRIAL 模式，如 Workflow 试运行、业务方法/HTTP 只读试调用、模型测试）。",
                Map.of("tool", text("底层试运行或连通探测工具名，如 reachai_workflow_trial_read_only"),
                        "arguments", Map.of("type", "object", "description", "传给该底层工具的参数对象")),
                List.of("tool"), false, false, true));
        tools.add(descriptor(WRITE_DRAFT,
                "执行工作区草稿与安全写入类底层工具（WRITE_DRAFT 模式，如新建/保存草稿 Patch、推进接入检查点、汇报改造记录、管理本人记忆）。",
                Map.of("tool", text("底层草稿或工作区写工具名，如 reachai_workflow_save_patch"),
                        "arguments", Map.of("type", "object", "description", "传给该底层工具的参数对象")),
                List.of("tool"), false, false, false));
        tools.add(descriptor(APPROVAL,
                "高影响变更本人审核状态机（APPROVAL 模式）：REQUEST 提交审核申请 → 请本人在控制台「待办与审核」批准 → STATUS/LIST 查询 → EXECUTE 原连接单次执行。",
                Map.of("stage", Map.of("type", "string", "enum", List.of("REQUEST", "STATUS", "LIST", "EXECUTE"),
                                "description", "审批阶段"),
                        "tool", text("REQUEST 或 EXECUTE 时对应的底层审批工具名，如 reachai_workflow_request_publish"),
                        "approvalId", text("STATUS 或 EXECUTE 时的审批单标识"),
                        "arguments", Map.of("type", "object", "description", "传给底层审批工具的参数对象")),
                List.of("stage"), false, true, true));
        return tools;
    }

    private static Map<String, Object> descriptor(String name, String description, Map<String, Object> properties,
                                                  List<String> required, boolean readOnly, boolean destructive,
                                                  boolean openWorld) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return Map.of("name", name, "description", description, "inputSchema", schema,
                "annotations", Map.of("readOnlyHint", readOnly, "destructiveHint", destructive, "openWorldHint", openWorld));
    }

    static GatewayMode modeOf(Tool tool) {
        if (APPROVAL_TOOLS.contains(tool.name())) return GatewayMode.APPROVAL;
        if (READ_ONLY_TRIAL_TOOLS.contains(tool.name()) || EXTRA_TRIAL_TOOLS.contains(tool.name())) return GatewayMode.TRIAL;
        return tool.readOnly() ? GatewayMode.READ : GatewayMode.WRITE_DRAFT;
    }

    static boolean isApprovalExecuteTool(String name) {
        return name != null && APPROVAL_TOOLS.contains(name)
                && (name.contains("_execute_approved") || name.endsWith("_execute"));
    }

    static boolean isApprovalRequestTool(String name) {
        return name != null && APPROVAL_TOOLS.contains(name) && !isApprovalExecuteTool(name);
    }

    static String pairedApprovalTool(String name, Map<String, Tool> toolsByName) {
        if (name == null || !APPROVAL_TOOLS.contains(name)) return null;
        Map<String, String> special = Map.of(
                "reachai_skill_version_request_review", "reachai_skill_version_execute_approved_change",
                "reachai_skill_version_request_lifecycle", "reachai_skill_version_execute_approved_change",
                "reachai_tool_acl_request_batch_grant", "reachai_tool_acl_execute_approved_change",
                "reachai_business_system_request_credential", "reachai_business_system_execute_approved_change",
                "reachai_business_method_request_write", "reachai_business_method_execute_approved",
                "reachai_http_api_request_write", "reachai_http_api_execute_approved",
                "reachai_onboarding_enrollment_request", "reachai_onboarding_enrollment_execute",
                "reachai_page_workflow_delivery_request", "reachai_page_workflow_delivery_execute_approved");
        if (special.containsKey(name)) return special.get(name);
        for (Map.Entry<String, String> entry : special.entrySet()) {
            if (entry.getValue().equals(name) && !entry.getValue().endsWith("_execute_approved_change")) {
                return entry.getKey();
            }
        }
        String candidate = isApprovalRequestTool(name)
                ? name.replace("_request_", "_execute_approved_")
                : name.replace("_execute_approved_", "_request_");
        return !candidate.equals(name) && toolsByName.containsKey(candidate) ? candidate : null;
    }

    /** Multi-tag module classification so cross-domain tools can be found from any related module. */
    static List<String> modulesOf(String name) {
        Set<String> tags = new LinkedHashSet<>();
        if (name.startsWith("reachai_project_onboarding_") || name.startsWith("reachai_onboarding_")
                || name.equals("reachai_doctor") || name.equals("reachai_integration_guide")
                || name.startsWith("reachai_registry_instance") || name.startsWith("reachai_page_workbench_")
                || name.equals("reachai_page_action_effect_review_get") || name.startsWith("reachai_embed_")
                || name.startsWith("reachai_ai_coding_") || name.startsWith("reachai_retrofit_record")
                || name.startsWith("reachai_page_workflow_delivery_") || name.startsWith("reachai_business_system_sdk_")
                || name.startsWith("reachai_project_store_") || name.startsWith("reachai_page_copilot_")
                || name.equals("reachai_projects_list")) {
            tags.add("project_onboarding");
        }
        if (name.equals("reachai_projects_list") || name.startsWith("reachai_business_system_")
                || name.startsWith("reachai_business_method") || name.equals("reachai_tools_list")
                || name.startsWith("reachai_http_api")
                || name.startsWith("reachai_api_market_") || name.startsWith("reachai_business_capability_")
                || name.startsWith("reachai_capability_")) {
            tags.add("capability_api");
        }
        if (name.startsWith("reachai_workflow") || name.startsWith("reachai_page_workflow_delivery_")
                || name.startsWith("reachai_agent_workflow_") || name.startsWith("reachai_run_workflow_candidate_")
                || name.startsWith("reachai_flow_evolution_") || name.equals("reachai_agent_learned_flow_draft_create")
                || name.startsWith("reachai_prompt") || name.startsWith("reachai_project_store_")) {
            tags.add("workflow");
        }
        if (name.startsWith("reachai_agent") || name.equals("reachai_learned_flows_pending")
                || name.startsWith("reachai_page_copilot_") || name.startsWith("reachai_flow_evolution_")
                || name.equals("reachai_skill_agent_bindings")
                || name.equals("reachai_workflow_agent_references") || name.startsWith("reachai_workflow_page_assistant_")
                || name.startsWith("reachai_prompt") || name.startsWith("reachai_project_store_")) {
            tags.add("agent");
        }
        if (name.startsWith("reachai_skill")) {
            tags.add("skill");
        }
        if (name.startsWith("reachai_knowledge_") || name.startsWith("reachai_business_index")
                || name.equals("reachai_upload_get")) {
            tags.add("knowledge_index");
        }
        if (name.startsWith("reachai_model")) {
            tags.add("model");
        }
        if (name.startsWith("reachai_mcp_") || name.startsWith("reachai_a2a_")) {
            tags.add("mcp_a2a");
        }
        if (name.startsWith("reachai_run_") || name.equals("reachai_runs_list") || name.equals("reachai_trace_get")
                || name.equals("reachai_runtime_human_approvals") || name.startsWith("reachai_eval_")
                || name.startsWith("reachai_automation") || name.startsWith("reachai_workflow_execution_")) {
            tags.add("run_eval_automation");
        }
        if (name.startsWith("reachai_platform_") || name.startsWith("reachai_tool_acl_")
                || name.startsWith("reachai_account") || name.equals("reachai_roles_list")
                || name.equals("reachai_permissions_list") || name.equals("reachai_runtime_user_mappings")
                || name.startsWith("reachai_business_user") || name.startsWith("reachai_identity_mapping_")
                || name.startsWith("reachai_my_") || name.startsWith("reachai_personal_memory_")
                || name.startsWith("reachai_memory_erasure_") || name.equals("reachai_http_egress_hosts_list")
                || name.equals("reachai_project_resource_grants_get")) {
            tags.add("governance_me");
        }
        if (tags.isEmpty()) {
            tags.add("governance_me");
        }
        return List.copyOf(tags);
    }

    /** Resolves the inner domain tool name for write-intent persistence and call auditing before dispatch. */
    static String effectiveAuditToolName(String outerName, Map<String, Object> args, Map<String, Tool> toolsByName) {
        if (outerName == null || !isGatewayTool(outerName)) return outerName;
        Map<String, Object> safeArgs = args == null ? Map.of() : args;
        if (READ.equals(outerName) || TRIAL.equals(outerName) || WRITE_DRAFT.equals(outerName)) {
            Tool resolved = resolveInnerTool(rawText(safeArgs.get("tool")), toolsByName);
            return resolved != null ? resolved.name() : outerName;
        }
        if (APPROVAL.equals(outerName)) {
            String stage = rawText(safeArgs.get("stage"));
            if ("STATUS".equalsIgnoreCase(stage)) return "reachai_platform_approval_status";
            if ("LIST".equalsIgnoreCase(stage)) return "reachai_platform_approvals_list";
            Tool resolved = resolveApprovalTool(stage, rawText(safeArgs.get("tool")), toolsByName);
            return resolved != null ? resolved.name() : outerName;
        }
        return outerName;
    }

    static McpToolCallResult dispatch(McpPlatformProtocolService service, ConnectionIdentity identity,
                                      String gatewayTool, Map<String, Object> args,
                                      List<Tool> allTools, Map<String, Tool> toolsByName,
                                      String catalogRevision) {
        Map<String, Object> arguments = args == null ? Map.of() : args;
        return switch (gatewayTool) {
            case CONTEXT -> context(service, identity, arguments, allTools, toolsByName, catalogRevision);
            case GUIDE -> guide(service, identity, arguments, toolsByName);
            case CATALOG -> catalog(identity, arguments, allTools, toolsByName, catalogRevision);
            case TOOL_SCHEMA -> toolSchema(identity, arguments, toolsByName);
            case READ -> executeShell(service, identity, GatewayMode.READ, arguments, toolsByName);
            case TRIAL -> executeShell(service, identity, GatewayMode.TRIAL, arguments, toolsByName);
            case WRITE_DRAFT -> executeShell(service, identity, GatewayMode.WRITE_DRAFT, arguments, toolsByName);
            case APPROVAL -> executeApproval(service, identity, arguments, toolsByName);
            default -> throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform gateway tool");
        };
    }

    private static McpToolCallResult context(McpPlatformProtocolService service, ConnectionIdentity identity,
                                             Map<String, Object> arguments, List<Tool> allTools,
                                             Map<String, Tool> toolsByName, String catalogRevision) {
        requireKnownKeys(arguments, Set.of("projectCode", "includeProjects"));
        String projectCode = optionalText(arguments, "projectCode");
        Boolean includeProjects = optionalBoolean(arguments, "includeProjects");
        PlatformAuthenticatedSession actor = identity.session();

        long authorizedCount = allTools.stream().filter(tool -> allowed(identity, tool)).count();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("connectionId", identity.connectionId());
        payload.put("toolKind", identity.toolKind());
        payload.put("userId", actor.user().getId());
        payload.put("username", actor.user().getUsername());
        payload.put("roles", actor.roles());
        payload.put("permissionGrants", actor.permissionGrants());
        payload.put("permissionsOutdated", identity.permissionsOutdated());
        if (identity.permissionsOutdated()) {
            payload.put("permissionSyncNotice",
                    "当前账号已有新增平台权限未同步到此凭据快照。请提示用户在 ReachAI 控制台「AI 工具接入 → 访问凭据」点击「同步最新权限」（无需更换 Token，也无需重启客户端）。");
        }
        payload.put("catalogRevision", catalogRevision);
        payload.put("authorizedToolCount", authorizedCount);

        if (!Boolean.FALSE.equals(includeProjects)) {
            Tool listProjects = toolsByName.get("reachai_projects_list");
            if (listProjects != null && allowed(identity, listProjects)) {
                try {
                    McpToolCallResult projects = service.callInnerTool(identity, "reachai_projects_list", Map.of());
                    if (projects.success() && projects.output() != null) {
                        payload.put("projects", projects.output().get("data"));
                    }
                } catch (RuntimeException degraded) {
                    payload.put("projectsStatus", "UNAVAILABLE");
                }
            }
        }
        if (projectCode != null && service.integration != null) {
            Tool doctorTool = toolsByName.get("reachai_doctor");
            if (doctorTool != null && allowed(identity, doctorTool)) {
                try {
                    ResponseEntity<?> doctor = service.integration.doctor(identity, projectCode);
                    if (doctor != null && doctor.getStatusCode().is2xxSuccessful()) {
                        payload.put("projectDoctor", doctor.getBody());
                    }
                } catch (RuntimeException degraded) {
                    payload.put("projectDoctorStatus", "UNAVAILABLE");
                }
            }
        }
        return new McpToolCallResult(true, payload, null, null, null);
    }

    private static McpToolCallResult guide(McpPlatformProtocolService service, ConnectionIdentity identity,
                                           Map<String, Object> arguments, Map<String, Tool> toolsByName) {
        requireKnownKeys(arguments, Set.of("topic", "goal", "projectCode", "includeSchemas"));
        Tool guideInner = toolsByName.get("reachai_integration_guide");
        if (guideInner != null && !allowed(identity, guideInner)) {
            throw new McpDomainException("MCP_TOOL_ACL_DENIED", "platform permission is required");
        }
        if (service.integration == null) {
            return McpPlatformToolSupport.failed(503);
        }
        String topic = optionalText(arguments, "topic");
        String goal = optionalText(arguments, "goal");
        String projectCode = optionalText(arguments, "projectCode");
        boolean includeSchemas = !Boolean.FALSE.equals(optionalBoolean(arguments, "includeSchemas"));

        ResponseEntity<?> response = service.integration.guide(topic, projectCode);
        if (response == null || !response.getStatusCode().is2xxSuccessful()
                || !(response.getBody() instanceof Map<?, ?> rawBody)) {
            return McpPlatformToolSupport.fromResponse(response);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        rawBody.forEach((k, v) -> data.put(String.valueOf(k), v));

        if ((topic == null || topic.isBlank()) && goal != null) {
            List<String> keywords = tokens(goal);
            List<Map<String, String>> matched = new ArrayList<>();
            for (Map.Entry<String, String> entry : new java.util.TreeMap<>(McpPlatformIntegrationService.GUIDE_TOPICS).entrySet()) {
                String haystack = (entry.getKey() + " " + entry.getValue()).toLowerCase(Locale.ROOT);
                if (keywords.stream().anyMatch(haystack::contains)) {
                    matched.add(Map.of("topic", entry.getKey(), "title", entry.getValue()));
                }
            }
            data.put("recommendedTopics", matched);
        }

        if (topic != null && !topic.isBlank() && includeSchemas && data.get("markdown") instanceof String markdown) {
            Set<String> mentioned = new LinkedHashSet<>();
            Matcher matcher = GUIDE_TOOL_PATTERN.matcher(markdown);
            while (matcher.find()) {
                String name = matcher.group();
                if (!isGatewayTool(name) && !"reachai_integration_guide".equals(name)) {
                    mentioned.add(name);
                }
            }
            List<Map<String, Object>> schemas = new ArrayList<>();
            for (String toolName : mentioned) {
                Tool tool = toolsByName.get(toolName);
                if (tool != null && allowed(identity, tool)) {
                    schemas.add(toolView(tool, toolsByName, true));
                }
            }
            data.put("recommendedTools", schemas);
        }
        return new McpToolCallResult(true, Map.of("data", data), null, null, null);
    }

    private static McpToolCallResult catalog(ConnectionIdentity identity, Map<String, Object> arguments,
                                             List<Tool> allTools, Map<String, Tool> toolsByName,
                                             String catalogRevision) {
        requireKnownKeys(arguments, Set.of("module", "query", "mode", "includeSchemas", "offset", "limit"));
        String module = optionalText(arguments, "module");
        String query = optionalText(arguments, "query");
        String modeFilter = optionalText(arguments, "mode");
        Boolean includeSchemasArg = optionalBoolean(arguments, "includeSchemas");
        boolean hasPaging = arguments.containsKey("offset") || arguments.containsKey("limit");
        int offset = nonNegativeInt(arguments, "offset", 0);
        int limit = boundedInt(arguments, "limit", 50, 100);

        List<Tool> authorized = allTools.stream().filter(tool -> allowed(identity, tool)).toList();

        // Default overview when no filters or explicit pagination are supplied.
        if (module == null && query == null && modeFilter == null && !hasPaging && includeSchemasArg == null) {
            List<Map<String, Object>> modules = new ArrayList<>();
            for (ModuleDef def : MODULES) {
                List<Tool> inModule = authorized.stream()
                        .filter(tool -> modulesOf(tool.name()).contains(def.code())).toList();
                if (inModule.isEmpty()) continue;
                Map<String, Integer> modeCounts = new LinkedHashMap<>();
                for (Tool tool : inModule) {
                    modeCounts.merge(modeOf(tool).name(), 1, Integer::sum);
                }
                Map<String, Object> view = new LinkedHashMap<>();
                view.put("module", def.code());
                view.put("title", def.title());
                view.put("description", def.description());
                view.put("toolCount", inModule.size());
                view.put("modeCounts", modeCounts);
                view.put("sampleTools", inModule.stream().limit(5).map(Tool::name).toList());
                modules.add(view);
            }
            Map<String, Object> overview = new LinkedHashMap<>();
            overview.put("catalogRevision", catalogRevision);
            overview.put("totalAuthorizedTools", authorized.size());
            if (identity.permissionsOutdated()) {
                overview.put("permissionsOutdated", true);
                overview.put("permissionSyncNotice", "账号存在未同步的新增权限；请在控制台「AI 工具接入 → 访问凭据」点击「同步最新权限」。");
            }
            overview.put("modules", modules);
            overview.put("nextStep", "传 module 拉取该模块工具（传 module=\"all\" 可分页拉取全部），或传 query 按关键词检索。");
            return new McpToolCallResult(true, overview, null, null, null);
        }

        String normalizedModule = module == null ? null : module.trim().toLowerCase(Locale.ROOT);
        boolean allModules = normalizedModule == null || "all".equals(normalizedModule) || "*".equals(normalizedModule);
        if (!allModules && !MODULES_BY_CODE.containsKey(normalizedModule)) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "unknown catalog module");
        }
        GatewayMode expectedMode = parseModeFilter(modeFilter);
        List<String> queryTokens = tokens(query);

        record ScoredTool(Tool tool, int score) { }
        List<ScoredTool> matched = new ArrayList<>();
        for (Tool tool : authorized) {
            List<String> toolModules = modulesOf(tool.name());
            if (!allModules && !toolModules.contains(normalizedModule)) continue;
            if (expectedMode != null && modeOf(tool) != expectedMode) continue;
            if (queryTokens.isEmpty()) {
                matched.add(new ScoredTool(tool, 1));
            } else {
                int score = matchScore(tool, toolModules, queryTokens);
                if (score > 0) matched.add(new ScoredTool(tool, score));
            }
        }
        if (!queryTokens.isEmpty()) {
            matched.sort(Comparator.comparingInt(ScoredTool::score).reversed());
        }

        int total = matched.size();
        int end = Math.min(total, offset + limit);
        List<Tool> page = offset >= total ? List.of()
                : matched.subList(offset, end).stream().map(ScoredTool::tool).toList();
        boolean withSchema = includeSchemasArg != null ? includeSchemasArg : (total <= 8);
        int schemaCap = 25;
        List<Map<String, Object>> items = new ArrayList<>(page.size());
        for (int i = 0; i < page.size(); i++) {
            items.add(toolView(page.get(i), toolsByName, withSchema && i < schemaCap));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("catalogRevision", catalogRevision);
        result.put("total", total);
        result.put("offset", offset);
        result.put("limit", limit);
        result.put("schemasIncluded", withSchema && !items.isEmpty());
        result.put("items", items);
        return new McpToolCallResult(true, result, null, null, null);
    }

    private static McpToolCallResult toolSchema(ConnectionIdentity identity, Map<String, Object> arguments,
                                                Map<String, Tool> toolsByName) {
        requireKnownKeys(arguments, Set.of("names"));
        List<String> names = stringList(arguments, "names", 20);
        if (names.isEmpty()) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "names must contain at least one tool name");
        }
        List<Map<String, Object>> schemas = new ArrayList<>(names.size());
        for (String requested : names) {
            Tool resolved = resolveInnerTool(requested, toolsByName);
            if (resolved == null) {
                schemas.add(Map.of("requestedName", requested, "status", "NOT_FOUND",
                        "hint", "未找到该工具，请调用 reachai_catalog 按模块或关键词检索最新工具名。"));
                continue;
            }
            if (!allowed(identity, resolved)) {
                Map<String, Object> denied = new LinkedHashMap<>();
                denied.put("requestedName", requested);
                denied.put("status", "PERMISSION_DENIED");
                denied.put("permissionsOutdated", identity.permissionsOutdated());
                denied.put("hint", identity.permissionsOutdated()
                        ? "当前凭据快照缺少该工具权限，且账号有新增权限未同步；请用户在「AI 工具接入 → 访问凭据」点击「同步最新权限」。"
                        : "当前账号或凭据没有该工具所需权限。");
                schemas.add(denied);
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            if (!requested.equals(resolved.name())) {
                item.put("requestedName", requested);
                item.put("replacedBy", resolved.name());
            }
            item.put("status", "AVAILABLE");
            item.putAll(toolView(resolved, toolsByName, true));
            schemas.add(item);
        }
        return new McpToolCallResult(true, Map.of("tools", schemas), null, null, null);
    }

    private static McpToolCallResult executeShell(McpPlatformProtocolService service, ConnectionIdentity identity,
                                                  GatewayMode shellMode, Map<String, Object> arguments,
                                                  Map<String, Tool> toolsByName) {
        requireKnownKeys(arguments, Set.of("tool", "arguments"));
        String requestedTool = requiredText(arguments, "tool");
        Map<String, Object> innerArgs = objectArgument(arguments, "arguments");
        Tool inner = resolveInnerTool(requestedTool, toolsByName);
        if (inner == null) {
            return gatewayError("MCP_GATEWAY_TOOL_UNKNOWN",
                    "未知的平台工具定义，可能已在服务端改名或下线；请调用 reachai_catalog 检索最新工具名。",
                    Map.of("tool", requestedTool), null);
        }
        if (!allowed(identity, inner)) {
            throw new McpDomainException("MCP_TOOL_ACL_DENIED", "platform permission is required");
        }
        GatewayMode actualMode = modeOf(inner);
        boolean compatibleApprovalQuery = shellMode == GatewayMode.READ && APPROVAL_QUERY_TOOLS.contains(inner.name());
        if (actualMode != shellMode && !compatibleApprovalQuery) {
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("tool", inner.name());
            if (!requestedTool.equals(inner.name())) extra.put("replacedBy", inner.name());
            extra.put("expectedExecutor", actualMode.executor());
            if (actualMode == GatewayMode.APPROVAL) {
                extra.put("expectedStage", isApprovalExecuteTool(inner.name()) ? "EXECUTE" : "REQUEST");
            }
            extra.put("required", inner.required());
            extra.put("inputSchema", schemaOf(inner));
            return gatewayError("MCP_GATEWAY_EXECUTOR_MISMATCH",
                    "工具安全分级不匹配：请改用 " + actualMode.executor() + " 调用该工具（已附最新参数契约）。",
                    extra, inner.name());
        }
        return invokeWithSchemaSelfHealing(service, identity, inner, requestedTool,
                innerArgs == null ? Map.of() : innerArgs, actualMode.executor(), null);
    }

    private static McpToolCallResult executeApproval(McpPlatformProtocolService service, ConnectionIdentity identity,
                                                     Map<String, Object> arguments, Map<String, Tool> toolsByName) {
        requireKnownKeys(arguments, Set.of("stage", "tool", "approvalId", "arguments"));
        String stage = requiredText(arguments, "stage").toUpperCase(Locale.ROOT);
        if (!Set.of("REQUEST", "STATUS", "LIST", "EXECUTE").contains(stage)) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "stage must be REQUEST, STATUS, LIST, or EXECUTE");
        }
        Map<String, Object> innerArgs = new LinkedHashMap<>();
        Map<String, Object> passedArgs = objectArgument(arguments, "arguments");
        if (passedArgs != null) innerArgs.putAll(passedArgs);
        String topApprovalId = optionalText(arguments, "approvalId");
        if (topApprovalId != null && !innerArgs.containsKey("approvalId")) {
            innerArgs.put("approvalId", topApprovalId);
        }

        if ("STATUS".equals(stage)) {
            Tool statusTool = toolsByName.get("reachai_platform_approval_status");
            if (!allowed(identity, statusTool)) {
                throw new McpDomainException("MCP_TOOL_ACL_DENIED", "platform permission is required");
            }
            return invokeWithSchemaSelfHealing(service, identity, statusTool, statusTool.name(),
                    innerArgs, APPROVAL, "STATUS");
        }
        if ("LIST".equals(stage)) {
            Tool listTool = toolsByName.get("reachai_platform_approvals_list");
            if (!allowed(identity, listTool)) {
                throw new McpDomainException("MCP_TOOL_ACL_DENIED", "platform permission is required");
            }
            return invokeWithSchemaSelfHealing(service, identity, listTool, listTool.name(),
                    innerArgs, APPROVAL, "LIST");
        }

        String requestedTool = requiredText(arguments, "tool");
        Tool inner = resolveApprovalTool(stage, requestedTool, toolsByName);
        if (inner == null) {
            return gatewayError("MCP_GATEWAY_TOOL_UNKNOWN",
                    "未知的平台审批工具名；请调用 reachai_catalog(mode=\"APPROVAL\") 查询最新审批工具。",
                    Map.of("tool", requestedTool, "expectedExecutor", APPROVAL), null);
        }
        if (!allowed(identity, inner)) {
            throw new McpDomainException("MCP_TOOL_ACL_DENIED", "platform permission is required");
        }
        if (modeOf(inner) != GatewayMode.APPROVAL) {
            GatewayMode actualMode = modeOf(inner);
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("tool", inner.name());
            extra.put("expectedExecutor", actualMode.executor());
            extra.put("required", inner.required());
            extra.put("inputSchema", schemaOf(inner));
            return gatewayError("MCP_GATEWAY_EXECUTOR_MISMATCH",
                    "该工具不需要走审批状态机，请直接改用 " + actualMode.executor() + " 调用。",
                    extra, inner.name());
        }
        boolean expectExecute = "EXECUTE".equals(stage);
        if (expectExecute != isApprovalExecuteTool(inner.name())) {
            String actualStage = isApprovalExecuteTool(inner.name()) ? "EXECUTE" : "REQUEST";
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("tool", inner.name());
            extra.put("expectedExecutor", APPROVAL);
            extra.put("expectedStage", actualStage);
            extra.put("required", inner.required());
            extra.put("inputSchema", schemaOf(inner));
            return gatewayError("MCP_GATEWAY_EXECUTOR_MISMATCH",
                    "审批阶段与工具不匹配：工具 " + inner.name() + " 属于 " + actualStage + " 阶段（已附最新参数契约）。",
                    extra, inner.name());
        }
        return invokeWithSchemaSelfHealing(service, identity, inner, requestedTool, innerArgs, APPROVAL, stage);
    }

    private static McpToolCallResult invokeWithSchemaSelfHealing(McpPlatformProtocolService service,
                                                                 ConnectionIdentity identity, Tool inner,
                                                                 String requestedName, Map<String, Object> innerArgs,
                                                                 String executor, String stage) {
        try {
            return service.callInnerTool(identity, inner.name(), innerArgs).withPublishedName(inner.name());
        } catch (McpDomainException failure) {
            if (!"MCP_PARAMS_INVALID".equals(failure.code())) {
                throw failure;
            }
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("tool", inner.name());
            if (!requestedName.equals(inner.name())) extra.put("replacedBy", inner.name());
            extra.put("expectedExecutor", executor);
            if (stage != null) extra.put("expectedStage", stage);
            if (failure.getMessage() != null && !failure.getMessage().isBlank()) {
                extra.put("detail", failure.getMessage());
            }
            extra.put("required", inner.required());
            extra.put("inputSchema", schemaOf(inner));
            return gatewayError("MCP_GATEWAY_PARAMS_INVALID",
                    "调用参数与服务端当前最新工具契约不匹配；请对照附带的最新 inputSchema 与 required 字段修正后重试。",
                    extra, inner.name());
        }
    }

    private static McpToolCallResult gatewayError(String code, String message, Map<String, Object> extra,
                                                  String publishedName) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("message", message);
        payload.putAll(extra);
        return new McpToolCallResult(false, payload, null, null, code, publishedName);
    }

    private static Tool resolveApprovalTool(String stage, String requestedName, Map<String, Tool> toolsByName) {
        Tool direct = resolveInnerTool(requestedName, toolsByName);
        if (direct == null) return null;
        if ("EXECUTE".equalsIgnoreCase(stage) && isApprovalRequestTool(direct.name())) {
            String paired = pairedApprovalTool(direct.name(), toolsByName);
            if (paired != null && toolsByName.containsKey(paired)) {
                return toolsByName.get(paired);
            }
        }
        return direct;
    }

    private static Tool resolveInnerTool(String name, Map<String, Tool> toolsByName) {
        if (name == null || name.isBlank()) return null;
        String trimmed = name.trim();
        Tool direct = toolsByName.get(trimmed);
        if (direct != null) return direct;
        String aliased = TOOL_ALIASES.get(trimmed);
        return aliased == null ? null : toolsByName.get(aliased);
    }

    private static Map<String, Object> toolView(Tool tool, Map<String, Tool> toolsByName, boolean withSchema) {
        GatewayMode mode = modeOf(tool);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("name", tool.name());
        view.put("description", tool.description());
        view.put("modules", modulesOf(tool.name()));
        view.put("executionMode", mode.name());
        view.put("executor", mode.executor());
        if (mode == GatewayMode.APPROVAL) {
            view.put("approvalStage", isApprovalExecuteTool(tool.name()) ? "EXECUTE" : "REQUEST");
            String paired = pairedApprovalTool(tool.name(), toolsByName);
            if (paired != null) view.put("pairedTool", paired);
        }
        view.put("required", tool.required());
        if (withSchema) {
            view.put("inputSchema", schemaOf(tool));
        }
        return view;
    }

    private static Map<String, Object> schemaOf(Tool tool) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", tool.properties());
        schema.put("required", tool.required());
        schema.put("additionalProperties", false);
        return schema;
    }

    private static GatewayMode parseModeFilter(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "READ" -> GatewayMode.READ;
            case "TRIAL", "READ_ONLY_TRIAL" -> GatewayMode.TRIAL;
            case "WRITE", "WRITE_DRAFT", "PLATFORM_WRITE" -> GatewayMode.WRITE_DRAFT;
            case "APPROVAL" -> GatewayMode.APPROVAL;
            default -> throw new McpDomainException("MCP_PARAMS_INVALID", "unsupported mode filter");
        };
    }

    private static List<String> tokens(String query) {
        if (query == null || query.isBlank()) return List.of();
        List<String> result = new ArrayList<>();
        for (String part : query.trim().toLowerCase(Locale.ROOT).split("[\\s,;/|]+")) {
            if (!part.isBlank()) result.add(part);
        }
        return result;
    }

    private static int matchScore(Tool tool, List<String> toolModules, List<String> queryTokens) {
        String nameLower = tool.name().toLowerCase(Locale.ROOT);
        String descLower = (tool.description() == null ? "" : tool.description()).toLowerCase(Locale.ROOT);
        String modLower = toolModules.stream()
                .map(code -> code + " " + MODULES_BY_CODE.getOrDefault(code, new ModuleDef(code, "", "")).title())
                .reduce("", (a, b) -> a + " " + b).toLowerCase(Locale.ROOT);
        int score = 0;
        int matchedCount = 0;
        for (String token : queryTokens) {
            int tokenScore = 0;
            if (nameLower.equals(token) || nameLower.equals("reachai_" + token)) tokenScore += 20;
            else if (nameLower.contains(token)) tokenScore += 10;
            if (descLower.contains(token)) tokenScore += 5;
            if (modLower.contains(token)) tokenScore += 3;
            if (tokenScore > 0) {
                matchedCount++;
                score += tokenScore;
            }
        }
        if (matchedCount == 0) return 0;
        if (matchedCount == queryTokens.size()) score += 15;
        return score;
    }

    private static void requireKnownKeys(Map<String, Object> arguments, Set<String> allowedKeys) {
        if (!allowedKeys.containsAll(arguments.keySet())) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "unexpected gateway tool argument");
        }
    }

    private static String rawText(Object value) {
        if (!(value instanceof String text)) return null;
        String trimmed = text.trim();
        return trimmed.isEmpty() || trimmed.length() > 128 ? null : trimmed;
    }

    /** Deterministic short revision fingerprint over all registered domain tools and their argument keys. */
    static String computeCatalogRevision(List<Tool> tools) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Tool tool : tools) {
                digest.update(tool.name().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) ':');
                digest.update(new TreeSet<>(tool.properties().keySet()).toString().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) ':');
                digest.update(tool.required().toString().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\n');
            }
            return "cat-" + HexFormat.of().formatHex(digest.digest()).substring(0, 12);
        } catch (NoSuchAlgorithmException unreachable) {
            return "cat-v1";
        }
    }
}
