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

/** Platform profile/status/approvals, personal memory, memory erasure, Tool ACL, accounts, identity mappings, MCP Hub, and A2A Hub Platform MCP tools. */
final class McpPlatformGovernanceHubTools {
    private static final String ACL_TARGET =
            "能力标识。员工 MCP 请先用 reachai_mcp_publication_resolve_preview 核对项目和版本，取解析成功的 tool.sourceRef，勿用条目顶层 sourceRef、工具名或别名。";

    static final List<Tool> TOOLS = List.of(
            new Tool("reachai_tool_acl_list", "分页查看工具调用权限规则（哪些角色可以或不能调用哪些工具）。",
                    PlatformPermissions.TOOL_ACL_READ, Map.of("current", integer("页码，从 1 开始"), "size", integer("每页数量，1–100"),
                    "roleCode", text("按角色筛选"), "targetKind", Map.of("type", "string", "enum", List.of("TOOL", "ALL"), "description", "按目标类型筛选")),
                    List.of()),
            new Tool("reachai_tool_acl_roles", "列出调用权限规则中已知的角色编码。", PlatformPermissions.TOOL_ACL_READ, Map.of(), List.of()),
            new Tool("reachai_tool_acl_explain", "按当前规则判断这些角色能否调用这些工具，只读，不改规则。",
                    PlatformPermissions.TOOL_ACL_READ, Map.of("roles", Map.of("type", "array", "maxItems", 20, "items", Map.of("type", "string", "maxLength", 64)),
                    "targets", Map.of("type", "array", "minItems", 1, "maxItems", 50, "items", Map.of("type", "object", "additionalProperties", false,
                            "required", List.of("kind", "name"), "properties", Map.of("kind", Map.of("type", "string", "enum", List.of("TOOL", "ALL")), "name", Map.of("type", "string", "maxLength", 256, "description", ACL_TARGET)))),
                    "projectId", integer("项目编号，项目规则同时限定编码时请一并提供编码"),
                    "projectCode", text("项目编码，只传编码会在当前账号可见的项目中解析编号")), List.of("roles", "targets")),
            new Tool("reachai_tool_acl_request_change", "申请本人审核一次调用权限规则修改：新建、修改、启停或删除。冻结现有规则（含更新时间）与要写入的规则；申请不会改变规则。",
                    PlatformPermissions.TOOL_ACL_MANAGE, Map.of("operation", Map.of("type", "string", "enum", List.of("CREATE", "UPDATE", "TOGGLE", "DELETE"), "description", "操作"),
                    "aclId", integer("规则编号；新建时不传"),
                    "rule", Map.of("type", "object", "additionalProperties", false, "description", "新建和修改须指定 targetKind 和 permission。新建须传 enabled，修改未传时保留原开关和项目范围。启停只传 enabled，删除不传规则。",
                            "properties", Map.of("roleCode", text("角色编码"), "projectId", integer("项目编号，不传表示平台级"), "projectCode", text("项目编码"),
                                    "targetKind", Map.of("type", "string", "enum", List.of("TOOL", "ALL")), "targetName", text(ACL_TARGET),
                                    "permission", Map.of("type", "string", "enum", List.of("ALLOW", "DENY")), "note", text("备注"),
                                    "enabled", Map.of("type", "boolean"))),
                    "invocationId", text("本次申请的小写 UUID")), List.of("operation", "invocationId"), false),
            new Tool("reachai_tool_acl_request_batch_grant", "申请本人审核一次批量授权：给一个角色在同一项目范围内对最多 100 个工具设置允许或拒绝，与页面上的「批量授权」相同；已有的同角色同范围规则会被覆盖并重新启用，审核单列出会被覆盖的规则。",
                    PlatformPermissions.TOOL_ACL_MANAGE, Map.of("roleCode", text("角色编码"), "projectId", integer("项目编号，不传表示平台级"),
                    "projectCode", text("项目编码"), "permission", Map.of("type", "string", "enum", List.of("ALLOW", "DENY")), "note", text("备注"),
                    "targets", Map.of("type", "array", "maxItems", 100, "items", Map.of("type", "object", "additionalProperties", false,
                            "required", List.of("kind", "name"), "properties", Map.of("kind", Map.of("type", "string", "enum", List.of("TOOL", "ALL")), "name", Map.of("type", "string", "maxLength", 256, "description", ACL_TARGET)))),
                    "invocationId", text("本次申请的小写 UUID")), List.of("roleCode", "permission", "targets", "invocationId"), false),
            new Tool("reachai_tool_acl_execute_approved_change", "执行本人已批准的一次调用权限规则修改；规则已被他人改动时拒绝。结果未知时查询原审批并重新读取规则列表，不新建申请重试。",
                    PlatformPermissions.TOOL_ACL_MANAGE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_mcp_publications_list", "分页查看 MCP 发布（对外提供给外部 AI 客户端的工具集合）及其状态。",
                    PlatformPermissions.MCP_HUB_READ, Map.of("search", text("搜索词"), "state", text("状态"),
                    "offset", integer("从 0 开始的偏移量"), "limit", integer("每页数量，1–100")), List.of()),
            new Tool("reachai_mcp_publication_get", "读取一个 MCP 发布的详情：条目、修订、客户端摘要和当前可用工具名。",
                    PlatformPermissions.MCP_HUB_READ, Map.of("publicationId", integer("发布编号")), List.of("publicationId")),
            new Tool("reachai_mcp_publication_revisions", "列出 MCP 发布的历史修订，用于选择回滚目标。",
                    PlatformPermissions.MCP_HUB_READ, Map.of("publicationId", integer("发布编号")), List.of("publicationId")),
            new Tool("reachai_mcp_publication_resolve_preview", "预览条目解析结果。员工 MCP 权限按 tool.sourceRef 校验。预览基于当前配置，需另行核对已发布版本。",
                    PlatformPermissions.MCP_HUB_READ, Map.of("publicationId", integer("发布编号")), List.of("publicationId")),
            new Tool("reachai_mcp_publication_precheck", "发布前检查：所有启用条目都能解析，并给出工具数量、风险汇总和不可逆工具数。",
                    PlatformPermissions.MCP_HUB_READ, Map.of("publicationId", integer("发布编号")), List.of("publicationId")),
            new Tool("reachai_mcp_publication_clients", "列出 MCP 发布的客户端（只显示密钥前缀，不返回密钥）。",
                    PlatformPermissions.MCP_HUB_READ, Map.of("publicationId", integer("发布编号")), List.of("publicationId")),
            new Tool("reachai_mcp_publication_employee_access", "读取 MCP 发布的员工接入设置（所属项目、是否开放给员工、写操作是否需要审批）。",
                    PlatformPermissions.MCP_HUB_READ, Map.of("publicationId", integer("发布编号")), List.of("publicationId")),
            new Tool("reachai_mcp_publication_create", "新建一个 MCP 发布草稿；名称重复时返回 MCP_PUBLICATION_NAME_CONFLICT，可据此确认上次是否已创建。",
                    PlatformPermissions.MCP_PUBLICATION_MANAGE, Map.of("name", text("名称"), "description", text("说明")), List.of("name"), false),
            new Tool("reachai_mcp_publication_rename", "修改 MCP 发布的名称和说明。",
                    PlatformPermissions.MCP_PUBLICATION_MANAGE, Map.of("publicationId", integer("发布编号"), "name", text("名称"),
                    "description", text("说明")), List.of("publicationId", "name"), false),
            new Tool("reachai_mcp_publication_add_item", "向 MCP 发布草稿添加一个条目（CAPABILITY 业务方法、HTTP_API 已接纳接口、WORKFLOW 流程）。草稿只影响下一次发布的修订，外部客户端和员工侧要发布后才变化。",
                    PlatformPermissions.MCP_PUBLICATION_MANAGE, Map.of("publicationId", integer("发布编号"),
                    "sourceKind", Map.of("type", "string", "enum", List.of("CAPABILITY", "HTTP_API", "WORKFLOW"), "description", "条目来源类型"), "sourceRef", text("来源标识；HTTP_API 填已接纳的 qualifiedName（http-api:<projectCode>:<method>:<path>）"), "alias", text("对外工具名，可选"),
                    "descriptionOverride", text("对外说明，可选"), "riskLevelOverride", text("风险等级覆盖，可选")),
                    List.of("publicationId", "sourceKind", "sourceRef"), false),
            new Tool("reachai_mcp_publication_add_items_batch", "向 MCP 发布草稿批量添加多个条目（一次最多 500 个，支持 CAPABILITY、HTTP_API、WORKFLOW）。草稿只影响下一次发布的修订，外部客户端和员工侧要发布后才变化。",
                    PlatformPermissions.MCP_PUBLICATION_MANAGE, Map.of("publicationId", integer("发布编号"),
                    "skipExisting", Map.of("type", "boolean", "description", "是否跳过已存在的同类型同来源条目，默认 true"),
                    "items", Map.of("type", "array", "minItems", 1, "maxItems", 500, "description", "要批量添加的条目",
                            "items", Map.of("type", "object", "additionalProperties", false, "required", List.of("sourceKind", "sourceRef"),
                                    "properties", Map.of(
                                            "sourceKind", Map.of("type", "string", "enum", List.of("CAPABILITY", "HTTP_API", "WORKFLOW"), "description", "条目来源类型"),
                                            "sourceRef", text("来源标识；HTTP_API 填已接纳的 qualifiedName（http-api:<projectCode>:<method>:<path>）"),
                                            "alias", text("对外工具名，可选"),
                                            "descriptionOverride", text("对外说明，可选"),
                                            "riskLevelOverride", text("风险等级覆盖，可选"))))),
                    List.of("publicationId", "items"), false),
            new Tool("reachai_mcp_publication_remove_item", "从 MCP 发布草稿移除一个条目；发布后才影响外部客户端。",
                    PlatformPermissions.MCP_PUBLICATION_MANAGE, Map.of("publicationId", integer("发布编号"), "itemId", integer("条目编号")),
                    List.of("publicationId", "itemId"), false),
            new Tool("reachai_mcp_publication_request_change", "申请本人审核一次 MCP 发布变更：发布当前草稿（PUBLISH，含不可逆工具时须 irreversibleAcknowledged 且有对应权限）、暂停、恢复、归档、回滚到某个修订（ROLLBACK，targetId 为修订编号）、修改员工接入（EMPLOYEE_ACCESS）、修改或吊销客户端（CLIENT_UPDATE / CLIENT_REVOKE，targetId 为客户端编号）。冻结发布当前条目、修订和检查结果；新建客户端和轮换密钥只能在控制台由本人操作。",
                    PlatformPermissions.MCP_HUB_READ, Map.of("operation", Map.of("type", "string", "enum",
                            List.of("PUBLISH", "SUSPEND", "RESUME", "ARCHIVE", "ROLLBACK", "EMPLOYEE_ACCESS", "CLIENT_UPDATE", "CLIENT_REVOKE"), "description", "操作"),
                    "publicationId", integer("发布编号"), "targetId", integer("回滚的修订编号或客户端编号"),
                    "fields", McpPlatformInputSchemas.publication(),
                    "invocationId", text("本次申请的小写 UUID")), List.of("operation", "publicationId", "invocationId"), false),
            new Tool("reachai_mcp_publication_execute_approved_change", "执行本人已批准的一次 MCP 发布变更；发布或客户端在此期间被改动时拒绝。结果未知时查询原审批并重新读取发布详情，不新建申请重试。",
                    PlatformPermissions.MCP_HUB_READ, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_accounts_list", "平台管理员查看平台账号、状态、活跃会话数和角色授权，可按用户名、姓名、邮箱、手机号搜索。",
                    PlatformPermissions.PLATFORM_ADMIN, Map.of("keyword", text("搜索词"), "limit", integer("数量，1–500")), List.of()),
            new Tool("reachai_roles_list", "平台管理员查看系统角色和自定义角色、权限及授权人数。",
                    PlatformPermissions.PLATFORM_ADMIN, Map.of(), List.of()),
            new Tool("reachai_permissions_list", "平台管理员查看全部权限点，自定义角色只能使用其中未保留给系统角色的权限。",
                    PlatformPermissions.PLATFORM_ADMIN, Map.of(), List.of()),
            new Tool("reachai_account_audit_events", "平台管理员查看账号与角色审计事件（登录、改账号、改授权、改角色等）。",
                    PlatformPermissions.PLATFORM_ADMIN, Map.of("eventType", text("事件类型"), "targetType", text("对象类型，如 PLATFORM_USER、PLATFORM_ROLE"),
                    "limit", integer("数量，1–500")), List.of()),
            new Tool("reachai_account_request_change", "申请本人审核一次账号或角色变更：修改账号资料或状态、强制下线、替换角色授权、新建或修改自定义角色。不能改你自己的账号、授权或你持有的角色；新建账号和重置密码只能由人在页面上操作。",
                    PlatformPermissions.PLATFORM_ADMIN, Map.of("operation", Map.of("type", "string", "enum",
                            List.of("UPDATE_USER", "REVOKE_SESSIONS", "REPLACE_GRANTS", "CREATE_ROLE", "UPDATE_ROLE"), "description", "操作"),
                    "targetId", integer("账号编号（账号操作）或角色编号（UPDATE_ROLE）；新建角色时不传"),
                    "fields", McpPlatformInputSchemas.account(),
                    "invocationId", text("本次申请的小写 UUID")), List.of("operation", "invocationId"), false),
            new Tool("reachai_account_execute_approved_change", "执行本人已批准的一次账号或角色变更；账号、授权或角色已被改动时拒绝。结果未知时查询原审批并重新读取账号和角色，不新建申请重试。",
                    PlatformPermissions.PLATFORM_ADMIN, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_business_users", "分页查看业务用户目录；需要全局业务用户读取权限。",
                    PlatformPermissions.BUSINESS_USER_READ, Map.of("current", integer("页码，从 1 开始"), "size", integer("每页数量，1–200"),
                    "tenantId", text("租户编码，默认 default"), "keyword", text("搜索词"), "status", text("状态")), List.of()),
            new Tool("reachai_business_user_identities", "查看一个业务用户在各业务系统里的账号身份。",
                    PlatformPermissions.BUSINESS_USER_READ, Map.of("businessUserId", integer("业务用户编号")), List.of("businessUserId")),
            new Tool("reachai_identity_mapping_request_change", "申请本人审核一次业务用户身份修改：保存业务用户在某个业务系统里的账号身份。",
                    PlatformPermissions.BUSINESS_USER_MANAGE, Map.of("operation", Map.of("type", "string", "enum",
                            List.of("BUSINESS_IDENTITY_SAVE"), "description", "操作"),
                    "targetId", integer("业务用户编号"),
                    "fields", McpPlatformInputSchemas.identity(),
                    "invocationId", text("本次申请的小写 UUID")), List.of("operation", "targetId", "fields", "invocationId"), false),
            new Tool("reachai_identity_mapping_execute_approved_change", "执行本人已批准的一次身份映射修改；映射或身份已被改动时拒绝。结果未知时查询原审批并重新读取，不新建申请重试。",
                    PlatformPermissions.BUSINESS_USER_MANAGE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_my_memory_tree", "查看你自己的个人记忆分层与分组（个人层、各项目层），与「我的记忆」页面相同。",
                    null, Map.of(), List.of()),
            new Tool("reachai_my_memories_list", "分页查看你自己的个人记忆，可按层、分组和关键词筛选。",
                    null, Map.of("scope", text("层：PERSONAL 或项目层标识"), "groupId", integer("分组编号"), "keyword", text("搜索词"),
                    "limit", integer("数量，1–100"), "offset", integer("从 0 开始的偏移量")), List.of()),
            new Tool("reachai_my_memory_get", "读取你自己的一条个人记忆。", null, Map.of("memoryId", integer("记忆编号")), List.of("memoryId")),
            new Tool("reachai_my_memory_save", "提交记忆新增建议，须本人在「我的记忆」确认。PENDING 表示尚未保存。不要记密码、密钥或一次性数据。",
                    null, Map.of("content", text("要记住的内容"), "title", text("简短标题"),
                    "type", Map.of("type", "string", "enum", List.of("PREFERENCE", "RULE", "FACT", "NOTE"), "description", "类型，默认按分组决定"),
                    "tags", Map.of("type", "array", "maxItems", 10, "items", Map.of("type", "string")),
                    "projectCode", text("只跟这个项目有关时填写"), "groupId", integer("放进哪个分组"),
                    "invocationId", text("本次保存的小写 UUID，重试时沿用")), List.of("content", "invocationId"), false),
            new Tool("reachai_my_memory_update", "提议修改本人的记忆，只改传入的字段。PENDING 时须本人在「我的记忆」核对并确认。",
                    null, Map.of("memoryId", integer("记忆编号"), "content", text("新内容"), "title", text("新标题"),
                    "type", Map.of("type", "string", "enum", List.of("PREFERENCE", "RULE", "FACT", "NOTE"), "description", "类型"),
                    "tags", Map.of("type", "array", "maxItems", 10, "items", Map.of("type", "string")), "groupId", integer("移到哪个分组")),
                    List.of("memoryId"), false),
            new Tool("reachai_my_memory_forget", "提议删除本人的一条记忆。PENDING 时须本人在「我的记忆」核对并确认。", null, Map.of("memoryId", integer("记忆编号")), List.of("memoryId"), false),
            new Tool("reachai_my_memory_group_change", "提议整理自己的记忆分组，须本人在「我的记忆」确认。新建、重命名或删除分组，或添加一个项目层。删除分组前先确认里面的记忆已移走。",
                    null, Map.of("operation", Map.of("type", "string", "enum", List.of("CREATE_GROUP", "UPDATE_GROUP", "DELETE_GROUP", "ADD_PROJECT"), "description", "操作"),
                    "groupId", integer("分组编号（改名、删除时必填）"), "name", text("分组名称"),
                    "kind", Map.of("type", "string", "enum", List.of("PREFERENCE", "NOTE"), "description", "分组类型"),
                    "projectCode", text("项目编码（新建项目层分组或添加项目层时填写）")), List.of("operation"), false),
            new Tool("reachai_my_memory_export", "导出你自己的全部个人记忆（JSON），与页面上的「导出」相同。", null, Map.of(), List.of()),
            new Tool("reachai_my_ai_connections", "查看你自己的平台 AI 连接（各个 AI 工具的连接、状态、最近使用时间），不含令牌。",
                    null, Map.of(), List.of()),
            new Tool("reachai_my_ai_connection_revoke", "吊销你自己的一个平台 AI 连接，之后那个 AI 工具就不能再用它调用平台；吊销当前连接后本次会话也会失效。新建连接只能由你在页面上操作（令牌只给人看一次）。",
                    null, Map.of("connectionId", integer("连接编号")), List.of("connectionId"), false),
            new Tool("reachai_my_ai_calls", "查看你的 AI 工具最近通过平台连接做过的调用（工具名、结果、时间）。",
                    null, Map.of("limit", integer("数量，1–500")), List.of()),
            new Tool("reachai_personal_memory_identity_links", "查看某个业务身份绑定关联的跨系统个人记忆身份链接列表（含核验依据与状态）；新建与撤销仍由管理员操作。",
                    PlatformPermissions.BUSINESS_USER_MANAGE, Map.of("bindingId", integer("业务身份绑定编号"), "offset", integer("分页偏移，默认 0")),
                    List.of("bindingId")),
            new Tool("reachai_platform_services_health", "查看平台各后端服务（运行、能力、模型、知识）的健康状态。",
                    null, Map.of(), List.of()),
            new Tool("reachai_platform_system_check", "管理员查看安装体检：数据库、各服务、密钥配置、默认管理员密码和依赖组件。",
                    PlatformPermissions.PLATFORM_ADMIN, Map.of(), List.of()),
            new Tool("reachai_platform_auth_providers", "管理员查看已配置的登录方式（不含密钥）；修改登录方式仍在控制台由管理员操作。",
                    PlatformPermissions.PLATFORM_ADMIN, Map.of(), List.of()),
            new Tool("reachai_memory_erasure_get", "合规管理员读取一个跨域记忆删除请求的状态和各数据域进度。",
                    PlatformPermissions.MEMORY_ERASURE_MANAGE, Map.of("requestId", text("删除请求标识")), List.of("requestId")),
            new Tool("reachai_memory_erasure_retry", "重新处理一个删除请求里未完成的数据域。结果未知时先读取请求，不要直接重试。",
                    PlatformPermissions.MEMORY_ERASURE_MANAGE, Map.of("requestId", text("删除请求标识")), List.of("requestId"), false),
            new Tool("reachai_memory_erasure_request_create", "申请本人审核一次跨域记忆删除：永久删除一个运行时用户在所有数据域的记忆，不可恢复。confirmation 必须为 ERASE_ALL_AGENT_MEMORY_DOMAINS；clientRequestId 是本次请求的幂等键。各数据域的人工证据仍由合规管理员在控制台提交。",
                    PlatformPermissions.MEMORY_ERASURE_MANAGE, Map.of("confirmation", text("固定为 ERASE_ALL_AGENT_MEMORY_DOMAINS"),
                    "tenantId", text("租户标识"), "runtimeUserId", text("运行时用户标识"), "clientRequestId", text("幂等键，字母数字和 ._:-，最多 64 位"),
                    "reasonCode", text("原因代码，如 GDPR_ART17"), "referenceId", text("工单或外部参考编号"), "invocationId", text("本次申请的小写 UUID")),
                    List.of("confirmation", "tenantId", "runtimeUserId", "clientRequestId", "reasonCode", "referenceId", "invocationId"), false),
            new Tool("reachai_memory_erasure_execute_approved_create", "执行本人已批准的跨域记忆删除申请。结果未知时用同一个 clientRequestId 重新申请，服务端会返回已有请求而不重复删除。",
                    PlatformPermissions.MEMORY_ERASURE_MANAGE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_platform_approval_status", "查询或短等本连接的审批决定，不返回审批输入。仍待处理时保留原编号，不重复发起。",
                    null, Map.of("approvalId", text("审批标识"), "waitSeconds", McpPlatformDecisions.WAIT), List.of("approvalId")),
            new Tool("reachai_platform_approval_group", "集中查看原连接、同项目的新增能力接纳申请。向本人展示 decision.reviewPath，按 items 中已批准项的 approvedTool 分别执行。",
                    null, Map.of("approvalIds", Map.of("type", "array", "items", Map.of("type", "string", "format", "uuid"),
                            "uniqueItems", true, "minItems", 2, "maxItems", 20), "waitSeconds", McpPlatformDecisions.WAIT),
                    List.of("approvalIds")),
            new Tool("reachai_platform_approvals_list", "查询本连接最近至多 100 条个人审批元数据，可按原 invocationId 找回创建响应丢失的审批；不返回审核内容。",
                    null, Map.of("invocationId", text("可选的原请求小写 UUID")), List.of()),
            new Tool("reachai_a2a_overview", "查看 A2A Hub 概览：发布、远程 Agent、任务和凭据的数量与状态。", PlatformPermissions.A2A_HUB_READ, Map.of(), List.of()),
            new Tool("reachai_a2a_publications_list", "列出对外发布的 A2A Agent。", PlatformPermissions.A2A_HUB_READ, Map.of("search", text("搜索词"), "status", text("状态"), "limit", integer("数量，1–200"), "offset", integer("偏移")), List.of()),
            new Tool("reachai_a2a_publication_get", "读取一个 A2A 发布及其修订和预检结果。", PlatformPermissions.A2A_HUB_READ, Map.of("publicationId", integer("发布编号")), List.of("publicationId")),
            new Tool("reachai_a2a_remote_agents_list", "列出接入的远程 A2A Agent，可按健康状态筛选。", PlatformPermissions.A2A_HUB_READ,
                    Map.of("search", text("搜索词"), "status", text("状态"), "limit", integer("数量，1–200"), "offset", integer("偏移"), "health", text("健康状态")), List.of()),
            new Tool("reachai_a2a_remote_agent_get", "读取一个远程 A2A Agent 及其已发现的修订。", PlatformPermissions.A2A_HUB_READ, Map.of("remoteAgentId", integer("远程 Agent 编号")), List.of("remoteAgentId")),
            new Tool("reachai_a2a_tasks_list", "列出 A2A 任务（入站或出站），可按状态、发布或远程 Agent 筛选。", PlatformPermissions.A2A_HUB_READ,
                    Map.of("search", text("搜索词"), "direction", text("INBOUND 或 OUTBOUND"), "state", text("任务状态"), "publicationId", integer("发布编号"),
                    "remoteAgentId", integer("远程 Agent 编号"), "limit", integer("数量，1–200"), "offset", integer("偏移")), List.of()),
            new Tool("reachai_a2a_task_get", "读取一个 A2A 任务的状态、消息和产物摘要（不含载荷）。", PlatformPermissions.A2A_HUB_READ,
                    Map.of("taskId", text("任务标识"), "direction", text("INBOUND 或 OUTBOUND")), List.of("taskId")),
            new Tool("reachai_a2a_task_payload", "读取 A2A 任务中一条消息或一个产物的载荷；需要载荷读取权限，读取会记入审计。", PlatformPermissions.A2A_HUB_PAYLOAD_READ,
                    Map.of("taskId", text("任务标识"), "kind", Map.of("type", "string", "enum", List.of("MESSAGE", "ARTIFACT")), "itemId", text("消息或产物标识"),
                    "direction", text("INBOUND 或 OUTBOUND")), List.of("taskId", "kind", "itemId")),
            new Tool("reachai_a2a_principals_list", "列出可调用 A2A 发布的外部主体。", PlatformPermissions.A2A_HUB_READ, Map.of("search", text("搜索词"), "status", text("状态"), "limit", integer("数量，1–200"), "offset", integer("偏移")), List.of()),
            new Tool("reachai_a2a_principal_get", "读取一个 A2A 外部主体。", PlatformPermissions.A2A_HUB_READ, Map.of("principalId", integer("主体编号")), List.of("principalId")),
            new Tool("reachai_a2a_trust_profiles_list", "列出 A2A 信任配置。", PlatformPermissions.A2A_HUB_READ, Map.of("search", text("搜索词"), "status", text("状态"), "limit", integer("数量，1–200"), "offset", integer("偏移")), List.of()),
            new Tool("reachai_a2a_trust_profile_get", "读取一个 A2A 信任配置。", PlatformPermissions.A2A_HUB_READ, Map.of("trustProfileId", integer("信任配置编号")), List.of("trustProfileId")),
            new Tool("reachai_a2a_credentials_list", "列出 A2A 凭据的名称、方向、状态和指纹；不返回密钥。", PlatformPermissions.A2A_HUB_READ, Map.of("search", text("搜索词"), "status", text("状态"), "limit", integer("数量，1–200"), "offset", integer("偏移")), List.of()),
            new Tool("reachai_a2a_credential_get", "读取一个 A2A 凭据的元数据和指纹；不返回密钥。", PlatformPermissions.A2A_HUB_READ, Map.of("credentialId", integer("凭据编号")), List.of("credentialId")),
            new Tool("reachai_mcp_overview", "查看 MCP Hub 概览：发布、客户端、员工连接和最近调用的数量与失败情况。", PlatformPermissions.MCP_HUB_READ,
                    Map.of("days", integer("最近天数，1–90")), List.of()),
            new Tool("reachai_mcp_usage", "查看员工和外部客户端使用 AI 工具的情况（按人、按工具），嵌入式对话部分按运行中心权限返回。", PlatformPermissions.MCP_HUB_READ,
                    Map.of("days", integer("最近天数，1–90"), "projectCode", text("业务系统编码")), List.of()),
            new Tool("reachai_mcp_usage_evidence", "按项目核对同一统计窗口内的用量明细，每页最多 20 条，仅含元数据。CHAT 还须同项目运行中心读权限。",
                    PlatformPermissions.MCP_HUB_READ, Map.of("projectCode", text("业务系统编码"),
                    "kind", Map.of("type", "string", "enum", List.of("CALL", "ASSISTANT", "APPROVAL", "CHAT"),
                            "description", "员工工具、助手工具、员工写审批或嵌入对话"),
                    "days", integer("与用量报告一致的天数，1–90"), "asOf", integer("reachai_mcp_usage 返回的统计截止毫秒时间戳"),
                    "failures", Map.of("type", "boolean", "description", "仅查看失败项"),
                    "toolName", text("工具名称，CHAT 不支持"), "offset", integer("分页偏移，默认 0")),
                    List.of("projectCode", "kind", "days", "asOf")),
            new Tool("reachai_mcp_usage_activity_settings", "查询项目的用户操作采集设置、搜索记录开关、姓名隐藏策略和保留天数，不修改采集策略。",
                    PlatformPermissions.MCP_HUB_READ, Map.of("projectCode", text("业务系统编码")), List.of("projectCode")),
            new Tool("reachai_mcp_call_logs", "查看 MCP 调用日志（不含请求和响应正文），可按发布、员工连接、工具、成功与否筛选。", PlatformPermissions.MCP_HUB_READ,
                    Map.of("publicationId", integer("发布编号"), "connectionId", integer("员工连接编号"),
                    "toolName", text("工具名"), "success", Map.of("type", "boolean"), "errorCategory", text("错误类别"), "days", integer("最近天数"),
                    "limit", integer("数量，1–500"), "offset", integer("偏移")), List.of()),
            new Tool("reachai_mcp_call_log_get", "读取一条 MCP 调用日志；只有具备载荷读取权限时才包含请求和响应正文。", PlatformPermissions.MCP_HUB_READ,
                    Map.of("callLogId", integer("日志编号")), List.of("callLogId")),
            new Tool("reachai_mcp_employee_connections", "查看员工用自己的 AI 工具建立的连接，可按业务系统、状态和关键词筛选。", PlatformPermissions.MCP_HUB_READ,
                    Map.of("projectCode", text("业务系统编码"), "state", text("状态"), "keyword", text("关键词"), "limit", integer("数量，1–200"),
                    "offset", integer("偏移")), List.of()),
            new Tool("reachai_mcp_employee_connection_revoke", "断开一位员工的 AI 工具连接，与页面上的「断开」相同；员工需要重新接入。", PlatformPermissions.MCP_EMPLOYEE_CONNECTION_MANAGE,
                    Map.of("connectionId", integer("连接编号")), List.of("connectionId"), false),
            new Tool("reachai_mcp_employee_write_approvals", "查看员工 AI 工具提交的写操作审批。批准或拒绝只能由人在页面上操作。", PlatformPermissions.MCP_HUB_READ,
                    Map.of("projectCode", text("业务系统编码"), "state", text("状态"), "keyword", text("关键词"), "limit", integer("数量，1–200"),
                    "offset", integer("偏移")), List.of()),
            new Tool("reachai_mcp_employee_write_approval_get", "读取一条员工写操作审批的内容和状态。", PlatformPermissions.MCP_HUB_READ,
                    Map.of("approvalId", integer("审批编号")), List.of("approvalId")),
            new Tool("reachai_run_conversations", "运行中心对话视角：列出业务用户在嵌入式对话中的会话及每轮运行状态；按项目授权。", PlatformPermissions.RUNOPS_READ,
                    Map.of("projectCode", text("项目编码"), "agentId", text("Agent 标识"), "keyword", text("关键词"),
                    "problemsOnly", Map.of("type", "boolean", "description", "只看有问题的会话"), "days", integer("最近天数，1–90"), "limit", integer("数量，1–100")), List.of()),
            new Tool("reachai_run_conversation_get", "读取一个嵌入式对话会话的完整对话和每轮运行。", PlatformPermissions.RUNOPS_READ,
                    Map.of("sessionId", text("会话标识")), List.of("sessionId")),
            new Tool("reachai_http_egress_hosts_list", "平台管理员查看允许 HTTP API 与文档导入访问的内网出站地址白名单（主机、端口、限定项目与备注）；增删白名单仍在控制台由管理员操作。",
                    PlatformPermissions.PLATFORM_ADMIN, Map.of(), List.of()),
            new Tool("reachai_project_resource_grants_get", "读取 SDK 资源授权。模型和本地知识库别名分别列出代码定义使用（definitions）与业务代码直调（direct）权限。只读执行器仅供代码 Agent 使用。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码")), List.of("projectCode")),
            new Tool("reachai_mcp_usage_cost", "查看 AI 模型调用的 Token 消耗与估算费用汇总（按系统、模型与入口），需同时具备 MCP Hub 和运行中心读权限。", PlatformPermissions.MCP_HUB_READ,
                    Map.of("days", integer("最近天数，1–90"), "projectCode", text("业务系统编码")), List.of()),
            new Tool("reachai_mcp_usage_routes", "查看业务系统内助手通过模型推理与直达流程完成的次数、平均耗时和 Token 对比，需同时具备 MCP Hub 和运行中心读权限。", PlatformPermissions.MCP_HUB_READ,
                    Map.of("days", integer("最近天数，1–90"), "projectCode", text("业务系统编码")), List.of()),
            new Tool("reachai_mcp_usage_activity", "查看员工在已接入业务系统内的主动感知操作统计（高频页面、查询与操作分布）。", PlatformPermissions.MCP_HUB_READ,
                    Map.of("days", integer("最近天数，1–90"), "projectCode", text("业务系统编码")), List.of()),
            new Tool("reachai_mcp_usage_activity_insights", "查看指定业务系统的主动感知归纳结论（高频重复操作与快捷指令建议，只读）。", PlatformPermissions.MCP_HUB_READ,
                    Map.of("projectCode", text("业务系统编码")), List.of("projectCode")),
            new Tool("reachai_mcp_employee_access_by_project", "按项目编码查询该业务系统当前开放给员工和助手的 MCP 服务发布状态、工具数与因缺少风险契约被隐藏的工具数。", PlatformPermissions.MCP_HUB_READ,
                    Map.of("projectCode", text("业务系统编码")), List.of("projectCode"))
    );

    private static final Set<String> TOOL_NAMES = TOOLS.stream()
            .map(Tool::name)
            .collect(Collectors.toUnmodifiableSet());

    private McpPlatformGovernanceHubTools() {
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
            case "reachai_my_memory_tree" -> ctx.memories.call(actor, McpPlatformMemoryPort.Operation.TREE, null, Map.of());
            case "reachai_my_memories_list" -> {
                    Map<String, Object> query = new LinkedHashMap<>();
                    query.put("scope", optionalText(arguments, "scope"));
                    query.put("groupId", optionalLong(arguments, "groupId"));
                    query.put("keyword", optionalText(arguments, "keyword"));
                    query.put("limit", boundedInt(arguments, "limit", 50, 100));
                    query.put("offset", nonNegativeInt(arguments, "offset", 0));
                    yield ctx.memories.call(actor, McpPlatformMemoryPort.Operation.LIST, null, query);
                }
            case "reachai_my_memory_get" -> ctx.memories.call(actor, McpPlatformMemoryPort.Operation.GET, requiredLong(arguments, "memoryId"), Map.of());
            case "reachai_my_memory_save" -> {
                    Map<String, Object> memory = memoryFields(arguments);
                    memory.put("content", requiredText(arguments, "content"));
                    memory.put("projectCode", optionalText(arguments, "projectCode"));
                    // The invocation id is the owner's idempotency key, so a retried save keeps a single memory.
                    memory.put("clientRequestId", "platform-ai:" + identity.connectionId() + ":" + invocationId(arguments));
                    yield ctx.memories.call(actor, McpPlatformMemoryPort.Operation.REMEMBER, null, memory);
                }
            case "reachai_my_memory_update" -> {
                    Map<String, Object> memory = memoryFields(arguments);
                    String content = optionalText(arguments, "content");
                    if (content != null) memory.put("content", content);
                    memory.values().removeIf(Objects::isNull);
                    if (memory.isEmpty()) throw new McpDomainException("MCP_PARAMS_INVALID", "nothing to update");
                    yield ctx.memories.call(actor, McpPlatformMemoryPort.Operation.UPDATE, requiredLong(arguments, "memoryId"), memory);
                }
            case "reachai_my_memory_forget" -> ctx.memories.call(actor, McpPlatformMemoryPort.Operation.FORGET, requiredLong(arguments, "memoryId"), Map.of());
            case "reachai_my_memory_group_change" -> {
                    var operation = McpPlatformMemoryPort.Operation.valueOf(enumText(arguments, "operation", Set.of("CREATE_GROUP", "UPDATE_GROUP", "DELETE_GROUP", "ADD_PROJECT")));
                    Map<String, Object> group = new LinkedHashMap<>();
                    if (operation == McpPlatformMemoryPort.Operation.CREATE_GROUP || operation == McpPlatformMemoryPort.Operation.UPDATE_GROUP) {
                        group.put("name", optionalText(arguments, "name"));
                        group.put("kind", arguments.containsKey("kind") ? enumText(arguments, "kind", Set.of("PREFERENCE", "NOTE")) : null);
                    }
                    if (operation == McpPlatformMemoryPort.Operation.CREATE_GROUP || operation == McpPlatformMemoryPort.Operation.ADD_PROJECT) {
                        group.put("projectCode", optionalText(arguments, "projectCode"));
                    }
                    Long groupId = operation == McpPlatformMemoryPort.Operation.UPDATE_GROUP || operation == McpPlatformMemoryPort.Operation.DELETE_GROUP
                            ? requiredLong(arguments, "groupId") : null;
                    yield ctx.memories.call(actor, operation, groupId, group);
                }
            case "reachai_my_memory_export" -> ctx.memories.call(actor, McpPlatformMemoryPort.Operation.EXPORT, null, Map.of());
            case "reachai_my_ai_connections" -> ResponseEntity.ok(ctx.connections.list(actor));
            case "reachai_my_ai_connection_revoke" -> ResponseEntity.ok(ctx.connections.revoke(actor, requiredLong(arguments, "connectionId")));
            case "reachai_my_ai_calls" -> ResponseEntity.ok(ctx.callRecords.recent(actor, boundedInt(arguments, "limit", 200, 500)));
            case "reachai_platform_services_health" -> ctx.systemStatus.read(identity, McpPlatformSystemStatusPort.Read.SERVICES_HEALTH);
            case "reachai_platform_system_check" -> ctx.systemStatus.read(identity, McpPlatformSystemStatusPort.Read.SYSTEM_CHECK);
            case "reachai_platform_auth_providers" -> ctx.systemStatus.read(identity, McpPlatformSystemStatusPort.Read.AUTH_PROVIDERS);
            case "reachai_personal_memory_identity_links" -> ctx.embed.personalMemoryIdentityLinks(identity,
                        requiredLong(arguments, "bindingId"), nonNegativeInt(arguments, "offset", 0));
            case "reachai_http_egress_hosts_list" -> ctx.reads.listHttpEgressHosts(actor);
            case "reachai_project_resource_grants_get" -> ctx.resourceGrants.getProjectResourceGrants(actor, projectCode(arguments));
            case "reachai_memory_erasure_get" -> ctx.memoryErasures.get(identity, requiredText(arguments, "requestId"));
            case "reachai_memory_erasure_retry" -> ctx.memoryErasures.retry(identity, requiredText(arguments, "requestId"));
            case "reachai_memory_erasure_request_create" -> {
                    Map<String, Object> command = new LinkedHashMap<>();
                    for (String field : List.of("confirmation", "tenantId", "runtimeUserId", "clientRequestId", "reasonCode", "referenceId")) {
                        command.put(field, requiredText(arguments, field));
                    }
                    yield ctx.memoryErasures.request(identity, command, invocationId(arguments));
                }
            case "reachai_memory_erasure_execute_approved_create" -> ctx.memoryErasures.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_platform_approval_status" -> ResponseEntity.ok(McpPlatformDecisions.status(ctx.approvals, identity, arguments));
            case "reachai_platform_approval_group" -> ResponseEntity.ok(McpPlatformDecisions.group(ctx.approvals, identity, arguments));
            case "reachai_platform_approvals_list" -> ResponseEntity.ok(ctx.approvals.findRequests(identity,
                        arguments.containsKey("invocationId") ? invocationId(arguments) : null));
            case "reachai_tool_acl_list" -> ctx.toolAcl.page(actor, Math.max(1, nonNegativeInt(arguments, "current", 1)),
                        Math.max(1, boundedInt(arguments, "size", 20, 100)), optionalText(arguments, "roleCode"),
                        optionalText(arguments, "targetKind") == null ? null : enumText(arguments, "targetKind", Set.of("TOOL", "ALL")));
            case "reachai_tool_acl_roles" -> ctx.toolAcl.roles(actor);
            case "reachai_tool_acl_explain" -> {
                String code = optionalText(arguments, "projectCode");
                Long id = optionalLong(arguments, "projectId");
                if (code != null && id == null) {
                    id = projectIdForCode(ctx, actor, arguments, code);
                }
                yield ctx.toolAcl.explain(actor, stringList(arguments, "roles", 20), aclTargets(arguments), id, code);
            }
            case "reachai_tool_acl_request_change" -> ctx.toolAclChanges.request(identity,
                        ControlToolAclPlatformOperations.Operation.valueOf(enumText(arguments, "operation", Set.of("CREATE", "UPDATE", "TOGGLE", "DELETE"))),
                        optionalLong(arguments, "aclId"), aclRule(arguments), invocationId(arguments));
            case "reachai_tool_acl_execute_approved_change" -> ctx.toolAclChanges.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_tool_acl_request_batch_grant" -> {
                    Map<String, Object> command = new LinkedHashMap<>();
                    for (String key : List.of("roleCode", "projectId", "projectCode", "permission", "note", "targets")) {
                        if (arguments.containsKey(key)) command.put(key, arguments.get(key));
                    }
                    yield ctx.toolAclChanges.requestBatch(identity, command, invocationId(arguments));
                }
            case "reachai_accounts_list" -> ctx.accounts.users(identity, optionalText(arguments, "keyword"), boundedInt(arguments, "limit", 100, 500));
            case "reachai_roles_list" -> ctx.accounts.read(identity, McpPlatformAccountPort.Operation.ROLES, Map.of());
            case "reachai_permissions_list" -> ctx.accounts.read(identity, McpPlatformAccountPort.Operation.PERMISSIONS, Map.of());
            case "reachai_account_audit_events" -> {
                    Map<String, Object> query = new LinkedHashMap<>();
                    query.put("eventType", optionalText(arguments, "eventType")); query.put("targetType", optionalText(arguments, "targetType"));
                    query.put("limit", boundedInt(arguments, "limit", 100, 500));
                    yield ctx.accounts.read(identity, McpPlatformAccountPort.Operation.AUDIT_EVENTS, query);
                }
            case "reachai_account_request_change" -> ctx.accounts.request(identity,
                        McpPlatformAccountService.Change.valueOf(enumText(arguments, "operation", Set.of("UPDATE_USER", "REVOKE_SESSIONS", "REPLACE_GRANTS", "CREATE_ROLE", "UPDATE_ROLE"))),
                        optionalLong(arguments, "targetId"), objectArgument(arguments, "fields"), invocationId(arguments));
            case "reachai_account_execute_approved_change" -> ctx.accounts.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_business_users" -> {
                    Map<String, Object> query = new LinkedHashMap<>();
                    query.put("current", boundedInt(arguments, "current", 1, 1_000_000));
                    query.put("size", boundedInt(arguments, "size", 20, 200));
                    query.put("tenantId", Objects.requireNonNullElse(optionalText(arguments, "tenantId"), "default"));
                    query.put("keyword", optionalText(arguments, "keyword"));
                    query.put("status", optionalText(arguments, "status"));
                    yield ctx.identityMappings.read(identity, McpPlatformIdentityPort.Operation.BUSINESS_USERS, null, query);
                }
            case "reachai_business_user_identities" -> ctx.identityMappings.read(identity, McpPlatformIdentityPort.Operation.BUSINESS_USER_IDENTITIES,
                        requiredLong(arguments, "businessUserId"), Map.of());
            case "reachai_identity_mapping_request_change" -> ctx.identityMappings.request(identity,
                        McpPlatformIdentityMappingService.Change.valueOf(enumText(arguments, "operation", Set.of("BUSINESS_IDENTITY_SAVE"))),
                        optionalLong(arguments, "targetId"), objectArgument(arguments, "fields"), invocationId(arguments));
            case "reachai_identity_mapping_execute_approved_change" -> ctx.identityMappings.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_a2a_overview", "reachai_a2a_publications_list", "reachai_a2a_publication_get", "reachai_a2a_remote_agents_list",
                     "reachai_a2a_remote_agent_get", "reachai_a2a_tasks_list", "reachai_a2a_task_get", "reachai_a2a_task_payload",
                     "reachai_a2a_principals_list", "reachai_a2a_principal_get", "reachai_a2a_trust_profiles_list", "reachai_a2a_trust_profile_get",
                     "reachai_a2a_credentials_list", "reachai_a2a_credential_get" -> a2aRead(ctx, actor, name, arguments);
            case "reachai_mcp_overview", "reachai_mcp_usage", "reachai_mcp_call_logs", "reachai_mcp_call_log_get", "reachai_mcp_employee_connections",
                     "reachai_mcp_employee_write_approvals", "reachai_mcp_employee_write_approval_get", "reachai_run_conversations",
                     "reachai_run_conversation_get", "reachai_mcp_usage_cost", "reachai_mcp_usage_routes", "reachai_mcp_usage_evidence",
                     "reachai_mcp_employee_access_by_project" -> opsRead(ctx, actor, name, arguments);
            case "reachai_mcp_usage_activity" -> ctx.activityReads.report(
                        actor, arguments.containsKey("days") ? boundedInt(arguments, "days", 30, 90) : null,
                        optionalText(arguments, "projectCode"));
            case "reachai_mcp_usage_activity_insights" -> ctx.activityReads.insights(actor, projectCode(arguments));
            case "reachai_mcp_usage_activity_settings" -> ctx.activityReads.setting(actor, projectCode(arguments));
            case "reachai_mcp_employee_connection_revoke" -> ctx.opsReads.revokeEmployeeConnection(actor, requiredLong(arguments, "connectionId"));
            case "reachai_mcp_publications_list" -> {
                    Map<String, Object> query = new LinkedHashMap<>();
                    query.put("search", optionalText(arguments, "search")); query.put("state", optionalText(arguments, "state"));
                    query.put("limit", boundedInt(arguments, "limit", 50, 100)); query.put("offset", nonNegativeInt(arguments, "offset", 0));
                    yield ctx.mcpPublications.read(actor, McpPlatformPublicationPort.Read.LIST, null, query);
                }
            case "reachai_mcp_publication_get" -> ctx.mcpPublications.read(actor, McpPlatformPublicationPort.Read.DETAIL, requiredLong(arguments, "publicationId"), Map.of());
            case "reachai_mcp_publication_revisions" -> ctx.mcpPublications.read(actor, McpPlatformPublicationPort.Read.REVISIONS, requiredLong(arguments, "publicationId"), Map.of());
            case "reachai_mcp_publication_resolve_preview" -> ctx.mcpPublications.read(actor, McpPlatformPublicationPort.Read.RESOLVE_PREVIEW, requiredLong(arguments, "publicationId"), Map.of());
            case "reachai_mcp_publication_precheck" -> ctx.mcpPublications.read(actor, McpPlatformPublicationPort.Read.PRECHECK, requiredLong(arguments, "publicationId"), Map.of());
            case "reachai_mcp_publication_clients" -> ctx.mcpPublications.read(actor, McpPlatformPublicationPort.Read.CLIENTS, requiredLong(arguments, "publicationId"), Map.of());
            case "reachai_mcp_publication_employee_access" -> ctx.mcpPublications.read(actor, McpPlatformPublicationPort.Read.EMPLOYEE_ACCESS, requiredLong(arguments, "publicationId"), Map.of());
            case "reachai_mcp_publication_create", "reachai_mcp_publication_rename" -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("name", requiredText(arguments, "name")); body.put("description", optionalText(arguments, "description"));
                    yield "reachai_mcp_publication_create".equals(name)
                            ? ctx.mcpPublications.draft(actor, McpPlatformPublicationPort.Draft.CREATE, null, null, body)
                            : ctx.mcpPublications.draft(actor, McpPlatformPublicationPort.Draft.RENAME, requiredLong(arguments, "publicationId"), null, body);
                }
            case "reachai_mcp_publication_add_item" -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("sourceKind", enumText(arguments, "sourceKind", Set.of("CAPABILITY", "HTTP_API", "WORKFLOW"))); body.put("sourceRef", requiredText(arguments, "sourceRef"));
                    for (String field : List.of("alias", "descriptionOverride", "riskLevelOverride")) body.put(field, optionalText(arguments, field));
                    yield ctx.mcpPublications.draft(actor, McpPlatformPublicationPort.Draft.ADD_ITEM, requiredLong(arguments, "publicationId"), null, body);
                }
            case "reachai_mcp_publication_add_items_batch" -> {
                    if (!(arguments.get("items") instanceof List<?> rawItems) || rawItems.isEmpty() || rawItems.size() > 500) {
                        throw new McpDomainException("MCP_PARAMS_INVALID", "items must contain 1 to 500 entries");
                    }
                    List<Map<String, Object>> normalizedItems = new ArrayList<>(rawItems.size());
                    for (Object rawItem : rawItems) {
                        if (!(rawItem instanceof Map<?, ?> row)) {
                            throw new McpDomainException("MCP_PARAMS_INVALID", "each item must be an object");
                        }
                        Map<String, Object> rowArgs = new LinkedHashMap<>();
                        row.forEach((k, v) -> rowArgs.put(String.valueOf(k), v));
                        if (!Set.of("sourceKind", "sourceRef", "alias", "descriptionOverride", "riskLevelOverride").containsAll(rowArgs.keySet())) {
                            throw new McpDomainException("MCP_PARAMS_INVALID", "items contains unsupported fields");
                        }
                        Map<String, Object> itemBody = new LinkedHashMap<>();
                        itemBody.put("sourceKind", enumText(rowArgs, "sourceKind", Set.of("CAPABILITY", "HTTP_API", "WORKFLOW")));
                        itemBody.put("sourceRef", requiredText(rowArgs, "sourceRef"));
                        for (String field : List.of("alias", "descriptionOverride", "riskLevelOverride")) {
                            String val = optionalText(rowArgs, field);
                            if (val != null) itemBody.put(field, val);
                        }
                        normalizedItems.add(itemBody);
                    }
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("items", normalizedItems);
                    Boolean skipExisting = optionalBoolean(arguments, "skipExisting");
                    if (skipExisting != null) body.put("skipExisting", skipExisting);
                    yield ctx.mcpPublications.draft(actor, McpPlatformPublicationPort.Draft.ADD_ITEMS_BATCH,
                            requiredLong(arguments, "publicationId"), null, body);
                }
            case "reachai_mcp_publication_remove_item" -> ctx.mcpPublications.draft(actor, McpPlatformPublicationPort.Draft.REMOVE_ITEM,
                        requiredLong(arguments, "publicationId"), requiredLong(arguments, "itemId"), Map.of());
            case "reachai_mcp_publication_request_change" -> ctx.mcpPublicationChanges.request(identity,
                        McpPlatformPublicationPort.Change.valueOf(enumText(arguments, "operation",
                                Set.of("PUBLISH", "SUSPEND", "RESUME", "ARCHIVE", "ROLLBACK", "EMPLOYEE_ACCESS", "CLIENT_UPDATE", "CLIENT_REVOKE"))),
                        requiredLong(arguments, "publicationId"), optionalLong(arguments, "targetId"), objectArgument(arguments, "fields"),
                        invocationId(arguments));
            case "reachai_mcp_publication_execute_approved_change" -> ctx.mcpPublicationChanges.execute(identity, requiredText(arguments, "approvalId"));
            default -> throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform tool");
        };
    }

    private static Map<String, Object> memoryFields(Map<String, Object> args) {
        Map<String, Object> memory = new LinkedHashMap<>();
        memory.put("title", optionalText(args, "title"));
        memory.put("type", args.containsKey("type") ? enumText(args, "type", Set.of("PREFERENCE", "RULE", "FACT", "NOTE")) : null);
        memory.put("tags", args.containsKey("tags") ? stringList(args, "tags", 10) : null);
        memory.put("groupId", optionalLong(args, "groupId"));
        return memory;
    }

    private static List<Map<String, String>> aclTargets(Map<String, Object> args) {
        if (!(args.get("targets") instanceof List<?> values) || values.isEmpty() || values.size() > 50) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "targets must list 1 to 50 tools");
        }
        List<Map<String, String>> result = new ArrayList<>();
        for (Object value : values) {
            if (!(value instanceof Map<?, ?> target) || !Set.of("kind", "name").containsAll(target.keySet())
                    || !(target.get("name") instanceof String name) || name.isBlank() || name.length() > 256
                    || !(target.get("kind") instanceof String kind) || !Set.of("TOOL", "ALL").contains(kind)) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "targets contains an invalid tool");
            }
            Map<String, String> ref = new LinkedHashMap<>();
            ref.put("kind", kind);
            ref.put("name", name);
            result.add(ref);
        }
        return result;
    }

    private static Map<String, Object> aclRule(Map<String, Object> args) {
        return objectArgument(args, "rule");
    }

    private static ResponseEntity<?> opsRead(McpPlatformProtocolService ctx, PlatformAuthenticatedSession actor, String name, Map<String, Object> arguments) {
        Map<String, Object> query = new LinkedHashMap<>();
        if ("reachai_mcp_call_logs".equals(name) && arguments.containsKey("direction")) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "MCP call logs do not accept a direction filter");
        }
        for (String key : List.of("projectCode", "agentId", "keyword", "state", "toolName", "errorCategory")) query.put(key, optionalText(arguments, key));
        query.put("days", boundedInt(arguments, "days", 7, 90));
        query.put("limit", boundedInt(arguments, "limit", 50, "reachai_mcp_call_logs".equals(name) ? 500 : "reachai_run_conversations".equals(name) ? 100 : 200));
        query.put("offset", nonNegativeInt(arguments, "offset", 0));
        query.put("publicationId", optionalLong(arguments, "publicationId"));
        query.put("connectionId", optionalLong(arguments, "connectionId"));
        query.put("success", optionalBoolean(arguments, "success"));
        query.put("problemsOnly", Boolean.TRUE.equals(optionalBoolean(arguments, "problemsOnly")));
        return switch (name) {
            case "reachai_mcp_overview" -> ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.MCP_OVERVIEW, null, query);
            case "reachai_mcp_usage" -> ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.MCP_USAGE, null, query);
            case "reachai_mcp_usage_evidence" -> {
                String kind = requiredText(arguments, "kind");
                if (arguments.get("days") == null) throw new McpDomainException("MCP_PARAMS_INVALID", "days is required");
                if (!Set.of("CALL", "ASSISTANT", "APPROVAL", "CHAT").contains(kind)
                        || ("CHAT".equals(kind) && arguments.containsKey("toolName"))) {
                    throw new McpDomainException("MCP_PARAMS_INVALID", "invalid usage kind or tool filter");
                }
                query.put("projectCode", projectCode(arguments));
                query.put("kind", kind);
                query.put("asOf", requiredLong(arguments, "asOf"));
                query.put("failures", Boolean.TRUE.equals(optionalBoolean(arguments, "failures")));
                yield ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.MCP_USAGE_EVIDENCE, null, query);
            }
            case "reachai_mcp_usage_cost" -> ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.MCP_USAGE_COST, null, query);
            case "reachai_mcp_usage_routes" -> ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.MCP_USAGE_ROUTES, null, query);
            case "reachai_mcp_employee_access_by_project" -> {
                    query.put("projectCode", projectCode(arguments));
                    yield ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.EMPLOYEE_ACCESS_BY_PROJECT, null, query);
                }
            case "reachai_mcp_call_logs" -> ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.MCP_CALL_LOGS, null, query);
            case "reachai_mcp_call_log_get" -> ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.MCP_CALL_LOG, String.valueOf(requiredLong(arguments, "callLogId")), query);
            case "reachai_mcp_employee_connections" -> ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.EMPLOYEE_CONNECTIONS, null, query);
            case "reachai_mcp_employee_write_approvals" -> ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.EMPLOYEE_WRITE_APPROVALS, null, query);
            case "reachai_mcp_employee_write_approval_get" -> ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.EMPLOYEE_WRITE_APPROVAL,
                    String.valueOf(requiredLong(arguments, "approvalId")), query);
            case "reachai_run_conversations" -> ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.CONVERSATIONS, null, query);
            default -> ctx.opsReads.read(actor, McpPlatformOpsReadPort.Read.CONVERSATION, requiredText(arguments, "sessionId"), query);
        };
    }

    private static ResponseEntity<?> a2aRead(McpPlatformProtocolService ctx, PlatformAuthenticatedSession actor, String name, Map<String, Object> arguments) {
        Map<String, Object> query = new LinkedHashMap<>();
        for (String key : List.of("search", "status", "health", "direction", "state")) query.put(key, optionalText(arguments, key));
        query.put("limit", boundedInt(arguments, "limit", 50, 200));
        query.put("offset", nonNegativeInt(arguments, "offset", 0));
        query.put("publicationId", optionalLong(arguments, "publicationId"));
        query.put("remoteAgentId", optionalLong(arguments, "remoteAgentId"));
        return switch (name) {
            case "reachai_a2a_overview" -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.OVERVIEW, null, null, query);
            case "reachai_a2a_publications_list" -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.PUBLICATIONS, null, null, query);
            case "reachai_a2a_publication_get" -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.PUBLICATION, String.valueOf(requiredLong(arguments, "publicationId")), null, query);
            case "reachai_a2a_remote_agents_list" -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.REMOTE_AGENTS, null, null, query);
            case "reachai_a2a_remote_agent_get" -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.REMOTE_AGENT, String.valueOf(requiredLong(arguments, "remoteAgentId")), null, query);
            case "reachai_a2a_tasks_list" -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.TASKS, null, null, query);
            case "reachai_a2a_task_get" -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.TASK, requiredText(arguments, "taskId"), null, query);
            case "reachai_a2a_task_payload" -> ctx.a2a.read(actor, "ARTIFACT".equals(enumText(arguments, "kind", Set.of("MESSAGE", "ARTIFACT")))
                    ? McpPlatformA2aReadPort.Read.ARTIFACT_PAYLOAD : McpPlatformA2aReadPort.Read.MESSAGE_PAYLOAD,
                    requiredText(arguments, "taskId"), requiredText(arguments, "itemId"), query);
            case "reachai_a2a_principals_list" -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.PRINCIPALS, null, null, query);
            case "reachai_a2a_principal_get" -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.PRINCIPAL, String.valueOf(requiredLong(arguments, "principalId")), null, query);
            case "reachai_a2a_trust_profiles_list" -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.TRUST_PROFILES, null, null, query);
            case "reachai_a2a_trust_profile_get" -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.TRUST_PROFILE, String.valueOf(requiredLong(arguments, "trustProfileId")), null, query);
            case "reachai_a2a_credentials_list" -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.CREDENTIALS, null, null, query);
            default -> ctx.a2a.read(actor, McpPlatformA2aReadPort.Read.CREDENTIAL, String.valueOf(requiredLong(arguments, "credentialId")), null, query);
        };
    }
}
