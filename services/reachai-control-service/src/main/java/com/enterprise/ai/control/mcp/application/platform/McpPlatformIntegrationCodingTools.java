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
            new Tool("reachai_embed_request_change", "申请本人审核一次嵌入修改：修改接入策略（允许的来源域名、Agent、令牌时长、状态，未传的沿用当前值），或删除一个登记的页面（保留历史会话与动作审计记录）。",
                    PlatformPermissions.EMBED_MANAGE, Map.of("operation", Map.of("type", "string", "enum", List.of("UPDATE_POLICY", "DELETE_PAGE"), "description", "操作"),
                    "targetId", integer("接入策略编号或页面编号"),
                    "fields", Map.of("type", "object", "additionalProperties", false, "description", "UPDATE_POLICY 时要改的字段；DELETE_PAGE 不传",
                            "properties", Map.of("allowedOrigins", Map.of("type", "array", "items", Map.of("type", "string"), "maxItems", 50),
                                    "allowedAgentIds", Map.of("type", "array", "items", Map.of("type", "string"), "maxItems", 50),
                                    "tokenTtlSeconds", integer("嵌入令牌有效秒数"), "status", text("状态"))),
                    "invocationId", text("本次申请的小写 UUID")), List.of("operation", "targetId", "invocationId"), false),
            new Tool("reachai_embed_execute_approved_change", "执行本人已批准的一次嵌入修改；策略或页面已变化时拒绝。结果未知时查询原审批并重新读取，不新建申请重试。",
                    PlatformPermissions.EMBED_MANAGE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_page_workbench_read", "读取业务资源管理中的页面与动作。支持接入总览、页面列表或单个页面、页面接入就绪度、页面地图、页面分析发现、已交付的页面 Workflow 及页面动作的流程节点引用。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码"),
                    "view", Map.of("type", "string", "enum", List.of("ACCESS_CENTER", "PAGES", "PAGE", "PAGE_READINESS", "PAGE_MAP", "FINDINGS", "PUBLISHED", "ACTION_REFERENCES"), "description", "要看什么"),
                    "pageId", integer("PAGE、PAGE_READINESS 必填，FINDINGS 可选"), "includeArchived", Map.of("type", "boolean", "description", "PAGES 时包含已归档"),
                    "status", text("FINDINGS 时的状态 UNREAD/KEPT/IGNORED"), "pageKey", text("PUBLISHED 可选，ACTION_REFERENCES 必填的页面标识"),
                    "actionKey", text("ACTION_REFERENCES 必填的动作标识")), List.of("projectCode", "view")),
            new Tool("reachai_page_workbench_page_create", "在业务资源管理手动新增页面、编辑手动页或补充手动动作。只登记声明，不能代替 SDK 注册、审核或验证。结果未知时先回读页面，不要重试。",
                    PlatformPermissions.PLATFORM_WRITE, Map.ofEntries(Map.entry("projectCode", text("项目编码")), Map.entry("projectId", integer("项目编号")),
                    Map.entry("pageKey", text("页面标识，新增时不得与已有页面重复")),
                    Map.entry("expectedPageId", integer("编辑或补动作时必传当前页面 id，新增时省略")),
                    Map.entry("primaryModuleKey", text("仅新增时可传当前项目的正式模块标识。已有页面改归属用 reachai_project_business_resources_assign")),
                    Map.entry("moduleKey", text("来源模块线索，不改变正式归属")), Map.entry("moduleName", text("来源模块名称")),
                    Map.entry("name", text("页面名称")), Map.entry("description", text("说明")), Map.entry("routePattern", text("前端路由")),
                    Map.entry("businessPageUrl", text("业务系统页面地址")), Map.entry("componentPath", text("前端组件路径")),
                    Map.entry("resources", Map.of("type", "array", "maxItems", 100, "items", Map.of("type", "object"), "description", "页面用到的接口等资源：resourceType、resourceKey、displayName、location、httpMethod、accessMode、metadata")),
                    Map.entry("actions", Map.of("type", "array", "maxItems", 100, "items", Map.of("type", "object"), "description", "仅增补或更新手动动作，未列出动作保留。不能占用其他来源的键。每项含 actionKey、title、description、actionType、riskLevel、confirmRequired、permissionKey、inputSchema、outputSchema、sampleArgs、allowedAgentIds、implementationRef、metadata"))),
                    List.of("projectCode", "projectId", "pageKey", "name"), false),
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
            new Tool("reachai_page_action_effect_review_get", "读取页面动作的效果契约与审核记录。无有效审核时 decision 定位到当前页面与动作。批准和撤销由发布负责人在业务资源管理中确认。",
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
            new Tool("reachai_ai_coding_task_create", "在 AI 编码控制台新建一个任务，创建人记为当前账号。外部工具凭一次性领取码领取，托管执行须由人在控制台启动。结果未知时先列出任务，不要直接重试。",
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
                    "questionId", text("问题标识，省略时按任务与 clientEventId 生成，重试保持一致"), "title", text("问题标题"), "body", text("问题说明"),
                    "options", Map.of("type", "array", "maxItems", 10, "items", Map.of("type", "string"), "description", "可选答案")),
                    List.of("taskId", "clientEventId", "title", "body"), false),
            new Tool("reachai_ai_coding_task_artifact", "提交已领取任务的结果（Artifact），按上下文里的结果格式和 artifactIdempotencyPolicy 填写。返回 ACCEPTANCE_READY 或 COMPLETED 才能告诉用户去验收。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("taskId", text("任务标识"), "clientEventId", text("本次提交的唯一标识，重试时不变"),
                    "artifactKey", text("结果标识；同一内容重试保持不变，修正内容时换新的"),
                    "contract", McpPlatformInputSchemas.contract(),
                    "content", McpPlatformInputSchemas.dynamic("按已领取任务上下文的结果契约填写")),
                    List.of("taskId", "clientEventId", "artifactKey", "contract", "content"), false),
            new Tool("reachai_ai_coding_task_verify", "请 ReachAI 对已领取任务做一项平台校验，verificationKey 取自任务上下文。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("taskId", text("任务标识"), "verificationKey", text("校验项")), List.of("taskId", "verificationKey"), false),
            new Tool("reachai_doctor", "一键体检一个业务系统的 ReachAI 接入：项目权限、SDK 实例是否在线、业务页面、嵌入接入策略、可用模型、MCP 发布和各服务状态；每项给出结果和修法，并附上需要在业务仓库本地检查的清单（localChecks）。新对话中若用户未明确提到 ReachAI，调用前先确认是否查看 ReachAI 接入情况。只读。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码")), List.of("projectCode")),
            new Tool("reachai_project_onboarding_start", "接入当前业务仓库：先识别技术栈，用 reachai_projects_list 确认目标项目，为已有项目创建或续接项目接入任务并绑定当前连接。新项目或 sdkRegistrationStatus 为 PENDING 的项目先读取 reachai_guide 和 reachai_onboarding_resources，取得有效令牌并完成 SDK 首次注册后再启动任务。需要签发令牌时，通过 reachai_onboarding_enrollment_request 申请本人审核，批准后调用 reachai_onboarding_enrollment_execute。基础任务不含业务资源接入。仅明确选择对话框时传 embedChat=true 并配置页面助手，项目助手配置结果 UNKNOWN 时先核查，不自动重试。返回任务后读取任务上下文并回报进度。结果未知时先查询任务。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectCode", text("已有项目编码"),
                            "embedChat", Map.of("type", "boolean", "description", "是否嵌入对话框并验证授权对话。默认关闭，续接时沿用原范围"),
                            "sdkLanguage", Map.of("type", "string", "enum", List.of("java", "csharp", "python", "node", "go", "php"), "description", "业务后端 SDK 技术栈"),
                            "executorProvider", Map.of("type", "string", "enum", McpPlatformProjectOnboardingPort.EXECUTOR_PROVIDERS, "description", "当前 AI 编程工具，其他 MCP 编程工具用 OTHER")),
                    List.of("projectCode", "sdkLanguage", "executorProvider"), false),
            new Tool("reachai_project_business_resources_get", "分页读取正式业务模块、资源归属与开放三态（PENDING 待处理 / CLOSED 未开放 / OPEN 已开放 / RESTRICTED 不可开放），含稳定标识、版本及跨模块引用。先读后写，按需获取 business-resources 指南。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码"), "moduleKey", text("省略查全部，~unassigned 查无主归属资源，正式模块键匹配主归属或跨模块引用"),
                    "subjectType", resourceType(),
                    "stage", Map.of("type", "string", "enum", List.of("PENDING", "CLOSED", "OPEN", "RESTRICTED"), "description", "按资源开放阶段筛选"),
                    "keyword", text("名称或完整标识关键词"),
                    "page", integer("页码，从 1 开始"), "pageSize", integer("每页 1–100 项，默认 20")), List.of("projectCode")),
            new Tool("reachai_project_business_module_create", "在项目创建正式业务模块，立即生效。先检查已有模块，避免重复创建。不会授予权限。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectCode", text("项目编码"), "name", text("新模块名称"),
                    "description", text("模块说明")), List.of("projectCode", "name"), false),
            new Tool("reachai_project_business_module_update", "按版本修改有效业务模块名称和说明，立即生效。保留稳定标识，不支持归档。只改名称时原样传回说明。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectCode", text("项目编码"), "moduleKey", text("正式模块标识"),
                    "expectedRevision", integer("模块当前 revision"), "name", text("模块名称"), "description", text("完整说明，可为空字符串")),
                    List.of("projectCode", "moduleKey", "expectedRevision", "name", "description"), false),
            new Tool("reachai_project_business_resources_assign", "按版本替换资源主归属和跨模块引用，立即生效。页面和能力分批提交。引用不授权，不更改发布版本。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectCode", text("项目编码"), "items", resourceAssignments()),
                    List.of("projectCode", "items"), false),
            new Tool("reachai_project_semantics_get", "读取项目业务板块、词典、业务对象、展示项、分歧与能力语义卡。分析前和断点续传时先核对修订号、已有标识、输入输出关联与人工锁。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码"), "module", text("板块 key 或名称"),
                    "displayInventory", Map.of("type", "boolean", "description", "true 单独分页读取全项目展示项和覆盖度，只配合 page 与 pageSize 使用"),
                    "qualifiedName", text("能力完整标识"), "keyword", text("卡片关键词"),
                    "page", integer("页码，从 1 开始"), "pageSize", integer("每页 1–150 张，默认 20")), List.of("projectCode")),
            new Tool("reachai_project_semantics_upsert", "按项目增量上报业务语义。先以 preview=true 和 expectedRevision 预览，关闭预览后写入立即生效。按 key、id 或 qualifiedName 合并，每批最多 150 张卡和 150 个展示项。禁止密钥，跳过人工锁与已裁决分歧。收到 metricObjectChecks 时按字段回读，核对已补齐的对象和待核实的统计范围。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectCode", text("项目编码"),
                    "preview", Map.of("type", "boolean", "description", "true 仅核对差异，不保存或授予权限"),
                    "expectedRevision", Map.of("type", "integer", "minimum", 0, "description", "最近读取的项目语义 revision，删除展示项必填"),
                    "displayItems", semanticDisplayItems(),
                    "domains", Map.of("type", "array", "maxItems", 300, "items", Map.of("type", "object",
                            "required", List.of("key", "name", "status"), "properties", Map.of(
                                    "key", text("语义板块稳定标识"), "name", text("板块名"),
                                    "status", Map.of("type", "string", "enum", List.of("CONNECTED", "UNCONNECTED")),
                                    "summary", text("数据范围和缺口"),
                                    "pageKeys", semanticReferences(64, "已登记页面的 pageKey，取自业务资源 PAGE 的 qualifiedName"),
                                    "pageRoutes", semanticReferences(64, "未登记位置的路由")))),
                    "glossary", semanticGlossary(),
                    "objects", semanticObjects(),
                    "cards", semanticCards(),
                    "disputes", Map.of("type", "array", "description", "id、module、title、question、options（key、label、effect）、recommendedOption、evidence。只上报 OPEN",
                            "items", Map.of("type", "object", "properties", Map.of("qualifiedNames",
                                    Map.of("type", "array", "minItems", 1, "maxItems", 150, "uniqueItems", true,
                                            "items", text("受影响能力完整标识，裁决前禁用该能力的对象和指标字段绑定")))))),
                    List.of("projectCode"), false),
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
            new Tool("reachai_onboarding_checkpoint", "开始或恢复业务资源批次时先读检查点，核对阶段、已选模块、敏感接口决定、coverage 原始操作缺口、参数与员工发布版本。待处理时按 decision.reviewPath 展示本批工作台，按 decision.resume 短等。仅已明确选择的模块可填 decision.submit.requiredInput 后提交。只读。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码")), List.of("projectCode")),
            new Tool("reachai_onboarding_modules_select", "按用户已明确的接入范围选择模块并开始改造。先读 reachai_onboarding_checkpoint，SELECTING_MODULES 时提交完整选择，OPENED 时选择新增模块并保留已开放模块。立即生效，结果核对 selectionConfirmed、selectionSource 和 modules[].selected。范围变化或写入结果未知时先回读，不替代敏感操作审核或最终开放。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectCode", text("项目编码"),
                    "selectedModuleKeys", Map.of("type", "array", "minItems", 1, "maxItems", 40, "uniqueItems", true,
                            "items", Map.of("type", "string", "minLength", 1, "maxLength", 96),
                            "description", "检查点 modules[].moduleKey 列表，全选时逐一列出，不能传名称、通配符或推荐值代替决定"),
                    "expectedRevision", Map.of("type", "integer", "minimum", 1, "maximum", Integer.MAX_VALUE, "description", "本次选择依据的检查点 revision")),
                    List.of("projectCode", "selectedModuleKeys", "expectedRevision"), false),
            new Tool("reachai_onboarding_checkpoint_report", "向 ReachAI 汇报或更新业务资源接入批次检查点与活跃心跳（保存当前阶段、轻量仓库上下文、识别出的业务模块与页面 Page Bridge / 后端接口进度、排除的系统接口、需用户确认的敏感写接口及简洁中文工作记录）。所选模块完整盘点 operations，覆盖不足会保留 RETROFITTING。禁止提交最终 OPENED 状态（须由人在工作台确认开放），禁止包含任何密钥或令牌。结果未知时先用 reachai_onboarding_checkpoint 查询当前修订。",
                    PlatformPermissions.PLATFORM_WRITE, Map.ofEntries(
                            Map.entry("projectCode", text("项目编码")),
                            Map.entry("expectedRevision", integer("本次汇报依据的检查点 revision，避免覆盖另一入口的新进展")),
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
                                                    Map.entry("selected", Map.of("type", "boolean", "description", "扫描预选值。用户在对话中明确选择后用 reachai_onboarding_modules_select 提交，进度上报不会改变已确认范围")),
                                                    Map.entry("recommended", Map.of("type", "boolean", "description", "可选：是否标记为大项目推荐首批试点模块")),
                                                    Map.entry("status", Map.of("type", "string", "enum", List.of("DISCOVERED", "QUEUED", "IN_PROGRESS", "DONE", "SKIPPED"), "description", "模块接入状态")),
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
                                                    Map.entry("operations", Map.of("type", "array", "maxItems", McpPlatformOnboardingCheckpointPort.MAX_OPERATIONS_PER_MODULE,
                                                            "description", "所选模块必须独立盘点全部原操作。按 key 增量合并，遗漏不会删除。全项目合并后最多 "
                                                                    + McpPlatformOnboardingCheckpointPort.MAX_OPERATIONS_PER_PROJECT
                                                                    + " 项。逐项映射或写明排除理由，保留全部查询参数。核对 coverage.items 后再开放。",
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
                                    "items", Map.of("type", "object", "additionalProperties", false, "required", List.of("itemKey", "title", "reason"),
                                            "properties", Map.of(
                                                    "itemKey", text("敏感项唯一标识"),
                                                    "moduleKey", text("所属模块编码"),
                                                    "title", text("敏感操作中文名称"),
                                                    "reason", text("敏感原因与风险说明"),
                                                    "resolution", Map.of("type", "string", "enum", List.of("PENDING"), "description", "只可省略或填 PENDING，已有决定由平台保留，须由人处理敏感项"))))),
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
            new Tool("reachai_onboarding_await_decision", "只读短等模块选择、敏感接口审核或最终开放，修订变化或等待结束时返回当前检查点。decisionReady=true 后按实际阶段继续，只有 OPENED 表示已开放。仍有 decision 时按返回的 reviewPath 和 resume 处理，不代替本人审核，不要求用户转述结果。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码"),
                            "waitSeconds", Map.of("type", "integer", "minimum", 0, "maximum", 25, "default", 15,
                                    "description", "最长等待秒数，0 表示立即查询，默认 15 秒")), List.of("projectCode"))
    );

    private static Map<String, Object> resourceType() {
        return Map.of("type", "string", "enum", List.of("PAGE", "BUSINESS_METHOD", "HTTP_API"));
    }

    private static Map<String, Object> resourceAssignments() {
        return Map.of("type", "array", "minItems", 1, "maxItems", 100, "items",
                Map.of("type", "object", "additionalProperties", false,
                        "required", List.of("subjectType", "subjectId", "expectedRevision", "primaryModuleKey", "referenceModuleKeys"),
                        "properties", Map.of("subjectType", resourceType(), "subjectId", integer("资源 ID"),
                                "expectedRevision", integer("资源当前 revision，未归属时也必须回传"),
                                "primaryModuleKey", Map.of("type", List.of("string", "null"), "description", "主模块标识，显式 null 取消主归属"),
                                "referenceModuleKeys", Map.of("type", "array", "items", text("引用模块标识"), "description", "完整的引用列表，空数组清除引用"))));
    }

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
                    String view = enumText(arguments, "view", Set.of("ACCESS_CENTER", "PAGES", "PAGE", "PAGE_READINESS", "PAGE_MAP", "FINDINGS", "PUBLISHED", "ACTION_REFERENCES"));
                    Map<String, Object> query = new LinkedHashMap<>();
                    Long pageId = optionalLong(arguments, "pageId");
                    if (pageId != null) query.put("pageId", requiredLong(arguments, "pageId"));
                    Boolean archived = optionalBoolean(arguments, "includeArchived");
                    if (archived != null) query.put("includeArchived", archived);
                    if (arguments.containsKey("status")) query.put("status", enumText(arguments, "status", Set.of("UNREAD", "KEPT", "IGNORED")));
                    String pageKey = optionalText(arguments, "pageKey");
                    if (pageKey != null) query.put("pageKey", pageKey);
                    String actionKey = optionalText(arguments, "actionKey");
                    if (actionKey != null) query.put("actionKey", actionKey);
                    yield ctx.projectPages.read(identity, projectCode(arguments), McpPlatformProjectPagesPort.Read.valueOf(view), query);
                }
            case "reachai_page_workbench_page_create" -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("projectId", requiredLong(arguments, "projectId"));
                    Long expectedPageId = optionalLong(arguments, "expectedPageId");
                    String primary = optionalText(arguments, "primaryModuleKey");
                    if (expectedPageId != null && primary != null) {
                        throw new McpDomainException("MCP_PARAMS_INVALID", "已有页面请用 reachai_project_business_resources_assign 调整归属");
                    }
                    if (expectedPageId != null) body.put("expectedPageId", expectedPageId);
                    if (primary != null) body.put("primaryModuleKey", primary);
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
                        McpPlatformProjectPagesPort.Write.FINDING_STATUS, requiredLong(arguments, "findingId"),
                        Map.of("status", enumText(arguments, "status", Set.of("UNREAD", "KEPT", "IGNORED"))));
            case "reachai_registry_instances" -> ctx.projectPages.read(identity, projectCode(arguments), McpPlatformProjectPagesPort.Read.INSTANCES, Map.of());
            case "reachai_page_action_effect_review_get" -> ctx.embed.pageActionEffectReview(identity, projectCode(arguments),
                        requiredText(arguments, "pageKey"), requiredText(arguments, "actionKey"));
            case "reachai_ai_coding_credential_policy_get" -> ctx.aiCoding.credentialPolicy(identity, requiredLong(arguments, "projectId"));
            case "reachai_registry_instance_status" -> ctx.projectPages.write(identity, projectCode(arguments),
                        McpPlatformProjectPagesPort.Write.INSTANCE_STATUS, null, Map.of("instanceId", requiredText(arguments, "instanceId"),
                                "status", enumText(arguments, "status", Set.of("ONLINE", "OFFLINE", "DISABLED"))));
            case "reachai_registry_instances_purge_offline" -> ctx.projectPages.write(identity, projectCode(arguments),
                        McpPlatformProjectPagesPort.Write.PURGE_OFFLINE_INSTANCES, null,
                        Map.of("minIdleMinutes", nonNegativeInt(arguments, "minIdleMinutes", 0)));
            case "reachai_onboarding_resources" -> ctx.onboardingEnrollment.resources();
            case "reachai_onboarding_enrollment_request" -> ctx.onboardingEnrollment.request(identity,
                        requiredText(arguments, "projectCode"), optionalText(arguments, "name"), optionalText(arguments, "baseUrl"),
                        optionalText(arguments, "sdkLanguage"), invocationId(arguments));
            case "reachai_onboarding_enrollment_execute" -> ctx.onboardingEnrollment.execute(identity, requiredText(arguments, "approvalId"));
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
            case "reachai_project_onboarding_start" -> ctx.projectOnboarding.start(identity, requiredText(arguments, "projectCode"),
                        requiredText(arguments, "sdkLanguage"), requiredText(arguments, "executorProvider"), optionalBoolean(arguments, "embedChat"));
            case "reachai_retrofit_records" -> {
                    Map<String, Object> query = new LinkedHashMap<>();
                    for (String field : List.of("stage", "deliveryStatus", "toolKind", "keyword")) {
                        String val = optionalText(arguments, field);
                        if (val != null) query.put(field, val);
                    }
                    Boolean includeArchived = optionalBoolean(arguments, "includeArchived");
                    if (includeArchived != null) query.put("includeArchived", includeArchived);
                    query.put("limit", boundedInt(arguments, "limit", 50, 100));
                    yield ctx.capabilityRetrofit.readRecords(identity, requiredText(arguments, "projectCode"),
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
                    yield ctx.capabilityRetrofit.reportRecord(identity, command);
                }
            case "reachai_project_business_resources_get" -> ctx.businessResources.invoke(actor, projectCode(arguments),
                    McpPlatformBusinessResourcesPort.Operation.GET, arguments);
            case "reachai_project_business_module_create", "reachai_project_business_module_update",
                 "reachai_project_business_resources_assign" -> PlatformAiDirectWrites.once(
                    () -> ctx.businessResources.invoke(actor, projectCode(arguments), switch (name) {
                        case "reachai_project_business_module_create" -> McpPlatformBusinessResourcesPort.Operation.CREATE;
                        case "reachai_project_business_module_update" -> McpPlatformBusinessResourcesPort.Operation.UPDATE;
                        default -> McpPlatformBusinessResourcesPort.Operation.ASSIGN;
                    }, arguments), "归属或模块变更结果未知，请先用 reachai_project_business_resources_get 核对，勿直接重试。");
            case "reachai_project_semantics_get" -> ctx.projectSemantics.get(actor, projectCode(arguments), arguments);
            case "reachai_project_semantics_upsert" -> PlatformAiDirectWrites.once(
                    () -> ctx.projectSemantics.upsert(actor, projectCode(arguments), arguments),
                    "上报结果未知，请先用 reachai_project_semantics_get 核对已有语义。");
            case "reachai_onboarding_checkpoint" -> ctx.getOnboardingCheckpoint()
                    .readCheckpoint(identity, requiredText(arguments, "projectCode"));
            case "reachai_onboarding_modules_select" -> {
                String code = requiredText(arguments, "projectCode");
                int revision = boundedInt(arguments, "expectedRevision", 0, Integer.MAX_VALUE);
                if (revision == 0 || !(arguments.get("selectedModuleKeys") instanceof List<?> values)
                        || values.isEmpty() || values.size() > 40) {
                    throw new McpDomainException("MCP_PARAMS_INVALID", "请提供当前检查点 expectedRevision 和 1 至 40 个 selectedModuleKeys");
                }
                List<String> keys = new ArrayList<>();
                for (Object value : values) {
                    if (!(value instanceof String key) || key.isBlank() || key.length() > 96 || keys.contains(key.trim()))
                        throw new McpDomainException("MCP_PARAMS_INVALID", "selectedModuleKeys 必须是非空且不重复的模块编码");
                    keys.add(key.trim());
                }
                yield PlatformAiDirectWrites.once(() -> ctx.getOnboardingCheckpoint().selectModules(identity, code, keys, revision),
                        "模块选择结果未知，请先调用 reachai_onboarding_checkpoint 核对当前范围和修订，勿重复提交。");
            }
            case "reachai_onboarding_checkpoint_report" -> {
                    Map<String, Object> command = new LinkedHashMap<>(arguments);
                    command.put("projectCode", requiredText(arguments, "projectCode"));
                    yield PlatformAiDirectWrites.once(() -> ctx.getOnboardingCheckpoint().reportCheckpoint(identity, command),
                            "接入检查点是否已保存未确认，请先调用 reachai_onboarding_checkpoint 读取当前修订后再决定后续操作。");
                }
            case "reachai_onboarding_await_decision" -> ctx.getOnboardingCheckpoint()
                    .awaitDecision(identity, requiredText(arguments, "projectCode"), decisionWaitSeconds(arguments));
            default -> throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform tool");
        };
    }

    private static Map<String, Object> semanticEvidence() {
        return Map.of("type", "array", "minItems", 1, "maxItems", 8,
                "description", "源码、PRD 或补充说明的定位，例如 path、symbol、lines，禁止源码、凭据或业务明细");
    }

    private static Map<String, Object> semanticGlossary() {
        return Map.of("type", "array", "maxItems", 5000,
                "description", "按项目内稳定 key 增量维护。新词条须含 term 和 category。指标属性只用于 METRIC",
                "items", Map.of("type", "object", "required", List.of("key"), "properties", Map.ofEntries(
                        Map.entry("key", text("项目内稳定标识")), Map.entry("term", text("业务名称")),
                        Map.entry("aliases", semanticReferences(32, "别名")),
                        Map.entry("category", Map.of("type", "string", "enum", List.of("DIMENSION","METRIC","STATUS","RULE"))),
                        Map.entry("definition", text("口径、计算规则和适用范围")),
                        Map.entry("codeMapping", Map.of("type", List.of("object","string"), "description", "已核实的编码映射")),
                        Map.entry("unit", text("原始数值单位")),
                        Map.entry("measureKind", Map.of("type", "string", "enum", List.of("FLOW","STOCK","RATIO"))),
                        Map.entry("changeMode", Map.of("type", "string", "enum", List.of("PERCENTAGE_POINT","RELATIVE_PERCENT","ABSOLUTE"))),
                        Map.entry("polarity", Map.of("type", "string", "enum", List.of("HIGHER_BETTER","LOWER_BETTER","NEUTRAL"))),
                        Map.entry("objectKeys", semanticReferences(64, "仅限定指标适用范围，不能据此推断字段所属对象")),
                        Map.entry("targetTermKey", Map.of("type", List.of("string","null"),
                                "description", "同项目另一个 METRIC 目标值词条，新增或改变关联须提供 evidence，明确解除传 null")),
                        Map.entry("evidence", semanticEvidence()))));
    }

    private static Map<String, Object> semanticReferences(int max, String description) {
        return Map.of("type", "array", "maxItems", max, "uniqueItems", true, "items", text(description));
    }

    private static Map<String, Object> semanticObjects() {
        var identifiers = Map.of("type", "array", "minItems", 1, "maxItems", 16, "items", Map.of(
                "type", "object", "required", List.of("key", "name"), "properties", Map.of(
                        "key", text("对象内唯一的标识键"), "name", text("标识名称"), "description", text("用途和适用范围"),
                        "lookupOnly", Map.of("type", "boolean", "description", "仅用于局部条件查询，不能认作全局唯一"))));
        var perspectives = Map.of("type", "array", "maxItems", 32, "items", Map.of(
                "type", "object", "required", List.of("key", "name", "metricKeys"), "properties", Map.of(
                        "key", text("对象内稳定的分析视角标识"), "name", text("视角名称"),
                        "aliases", semanticReferences(16, "视角别名"), "evidence", semanticEvidence(),
                        "metricKeys", Map.of("type","array", "minItems",1, "maxItems",64, "uniqueItems",true,
                                "items", text("适用于本对象的 METRIC 词条 key")))));
        return Map.of("type", "array", "maxItems", 500, "description", "新增须含 name 和 identifiers。更新视角时提交该对象的完整 perspectives",
                "items", Map.of("type", "object", "required", List.of("key"), "properties", Map.of(
                        "key", text("项目内稳定业务对象键"), "name", text("业务对象名称"),
                        "aliases", semanticReferences(16, "对象别名"), "domainKey", text("所属板块"),
                        "summary", text("业务含义与边界"), "identifiers", identifiers, "perspectives", perspectives)));
    }

    private static Map<String, Object> semanticDisplayItems() {
        var params = Map.of("type", "array", "maxItems", 32, "items", Map.of("type", "object",
                "required", List.of("name", "source"), "properties", Map.of(
                        "name", text("已接纳的参数路径"), "description", text("参数依据，不含员工选择值"),
                        "source", Map.of("type", "string", "enum", List.of("USER", "PAGE", "TIME", "FIXED", "UPSTREAM", "DEFAULT")))));
        var bindings = Map.of("type", "array", "maxItems", 12, "items", Map.of("type", "object",
                "required", List.of("qualifiedName", "path"), "properties", Map.of(
                        "qualifiedName", text("同项目的能力完整标识"), "usageKey", text("已核实的业务用法"),
                        "path", text("具体控件绑定的返回路径"), "parameters", params, "evidence", semanticEvidence())));
        return Map.of("type", "array", "maxItems", 150,
                "description", "逐项盘点页面展示用途，保留没有可执行能力的缺口。MAPPED 要求准确的只读字段及依据，不能声明员工授权或实测成功。",
                "items", Map.of("type", "object", "required", List.of("key"), "properties", Map.ofEntries(
                        Map.entry("key", text("项目内稳定展示项标识，不能使用当前筛选值")),
                        Map.entry("deleted", Map.of("type", "boolean", "description", "明确删除只传 key 和 deleted=true")),
                        Map.entry("title", text("控件展示名")), Map.entry("pageKey", text("登记页面标识")),
                        Map.entry("routePath", text("未登记页面路径，不含参数")), Map.entry("pageTitle", text("页面名称")),
                        Map.entry("component", text("稳定组件标识")), Map.entry("module", text("所属模块")),
                        Map.entry("batch", text("盘点批次")), Map.entry("termKey", text("METRIC 词条标识")),
                        Map.entry("unit", text("单位")), Map.entry("object", text("已核实的统计对象")),
                        Map.entry("scope", text("统计范围")), Map.entry("aggregation", text("聚合规则")),
                        Map.entry("formula", text("仅供核对的公式说明，禁止脚本")),
                        Map.entry("purpose", Map.of("type", "string", "enum", List.of("VALUE","TREND","LIST","SUMMARY","YOY","MOM","TARGET"))),
                        Map.entry("transform", Map.of("type", "string", "enum", List.of("IDENTITY","PERCENT","FORMULA"))),
                        Map.entry("status", Map.of("type", "string", "enum", List.of("PENDING","UNMAPPED","COMPUTED","MOCK","STATIC","CONFLICT","MAPPED"))),
                        Map.entry("sourceRevision", text("核对过的代码或文档修订标识")),
                        Map.entry("bindings", bindings), Map.entry("evidence", semanticEvidence()))));
    }

    private static Map<String, Object> semanticFields() {
        return Map.of("type", "array", "maxItems", 200,
                "description", "提交完整字段数组。只读指标必须有字段或卡片依据，禁止猜测动态指标编码",
                "items", Map.of("type", "object", "required", List.of("path"), "properties", Map.ofEntries(
                        Map.entry("path", text("响应字段路径，如 data.items[].amount")), Map.entry("label", text("字段名")),
                        Map.entry("unit", text("原始单位")), Map.entry("note", text("口径与边界")),
                        Map.entry("object", text("仅在分组、查询条件或响应能证明字段统计对象时填写对应 objects.key。全局汇总可省略，禁止仅凭 objectKeys 推断")),
                        Map.entry("granularity", text("业务统计粒度")),
                        Map.entry("termKey", text("本项目 METRIC 词条 key，时间和范围字段须同时指定该引用")),
                        Map.entry("timeGrain", Map.of("type","string","enum",List.of("DAY","MONTH","QUARTER","YEAR"))),
                        Map.entry("timeScope", Map.of("type","string","enum",List.of("PERIOD","CUMULATIVE","END","ROLLING"))),
                        Map.entry("timePath", text("同一结果行中时间的相对路径")),
                        Map.entry("timeArg", text("契约中表示时间的非敏感标量入参，如 body.yearMonth")),
                        Map.entry("labelPath", text("同一结果行中展示名的相对路径")),
                        Map.entry("scopePath", text("统计实体标识的相对路径，数组取行内路径，无数组时从响应根算起。核对卡片 provides 中的对应标识")),
                        Map.entry("reasonPath", text("同一记录中已登记的异动原因文本的相对路径，不得推测")),
                        Map.entry("evidence", semanticEvidence()))));
    }

    private static Map<String, Object> semanticCards() {
        var evidence = Map.of("type", "array", "minItems", 1, "maxItems", 8,
                "description", "源码或文档定位，省略时必须在所在卡片或用法提供依据");
        var accepts = Map.of("type", "array", "maxItems", 32, "items", Map.of("type", "object",
                "required", List.of("parameter", "object", "identifier"), "properties", Map.of(
                        "parameter", text("契约参数路径，嵌套用点分隔，不能与固定参数重复"),
                        "object", text("objects.key"), "identifier", text("该对象的 identifiers.key"),
                        "multiple", Map.of("type", "boolean", "description", "目标参数为标量数组"),
                        "relation", Map.of("type", "string", "enum", List.of("IDENTIFIER", "SCOPED_LINK")),
                        "condition", text("关联适用条件"), "evidence", evidence)));
        var provides = Map.of("type", "array", "maxItems", 32, "items", Map.of("type", "object",
                "required", List.of("path", "object", "identifier"), "properties", Map.of(
                        "path", text("响应中的标识路径，数组用 []，例如 data.list[].id"),
                        "object", text("objects.key"), "identifier", text("该对象的 identifiers.key"),
                        "labelPath", text("行内展示名称的相对路径"), "whenField", text("多态标识的行内类型字段，与 whenValue 同时提供"),
                        "whenValue", Map.of("type", List.of("string","boolean","number"), "description", "必须精确匹配的鉴别值"),
                        "evidence", evidence)));
        var hints = Map.of("type", "array", "maxItems", 100, "items", Map.of("type", "object",
                "required", List.of("name"), "properties", Map.of(
                        "name", text("参数名"), "description", text("含义"), "required", Map.of("type", "boolean"),
                        "fixedValue", Map.of("description", "有源码证据的固定值"),
                        "termKey", text("本项目词条 key，沿用对象型 codeMapping"),
                        "codeMap", Map.of("type", "object", "description", "仅接口专用编码，填写后覆盖词典映射"))));
        var locations = Map.of("type", "array", "maxItems", 40, "items", Map.of("type", "object",
                "properties", Map.of("pageKey", text("已登记页面稳定标识，名称与路由由平台解析"),
                        "routePath", text("未登记页面的路由"), "breadcrumb", Map.of("description", "导航文字或文字数组"),
                        "cardTitle", text("页内卡片标题"), "operationGuide", text("页内操作说明"))));
        var usages = Map.of("type", "array", "maxItems", 64, "description", "同一能力在业务中的不同用法。按稳定 key 增量合并，同 key 提交完整用法，不组合推测的枚举值",
                "items", Map.of("type", "object", "required", List.of("key", "title", "evidence"), "properties", Map.of(
                        "key", text("卡片内稳定标识"), "title", text("员工使用的业务名称"),
                        "aliases", semanticReferences(16, "同一用法的别称"), "description", text("适用场景和限制"),
                        "fixedArgs", Map.of("type", "object", "maxProperties", 32,
                                "description", "该用法已核实的固定选择条件。键为契约参数名，值为原类型标量，保留 0 和 false"),
                        "requiredArgs", semanticReferences(32, "该用法还需确定的契约参数名，与固定条件不重叠"),
                        "accepts", accepts, "provides", provides,
                        "evidence", Map.of("type", "array", "minItems", 1, "maxItems", 8,
                                "description", "前后端源码、PRD 或补充说明的定位，例如 path、symbol、lines，禁止源码、凭据或业务明细"))));
        return Map.of("type", "array", "maxItems", 150, "description", "由开发者的 AI 编程工具分析项目后增量上报。保留未提交的卡片及字段，跳过人工锁定项",
                "items", Map.of("type", "object", "required", List.of("qualifiedName"), "properties", Map.ofEntries(
                        Map.entry("qualifiedName", text("能力完整标识")),
                        Map.entry("assetKind", Map.of("type", "string", "enum", List.of("BUSINESS_METHOD", "HTTP_API"))),
                        Map.entry("domainKey", text("引用业务板块 key，无需复制板块名")),
                        Map.entry("summary", text("业务摘要")),
                        Map.entry("termKeys", semanticReferences(200, "本项目已有或同批提交的 glossary.key，自动沿用名称与别名")),
                        Map.entry("coveredMetrics", semanticReferences(200, "仅填写接口特有、尚未进入词典的指标及俗称")),
                        Map.entry("argHints", hints), Map.entry("pageLocations", locations),
                        Map.entry("usages", usages),
                        Map.entry("accepts", accepts), Map.entry("provides", provides),
                        Map.entry("ioContractHash", text("服务端固定的对象及指标字段契约摘要，契约改变后须一并核对")),
                        Map.entry("revision", integer("移除用法时必填，先读取该卡片的 revision")),
                        Map.entry("removeUsageKeys", semanticReferences(64, "明确已失效的用法 key，不得与本批 usages 重复")),
                        Map.entry("fieldSemantics", semanticFields()),
                        Map.entry("caveats", semanticReferences(40, "业务边界与注意事项")),
                        Map.entry("evidence", Map.of("type", "array", "description", "相对路径、符号和行号，禁止凭据和业务明细")))));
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
