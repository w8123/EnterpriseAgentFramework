package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.common.capability.ConsoleCapabilityInvocationContracts;
import com.enterprise.ai.common.capability.HttpApiConsoleContracts;
import com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy;
import com.enterprise.ai.control.governance.ControlToolAclPlatformOperations;
import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.*;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.*;

/** Page workbench, SDK registry instances, onboarding, AI coding, retrofit records, integration guide, and embed Platform MCP tools. */
final class McpPlatformIntegrationCodingTools {

    static final List<Tool> TOOLS = List.of(
            new Tool("reachai_embed_sessions", "查看嵌入式对话的会话（哪个业务页面、哪位员工、哪个 Agent），不含对话内容；需要平台级嵌入读取权限。",
                    PlatformPermissions.EMBED_READ, Map.of("appId", text("业务应用"), "agentId", text("Agent 标识"), "externalUserId", text("业务用户"),
                    "status", text("状态"), "limit", integer("数量，1–500")), List.of()),
            new Tool("reachai_embed_page_action_events", "查看嵌入页面上执行过的页面动作（谁在哪个会话触发、结果）。",
                    PlatformPermissions.EMBED_READ, Map.of("sessionId", text("会话标识"), "appId", text("业务应用"), "agentId", text("Agent 标识"),
                    "status", text("状态"), "limit", integer("数量，1–500")), List.of()),
            new Tool("reachai_embed_pages", "查看业务系统登记的页面及在线状态。",
                    PlatformPermissions.EMBED_READ, Map.of("projectCode", text("项目编码"), "limit", integer("数量，1–500")), List.of()),
            new Tool("reachai_embed_page_actions", "查看业务页面登记的页面动作目录（动作、输入结构、是否需要确认）。",
                    PlatformPermissions.EMBED_READ, Map.of("projectCode", text("项目编码"), "pageKey", text("页面标识"), "status", text("状态"),
                    "limit", integer("数量，1–500")), List.of()),
            new Tool("reachai_embed_readiness", "逐项检查某个 Agent 能否在某个业务页面上打开（凭据、来源域名、Agent 许可等），与嵌入就绪检查页相同。",
                    PlatformPermissions.EMBED_READ, Map.of("projectCode", text("项目编码"), "agentId", text("Agent 标识"), "origin", text("来源域名，如 https://erp.example.com")),
                    List.of("projectCode", "agentId", "origin")),
            new Tool("reachai_embed_credential_policies", "查看业务系统的嵌入接入策略（允许的来源域名、Agent、令牌时长、状态），不含密钥。",
                    PlatformPermissions.EMBED_READ, Map.of("projectCode", text("项目编码"), "status", text("状态"), "limit", integer("数量，1–500")), List.of()),
            new Tool("reachai_embed_page_action_debug_result", "按请求标识查看一次页面动作调试的结果。",
                    PlatformPermissions.EMBED_READ, Map.of("requestId", text("调试请求标识")), List.of("requestId")),
            new Tool("reachai_embed_request_change", "申请本人审核一次嵌入修改：修改接入策略（允许的来源域名、Agent、令牌时长、状态，未传的沿用当前值），或删除一个登记的页面（连同其会话和对话记录）。",
                    PlatformPermissions.EMBED_MANAGE, Map.of("operation", Map.of("type", "string", "enum", List.of("UPDATE_POLICY", "DELETE_PAGE"), "description", "操作"),
                    "targetId", integer("接入策略编号或页面编号"),
                    "fields", Map.of("type", "object", "additionalProperties", false, "description", "UPDATE_POLICY 时要改的字段；DELETE_PAGE 不传",
                            "properties", Map.of("allowedOrigins", Map.of("type", "array", "items", Map.of("type", "string"), "maxItems", 50),
                                    "allowedAgentIds", Map.of("type", "array", "items", Map.of("type", "string"), "maxItems", 50),
                                    "tokenTtlSeconds", integer("嵌入令牌有效秒数"), "status", text("状态"))),
                    "invocationId", text("本次申请的小写 UUID")), List.of("operation", "targetId", "invocationId"), false),
            new Tool("reachai_embed_execute_approved_change", "执行本人已批准的一次嵌入修改；策略或页面已变化时拒绝。结果未知时查询原审批并重新读取，不新建申请重试。",
                    PlatformPermissions.EMBED_MANAGE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_page_workbench_read", "读取项目的页面工作台：接入总览、页面列表或单个页面、页面接入就绪度、页面地图、页面分析发现、已交付的页面 Workflow。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码"),
                    "view", Map.of("type", "string", "enum", List.of("ACCESS_CENTER", "PAGES", "PAGE", "PAGE_READINESS", "PAGE_MAP", "FINDINGS", "PUBLISHED"), "description", "要看什么"),
                    "pageId", integer("PAGE、PAGE_READINESS 必填，FINDINGS 可选"), "includeArchived", Map.of("type", "boolean", "description", "PAGES 时包含已归档"),
                    "status", text("FINDINGS 时的状态 UNREAD/KEPT/IGNORED"), "pageKey", text("PUBLISHED 时的页面标识")), List.of("projectCode", "view")),
            new Tool("reachai_page_workbench_page_create", "在页面工作台手工登记一个业务页面及其资源和页面动作。结果未知时先列出页面，不要直接重试。",
                    PlatformPermissions.PLATFORM_WRITE, Map.ofEntries(Map.entry("projectCode", text("项目编码")), Map.entry("projectId", integer("项目编号")),
                    Map.entry("pageKey", text("页面标识")), Map.entry("moduleKey", text("模块标识")), Map.entry("moduleName", text("模块名称")),
                    Map.entry("name", text("页面名称")), Map.entry("description", text("说明")), Map.entry("routePattern", text("前端路由")),
                    Map.entry("businessPageUrl", text("业务系统页面地址")), Map.entry("componentPath", text("前端组件路径")),
                    Map.entry("resources", Map.of("type", "array", "maxItems", 100, "items", Map.of("type", "object"), "description", "页面用到的接口等资源：resourceType、resourceKey、displayName、location、httpMethod、accessMode、metadata")),
                    Map.entry("actions", Map.of("type", "array", "maxItems", 100, "items", Map.of("type", "object"), "description", "页面动作：actionKey、title、description、actionType、riskLevel、confirmRequired、permissionKey、inputSchema、outputSchema、sampleArgs、allowedAgentIds、implementationRef、metadata"))),
                    List.of("projectCode", "pageKey", "name"), false),
            new Tool("reachai_page_workbench_finding_mark", "把一条页面分析发现标记为未读、保留或忽略，审核人记为当前账号。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectCode", text("项目编码"), "findingId", integer("发现编号"),
                    "status", Map.of("type", "string", "enum", List.of("UNREAD", "KEPT", "IGNORED"), "description", "新状态")),
                    List.of("projectCode", "findingId", "status"), false),
            new Tool("reachai_registry_instances", "列出项目已注册的业务系统实例（SDK 心跳上报）及其状态。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码")), List.of("projectCode")),
            new Tool("reachai_registry_instance_status", "修改一个业务系统实例的状态（上线、下线或停用）；停用后不再把调用路由到它。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectCode", text("项目编码"), "instanceId", text("实例标识"),
                    "status", Map.of("type", "string", "enum", List.of("ONLINE", "OFFLINE", "DISABLED"), "description", "新状态")),
                    List.of("projectCode", "instanceId", "status"), false),
            new Tool("reachai_registry_instances_purge_offline", "清理项目里离线超过指定分钟数的实例记录；仍在运行的实例下次心跳会重新登记。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectCode", text("项目编码"), "minIdleMinutes", integer("至少空闲多少分钟，默认 0")),
                    List.of("projectCode"), false),
            new Tool("reachai_page_action_effect_review_get", "读取一个页面动作的影响面契约与当前审核记录（草稿填充或持久操作）；批准与撤销仍由发布负责人在控制台确认。",
                    PlatformPermissions.EMBED_READ, Map.of("projectCode", text("项目编码"), "pageKey", text("页面标识"), "actionKey", text("页面动作标识")),
                    List.of("projectCode", "pageKey", "actionKey")),
            new Tool("reachai_ai_coding_credential_policy_get", "读取项目的 AI 编码凭据策略（允许的凭据模式与范围）；修改仍由负责人在控制台设置。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("项目编号")), List.of("projectId")),
            new Tool("reachai_onboarding_resources", "读取首次注册前所需的 SDK 制品下载地址、摘要和接入工具包。按技术栈选择并校验制品后安装。",
                    PlatformPermissions.PLATFORM_READ, Map.of(), List.of()),
            new Tool("reachai_onboarding_enrollment_request", "申请为新项目或待接入项目签发一次性 SDK 接入令牌。请先确认项目编码，再让本人在 ReachAI 审核。待接入项目重新签发后，原令牌失效。批准后由当前连接调用 reachai_onboarding_enrollment_execute。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectCode", text("用户确认的项目编码"),
                            "name", text("用户确认的项目名称，可选"), "baseUrl", text("用户确认的业务后端地址，可选，请使用不含凭据的地址"),
                            "sdkLanguage", Map.of("type", "string", "enum", List.of("java", "csharp", "python", "node", "go", "php"),
                                    "description", "业务后端 SDK 技术栈，可选"),
                            "invocationId", text("本次申请的小写 UUID")), List.of("projectCode", "invocationId"), false),
            new Tool("reachai_onboarding_enrollment_execute", "由原连接执行本人批准的首次注册授权，保存待接入项目并返回一次性 SDK 接入令牌。只放入业务服务的受保护环境，勿写入代码、日志或报告。结果未知时先检查原审批和项目列表。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("approvalId", text("本人批准的授权编号")), List.of("approvalId"), false),
            new Tool("reachai_ai_coding_tasks", "列出 AI 编码控制台的任务（只含你有权限的项目），可按项目、类型、执行状态筛选。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("项目编号"), "projectCode", text("项目编码"), "taskKind", text("任务类型"),
                    "executionStatus", text("执行状态"), "limit", integer("数量，1–200")), List.of()),
            new Tool("reachai_ai_coding_task_get", "读取一个 AI 编码任务：详情（目标、事件、问题、产物）、托管执行状态、托管产物列表或验收就绪检查。",
                    PlatformPermissions.PLATFORM_READ, Map.of("taskId", text("任务标识"),
                    "view", Map.of("type", "string", "enum", List.of("DETAIL", "MANAGED_EXECUTION", "ARTIFACTS", "ACCEPTANCE_READINESS"), "description", "要看什么，默认 DETAIL")),
                    List.of("taskId")),
            new Tool("reachai_ai_coding_task_create", "在 AI 编码控制台新建一个任务，创建人记为当前账号。任务创建后要由人发放接入包或启动托管执行才会开始。结果未知时先列出任务，不要直接重试。",
                    PlatformPermissions.PLATFORM_WRITE, Map.ofEntries(Map.entry("projectId", integer("项目编号")), Map.entry("projectCode", text("项目编码")),
                    Map.entry("taskKind", text("任务类型")), Map.entry("executorProvider", text("执行方，如 TRAE、CODEX")), Map.entry("title", text("标题")),
                    Map.entry("objective", text("目标")), Map.entry("executionMode", text("执行方式")), Map.entry("sandboxProfile", text("沙箱配置")),
                    Map.entry("targets", Map.of("type", "array", "maxItems", 50, "description", "任务目标：targetType、targetKey、targetRole、accessMode",
                            "items", Map.of("type", "object", "additionalProperties", false,
                                    "properties", Map.of("targetType", text("目标类型"), "targetKey", text("目标标识"), "targetRole", text("PRIMARY 等"), "accessMode", text("READ_ONLY 或 READ_WRITE")))))),
                    List.of("projectCode", "taskKind", "executorProvider", "title", "objective", "targets"), false),
            new Tool("reachai_ai_coding_task_cancel", "取消一个 AI 编码任务，操作人记为当前账号。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("taskId", text("任务标识")), List.of("taskId"), false),
            new Tool("reachai_ai_coding_question_answer", "回答编码智能体在任务里提出的问题，回答人记为当前账号。结果未知时先重新读取任务。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("taskId", text("任务标识"), "questionId", text("问题标识"), "answer", text("回答")),
                    List.of("taskId", "questionId", "answer"), false),
            new Tool("reachai_ai_coding_task_claim", "用页面上「交给我的 AI」给出的一次性领取码领取 AI 编码任务；领取后任务只属于这条连接，换会话也不用重新领取。领取码只能用一次，失败时让用户在页面上重新生成。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("taskId", text("任务标识"), "claimCode", text("一次性领取码")), List.of("taskId", "claimCode"), false),
            new Tool("reachai_ai_coding_task_context", "读取已领取任务的上下文：目标、范围、必读资源（requiredResources）、协议说明和结果格式。开始改代码前必须先读。",
                    PlatformPermissions.PLATFORM_READ, Map.of("taskId", text("任务标识")), List.of("taskId")),
            new Tool("reachai_ai_coding_task_heartbeat", "仅用于仍在执行的已领取任务。读任务上下文、发事件、提问或提交结果时会自动续期。无此类调用的长操作期间，按任务租约补发心跳，不要重复续期。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("taskId", text("任务标识")), List.of("taskId"), false),
            new Tool("reachai_ai_coding_task_events", "读取已领取任务的事件记录，可只取某个事件之后的。",
                    PlatformPermissions.PLATFORM_READ, Map.of("taskId", text("任务标识"), "afterEventId", integer("只返回这个事件之后的")), List.of("taskId")),
            new Tool("reachai_ai_coding_task_event", "给已领取的任务写回进度或结束会话状态：STARTED、PROGRESS、RESUMED、DISCONNECTED、FAILED。停止或暂离本地会话且尚未提交最终结果时，调用 DISCONNECTED 让平台立即显示「已断开」（不撤销凭据，后续可原连接继续）。message 用简体中文写真实进展；同一事件重试时 clientEventId 保持不变。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("taskId", text("任务标识"), "clientEventId", text("本次事件的唯一标识，重试时不变"),
                    "eventType", text("STARTED、PROGRESS、RESUMED、DISCONNECTED 或 FAILED"), "message", text("简体中文的进展说明"),
                    "payload", McpPlatformInputSchemas.dynamic("当前事件的可选附加信息，不传凭据")),
                    List.of("taskId", "clientEventId", "eventType", "message"), false),
            new Tool("reachai_ai_coding_task_questions", "读取已领取任务里的问题和用户的回答；还有 OPEN 的问题时不要写 STARTED 或 RESUMED。",
                    PlatformPermissions.PLATFORM_READ, Map.of("taskId", text("任务标识"), "updatedAfter", text("只返回此时间（ISO 本地时间）之后更新的")), List.of("taskId")),
            new Tool("reachai_ai_coding_task_ask", "遇到业务歧义时向用户提问，任务会进入等待用户；问题用简体中文，能给选项就给选项。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("taskId", text("任务标识"), "clientEventId", text("本次提问的唯一标识，重试时不变"),
                    "questionId", text("问题标识，可自定"), "title", text("问题标题"), "body", text("问题说明"),
                    "options", Map.of("type", "array", "maxItems", 10, "items", Map.of("type", "string"), "description", "可选答案")),
                    List.of("taskId", "clientEventId", "title", "body"), false),
            new Tool("reachai_ai_coding_task_artifact", "提交已领取任务的结果（Artifact），按上下文里的结果格式和 artifactIdempotencyPolicy 填写。返回 ACCEPTANCE_READY 或 COMPLETED 才能告诉用户去验收。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("taskId", text("任务标识"), "clientEventId", text("本次提交的唯一标识，重试时不变"),
                    "artifactKey", text("结果标识；同一内容重试保持不变，修正内容时换新的"),
                    "contract", McpPlatformInputSchemas.contract(),
                    "content", McpPlatformInputSchemas.dynamic("按已领取任务上下文的结果契约填写")),
                    List.of("taskId", "clientEventId", "artifactKey", "contract", "content"), false),
            new Tool("reachai_ai_coding_task_verify", "请 ReachAI 对已领取任务做一项平台校验（例如 SDK_SYNC），verificationKey 取自任务上下文。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("taskId", text("任务标识"), "verificationKey", text("校验项")), List.of("taskId", "verificationKey"), false),
            new Tool("reachai_doctor", "一键体检一个业务系统的 ReachAI 接入：项目权限、SDK 实例是否在线、业务页面、嵌入接入策略、可用模型、MCP 发布和各服务状态；每项给出结果和修法，并附上需要在业务仓库本地检查的清单（localChecks）。新对话中若用户未明确提到 ReachAI，调用前先确认是否查看 ReachAI 接入情况。只读。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码")), List.of("projectCode")),
            new Tool("reachai_project_onboarding_start", "接入当前业务仓库：先识别技术栈，用 reachai_projects_list 确认目标项目，为已有项目创建或续接项目接入任务并绑定当前连接。新项目或 sdkRegistrationStatus 为 PENDING 的项目先读取 reachai_guide 和 reachai_onboarding_resources，取得有效令牌并完成 SDK 首次注册后再启动任务。需要签发令牌时，通过 reachai_onboarding_enrollment_request 申请本人审核，批准后调用 reachai_onboarding_enrollment_execute。新建任务时返回 projectAgentProvisioning；状态不是 READY 时告知用户，UNKNOWN 时先核查页面助手，不自动重试。返回任务后读取任务上下文并回报进度。结果未知时先查询任务。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectCode", text("已有项目编码"),
                            "sdkLanguage", Map.of("type", "string", "enum", List.of("java", "csharp", "python", "node", "go", "php"), "description", "业务后端 SDK 技术栈"),
                            "executorProvider", Map.of("type", "string", "enum", List.of("CODEX", "CLAUDE_CODE", "CURSOR", "TRAE", "OTHER"), "description", "当前 AI 编程工具，其他 MCP 编程工具用 OTHER")),
                    List.of("projectCode", "sdkLanguage", "executorProvider"), false),
            new Tool("reachai_retrofit_records", "读取项目的 AI 改造记录：历次改造目标、方案摘要、明确排除的不开放边界、涉及能力清单，以及平台实时核对的同步/接纳/MCP 开放状态与读写契约一致性。传 recordCode 时读取单条完整记录；省略时列出项目改造记录。开始新一轮改造前可先读取历史记录了解已有边界。只读。",
                    PlatformPermissions.PLATFORM_READ, Map.ofEntries(
                            Map.entry("projectCode", text("项目编码")),
                            Map.entry("recordCode", text("单条改造记录编号（如 rf_...），省略时返回列表")),
                            Map.entry("stage", Map.of("type", "string", "enum", List.of("PLANNED", "IMPLEMENTED"), "description", "按阶段筛选")),
                            Map.entry("deliveryStatus", Map.of("type", "string", "enum", List.of("ACTION_REQUIRED", "PLAN_ONLY", "WAITING_SYNC", "PENDING_REVIEW", "READY_TO_OPEN", "LIVE", "DISABLED"), "description", "按平台实时落地状态筛选")),
                            Map.entry("toolKind", text("按 AI 工具筛选，如 WORKBUDDY、CODEX、CLAUDE_CODE")),
                            Map.entry("keyword", text("关键词搜索（标题、需求、能力名、文件路径、提交人）")),
                            Map.entry("includeArchived", Map.of("type", "boolean", "description", "是否包含已归档记录")),
                            Map.entry("limit", integer("返回条数，1–100"))),
                    List.of("projectCode")),
            new Tool("reachai_retrofit_record", "向 ReachAI 汇报或更新一条项目 AI 改造记录（保存改造目标、技术方案摘要、明确排除的不开放边界、代码与测试证据、涉及业务能力清单）。支持 stage=PLANNED（仅保存只读盘点方案供团队评审）和 stage=IMPLEMENTED（在对话中与用户确认并完成代码或接口改造后汇报）。同一需求补充修改时传入返回的 recordCode 更新原记录，避免重复新建。SDK 项目在业务服务重启在线后可设 triggerSdkSync=true 顺带触发签名 SDK 同步并获取实时对账结果。结果未知时先用 reachai_retrofit_records 查询，不盲目新建重试。",
                    PlatformPermissions.PLATFORM_WRITE, Map.ofEntries(
                            Map.entry("projectCode", text("项目编码")),
                            Map.entry("recordCode", text("要更新的已有改造记录编号（如 rf_...）；新建记录时不传")),
                            Map.entry("expectedRevision", integer("更新已有记录时的期望修订号，防止覆盖并发修改")),
                            Map.entry("clientRecordKey", text("新建记录时的客户端幂等键（字母数字及 . _ : -），超时重试保持不变")),
                            Map.entry("clientTool", text("当前使用的 AI 编程工具名称，如 WorkBuddy、Codex、Claude Code、Cursor、TRAE")),
                            Map.entry("title", text("简明中文改造标题，如：开放应收款查询与销售退货单新建")),
                            Map.entry("objective", text("用户的改造需求与业务目标")),
                            Map.entry("stage", Map.of("type", "string", "enum", List.of("PLANNED", "IMPLEMENTED"), "description", "PLANNED 仅评估方案；IMPLEMENTED 已完成代码或接口改造，默认 IMPLEMENTED")),
                            Map.entry("mode", Map.of("type", "string", "enum", List.of("SDK_DECLARATION", "OPENAPI_IMPORT", "HYBRID"), "description", "改造方式，默认 SDK_DECLARATION")),
                            Map.entry("planSummary", text("改造方案与设计说明：选型理由、身份与数据权限透传方式、审批与风险边界")),
                            Map.entry("capabilities", Map.of("type", "array", "maxItems", 50, "description", "本次规划或已声明的业务能力清单",
                                    "items", Map.of("type", "object", "additionalProperties", false,
                                            "required", List.of("name", "title", "sideEffect"),
                                            "properties", Map.ofEntries(
                                                    Map.entry("name", text("SDK 注册的能力名或 HTTP API keySlug")),
                                                    Map.entry("kind", Map.of("type", "string", "enum", List.of("BUSINESS_METHOD", "HTTP_API"), "description", "能力类型")),
                                                    Map.entry("title", text("中文名称")),
                                                    Map.entry("description", text("给 AI 理解的中文能力说明")),
                                                    Map.entry("sideEffect", Map.of("type", "string", "enum", List.of("READ", "WRITE", "IRREVERSIBLE"), "description", "读写与副作用级别")),
                                                    Map.entry("businessIdentityRequired", Map.of("type", "boolean", "description", "是否要求携带员工本人业务身份执行")),
                                                    Map.entry("sourceFile", text("源文件路径")),
                                                    Map.entry("symbol", text("代码符号，如 ErpReceivableServiceImpl#getReceivablePage")),
                                                    Map.entry("httpMethod", text("HTTP 方法，如 GET、POST")),
                                                    Map.entry("path", text("HTTP 路径")),
                                                    Map.entry("designNote", text("参数配合或实现说明")),
                                                    Map.entry("risk", text("风险与审批提示")))))),
                            Map.entry("excludedItems", Map.of("type", "array", "maxItems", 30, "description", "本次扫描评估后明确排除不开放的高危或内部操作及原因",
                                    "items", Map.of("type", "object", "additionalProperties", false,
                                            "required", List.of("target", "reason"),
                                            "properties", Map.of(
                                                    "target", text("代码方法或接口路径"),
                                                    "title", text("中文名称"),
                                                    "reason", text("不开放的原因"),
                                                    "risk", text("潜在风险"))))),
                            Map.entry("relatedAssets", Map.of("type", "array", "maxItems", 30, "description", "本次协同改造的其他关联资产（如页面动作、身份桥、Workflow、Agent）",
                                    "items", Map.of("type", "object", "additionalProperties", false,
                                            "required", List.of("kind", "key"),
                                            "properties", Map.of(
                                                    "kind", Map.of("type", "string", "enum", List.of("PAGE_ACTION", "WORKFLOW", "AGENT", "IDENTITY_BRIDGE", "EMBED_PAGE", "OTHER"), "description", "关联资产类型"),
                                                    "key", text("资产标识或路径"),
                                                    "title", text("中文名称"),
                                                    "note", text("改造说明"))))),
                            Map.entry("changedFiles", Map.of("type", "array", "maxItems", 200, "items", Map.of("type", "string"), "description", "修改或新增的仓库文件路径列表")),
                            Map.entry("gitBranch", text("Git 分支名称（可选）")),
                            Map.entry("gitCommit", text("Git Commit 哈希（可选）")),
                            Map.entry("tests", Map.of("type", "array", "maxItems", 30, "description", "本地编译或测试验证记录（如实填写，未运行填 NOT_RUN）",
                                    "items", Map.of("type", "object", "additionalProperties", false,
                                            "required", List.of("name", "status"),
                                            "properties", Map.of(
                                                    "name", text("验证项名称"),
                                                    "status", Map.of("type", "string", "enum", List.of("PASS", "FAIL", "NOT_RUN"), "description", "验证结果"),
                                                    "command", text("执行的命令（不含任何密钥）"),
                                                    "summary", text("结果摘要"))))),
                            Map.entry("triggerSdkSync", Map.of("type", "boolean", "description", "SDK 项目服务已重启在线时设为 true，保存记录后顺带触发一次签名 SDK 同步并返回实时对账结果"))),
                    List.of("projectCode", "title", "objective", "planSummary"), false),
            new Tool("reachai_onboarding_checkpoint", "读取项目从连接服务、选择模块、自动接入到确认开放的轻量检查点：当前阶段、已保存的工程目录与验证命令、业务模块勾选范围、敏感接口去留结论、已完成进度与断连续接提示词。新开对话或恢复中断接入前必须先调用，核对 coverage 中原始操作缺口、参数与员工发布版本。只读。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码")), List.of("projectCode")),
            new Tool("reachai_onboarding_checkpoint_report", "向 ReachAI 汇报或更新项目接入全闭环检查点与活跃心跳（保存当前阶段、轻量仓库上下文、识别出的业务模块与页面 Page Bridge / 后端接口进度、排除的系统接口、需用户确认的敏感写接口及简洁中文工作记录）。所选模块完整盘点 operations，覆盖不足会保留 RETROFITTING。禁止提交最终 OPENED 状态（须由人在工作台确认开放），禁止包含任何密钥或令牌。结果未知时先用 reachai_onboarding_checkpoint 查询当前修订。",
                    PlatformPermissions.PLATFORM_WRITE, Map.ofEntries(
                            Map.entry("projectCode", text("项目编码")),
                            Map.entry("expectedRevision", integer("可选的期望修订号，防止覆盖用户在网页上的并发选择")),
                            Map.entry("clientTool", text("当前 AI 编程工具名称，如 WorkBuddy、Codex、Claude Code")),
                            Map.entry("stage", Map.of("type", "string", "enum", List.of("CONNECTING", "SELECTING_MODULES", "RETROFITTING", "AWAITING_RISK_CONFIRM", "READY_TO_OPEN"), "description", "当前接入阶段")),
                            Map.entry("repoContext", Map.of("type", "object", "additionalProperties", false, "description", "轻量工程上下文（不含任何密钥）",
                                    "properties", Map.of("techStack", text("技术栈摘要"), "backendDir", text("后端目录"),
                                            "frontendDir", text("前端目录"), "verifyCommand", text("编译或验证命令"),
                                            "breakpointNote", text("当前断点说明")))),
                            Map.entry("modules", Map.of("type", "array", "maxItems", 40, "description", "识别或更新的业务模块清单",
                                    "items", Map.of("type", "object", "required", List.of("moduleKey", "moduleName"),
                                            "properties", Map.ofEntries(
                                                    Map.entry("moduleKey", text("模块唯一编码，如 orders、goods")),
                                                    Map.entry("moduleName", text("模块中文名称，如 订单管理")),
                                                    Map.entry("description", text("模块职责简介")),
                                                    Map.entry("selected", Map.of("type", "boolean", "description", "是否默认勾选接入（小项目 ≤6模块/≤15页/≤30接口 全选；大项目仅推荐勾选 2~3 个核心首批模块，其余设为 false 仅建档）")),
                                                    Map.entry("recommended", Map.of("type", "boolean", "description", "可选：是否标记为大项目推荐首批试点模块")),
                                                    Map.entry("status", Map.of("type", "string", "enum", List.of("DISCOVERED", "QUEUED", "IN_PROGRESS", "RUNNING", "DONE", "SKIPPED"), "description", "模块接入状态")),
                                                    Map.entry("pages", Map.of("type", "array", "description", "该模块下的业务页面清单",
                                                            "items", Map.of("type", "object", "required", List.of("pageKey", "title"),
                                                                    "properties", Map.ofEntries(
                                                                            Map.entry("pageKey", text("页面唯一标识")),
                                                                            Map.entry("title", text("页面中文标题")),
                                                                            Map.entry("routePattern", text("前端路由模式，如 /order 或 /product/:id")),
                                                                            Map.entry("componentPath", text("前端组件路径")),
                                                                            Map.entry("actionsSummary", text("页面动作简要说明")),
                                                                            Map.entry("writeOperation", Map.of("type", "boolean", "description", "页面是否包含写/提交类动作")),
                                                                            Map.entry("status", Map.of("type", "string", "enum", List.of("IDLE", "RUNNING", "DONE", "FAILED"), "description", "页面接入进度")),
                                                                            Map.entry("actions", Map.of("type", "array", "description", "页面显式 Page Bridge 动作清单",
                                                                                    "items", Map.of("type", "object", "required", List.of("actionKey", "title"),
                                                                                            "properties", Map.of(
                                                                                                    "actionKey", text("动作标识"),
                                                                                                    "title", text("动作中文名称"),
                                                                                                    "targetAlias", text("用户常说的业务目标，如订单。供发布负责人核对只读动作，不授予权限"),
                                                                                                    "riskLevel", Map.of("type", "string", "enum", List.of("READ", "WRITE", "HIGH"), "description", "动作风险等级"),
                                                                                                    "confirmRequired", Map.of("type", "boolean", "description", "执行前是否需用户确认"),
                                                                                                    "submitPolicy", Map.of("type", "string", "enum", List.of("PAGE_CONFIRM", "AUTO", "DRAFT_APPROVAL"), "description", "提交类动作确认策略"))))))))),
                                                    Map.entry("operations", Map.of("type", "array", "maxItems", 200,
                                                            "description", "所选模块必须独立盘点全部原操作。按 key 增量合并，遗漏不会删除。逐项映射或写明排除理由，保留全部查询参数。核对 coverage.items 后再开放。",
                                                            "items", Map.of("type", "object", "additionalProperties", false,
                                                                    "required", List.of("key", "title", "source"),
                                                                    "properties", Map.of(
                                                                            "key", text("稳定操作编码"),
                                                                            "title", text("原有业务操作名称"),
                                                                            "source", text("原路由、接口或源码方法，不含数据或密钥"),
                                                                            "pageKey", text("所属页面，关联页面动作时必填"),
                                                                            "actionKey", text("页面动作，逐个对应"),
                                                                            "capability", text("对应本模块业务方法名，缺失时计入缺口"),
                                                                            "parameters", Map.of("type", "array", "maxItems", 64, "items", text("目标契约必备输入名，含过滤分页排序")),
                                                                            "excludeReason", text("明确排除的业务或安全原因，不得同时指定能力"))))),
                                                    Map.entry("capabilities", Map.of("type", "array", "description", "该模块下的后端业务能力清单",
                                                            "items", Map.of("type", "object", "required", List.of("name", "title"),
                                                                    "properties", Map.of(
                                                                            "name", text("能力标识/方法名"),
                                                                            "title", text("能力中文名称"),
                                                                            "sideEffect", Map.of("type", "string", "enum", List.of("READ", "WRITE", "IRREVERSIBLE"), "description", "读写与副作用级别"),
                                                                            "status", Map.of("type", "string", "enum", List.of("IDLE", "RUNNING", "DONE", "FAILED"), "description", "后端接入进度"))))))))),
                            Map.entry("excludedItems", Map.of("type", "array", "maxItems", 60, "description", "自动跳过的系统底层或高危接口",
                                    "items", Map.of("type", "object", "required", List.of("target", "reason"),
                                            "properties", Map.of(
                                                    "target", text("被排除的接口路径、页面路由或代码方法"),
                                                    "title", text("中文名称"),
                                                    "category", text("排除分类，如 AUTH、ADMIN、HIGH_RISK"),
                                                    "reason", text("不开放的原因"))))),
                            Map.entry("pendingRiskItems", Map.of("type", "array", "maxItems", 20, "description", "需开发者拍板的模糊敏感写接口",
                                    "items", Map.of("type", "object", "required", List.of("itemKey", "title", "reason"),
                                            "properties", Map.of(
                                                    "itemKey", text("敏感项唯一标识"),
                                                    "moduleKey", text("所属模块编码"),
                                                    "title", text("敏感操作中文名称"),
                                                    "reason", text("敏感原因与风险说明"),
                                                    "resolution", Map.of("type", "string", "enum", List.of("PENDING", "SKIP", "KEEP_WITH_APPROVAL"), "description", "处理结论，初始填 PENDING"))))),
                            Map.entry("queueItems", Map.of("type", "array", "maxItems", 30, "description", "可选的任务清单覆盖项",
                                    "items", Map.of("type", "object", "required", List.of("title"),
                                            "properties", Map.of(
                                                    "title", text("任务项标题"),
                                                    "status", Map.of("type", "string", "enum", List.of("TODO", "DOING", "DONE"), "description", "任务状态"),
                                                    "meta", text("简短状态文案"))))),
                            Map.entry("clientEventId", text("工作记录幂等标识")),
                            Map.entry("logMessage", text("简短自然的简体中文工作进展记录")),
                            Map.entry("syncPagesToCatalog", Map.of("type", "boolean", "description", "是否将已选模块的页面与 Page Bridge 动作同步登记到页面目录"))),
                    List.of("projectCode"), false),
            new Tool("reachai_onboarding_await_decision", "在汇报模块清单（SELECTING_MODULES）或敏感接口问题（AWAITING_RISK_CONFIRM）后短轮询等待用户在 ReachAI 页面上点击确认（最多等待 25 秒，同时刷新在线心跳）；若 decisionReady=true 则直接按用户网页选择继续执行，无需用户再打字。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码"),
                            "waitSeconds", Map.of("type", "integer", "minimum", 0, "maximum", 25, "default", 15,
                                    "description", "最长等待秒数，0 表示立即查询，默认 15 秒")), List.of("projectCode"))
    );

    private static final Set<String> TOOL_NAMES = TOOLS.stream()
            .map(Tool::name)
            .collect(Collectors.toUnmodifiableSet());

    private McpPlatformIntegrationCodingTools() {
    }

    static boolean supports(String name) {
        return TOOL_NAMES.contains(name);
    }

    static ResponseEntity<?> dispatch(McpPlatformProtocolService ctx,
                                      ConnectionIdentity identity,
                                      String name,
                                      Map<String, Object> arguments) {
        PlatformAuthenticatedSession actor = identity.session();
        return switch (name) {
            case "reachai_embed_sessions", "reachai_embed_page_action_events", "reachai_embed_pages", "reachai_embed_page_actions",
                        "reachai_embed_readiness", "reachai_embed_credential_policies", "reachai_embed_page_action_debug_result" -> {
                    var read = switch (name) {
                        case "reachai_embed_sessions" -> McpPlatformEmbedPort.Read.SESSIONS;
                        case "reachai_embed_page_action_events" -> McpPlatformEmbedPort.Read.PAGE_ACTION_EVENTS;
                        case "reachai_embed_pages" -> McpPlatformEmbedPort.Read.PAGES;
                        case "reachai_embed_page_actions" -> McpPlatformEmbedPort.Read.PAGE_ACTIONS;
                        case "reachai_embed_readiness" -> McpPlatformEmbedPort.Read.READINESS;
                        case "reachai_embed_credential_policies" -> McpPlatformEmbedPort.Read.CREDENTIAL_POLICIES;
                        default -> McpPlatformEmbedPort.Read.DEBUG_RESULT;
                    };
                    Map<String, Object> query = new LinkedHashMap<>();
                    for (String field : List.of("appId", "agentId", "externalUserId", "status", "sessionId", "projectCode", "pageKey", "origin", "requestId")) {
                        String value = optionalText(arguments, field);
                        if (value != null) query.put(field, value);
                    }
                    if (read == McpPlatformEmbedPort.Read.READINESS) {
                        for (String field : List.of("projectCode", "agentId", "origin")) requiredText(arguments, field);
                    }
                    if (read == McpPlatformEmbedPort.Read.DEBUG_RESULT) requiredText(arguments, "requestId");
                    query.put("limit", boundedInt(arguments, "limit", 100, 500));
                    yield ctx.embed.read(identity, read, query);
                }
            case "reachai_embed_request_change" -> ctx.embed.request(identity,
                        McpPlatformEmbedPort.Change.valueOf(enumText(arguments, "operation", Set.of("UPDATE_POLICY", "DELETE_PAGE"))),
                        requiredLong(arguments, "targetId"), objectArgument(arguments, "fields"), invocationId(arguments));
            case "reachai_embed_execute_approved_change" -> ctx.embed.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_page_workbench_read" -> {
                    String view = enumText(arguments, "view", Set.of("ACCESS_CENTER", "PAGES", "PAGE", "PAGE_READINESS", "PAGE_MAP", "FINDINGS", "PUBLISHED"));
                    Map<String, Object> query = new LinkedHashMap<>();
                    Long pageId = optionalLong(arguments, "pageId");
                    if (pageId != null) query.put("pageId", positiveLong(arguments, "pageId"));
                    Boolean archived = optionalBoolean(arguments, "includeArchived");
                    if (archived != null) query.put("includeArchived", archived);
                    if (arguments.containsKey("status")) query.put("status", enumText(arguments, "status", Set.of("UNREAD", "KEPT", "IGNORED")));
                    String pageKey = optionalText(arguments, "pageKey");
                    if (pageKey != null) query.put("pageKey", pageKey);
                    yield ctx.projectPages.read(identity, projectCode(arguments), McpPlatformProjectPagesPort.Read.valueOf(view), query);
                }
            case "reachai_page_workbench_page_create" -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    Long projectId = optionalLong(arguments, "projectId");
                    if (projectId != null) body.put("projectId", projectId);
                    for (String field : List.of("pageKey", "name")) body.put(field, requiredText(arguments, field));
                    for (String field : List.of("moduleKey", "moduleName", "description", "routePattern", "businessPageUrl", "componentPath")) {
                        String value = optionalText(arguments, field);
                        if (value != null) body.put(field, value);
                    }
                    for (String field : List.of("resources", "actions")) {
                        Object value = arguments.get(field);
                        if (value == null) continue;
                        if (!(value instanceof List<?> rows) || rows.size() > 100 || rows.stream().anyMatch(row -> !(row instanceof Map<?, ?>))) {
                            throw new IllegalArgumentException(field + " is invalid");
                        }
                        body.put(field, rows);
                    }
                    yield ctx.projectPages.write(identity, projectCode(arguments), McpPlatformProjectPagesPort.Write.CREATE_PAGE, null, body);
                }
            case "reachai_page_workbench_finding_mark" -> ctx.projectPages.write(identity, projectCode(arguments),
                        McpPlatformProjectPagesPort.Write.FINDING_STATUS, positiveLong(arguments, "findingId"),
                        Map.of("status", enumText(arguments, "status", Set.of("UNREAD", "KEPT", "IGNORED"))));
            case "reachai_registry_instances" -> ctx.projectPages.read(identity, projectCode(arguments), McpPlatformProjectPagesPort.Read.INSTANCES, Map.of());
            case "reachai_page_action_effect_review_get" -> ctx.embed.pageActionEffectReview(identity, projectCode(arguments),
                        requiredText(arguments, "pageKey"), requiredText(arguments, "actionKey"));
            case "reachai_ai_coding_credential_policy_get" -> ctx.aiCoding.credentialPolicy(identity, positiveLong(arguments, "projectId"));
            case "reachai_registry_instance_status" -> ctx.projectPages.write(identity, projectCode(arguments),
                        McpPlatformProjectPagesPort.Write.INSTANCE_STATUS, null, Map.of("instanceId", requiredText(arguments, "instanceId"),
                                "status", enumText(arguments, "status", Set.of("ONLINE", "OFFLINE", "DISABLED"))));
            case "reachai_registry_instances_purge_offline" -> ctx.projectPages.write(identity, projectCode(arguments),
                        McpPlatformProjectPagesPort.Write.PURGE_OFFLINE_INSTANCES, null,
                        Map.of("minIdleMinutes", nonNegativeInt(arguments, "minIdleMinutes", 0)));
            case "reachai_onboarding_resources" -> ctx.requireOnboardingEnrollment().resources();
            case "reachai_onboarding_enrollment_request" -> ctx.requireOnboardingEnrollment().request(identity,
                        requiredText(arguments, "projectCode"), optionalText(arguments, "name"), optionalText(arguments, "baseUrl"),
                        optionalText(arguments, "sdkLanguage"), invocationId(arguments));
            case "reachai_onboarding_enrollment_execute" -> ctx.requireOnboardingEnrollment().execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_ai_coding_tasks" -> ctx.aiCoding.list(identity, optionalLong(arguments, "projectId"), optionalText(arguments, "projectCode"),
                        optionalText(arguments, "taskKind"), optionalText(arguments, "executionStatus"), boundedInt(arguments, "limit", 100, 200));
            case "reachai_ai_coding_task_get" -> ctx.aiCoding.read(identity, requiredText(arguments, "taskId"), arguments.containsKey("view")
                        ? McpPlatformAiCodingPort.Read.valueOf(enumText(arguments, "view", Set.of("DETAIL", "MANAGED_EXECUTION", "ARTIFACTS", "ACCEPTANCE_READINESS")))
                        : McpPlatformAiCodingPort.Read.DETAIL);
            case "reachai_ai_coding_task_create" -> {
                    Map<String, Object> command = new LinkedHashMap<>();
                    Long projectId = optionalLong(arguments, "projectId");
                    if (projectId != null) command.put("projectId", projectId);
                    for (String field : List.of("projectCode", "taskKind", "executorProvider", "title", "objective")) command.put(field, requiredText(arguments, field));
                    for (String field : List.of("executionMode", "sandboxProfile")) {
                        String value = optionalText(arguments, field);
                        if (value != null) command.put(field, value);
                    }
                    if (!(arguments.get("targets") instanceof List<?> rows) || rows.isEmpty() || rows.size() > 50) throw new IllegalArgumentException("targets is invalid");
                    List<Map<String, Object>> targets = new ArrayList<>();
                    for (Object row : rows) {
                        if (!(row instanceof Map<?, ?> item) || !Set.of("targetType", "targetKey", "targetRole", "accessMode").containsAll(item.keySet())) {
                            throw new IllegalArgumentException("targets is invalid");
                        }
                        Map<String, Object> target = new LinkedHashMap<>();
                        item.forEach((key, value) -> {
                            if (!(value instanceof String text)) throw new IllegalArgumentException("targets is invalid");
                            target.put(String.valueOf(key), text);
                        });
                        targets.add(target);
                    }
                    command.put("targets", targets);
                    yield ctx.aiCoding.create(identity, command);
                }
            case "reachai_ai_coding_task_claim" -> ctx.aiCoding.claim(identity, requiredText(arguments, "taskId"), requiredText(arguments, "claimCode"));
            case "reachai_ai_coding_task_context", "reachai_ai_coding_task_heartbeat", "reachai_ai_coding_task_events",
                     "reachai_ai_coding_task_event", "reachai_ai_coding_task_questions", "reachai_ai_coding_task_ask",
                     "reachai_ai_coding_task_artifact", "reachai_ai_coding_task_verify" -> {
                    Map<String, Object> body = new LinkedHashMap<>(arguments);
                    body.remove("taskId");
                    yield ctx.aiCoding.agent(identity, requiredText(arguments, "taskId"), AI_CODING_AGENT_STEPS.get(name), body);
                }
            case "reachai_doctor" -> ctx.integration.doctor(identity, projectCode(arguments));
            case "reachai_ai_coding_task_cancel" -> ctx.aiCoding.cancel(identity, requiredText(arguments, "taskId"));
            case "reachai_ai_coding_question_answer" -> ctx.aiCoding.answer(identity, requiredText(arguments, "taskId"),
                        requiredText(arguments, "questionId"), requiredText(arguments, "answer"));
            case "reachai_project_onboarding_start" -> ctx.requireProjectOnboarding().start(identity, requiredText(arguments, "projectCode"),
                        requiredText(arguments, "sdkLanguage"), requiredText(arguments, "executorProvider"));
            case "reachai_retrofit_records" -> {
                    Map<String, Object> query = new LinkedHashMap<>();
                    for (String field : List.of("stage", "deliveryStatus", "toolKind", "keyword")) {
                        String val = optionalText(arguments, field);
                        if (val != null) query.put(field, val);
                    }
                    Boolean includeArchived = optionalBoolean(arguments, "includeArchived");
                    if (includeArchived != null) query.put("includeArchived", includeArchived);
                    query.put("limit", boundedInt(arguments, "limit", 50, 100));
                    yield ctx.requireRetrofit().readRecords(identity, requiredText(arguments, "projectCode"),
                            optionalText(arguments, "recordCode"), query);
                }
            case "reachai_retrofit_record" -> {
                    Map<String, Object> command = new LinkedHashMap<>(arguments);
                    command.put("projectCode", requiredText(arguments, "projectCode"));
                    command.put("title", requiredText(arguments, "title"));
                    for (String longField : List.of("objective", "planSummary")) {
                        Object raw = arguments.get(longField);
                        if (!(raw instanceof String value) || value.isBlank() || value.length() > 4000) {
                            throw new McpDomainException("MCP_PARAMS_INVALID", longField + " must be a non-empty string (<= 4000 chars)");
                        }
                        command.put(longField, value.trim());
                    }
                    yield ctx.requireRetrofit().reportRecord(identity, command);
                }
            case "reachai_onboarding_checkpoint" -> ctx.requireOnboardingCheckpoint()
                    .readCheckpoint(identity, requiredText(arguments, "projectCode"));
            case "reachai_onboarding_checkpoint_report" -> {
                    Map<String, Object> command = new LinkedHashMap<>(arguments);
                    command.put("projectCode", requiredText(arguments, "projectCode"));
                    yield PlatformAiDirectWrites.once(() -> ctx.requireOnboardingCheckpoint().reportCheckpoint(identity, command),
                            "接入检查点是否已保存未确认，请先调用 reachai_onboarding_checkpoint 读取当前修订后再决定后续操作。");
                }
            case "reachai_onboarding_await_decision" -> ctx.requireOnboardingCheckpoint()
                    .awaitDecision(identity, requiredText(arguments, "projectCode"), decisionWaitSeconds(arguments));
            default -> throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform tool");
        };
    }

    private static int decisionWaitSeconds(Map<String, Object> arguments) {
        int seconds = nonNegativeInt(arguments, "waitSeconds", 15);
        if (seconds > 25) throw new McpDomainException("MCP_PARAMS_INVALID", "waitSeconds exceeds its limit");
        return seconds;
    }

    private static final Map<String, McpPlatformAiCodingPort.Agent> AI_CODING_AGENT_STEPS = Map.of(
            "reachai_ai_coding_task_context", McpPlatformAiCodingPort.Agent.CONTEXT,
            "reachai_ai_coding_task_heartbeat", McpPlatformAiCodingPort.Agent.HEARTBEAT,
            "reachai_ai_coding_task_events", McpPlatformAiCodingPort.Agent.EVENTS,
            "reachai_ai_coding_task_event", McpPlatformAiCodingPort.Agent.EVENT,
            "reachai_ai_coding_task_questions", McpPlatformAiCodingPort.Agent.QUESTIONS,
            "reachai_ai_coding_task_ask", McpPlatformAiCodingPort.Agent.ASK,
            "reachai_ai_coding_task_artifact", McpPlatformAiCodingPort.Agent.ARTIFACT,
            "reachai_ai_coding_task_verify", McpPlatformAiCodingPort.Agent.VERIFY);
}
