package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAiApprovalService.ApprovalView;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.Tool;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService.McpToolCallResult;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.http.ResponseEntity;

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
import java.util.Objects;
import java.util.Set;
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
 * upgrades while the authorized domain tools are discovered from the catalog.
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

    private static final Set<String> GATEWAY_TOOL_NAMES;
    private static final Set<String> OPERATION_KEYS = Set.of("tool", "arguments");
    private static final List<String> APPROVAL_STAGES = List.of("REQUEST", "EXECUTE");
    private static final Set<String> APPROVAL_KEYS = Set.of("stage", "tool", "arguments");

    private static final int SCHEMAS_PER_PAGE = 25;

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
                    "首次接入、SDK 注册实例、嵌入对话、业务资源管理中的页面与动作、AI Coding 任务、AI 改造记录与接入体检"),
            new ModuleDef("capability_api", "业务系统与能力接口",
                    "业务系统设置、业务方法、HTTP API、来源契约与 API 市场"),
            new ModuleDef("workflow", "工作流编排与调试",
                    "Workflow 草稿、结构化 Patch、发布前校验、只读试运行、凭据与页面流程交付"),
            new ModuleDef("agent", "智能体配置与发布",
                    "Agent 身份、草稿配置、知识问答挂载、学习流、版本新鲜度与发布生命周期"),
            new ModuleDef("skill", "标准 Skill 与市场",
                    "Skill 目录、ZIP 探查导入、外部市场导入、运行经验沉淀与版本评审发布"),
            new ModuleDef("knowledge_index", "知识库与业务数据索引",
                    "知识库设置、大文件上传与导入任务、切片治理、检索测试与业务数据索引"),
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
        GATEWAY_TOOL_NAMES = PROTOCOL_DESCRIPTORS.stream().map(tool -> (String) tool.get("name"))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private McpPlatformGatewayTools() {
    }

    static boolean isGatewayTool(String name) {
        return name != null && GATEWAY_TOOL_NAMES.contains(name);
    }

    static void requireGatewayTool(String name) {
        if (!isGatewayTool(name)) {
            throw new McpDomainException("MCP_TOOL_NOT_VISIBLE",
                    "tools/call 仅接受 tools/list 中的网关名。请用 reachai_catalog 查询操作，将 executor 作为 name，操作名作为 tool。");
        }
    }

    /** Fixed 8-tool MCP tools/list surface; never requires client cache refresh when inner tools evolve. */
    static List<Map<String, Object>> protocolTools(ConnectionIdentity identity) {
        return identity == null ? List.of() : PROTOCOL_DESCRIPTORS;
    }

    private static List<Map<String, Object>> buildProtocolDescriptors() {
        List<Map<String, Object>> tools = new ArrayList<>(8);
        tools.add(descriptor(CONTEXT,
                "会话起点。传 task 一次取得身份、授权操作及参数和短指南，按 task.items 中的 executor 调用。省略 task 可查完整授权和项目。",
                Map.of("task", text("简述目标，如新建智能体。匹配不到时按提示改查目录"),
                        "projectCode", text("项目编码。未传 task 时附带体检，任务模式只用于指南，不代填执行参数"),
                        "includeProjects", Map.of("type", "boolean", "description", "是否列出可访问项目。传 task 时默认 false，其他情况默认 true")),
                List.of(), true, false, false));
        tools.add(descriptor(GUIDE,
                "场景引导与操作规范：省略 topic 返回全部场景目录（可用 goal 筛选）；指定 topic 返回指南，默认仅附带当前账号获准操作的 inputSchema。指南提及某项操作不等于有权限。",
                Map.of("topic", text("场景主题编码，如 workflow-draft、project-onboarding、capability-retrofit；省略则列出目录"),
                        "goal", text("可选，按目标关键词筛选推荐主题"),
                        "projectCode", text("可选，项目编码，自动填入指南"),
                        "includeSchemas", Map.of("type", "boolean", "description", "是否附带关联工具最新 inputSchema，默认 true")),
                List.of(), true, false, false));
        tools.add(descriptor(CATALOG,
                "查授权操作。传 query 描述任务，例如「修改智能体草稿」。命中常用任务时优先返回少量相关操作和参数。先核对读写影响，再按 executor 调用。",
                Map.of("module", text("模块编码（如 project_onboarding、capability_api、workflow、agent、skill、knowledge_index、model、mcp_a2a、run_eval_automation、governance_me 或 all）"),
                        "query", text("任务、工具名或关键词。按相关性排序，排列顺序不是执行顺序"),
                        "mode", Map.of("type", "string", "enum", java.util.Arrays.stream(GatewayMode.values()).map(Enum::name).toList(),
                                "description", "按执行模式过滤"),
                        "includeSchemas", Map.of("type", "boolean", "description", "常用任务首批或命中不超过 8 条时默认附带 inputSchema。显式开启时每页最多附带 " + SCHEMAS_PER_PAGE + " 条"),
                        "offset", integer("分页偏移，从 0 开始"),
                        "limit", integer("每页 1–100。默认 50，任务首批只列重点操作，更多见 nextOffset。完整目录用 module=all")),
                List.of(), true, false, false));
        tools.add(descriptor(TOOL_SCHEMA,
                "查看 1–20 个底层工具在服务端当前最新的完整 inputSchema、必填字段、对应执行器与审批配对工具。",
                Map.of("names", Map.of("type", "array", "minItems", 1, "maxItems", 20,
                        "items", Map.of("type", "string"), "description", "底层工具名称列表")),
                List.of("names"), true, false, false));
        tools.add(descriptor(READ,
                "只读查询。用 reachai_platform_approval_status 传 approvalId，waitSeconds 可短等本人决定（0–20 秒）。找回申请用 reachai_platform_approvals_list。",
                Map.of("tool", text("底层只读工具名，如 reachai_projects_list、reachai_workflow_working_copy"),
                        "arguments", Map.of("type", "object", "description", "传给该底层工具的参数对象")),
                List.of("tool"), true, false, false));
        tools.add(descriptor(TRIAL,
                "按目录执行 TRIAL 试运行或连通性探测。会产生真实请求，可能消耗模型额度或记录运行轨迹。",
                Map.of("tool", text("底层试运行或连通探测工具名，如 reachai_workflow_trial_read_only"),
                        "arguments", Map.of("type", "object", "description", "传给该底层工具的参数对象")),
                List.of("tool"), false, false, true));
        tools.add(descriptor(WRITE_DRAFT,
                "执行 WRITE_DRAFT。先核对 writeEffect、对象和修订。DRAFT 保存草稿，IMMEDIATE 直接生效，TRIGGER 启动处理，REVOKE_OR_DELETE 撤销或删除。",
                Map.of("tool", text("目录中 WRITE_DRAFT 操作名，如 reachai_workflow_save_patch"),
                        "arguments", Map.of("type", "object", "description", "传给该底层工具的参数对象")),
                List.of("tool"), false, true, true));
        tools.add(descriptor(APPROVAL,
                "REQUEST 提交本人审核，展示 decision.reviewPath。原连接用 reachai_read 等待决定，无需用户回报。本人批准后用 approvedTool.name 显式 EXECUTE，结果未知先查原审批。",
                Map.of("stage", Map.of("type", "string", "enum", APPROVAL_STAGES),
                        "tool", text("对应阶段的准确操作名。执行时不可填申请操作名"),
                        "arguments", Map.of("type", "object", "description", "按操作契约填写。EXECUTE 时在这里传 approvalId")),
                List.of("stage", "tool", "arguments"), false, true, true));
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
        if (READ_ONLY_TRIAL_TOOLS.contains(tool.name())) return GatewayMode.TRIAL;
        return tool.readOnly() ? GatewayMode.READ : GatewayMode.WRITE_DRAFT;
    }

    static boolean isApprovalExecuteTool(String name) {
        return McpPlatformApprovalRoutes.isExecute(name);
    }

    static boolean isApprovalRequestTool(String name) {
        return name != null && APPROVAL_TOOLS.contains(name) && !isApprovalExecuteTool(name);
    }

    static String pairedApprovalTool(String name, Map<String, Tool> toolsByName) {
        String paired = McpPlatformApprovalRoutes.paired(name);
        return paired != null && toolsByName.containsKey(paired) ? paired : null;
    }

    /** Multi-tag module classification so cross-domain tools can be found from any related module. */
    static List<String> modulesOf(String name) {
        Set<String> tags = new LinkedHashSet<>();
        if (name.startsWith("reachai_project_semantics_") || name.startsWith("reachai_project_business_")
                || name.equals("reachai_project_input_default_policy_get")) {
            tags.add("project_onboarding");
            tags.add("capability_api");
        }
        if (name.startsWith("reachai_project_onboarding_") || name.startsWith("reachai_onboarding_")
                || name.equals("reachai_doctor")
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
                || name.startsWith("reachai_api_market_")
                || name.startsWith("reachai_capability_")) {
            tags.add("capability_api");
        }
        if (name.startsWith("reachai_workflow") || name.startsWith("reachai_page_workflow_delivery_")
                || name.startsWith("reachai_agent_workflow_") || name.startsWith("reachai_run_workflow_candidate_")
                || name.startsWith("reachai_flow_evolution_")
                || name.startsWith("reachai_prompt") || name.startsWith("reachai_project_store_")) {
            tags.add("workflow");
        }
        if (name.startsWith("reachai_agent")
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
                || name.equals("reachai_permissions_list")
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

    private static String approvalStage(Tool tool) {
        return isApprovalExecuteTool(tool.name()) ? "EXECUTE" : "REQUEST";
    }

    /** Never record a write intent for a rejected direct call, alias or wrong gateway. */
    static String effectiveAuditToolName(String outerName, Map<String, Object> args, Map<String, Tool> toolsByName) {
        requireGatewayTool(outerName);
        if (args == null || !(args.get("tool") instanceof String name)) return outerName;
        Tool tool = toolsByName.get(name.trim());
        if (tool == null || !modeOf(tool).executor().equals(outerName)) return outerName;
        if (APPROVAL.equals(outerName)) {
            if (!APPROVAL_KEYS.equals(args.keySet()) || !approvalStage(tool).equals(args.get("stage"))) return outerName;
        } else if (!OPERATION_KEYS.containsAll(args.keySet())) return outerName;
        if (args.containsKey("arguments") && !(args.get("arguments") instanceof Map<?, ?>)) return outerName;
        return tool.name();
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
            case APPROVAL -> executeShell(service, identity, GatewayMode.APPROVAL, arguments, toolsByName);
            default -> throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform gateway tool");
        };
    }

    private static McpToolCallResult context(McpPlatformProtocolService service, ConnectionIdentity identity,
                                             Map<String, Object> arguments, List<Tool> allTools,
                                             Map<String, Tool> toolsByName, String catalogRevision) {
        requireKnownKeys(arguments, Set.of("projectCode", "includeProjects", "task"));
        String task = optionalText(arguments, "task");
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
        if (task == null) payload.put("permissionGrants", actor.permissionGrants());
        payload.put("permissionsOutdated", identity.permissionsOutdated());
        if (identity.permissionsOutdated()) {
            payload.put("permissionSyncNotice",
                    "当前账号已有新增平台权限未同步到此凭据快照。请提示用户在 ReachAI 控制台「AI 工具接入 → 访问凭据」点击「同步最新权限」（无需更换 Token，也无需重启客户端）。");
        }
        payload.put("catalogRevision", catalogRevision);
        payload.put("authorizedToolCount", authorizedCount);

        if (task != null) {
            payload.put("task", taskContext(service, identity, task, projectCode, toolsByName));
        }
        if (includeProjects != null ? includeProjects : task == null) {
            Tool listProjects = toolsByName.get("reachai_projects_list");
            if (listProjects != null && allowed(identity, listProjects)) {
                try {
                    McpToolCallResult projects = service.callInnerTool(identity, "reachai_projects_list", Map.of());
                    if (projects.success() && projects.output() != null && projects.output().get("data") != null) {
                        payload.put("projects", projects.output().get("data"));
                    } else {
                        payload.put("projectsStatus", "UNAVAILABLE");
                    }
                } catch (RuntimeException degraded) {
                    payload.put("projectsStatus", "UNAVAILABLE");
                }
            }
        }
        if (task == null && projectCode != null && service.integration != null) {
            Tool doctorTool = toolsByName.get("reachai_doctor");
            if (doctorTool != null && allowed(identity, doctorTool)) {
                try {
                    ResponseEntity<?> doctor = service.integration.doctor(identity, projectCode);
                    if (doctor != null && doctor.getStatusCode().is2xxSuccessful() && doctor.getBody() != null) {
                        payload.put("projectDoctor", doctor.getBody());
                    } else {
                        payload.put("projectDoctorStatus", "UNAVAILABLE");
                    }
                } catch (RuntimeException degraded) {
                    payload.put("projectDoctorStatus", "UNAVAILABLE");
                }
            }
        }
        return new McpToolCallResult(true, payload, null, null, null);
    }

    private static Map<String, Object> taskContext(McpPlatformProtocolService service, ConnectionIdentity identity,
                                                   String task, String projectCode, Map<String, Tool> tools) {
        var hint = McpPlatformTaskSearch.find(task);
        if (hint == null) {
            return Map.of("items", List.of(), "nextStep", "任务可能包含多个目标。拆成单一操作，或用 reachai_catalog 查询模块、关键词或工具名。");
        }
        var items = hint.names().stream().map(tools::get).filter(Objects::nonNull)
                .filter(tool -> allowed(identity, tool) && !isApprovalExecuteTool(tool.name()))
                .map(tool -> discoveryView(tool, tools, true)).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        if (items.size() < hint.names().size()) {
            result.put("partial", true);
            result.put("nextStep", "部分操作不可用。只按已授权的操作执行，缺少必要权限时停止并说明。");
        }
        if (!items.isEmpty()) {
            result.put("guideTopic", hint.topic());
            if (service.integration != null) {
                String steps = service.integration.taskGuide(hint.topic(), projectCode);
                if (steps != null) {
                    result.put("guide", steps);
                } else if (!result.containsKey("nextStep")) {
                    result.put("nextStep", "执行前请先调用 reachai_guide(topic=\"" + hint.topic() + "\") 读取完整操作规范与边界。");
                }
            }
        }
        return result;
    }

    private static McpToolCallResult guide(McpPlatformProtocolService service, ConnectionIdentity identity,
                                           Map<String, Object> arguments, Map<String, Tool> toolsByName) {
        requireKnownKeys(arguments, Set.of("topic", "goal", "projectCode", "includeSchemas"));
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
            var hint = McpPlatformTaskSearch.find(goal);
            List<String> keywords = tokens(goal);
            List<Map<String, String>> matched = new ArrayList<>();
            for (Map.Entry<String, String> entry : new java.util.TreeMap<>(McpPlatformIntegrationService.GUIDE_TOPICS).entrySet()) {
                String haystack = (entry.getKey() + " " + entry.getValue()).toLowerCase(Locale.ROOT);
                if (keywords.stream().anyMatch(haystack::contains)) {
                    matched.add(Map.of("topic", entry.getKey(), "title", entry.getValue()));
                }
            }
            if (hint != null) {
                matched.removeIf(entry -> hint.topic().equals(entry.get("topic")));
                matched.add(0, Map.of("topic", hint.topic(), "title", McpPlatformIntegrationService.GUIDE_TOPICS.get(hint.topic())));
            }
            data.put("recommendedTopics", matched);
        }

        if (topic != null && !topic.isBlank() && includeSchemas && data.get("markdown") instanceof String markdown) {
            Set<String> mentioned = new LinkedHashSet<>();
            Matcher matcher = GUIDE_TOOL_PATTERN.matcher(McpPlatformIntegrationService.topicBody(topic, markdown));
            while (matcher.find()) {
                String name = matcher.group();
                if (!isGatewayTool(name)) {
                    mentioned.add(name);
                }
            }
            List<Map<String, Object>> schemas = new ArrayList<>();
            for (String toolName : mentioned) {
                Tool tool = toolsByName.get(toolName);
                if (tool != null && allowed(identity, tool) && !isApprovalExecuteTool(tool.name())) {
                    schemas.add(discoveryView(tool, toolsByName, true));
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
                view.put("sampleTools", inModule.stream().filter(tool -> !isApprovalExecuteTool(tool.name())).limit(5).map(Tool::name).toList());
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
        boolean allModules = normalizedModule == null || "all".equals(normalizedModule);
        if (!allModules && !MODULES_BY_CODE.containsKey(normalizedModule)) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "unknown catalog module");
        }
        GatewayMode expectedMode = parseModeFilter(modeFilter);
        List<String> queryTokens = tokens(query);

        // Ordinary discovery omits execution operations until approval.
        boolean inventory = "all".equals(normalizedModule)
                || expectedMode == GatewayMode.APPROVAL || (query != null && query.contains("_"));
        var hint = McpPlatformTaskSearch.find(query);
        record ScoredTool(Tool tool, int priority, int score) { }
        List<ScoredTool> matched = new ArrayList<>();
        for (Tool tool : authorized) {
            if (!inventory && isApprovalExecuteTool(tool.name())) continue;
            List<String> toolModules = modulesOf(tool.name());
            if (!allModules && !toolModules.contains(normalizedModule)) continue;
            if (expectedMode != null && modeOf(tool) != expectedMode) continue;
            if (queryTokens.isEmpty()) {
                matched.add(new ScoredTool(tool, 0, 1));
            } else {
                int score = matchScore(tool, toolModules, queryTokens);
                int priority = hint == null ? 0 : hint.priority(tool.name());
                if (priority > 0 || score > 0) matched.add(new ScoredTool(tool, priority, score));
            }
        }
        if (!queryTokens.isEmpty()) {
            matched.sort(Comparator.comparingInt(ScoredTool::priority).thenComparingInt(ScoredTool::score).reversed());
        }

        // Keep the long tail pageable. Only the initial, unsized task query gets a compact page.
        int focused = hint == null ? 0 : (int) matched.stream().filter(item -> item.priority() > 0).count();
        boolean firstTaskPage = focused > 0 && offset == 0 && !arguments.containsKey("limit");
        if (firstTaskPage) limit = focused;
        int total = matched.size();
        int end = (int) Math.min(total, (long) offset + limit);
        List<Tool> page = offset >= total ? List.of()
                : matched.subList(offset, end).stream().map(ScoredTool::tool).toList();
        boolean withSchema = includeSchemasArg != null ? includeSchemasArg : (total <= 8 || firstTaskPage);
        int schemaCount = withSchema ? Math.min(page.size(), SCHEMAS_PER_PAGE) : 0;
        List<Map<String, Object>> items = new ArrayList<>(page.size());
        for (int i = 0; i < page.size(); i++) {
            items.add(inventory ? toolView(page.get(i), toolsByName, i < schemaCount)
                    : discoveryView(page.get(i), toolsByName, i < schemaCount));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("catalogRevision", catalogRevision);
        if (focused > 0) result.put("guideTopic", hint.topic());
        if (total == 0 && query != null) {
            result.put("nextStep", "当前范围没有匹配的平台操作。用模块或较短的关键词重查，核对权限与筛选条件。员工办理业务时请检查对应的员工 MCP 连接。");
        }
        result.put("total", total);
        result.put("offset", offset);
        result.put("limit", limit);
        result.put("schemasIncluded", schemaCount > 0);
        result.put("schemaCount", schemaCount);
        result.put("schemasTruncated", withSchema && schemaCount < page.size());
        if (end < total) result.put("nextOffset", end);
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
            Tool resolved = toolsByName.get(requested);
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
            item.put("status", "AVAILABLE");
            item.putAll(toolView(resolved, toolsByName, true));
            schemas.add(item);
        }
        return new McpToolCallResult(true, Map.of("tools", schemas), null, null, null);
    }

    private static McpToolCallResult executeShell(McpPlatformProtocolService service, ConnectionIdentity identity,
                                                  GatewayMode shellMode, Map<String, Object> arguments,
                                                  Map<String, Tool> toolsByName) {
        boolean approval = shellMode == GatewayMode.APPROVAL;
        requireKnownKeys(arguments, approval ? APPROVAL_KEYS : OPERATION_KEYS);
        String stage = arguments.get("stage") instanceof String value ? value : null;
        if (approval && (stage == null || !APPROVAL_STAGES.contains(stage))) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "stage must be REQUEST or EXECUTE");
        }
        String requestedTool = requiredText(arguments, "tool");
        Map<String, Object> innerArgs = objectArgument(arguments, "arguments");
        if (innerArgs == null && (approval || arguments.containsKey("arguments"))) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "arguments must be an object");
        }
        Tool inner = toolsByName.get(requestedTool);
        if (inner == null) {
            return gatewayError("MCP_GATEWAY_TOOL_UNKNOWN",
                    "未知操作，请用 reachai_catalog 检索操作名和执行器。", Map.of("tool", requestedTool), null);
        }
        if (!allowed(identity, inner)) {
            throw new McpDomainException("MCP_TOOL_ACL_DENIED", "platform permission is required");
        }

        GatewayMode actualMode = modeOf(inner);
        if (shellMode != actualMode || (approval && !approvalStage(inner).equals(stage))) {
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("tool", inner.name());
            extra.put("expectedExecutor", actualMode.executor());
            if (actualMode == GatewayMode.APPROVAL) extra.put("expectedStage", approvalStage(inner));
            extra.put("required", inner.unconditionalFields());
            extra.put("inputSchema", schemaOf(inner));
            return gatewayError("MCP_GATEWAY_EXECUTOR_MISMATCH",
                    "操作与执行器或审批阶段不匹配。请核对目标和操作契约后使用 " + actualMode.executor() + "。",
                    extra, inner.name());
        }
        try {
            return service.callInnerTool(identity, inner.name(), innerArgs).withPublishedName(inner.name());
        } catch (McpDomainException failure) {
            if (!"MCP_PARAMS_INVALID".equals(failure.code())) {
                throw failure;
            }
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("tool", inner.name());
            extra.put("expectedExecutor", actualMode.executor());
            if (stage != null) extra.put("expectedStage", stage);
            if (failure.getMessage() != null && !failure.getMessage().isBlank()) {
                extra.put("detail", failure.getMessage());
            }
            extra.put("required", inner.unconditionalFields());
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

    static McpToolCallResult approvalStatus(ConnectionIdentity identity, McpToolCallResult result,
                                             Map<String, Tool> tools) {
        if (!result.success() || !(result.output().get("data") instanceof ApprovalView view)) return result;
        if (identity.connectionId() == null || !identity.connectionId().equals(view.connectionId())) {
            return McpPlatformToolSupport.failed(404);
        }
        var payload = new LinkedHashMap<>(result.output());
        Tool next = McpPlatformApprovalRoutes.approvedTool(identity, view, tools);
        if (next != null) {
            payload.put("approvedTool", discoveryView(next, tools, true));
        } else if ("APPROVED".equals(view.status())) {
            payload.put("nextStep", "当前连接无法确定获准的执行操作，请核对审批和权限，不要尝试其他工具。");
        } else if ("PENDING".equals(view.status())) {
            payload.put("decision", McpPlatformDecisions.single(view.id()));
            payload.put("nextStep", "把当前 ReachAI 工作台的审核链接交给本人，原连接可短等结果。不要代点、重复申请或要求用户回报。");
        } else {
            payload.put("nextStep", "按原审批状态核对结果，不要重放写入。");
        }
        return new McpToolCallResult(true, payload, result.runId(), result.traceId(), null, result.publishedName());
    }

    private static Map<String, Object> discoveryView(Tool tool, Map<String, Tool> tools, boolean withSchema) {
        var view = toolView(tool, tools, withSchema);
        view.remove("pairedTool");
        return view;
    }

    private static Map<String, Object> toolView(Tool tool, Map<String, Tool> toolsByName, boolean withSchema) {
        GatewayMode mode = modeOf(tool);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("name", tool.name());
        view.put("description", tool.description());
        view.put("modules", modulesOf(tool.name()));
        view.put("executionMode", mode.name());
        view.put("executor", mode.executor());
        if (mode == GatewayMode.WRITE_DRAFT) view.put("writeEffect", McpPlatformWriteEffect.of(tool.name()).name());
        view.put("openWorldHint", McpPlatformPermissionPolicy.openWorld(tool));
        if (mode == GatewayMode.APPROVAL) {
            view.put("approvalStage", approvalStage(tool));
            String paired = pairedApprovalTool(tool.name(), toolsByName);
            if (paired != null) view.put("pairedTool", paired);
        }
        view.put("required", tool.unconditionalFields());
        if (withSchema) {
            view.put("inputSchema", schemaOf(tool));
        }
        return view;
    }

    static Map<String, Object> schemaOf(Tool tool) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        if (tool.acceptsProjectReference()) {
            Map<String, Object> fields = new LinkedHashMap<>(tool.properties());
            fields.put("projectCode", text("与 projectId 二选一。按当前账号唯一可见的项目编码解析"));
            schema.put("properties", fields);
            schema.put("oneOf", List.of(Map.of("required", List.of("projectCode")), Map.of("required", List.of("projectId"))));
        } else {
            schema.put("properties", tool.properties());
        }
        schema.put("required", tool.unconditionalFields());
        schema.put("additionalProperties", false);
        return schema;
    }

    private static GatewayMode parseModeFilter(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return GatewayMode.valueOf(raw);
        } catch (IllegalArgumentException invalid) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "unsupported mode filter");
        }
    }

    private static List<String> tokens(String query) {
        if (query == null || query.isBlank()) return List.of();
        Set<String> result = new LinkedHashSet<>();
        for (String part : query.trim().toLowerCase(Locale.ROOT).split("[\\s,，。；、;/|]+")) {
            if (part.isBlank()) continue;
            result.add(part);
            // Preserve exact identifiers. Also recognize common goals with no whitespace.
            if (part.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN)) {
                for (String word : List.of("workflow", "agent", "mcp", "skill", "知识库", "业务数据索引", "业务索引", "自动化",
                        "定时", "模型", "智能体", "体检", "业务页面", "项目接入", "外部接口", "运行记录")) {
                    if (part.contains(word)) result.add(word);
                }
                if (part.contains("工作流")) result.add("workflow");
                if (part.contains("智能体")) result.add("agent");
                if (part.contains("定时")) result.add("自动化");
            }
        }
        return List.copyOf(result);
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

    /** Fingerprint the gateway, modules, task recommendations and domain contracts. */
    static String computeCatalogRevision(List<Tool> tools) {
        try {
            // Use the actual catalog views, including nested constraints. Map iteration order varies between JVMs.
            ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            Map<String, Tool> byName = new LinkedHashMap<>();
            tools.forEach(tool -> byName.put(tool.name(), tool));
            digest.update(mapper.writeValueAsBytes(PROTOCOL_DESCRIPTORS));
            digest.update(mapper.writeValueAsBytes(MODULES));
            digest.update(mapper.writeValueAsBytes(McpPlatformTaskSearch.hints()));
            for (Tool tool : tools) {
                digest.update(mapper.writeValueAsBytes(toolView(tool, byName, true)));
            }
            return "cat-" + HexFormat.of().formatHex(digest.digest()).substring(0, 12);
        } catch (NoSuchAlgorithmException | JsonProcessingException ex) {
            throw new IllegalStateException("Cannot fingerprint platform tool catalog", ex);
        }
    }
}
