package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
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

/** Workflow authoring, trials, releases, credentials, debug sessions, and Agent lifecycle/draft/publish Platform MCP tools. */
final class McpPlatformWorkflowAgentTools {

    // Keep discovery and the permitted field set together. Runtime applies the typed draft request.
    private static final Map<String, Object> AGENT_DRAFT_FIELDS = agentDraftFields();

    private static Map<String, Object> agentDraftFields() {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (String name : List.of("systemPrompt", "modelInstanceId", "policyProfile", "toolCatalogMode")) {
            fields.put(name, Map.of("type", "string"));
        }
        fields.put("configJson", Map.of("type", "string", "description",
                "完整配置 JSON。businessDiscovery.scope.modules 仅接受 project-module:<moduleKey>，从 reachai_project_business_resources_get 核对主归属。不可伪造 pins。"));
        for (String name : List.of("maxPlanSteps", "maxWorkflowCalls", "maxReplans", "totalTimeoutMs", "workflowTimeoutMs", "pageBridgeTimeoutMs")) {
            fields.put(name, Map.of("type", "integer", "minimum", name.equals("maxReplans") ? 0 : 1));
        }
        fields.put("parallelReadOnly", Map.of("type", "boolean"));
        for (String name : List.of("tools", "skills", "remoteAgents")) {
            fields.put(name, Map.of("type", "array", "items", Map.of("type", "object")));
        }
        fields.put("memory", Map.of("type", "object", "properties", Map.of(
                "sessionMemoryEnabled", Map.of("type", "boolean"), "sessionMemoryWindow", Map.of("type", "integer"),
                "personalMemoryRead", Map.of("type", "boolean"), "personalMemoryWrite", Map.of("type", "string"))));
        return java.util.Collections.unmodifiableMap(fields);
    }

    private static Map<String, Object> creationSlug() {
        return Map.of("type", "string", "description", "全局唯一标识，2–128 位，首位须为字母或数字",
                "pattern", "^[A-Za-z0-9][A-Za-z0-9_-]{1,127}$");
    }

    static final List<Tool> TOOLS = List.of(
            new Tool("reachai_workflow_runtime_validate", "按运行时规则校验一个 Workflow 定义（可传未保存的 GraphSpec），只校验不保存。",
                    PlatformPermissions.WORKFLOW_READ, Map.of("workflowId", text("Workflow 标识"), "graphSpecJson", text("要校验的 GraphSpec JSON，不填用已保存的"),
                    "executionEngine", text("执行引擎"), "defaultModelInstanceId", text("默认模型实例"), "projectCode", text("项目编码，未传 workflowId 时必填")), List.of()),
            new Tool("reachai_workflow_credentials", "列出 Workflow 运行时凭据（只返回打码后的密钥预览）；传项目时包含该项目和全局凭据。",
                    PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, Map.of("projectId", integer("项目编号"), "projectCode", text("项目编码")), List.of()),
            new Tool("reachai_workflow_credential_create", "新建一个 Workflow 运行时凭据。新凭据在被连接或 Workflow 引用前不会被使用。结果未知时先列出凭据，不要直接重试。",
                    PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, Map.of("name", text("名称"),
                    "type", Map.of("type", "string", "enum", List.of("BEARER", "BASIC", "API_KEY_HEADER", "API_KEY_QUERY", "CUSTOM_HEADERS"), "description", "类型"),
                    "scope", Map.of("type", "string", "enum", List.of("PROJECT", "GLOBAL"), "description", "范围，默认 PROJECT"),
                    "projectId", integer("项目编号"), "projectCode", text("项目编码"), "credentialRef", text("引用标识，不填自动生成"),
                    "secret", McpPlatformInputSchemas.credential()), List.of("name", "type", "secret"), false),
            new Tool("reachai_workflow_credential_request_change", "申请本人审核一次凭据修改：UPDATE 修改名称、类型、范围或项目并可更换密钥（未传的沿用当前值，换类型必须同时给新密钥），DISABLE 停用凭据（引用它的调用会失败）。审核单只保存密钥指纹，执行时须再次提供同一密钥。",
                    PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, Map.of("operation", Map.of("type", "string", "enum", List.of("UPDATE", "DISABLE"), "description", "操作"),
                    "credentialId", integer("凭据编号"), "projectId", integer("项目凭据所属项目编号；全局凭据不填"), "projectCode", text("项目凭据所属项目编码；全局凭据不填"),
                    "fields", Map.of("type", "object", "additionalProperties", false, "description", "UPDATE 时要改的字段",
                            "properties", Map.of("name", text("名称"), "type", text("类型"), "scope", text("PROJECT 或 GLOBAL"), "projectId", integer("项目编号"), "projectCode", text("项目编码"))),
                    "secret", McpPlatformInputSchemas.credential(), "invocationId", text("本次申请的小写 UUID")),
                    List.of("operation", "credentialId", "invocationId"), false),
            new Tool("reachai_workflow_credential_execute_approved_change", "执行本人已批准的一次凭据修改；更换密钥时须提供与审核时相同的密钥，凭据已变化时拒绝。结果未知时查询原审批并重新读取，不新建申请重试。",
                    PlatformPermissions.WORKFLOW_CREDENTIAL_MANAGE, Map.of("approvalId", text("已批准的审批标识"), "secret", McpPlatformInputSchemas.credential()), List.of("approvalId"), false),
            new Tool("reachai_workflow_debug_session_get", "读取一个 Studio 调试会话的状态、步骤和待处理交互；传会话标识或创建键其一。",
                    PlatformPermissions.WORKFLOW_DEBUG, Map.of("sessionId", text("调试会话标识"), "creationKey", text("创建键")), List.of()),
            new Tool("reachai_workflow_debug_session_cancel", "取消一个进行中的 Studio 调试会话。",
                    PlatformPermissions.WORKFLOW_DEBUG, Map.of("sessionId", text("调试会话标识")), List.of("sessionId"), false),
            new Tool("reachai_agent_knowledge_qa_prepare", "按模板在 Agent 所在项目创建一个知识问答 Workflow（不挂到 Agent，之后可在 Agent 草稿里加入）。需要该项目的 Agent 编辑、Workflow 发布和知识读取权限。结果未知时先查看项目 Workflow，不要直接重试。",
                    PlatformPermissions.AGENT_WRITE, Map.of("agentId", text("Agent 标识"), "knowledgeBaseCode", text("知识库编码"),
                    "knowledgeBaseName", text("知识库名称"), "modelInstanceId", text("模型实例，不填用默认")), List.of("agentId", "knowledgeBaseCode"), false),
            new Tool("reachai_agent_workflow_request_publish", "申请本人审核一次 Agent 线上配置发布：PUBLISH_LATEST 把线上配置里的 Workflow 都换成最新发布版本；KNOWLEDGE_QA 创建知识问答 Workflow 并直接挂到 Agent 上发布。审核单冻结 Agent 线上配置和各 Workflow 版本，期间有变化则拒绝执行。",
                    PlatformPermissions.AGENT_PUBLISH, Map.of("operation", Map.of("type", "string", "enum", List.of("PUBLISH_LATEST", "KNOWLEDGE_QA"), "description", "操作"),
                    "agentId", text("Agent 标识"), "knowledgeBaseCode", text("KNOWLEDGE_QA 时的知识库编码"), "knowledgeBaseName", text("知识库名称"),
                    "modelInstanceId", text("模型实例，不填用默认"), "invocationId", text("本次申请的小写 UUID")), List.of("operation", "agentId", "invocationId"), false),
            new Tool("reachai_agent_workflow_execute_approved_publish", "执行本人已批准的一次 Agent 线上配置发布，发布人记为当前账号。结果未知时查询原审批并重新读取 Workflow 版本状态，不新建申请重试。",
                    PlatformPermissions.AGENT_PUBLISH, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_page_workflow_delivery_request", "申请本人审核一次页面 Workflow 交付：把已验收的页面 Workflow 工程任务生成的 Workflow 发布，并可挂到 Agent 上。需要项目的 Workflow 发布权限，挂 Agent 还要 Agent 发布权限。审核单冻结交付请求和所用的工程结果。",
                    PlatformPermissions.WORKFLOW_PUBLISH, Map.of("projectCode", text("项目编码"), "taskId", text("页面 Workflow 工程任务标识"),
                    "pageKey", text("页面标识，须与任务一致"), "version", text("发布版本号，默认 v1.0.0"), "agentId", text("要挂到的 Agent"),
                    "modelInstanceId", text("模型实例"), "replaceWorkflowId", text("要替换的旧 Workflow"), "invocationId", text("本次申请的小写 UUID")),
                    List.of("projectCode", "taskId", "invocationId"), false),
            new Tool("reachai_page_workflow_delivery_execute_approved", "执行本人已批准的一次页面 Workflow 交付，发布人记为当前账号。结果未知时查询原审批并查看已发布 Workflow，不新建申请重试。",
                    PlatformPermissions.WORKFLOW_PUBLISH, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_agent_request_lifecycle_change", "申请本人审核启用、停用或删除一个 Agent，与 Agent 列表上的开关和删除相同。停用后用户不能再使用它，删除不能恢复，所以要本人批准。",
                    PlatformPermissions.AGENT_WRITE, Map.of("operation", Map.of("type", "string", "enum", List.of("ENABLE", "DISABLE", "DELETE"), "description", "操作"),
                    "agentId", text("Agent 标识"), "invocationId", text("本次申请的小写 UUID")), List.of("operation", "agentId", "invocationId"), false),
            new Tool("reachai_agent_execute_approved_lifecycle_change", "执行本人已批准的一次 Agent 启停或删除；Agent 已被改动时拒绝。结果未知时查询原审批并重新读取 Agent，不新建申请重试。",
                    PlatformPermissions.AGENT_WRITE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_workflows_list", "按项目查询 Workflow；项目范围账号需要提供项目编号或项目编码。",
                    PlatformPermissions.WORKFLOW_READ, Map.of(
                    "projectId", integer("项目编号"), "projectCode", text("项目编码"),
                    "workflowKind", text("Workflow 类型"), "status", text("状态")), List.of()),
            new Tool("reachai_workflow_get", "读取一个 Workflow 的当前状态和配置。",
                    PlatformPermissions.WORKFLOW_READ, Map.of("workflowId", text("Workflow 标识")), List.of("workflowId")),
            new Tool("reachai_workflow_versions", "读取 Workflow 发布版本与发布者，发布响应未知时按原版本标识核对，不重新执行。",
                    PlatformPermissions.WORKFLOW_READ, Map.of("workflowId", text("Workflow 标识")), List.of("workflowId")),
            new Tool("reachai_workflow_working_copy", "读取 Workflow 当前工作副本，供人员和 AI 查看同一草稿。",
                    PlatformPermissions.WORKFLOW_READ, Map.of("workflowId", text("Workflow 标识")), List.of("workflowId")),
            new Tool("reachai_workflow_node_types", "查看 Workflow 节点类型及其支持情况，辅助构造 GraphSpec。",
                    PlatformPermissions.WORKFLOW_READ, Map.of(), List.of()),
            new Tool("reachai_workflow_trial_read_only", "真实试运行已保存的 Workflow 草稿，只允许服务端确认的只读节点。先读取工作副本并使用其 revision；同一连接的 trialId 最多派发一次，结果未知时查询试运行状态。使用项目测试身份，不冒充业务用户。",
                    PlatformPermissions.WORKFLOW_DEBUG, Map.of("workflowId", text("Workflow 标识"),
                    "trialId", text("本次试运行的唯一小写 UUID"), "expectedRevision", text("已保存工作副本的 revision"),
                    "inputParams", McpPlatformInputSchemas.dynamic("依照目标 Workflow 的输入契约填入，不要猜字段名"),
                    "message", Map.of("type", "string", "maxLength", 4000, "description", "可选的用户输入")),
                    List.of("workflowId", "trialId", "expectedRevision", "inputParams"), false),
            new Tool("reachai_workflow_trial_status", "按原 trialId 查询本连接试运行的状态；未查到记录不证明原请求不会继续派发。",
                    PlatformPermissions.WORKFLOW_DEBUG, Map.of("workflowId", text("Workflow 标识"),
                    "trialId", text("原试运行 UUID")), List.of("workflowId", "trialId")),
            new Tool("reachai_workflow_request_publish", "申请发布已保存的 Workflow，由本人审核完整定义、固定后的业务契约和线上版本；申请不会发布。创建响应未知时按原 invocationId 查审批。",
                    PlatformPermissions.WORKFLOW_PUBLISH, Map.of("workflowId", text("Workflow 标识"), "baseRevision", text("工作副本 revision"),
                    "version", text("发布版本，至多 64 字符"), "note", Map.of("type", "string", "maxLength", 4000), "invocationId", text("本次申请的小写 UUID")),
                    List.of("workflowId", "baseRevision", "version", "invocationId"), false),
            new Tool("reachai_workflow_request_rollback", "申请本人审核一次 Workflow 回滚到历史发布版本。先读取工作副本 revision 和发布历史；冻结目标版本的 GraphSpec 摘要、当前线上版本和修订。申请不会改变线上版本。",
                    PlatformPermissions.WORKFLOW_ROLLBACK, Map.of("workflowId", text("Workflow 标识"), "versionId", integer("要恢复为线上的历史版本编号"),
                    "baseRevision", text("工作副本 revision"), "invocationId", text("本次申请的小写 UUID")),
                    List.of("workflowId", "versionId", "baseRevision", "invocationId"), false),
            new Tool("reachai_workflow_execute_approved_rollback", "执行本人已批准的一次 Workflow 回滚；版本、线上版本或修订变化时拒绝。结果未知时查询原审批和发布历史，不新建申请重试。",
                    PlatformPermissions.WORKFLOW_ROLLBACK, Map.of("approvalId", text("已批准的回滚审批标识")), List.of("approvalId"), false),
            new Tool("reachai_workflow_execute_approved_publish", "执行本人已批准的一次 Workflow 发布；只消费原连接审批，内容或来源变化时拒绝。结果未知先查询原审批和 Workflow 发布版本。",
                    PlatformPermissions.WORKFLOW_PUBLISH, Map.of("approvalId", text("已批准的发布审批标识")), List.of("approvalId"), false),
            new Tool("reachai_workflow_page_assistant_context", "读取把已发布页面助手同步到项目页面副驾驶前需要确认的状态：目标 Agent 是否存在、其修订、线上配置和是否已接入。与 Workflow Studio「同步到页面副驾驶」使用同一入口。",
                    PlatformPermissions.WORKFLOW_WRITE, Map.of("workflowId", text("PAGE_ASSISTANT 类型的 Workflow 标识")), List.of("workflowId")),
            new Tool("reachai_workflow_page_assistant_request_sync", "申请本人审核一次页面助手同步。先读取同步上下文：目标已存在时提交其 revision，尚未创建时提交 createTarget=true。冻结目标、修订与 Workflow 线上版本；申请不会改变页面副驾驶。",
                    PlatformPermissions.WORKFLOW_WRITE, Map.of("workflowId", text("Workflow 标识"),
                    "baseRevision", text("同步上下文中的 revision；目标不存在时不传"),
                    "createTarget", Map.of("type", "boolean", "description", "目标页面副驾驶尚未创建时为 true"),
                    "modelInstanceId", text("可选，指定启用的 LLM 模型实例"),
                    "replaceWorkflowId", text("可选，要替换的同页面旧页面助手 Workflow 标识"),
                    "invocationId", text("本次申请的小写 UUID")), List.of("workflowId", "invocationId"), false),
            new Tool("reachai_workflow_page_assistant_execute_approved_sync", "执行本人已批准的一次页面助手同步。目标、修订或 Workflow 线上版本变化时拒绝；结果未知时查询原审批并重新读取同步上下文，不新建申请重试。",
                    PlatformPermissions.WORKFLOW_WRITE, Map.of("approvalId", text("已批准的同步审批标识")), List.of("approvalId"), false),
            new Tool("reachai_workflows_search", "按关键词、项目、类型和状态分页搜索 Workflow；项目范围账号需要提供项目编号或项目编码。",
                    PlatformPermissions.WORKFLOW_READ, Map.of("projectId", integer("项目编号"), "projectCode", text("项目编码"),
                    "workflowKind", text("Workflow 类型"), "status", text("状态"), "keyword", text("搜索词"),
                    "current", integer("页码，从 1 开始"), "size", integer("每页数量，1–100")), List.of()),
            new Tool("reachai_workflow_validate_release", "按发布规则校验 Workflow 当前工作副本，返回错误与警告；不保存也不发布，与 Studio 发布前校验相同。",
                    PlatformPermissions.WORKFLOW_WRITE, Map.of("workflowId", text("Workflow 标识")), List.of("workflowId")),
            new Tool("reachai_workflow_agent_references", "查看哪些 Agent 引用了此 Workflow 及其固定版本；无权读取的项目只计数，不返回详情。",
                    PlatformPermissions.WORKFLOW_READ, Map.of("workflowId", text("Workflow 标识")), List.of("workflowId")),
            new Tool("reachai_agent_statistics", "读取 Agent 数量与状态统计；项目范围账号需要提供项目编号或项目编码。",
                    PlatformPermissions.AGENT_READ, Map.of("projectId", integer("项目编号"), "projectCode", text("项目编码")), List.of()),
            new Tool("reachai_agents_list", "按项目查询 Agent；项目范围账号需要提供项目编号或项目编码。",
                    PlatformPermissions.AGENT_READ, Map.of("projectId", integer("项目编号"), "projectCode", text("项目编码")), List.of()),
            new Tool("reachai_agent_get", "读取一个 Agent 的当前状态和配置。",
                    PlatformPermissions.AGENT_READ, Map.of("agentId", text("Agent 标识")), List.of("agentId")),
            new Tool("reachai_agent_config_versions", "读取 Agent 的草稿与已发布配置版本，包含已绑定的 Workflow、Skill 和策略。",
                    PlatformPermissions.AGENT_READ, Map.of("agentId", text("Agent 标识")), List.of("agentId")),
            new Tool("reachai_agent_config_version_get", "按 Agent 和配置版本 ID 查看历史配置及绑定，用于核对差异，不覆盖草稿。",
                    PlatformPermissions.AGENT_READ, Map.of("agentId", text("Agent 标识"),
                    "configVersionId", integer("配置版本 id，不是版本序号 versionNo")), List.of("agentId", "configVersionId")),
            new Tool("reachai_agent_workflow_freshness", "查看 Agent 线上配置使用的 Workflow 版本及是否有新发布版本，不更改配置。",
                    PlatformPermissions.AGENT_READ, Map.of("agentId", text("Agent 标识")), List.of("agentId")),
            new Tool("reachai_agent_draft_context", "读取人机共享的 Agent 可编辑配置与修订；若尚无草稿则基于当前发布配置。",
                    PlatformPermissions.AGENT_READ, Map.of("agentId", text("Agent 标识")), List.of("agentId")),
            new Tool("reachai_agent_save_draft", "按 revision 保存 Agent 草稿，不发布。能力分组只允许正式业务模块。请先阅读 agent-config，遇到冲突时重读合并。",
                    PlatformPermissions.AGENT_WRITE, Map.of("agentId", text("Agent 标识"), "baseRevision", text("读取草稿上下文得到的修订"),
                    "changes", Map.of("type", "object", "properties", AGENT_DRAFT_FIELDS, "minProperties", 1, "additionalProperties", false,
                            "description", "只传要修改的字段。tools、skills、remoteAgents 分别整组替换，空数组会清空该组。")),
                    List.of("agentId", "baseRevision", "changes"), false),
            new Tool("reachai_agent_copy_version_to_draft", "把指定配置版本复制为草稿，会替换现有草稿；只在用户要求时执行，不发布，并发修改会拒绝。",
                    PlatformPermissions.AGENT_WRITE, Map.of("agentId", text("Agent 标识"),
                    "configVersionId", integer("要复制的配置版本编号"), "baseRevision", text("读取草稿上下文得到的修订")),
                    List.of("agentId", "configVersionId", "baseRevision"), false),
            new Tool("reachai_agent_request_publish", "为确定的 Agent 草稿申请个人发布审核。先读取草稿修订和配置版本；平台冻结完整配置、当前线上配置及本次将固定的 Workflow 版本，由连接所属用户审核。申请不会发布。",
                    PlatformPermissions.AGENT_PUBLISH, Map.of("agentId", text("Agent 标识"),
                    "configVersionId", integer("草稿配置版本编号"), "baseRevision", text("草稿上下文中的 revision"),
                    "invocationId", text("本次发布申请的唯一小写 UUID")),
                    List.of("agentId", "configVersionId", "baseRevision", "invocationId"), false),
            new Tool("reachai_agent_execute_approved_publish", "执行本人已批准的一次 Agent 发布。只消费原连接的审批；配置、项目、线上配置或 Workflow 版本变化时拒绝。结果未知时查询原审批和 Agent 配置版本，不新建申请盲目重试。",
                    PlatformPermissions.AGENT_PUBLISH, Map.of("approvalId", text("已批准的发布审批标识")), List.of("approvalId"), false),
            new Tool("reachai_agent_create", "在 ReachAI 平台创建 Agent 身份，不创建或发布配置。新对话中若用户未明确提到 ReachAI，调用前先确认是否要在 ReachAI 平台创建。可只传 projectCode 确定所属项目。agentId 使用 32 位小写十六进制 UUID；响应未知时先按 agentId 查询，勿重复创建。",
                    PlatformPermissions.AGENT_WRITE, Map.of("agentId", Map.of("type", "string", "pattern", "^[a-f0-9]{32}$"),
                    "name", Map.of("type", "string", "maxLength", 128, "description", "Agent 名称"), "keySlug", creationSlug(),
                    "projectId", integer("可省略。若提供，须与 projectCode 一致"), "projectCode", text("项目编码，平台可从当前账号的可见项目补齐 projectId"),
                    "description", text("用途说明"), "visibility", Map.of("type", "string", "enum", List.of("PROJECT", "PRIVATE", "PUBLIC")),
                    "allowedRoles", Map.of("type", "array", "items", Map.of("type", "string"), "maxItems", 100),
                    "enabled", Map.of("type", "boolean")), List.of("agentId", "name", "keySlug"), false),
            new Tool("reachai_workflow_preview_patch", "预览结构化 Workflow 草稿变更和发布校验，不保存；先读取工作副本并使用其 revision。",
                    PlatformPermissions.WORKFLOW_READ, patchProperties(), List.of("workflowId", "baseRevision", "operations")),
            new Tool("reachai_workflow_save_patch", "保存结构化 Workflow 草稿变更，不发布；必须使用刚读取的 revision。请检查返回的 saved 与 validation；冲突时重新读取。",
                    PlatformPermissions.WORKFLOW_WRITE, patchProperties(), List.of("workflowId", "baseRevision", "operations"), false),
            new Tool("reachai_workflow_create_draft", "在 ReachAI 平台创建空 Workflow 草稿，不发布。新对话中若用户只说建 Workflow 而未明确提到 ReachAI，调用前先确认是否要在 ReachAI 平台创建。项目草稿可只传 projectCode，平台按可见项目精确匹配。仅全局权限可创建平台级草稿。超时后先按 keySlug 查询，不要盲目重试。",
                    PlatformPermissions.WORKFLOW_WRITE, Map.of(
                    "name", text("Workflow 名称"), "keySlug", creationSlug(),
                    "projectId", integer("可省略。若提供，须与 projectCode 一致"),
                    "projectCode", text("项目编码，平台可从当前账号的可见项目补齐 projectId"),
                    "workflowKind", Map.of("type", "string", "enum", List.of("GENERAL", "PAGE_ASSISTANT")),
                    "description", text("用途说明")), List.of("name", "keySlug"), false),
            new Tool("reachai_workflow_external_api_get", "读取一个 Workflow 的对外 API 开关、鉴权模式、限流及密钥状态（只返回脱敏提示，不返回密钥原文）。",
                    PlatformPermissions.WORKFLOW_READ, Map.of("workflowId", text("Workflow 标识")), List.of("workflowId")),
            new Tool("reachai_workflow_external_api_keys_list", "列出一个 Workflow 的对外多 API Key 列表（包含名称、密钥提示、过期时间、每分钟限流与最近调用时间，不返回密钥原文）。",
                    PlatformPermissions.WORKFLOW_READ, Map.of("workflowId", text("Workflow 标识")), List.of("workflowId")),
            new Tool("reachai_agent_sdk_readiness", "读取一个代码定义（Java SDK）Agent 的就绪诊断：模型别名授权、引用的 Workflow 与业务方法契约状态。",
                    PlatformPermissions.AGENT_READ, Map.of("agentId", text("Agent 标识")), List.of("agentId")),
            new Tool("reachai_agent_sdk_registration_attempts", "查看业务系统通过 Java SDK 上报 Agent 但尚未就绪的登记尝试与诊断原因（例如模型别名未授权）。",
                    PlatformPermissions.AGENT_READ, Map.of("projectId", integer("可省略，平台按可见项目编码补齐"), "projectCode", text("项目编码")),
                    List.of("projectCode"))
    );

    private static final Set<String> TOOL_NAMES = TOOLS.stream()
            .map(Tool::name)
            .collect(Collectors.toUnmodifiableSet());

    private McpPlatformWorkflowAgentTools() {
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
            case "reachai_workflow_runtime_validate" -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    // GraphSpec is a document, already bounded by the protocol request byte limit.
                    String graph = optionalText(arguments, "graphSpecJson", Integer.MAX_VALUE);
                    if (graph != null) body.put("graphSpecJson", graph);
                    for (String field : List.of("workflowId", "executionEngine", "defaultModelInstanceId", "projectCode")) {
                        String value = optionalText(arguments, field);
                        if (value != null) body.put(field, value);
                    }
                    if (!body.containsKey("workflowId") && graph == null) throw new IllegalArgumentException("workflowId or graphSpecJson is required");
                    yield ctx.reads.validateWorkflowRuntime(actor, body);
                }
            case "reachai_workflow_credentials" -> ctx.workflowCredentials.list(identity, optionalLong(arguments, "projectId"), optionalText(arguments, "projectCode"));
            case "reachai_workflow_credential_create" -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("name", requiredText(arguments, "name"));
                    body.put("type", enumText(arguments, "type", Set.of("BEARER", "BASIC", "API_KEY_HEADER", "API_KEY_QUERY", "CUSTOM_HEADERS")));
                    if (arguments.containsKey("scope")) body.put("scope", enumText(arguments, "scope", Set.of("PROJECT", "GLOBAL")));
                    Long projectId = optionalLong(arguments, "projectId");
                    if (projectId != null) body.put("projectId", projectId);
                    for (String field : List.of("projectCode", "credentialRef")) {
                        String value = optionalText(arguments, field);
                        if (value != null) body.put(field, value);
                    }
                    body.put("status", "ACTIVE");
                    body.put("secret", credentialSecret(arguments, true));
                    yield ctx.workflowCredentials.create(identity, body);
                }
            case "reachai_workflow_credential_request_change" -> {
                    var change = McpPlatformWorkflowCredentialService.Change.valueOf(enumText(arguments, "operation", Set.of("UPDATE", "DISABLE")));
                    Map<String, Object> fields = objectArgument(arguments, "fields");
                    if (fields != null && fields.containsKey("type")) {
                        fields = new LinkedHashMap<>(fields);
                        fields.put("type", enumText(fields, "type", Set.of("BEARER", "BASIC", "API_KEY_HEADER", "API_KEY_QUERY", "CUSTOM_HEADERS")));
                    }
                    if (fields != null && fields.containsKey("scope")) {
                        fields = new LinkedHashMap<>(fields);
                        fields.put("scope", enumText(fields, "scope", Set.of("PROJECT", "GLOBAL")));
                    }
                    yield ctx.workflowCredentials.request(identity, change, requiredLong(arguments, "credentialId"), optionalLong(arguments, "projectId"), optionalText(arguments, "projectCode"),
                            fields, credentialSecret(arguments, false), invocationId(arguments));
                }
            case "reachai_workflow_credential_execute_approved_change" -> ctx.workflowCredentials.execute(identity, requiredText(arguments, "approvalId"),
                        credentialSecret(arguments, false));
            case "reachai_workflow_debug_session_get" -> {
                    String sessionId = optionalText(arguments, "sessionId");
                    String creationKey = optionalText(arguments, "creationKey");
                    if ((sessionId == null) == (creationKey == null)) throw new IllegalArgumentException("sessionId or creationKey is required");
                    yield ctx.debugSessions.get(identity, sessionId, creationKey);
                }
            case "reachai_workflow_debug_session_cancel" -> ctx.debugSessions.cancel(identity, requiredText(arguments, "sessionId"));
            case "reachai_agent_knowledge_qa_prepare" -> ctx.agentWorkflows.prepareKnowledgeQa(identity, requiredText(arguments, "agentId"),
                        requiredText(arguments, "knowledgeBaseCode"), optionalText(arguments, "knowledgeBaseName"), optionalText(arguments, "modelInstanceId"));
            case "reachai_agent_workflow_request_publish" -> ctx.agentWorkflows.request(identity,
                        McpPlatformAgentWorkflowService.Operation.valueOf(enumText(arguments, "operation", Set.of("PUBLISH_LATEST", "KNOWLEDGE_QA"))),
                        requiredText(arguments, "agentId"), optionalText(arguments, "knowledgeBaseCode"), optionalText(arguments, "knowledgeBaseName"),
                        optionalText(arguments, "modelInstanceId"), invocationId(arguments));
            case "reachai_agent_workflow_execute_approved_publish" -> ctx.agentWorkflows.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_page_workflow_delivery_request" -> {
                    Map<String, Object> command = new LinkedHashMap<>();
                    for (String field : List.of("pageKey", "version", "agentId", "modelInstanceId", "replaceWorkflowId")) {
                        command.put(field, optionalText(arguments, field));
                    }
                    yield ctx.pageWorkflowDeliveries.request(identity, projectCode(arguments), requiredText(arguments, "taskId"), command, invocationId(arguments));
                }
            case "reachai_page_workflow_delivery_execute_approved" -> ctx.pageWorkflowDeliveries.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_workflows_list" -> ctx.reads.listWorkflows(actor, optionalLong(arguments, "projectId"),
                        optionalText(arguments, "projectCode"), optionalText(arguments, "workflowKind"),
                        optionalText(arguments, "status"));
            case "reachai_workflow_get" -> ctx.reads.getWorkflow(actor, requiredText(arguments, "workflowId"));
            case "reachai_workflow_versions" -> ctx.reads.listWorkflowVersions(actor, requiredText(arguments, "workflowId"));
            case "reachai_workflow_working_copy" -> ctx.reads.getWorkflowWorkingCopy(actor, requiredText(arguments, "workflowId"));
            case "reachai_workflow_node_types" -> ctx.reads.workflowNodeTypes(actor);
            case "reachai_workflow_trial_read_only" -> ctx.workflowTrials.run(identity, trialId(arguments), workflowTrialBody(arguments));
            case "reachai_workflow_trial_status" -> ctx.workflowTrials.status(identity, trialId(arguments), requiredText(arguments, "workflowId"));
            case "reachai_workflow_request_publish" -> ctx.workflowReleases.request(identity, requiredText(arguments, "workflowId"),
                        requiredText(arguments, "baseRevision"), publicationVersion(arguments), publicationNote(arguments), invocationId(arguments));
            case "reachai_workflow_request_rollback" -> ctx.workflowRollbacks.request(identity, requiredText(arguments, "workflowId"),
                        requiredLong(arguments, "versionId"), requiredText(arguments, "baseRevision"), invocationId(arguments));
            case "reachai_workflow_execute_approved_rollback" -> ctx.workflowRollbacks.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_workflow_execute_approved_publish" -> ctx.workflowReleases.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_workflow_page_assistant_context" -> ctx.pageAssistantSync.context(identity, requiredText(arguments, "workflowId"));
            case "reachai_workflow_page_assistant_request_sync" -> ctx.pageAssistantSync.request(identity, requiredText(arguments, "workflowId"),
                        optionalRevision(arguments), Boolean.TRUE.equals(optionalBoolean(arguments, "createTarget")),
                        optionalText(arguments, "modelInstanceId"), optionalText(arguments, "replaceWorkflowId"), invocationId(arguments));
            case "reachai_workflow_page_assistant_execute_approved_sync" -> ctx.pageAssistantSync.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_workflows_search" -> ctx.reads.searchWorkflows(actor, optionalLong(arguments, "projectId"),
                        optionalText(arguments, "projectCode"), optionalText(arguments, "workflowKind"), optionalText(arguments, "status"),
                        optionalText(arguments, "keyword"), Math.max(1, boundedInt(arguments, "current", 1, 10_000)),
                        Math.max(1, boundedInt(arguments, "size", 20, 100)));
            case "reachai_workflow_validate_release" -> ctx.reads.validateWorkflowRelease(actor, requiredText(arguments, "workflowId"));
            case "reachai_workflow_agent_references" -> ctx.reads.listWorkflowAgentReferences(actor, requiredText(arguments, "workflowId"));
            case "reachai_workflow_external_api_get" -> ctx.reads.getWorkflowExternalApi(actor, requiredText(arguments, "workflowId"));
            case "reachai_workflow_external_api_keys_list" -> ctx.reads.listWorkflowExternalApiKeys(actor, requiredText(arguments, "workflowId"));
            case "reachai_agent_sdk_readiness" -> ctx.reads.getAgentSdkReadiness(actor, requiredText(arguments, "agentId"));
            case "reachai_agent_sdk_registration_attempts" -> {
                String code = projectCode(arguments);
                yield ctx.reads.listAgentSdkRegistrationAttempts(actor, projectIdForCode(ctx, actor, arguments, code), code);
            }
            case "reachai_agent_statistics" -> ctx.reads.agentStatistics(actor, optionalLong(arguments, "projectId"), optionalText(arguments, "projectCode"));
            case "reachai_agents_list" -> ctx.reads.listAgents(actor, optionalLong(arguments, "projectId"),
                        optionalText(arguments, "projectCode"));
            case "reachai_agent_get" -> ctx.reads.getAgent(actor, requiredText(arguments, "agentId"));
            case "reachai_agent_request_lifecycle_change" -> ctx.agentLifecycle.request(identity,
                        McpPlatformAgentLifecycleService.Change.valueOf(enumText(arguments, "operation", Set.of("ENABLE", "DISABLE", "DELETE"))),
                        requiredText(arguments, "agentId"), invocationId(arguments));
            case "reachai_agent_execute_approved_lifecycle_change" -> ctx.agentLifecycle.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_agent_config_versions" -> ctx.reads.listAgentConfigVersions(actor, requiredText(arguments, "agentId"));
            case "reachai_agent_config_version_get" -> ctx.reads.getAgentConfigVersion(actor, requiredText(arguments, "agentId"),
                    requiredLong(arguments, "configVersionId"));
            case "reachai_agent_workflow_freshness" -> ctx.reads.getAgentWorkflowFreshness(actor, requiredText(arguments, "agentId"));
            case "reachai_agent_create" -> ctx.agentAuthoring.create(actor, createAgentBody(ctx.objectMapper, withProjectId(ctx, actor, arguments)));
            case "reachai_agent_draft_context" -> ctx.agentAuthoring.readDraft(actor, requiredText(arguments, "agentId"));
            case "reachai_agent_request_publish" -> ctx.agentReleases.request(identity, requiredText(arguments, "agentId"),
                        requiredLong(arguments, "configVersionId"), agentDraftRevision(arguments), invocationId(arguments));
            case "reachai_agent_execute_approved_publish" -> ctx.agentReleases.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_agent_save_draft" -> ctx.agentAuthoring.saveDraft(actor, requiredText(arguments, "agentId"),
                        agentDraftRevision(arguments), agentDraftChanges(ctx.objectMapper, arguments));
            case "reachai_agent_copy_version_to_draft" -> ctx.agentAuthoring.copyVersionToDraft(actor, requiredText(arguments, "agentId"),
                        requiredLong(arguments, "configVersionId"), agentDraftRevision(arguments));
            case "reachai_workflow_preview_patch", "reachai_workflow_save_patch" -> {
                    boolean dryRun = "reachai_workflow_preview_patch".equals(name);
                    yield ctx.authoring.patch(actor, requiredText(arguments, "workflowId"), dryRun,
                            patchBody(arguments, dryRun));
                }
            case "reachai_workflow_create_draft" -> ctx.authoring.createDraft(actor, createDraftBody(withProjectId(ctx, actor, arguments)));
            default -> throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform tool");
        };
    }

    private static String publicationVersion(Map<String, Object> args) {
        String value = requiredText(args, "version");
        if (value.length() > 64) throw new McpDomainException("MCP_PARAMS_INVALID", "version is too long");
        return value;
    }

    private static String publicationNote(Map<String, Object> args) {
        if (!args.containsKey("note")) return null;
        if (!(args.get("note") instanceof String value) || value.length() > 4000) throw new McpDomainException("MCP_PARAMS_INVALID", "invalid note");
        return value;
    }

    private static Map<String, Object> workflowTrialBody(Map<String, Object> args) {
        String workflowId = requiredText(args, "workflowId");
        String revision = requiredText(args, "expectedRevision");
        if (!workflowId.matches("[A-Za-z0-9_-]{1,32}") || !WorkflowReadOnlyTrialPolicy.validInputParams(args.get("inputParams")))
            throw new McpDomainException("MCP_PARAMS_INVALID", "invalid Workflow trial input");
        Map<?, ?> values = (Map<?, ?>) args.get("inputParams");
        Map<String, Object> input = new LinkedHashMap<>();
        for (var entry : values.entrySet()) {
            input.put((String) entry.getKey(), entry.getValue());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workflowId", workflowId);
        body.put("expectedRevision", revision);
        body.put("inputParams", input);
        if (args.containsKey("message")) {
            if (!(args.get("message") instanceof String message) || message.length() > 4000) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "invalid Workflow trial message");
            }
            body.put("message", message);
        }
        return body;
    }

    private static Map<String, Object> patchBody(Map<String, Object> args, boolean dryRun) {
        Object raw = args.get("operations");
        if (!(raw instanceof List<?> items) || items.isEmpty() || items.size() > 128) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "operations must contain 1-128 changes");
        }
        List<Map<String, Object>> operations = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> rawOperation)) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "each operation must be an object");
            }
            Map<String, Object> operation = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : rawOperation.entrySet()) {
                if (!(entry.getKey() instanceof String key) || !PATCH_FIELDS.containsKey(key)) {
                    throw new McpDomainException("MCP_PARAMS_INVALID", "unsupported operation field");
                }
                operation.put(key, entry.getValue());
            }
            if (!(operation.get("op") instanceof String op) || !PATCH_OPERATIONS.contains(op)) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "unsupported operation");
            }
            operations.add(operation);
        }
        Object autoLayout = args.get("autoLayout");
        if (autoLayout != null && !(autoLayout instanceof Boolean)) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "autoLayout must be boolean");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("baseRevision", requiredText(args, "baseRevision"));
        body.put("dryRun", dryRun);
        body.put("operations", operations);
        body.put("layout", Map.of("autoLayout", Boolean.TRUE.equals(autoLayout)));
        String reason = optionalText(args, "reason");
        if (reason != null) body.put("reason", reason);
        return body;
    }

    private static Map<String, Object> withProjectId(McpPlatformProtocolService ctx,
                                                      PlatformAuthenticatedSession actor,
                                                      Map<String, Object> args) {
        // Preserve explicit pairs (validated by the authoring service) and intentional platform scope.
        // A failed lookup must never silently turn a project operation into a platform-wide one.
        if (!args.containsKey("projectId") && !args.containsKey("projectCode")) return args;
        String code = requiredText(args, "projectCode");
        if (code.length() > 96) throw new McpDomainException("MCP_PARAMS_INVALID", "projectCode is too long");
        long id = projectIdForCode(ctx, actor, args, code);
        if (args.containsKey("projectId")) return args;
        Map<String, Object> resolved = new LinkedHashMap<>(args);
        resolved.put("projectId", id);
        return resolved;
    }

    private static Map<String, Object> createDraftBody(Map<String, Object> args) {
        String name = requiredText(args, "name");
        String keySlug = requiredText(args, "keySlug");
        if (!keySlug.matches("[A-Za-z0-9][A-Za-z0-9_-]{1,127}")) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "keySlug has an invalid format");
        }
        Long projectId = optionalLong(args, "projectId");
        String projectCode = optionalText(args, "projectCode");
        if ((projectId == null) != (projectCode == null)) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "projectId and projectCode must be supplied together");
        }
        String kind = optionalText(args, "workflowKind");
        if (kind == null) kind = "GENERAL";
        if (!Set.of("GENERAL", "PAGE_ASSISTANT").contains(kind)) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "unsupported workflowKind");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("keySlug", keySlug);
        if (projectId != null) {
            body.put("projectId", projectId);
            body.put("projectCode", projectCode);
        }
        String description = optionalText(args, "description");
        if (description != null) body.put("description", description);
        body.put("workflowKind", kind);
        body.put("executionEngine", "GRAPH_SPEC");
        body.put("definitionAuthority", "USER");
        body.put("creationChannel", "STUDIO");
        body.put("status", "DRAFT");
        body.put("graphSpecJson", "{\"schemaVersion\":2,\"nodes\":[],\"edges\":[],\"entryNodeId\":\"\",\"exitNodeIds\":[]}");
        body.put("canvasJson", "{\"schemaVersion\":1,\"layoutVersion\":1,\"nodes\":[],\"edges\":[]}");
        return body;
    }

    private static Map<String, Object> createAgentBody(ObjectMapper objectMapper, Map<String, Object> args) {
        String id = requiredText(args, "agentId");
        String name = requiredText(args, "name");
        String slug = requiredText(args, "keySlug");
        if (!id.matches("[a-f0-9]{32}") || name.length() > 128
                || !slug.matches("[A-Za-z0-9][A-Za-z0-9_-]{1,127}")) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "invalid agent identity");
        }
        Long projectId = optionalLong(args, "projectId");
        String projectCode = optionalText(args, "projectCode");
        if ((projectId == null) != (projectCode == null) || (projectCode != null && projectCode.length() > 96)) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "projectId and projectCode must identify the same project");
        }
        String visibility = optionalText(args, "visibility");
        if (visibility == null) visibility = "PROJECT";
        if (!Set.of("PROJECT", "PRIVATE", "PUBLIC").contains(visibility)) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "unsupported agent visibility");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", id);
        body.put("name", name);
        body.put("keySlug", slug);
        if (projectId != null) {
            body.put("projectId", projectId);
            body.put("projectCode", projectCode);
        }
        if (args.containsKey("description")) {
            Object description = args.get("description");
            if (!(description instanceof String text) || text.length() > 512) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "description must contain at most 512 characters");
            }
            body.put("description", text);
        }
        Object roles = args.get("allowedRoles");
        if (roles != null) {
            if (!(roles instanceof List<?> items) || items.size() > 100
                    || items.stream().anyMatch(item -> !(item instanceof String role) || role.isBlank() || role.length() > 128)) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "allowedRoles must contain role names");
            }
            try {
                body.put("allowedRolesJson", objectMapper.writeValueAsString(items));
            } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "invalid allowedRoles");
            }
        }
        Boolean enabled = optionalBoolean(args, "enabled");
        body.put("visibility", visibility);
        body.put("enabled", enabled == null || enabled);
        return body;
    }

    private static Map<String, Object> agentDraftChanges(ObjectMapper mapper, Map<String, Object> args) {
        if (!(args.get("changes") instanceof Map<?, ?> source) || source.isEmpty()) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "Agent draft changes are required");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (var entry : source.entrySet()) {
            if (!(entry.getKey() instanceof String field) || !AGENT_DRAFT_FIELDS.containsKey(field)) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "unsupported Agent draft field");
            }
            if ("configJson".equals(field) && entry.getValue() instanceof String raw && !raw.isBlank()) {
                try {
                    var config = mapper.readTree(raw);
                    AgentCapabilityScope.parse(config.at("/businessDiscovery/scope"));
                } catch (java.io.IOException | IllegalArgumentException invalid) {
                    throw new McpDomainException("MCP_PARAMS_INVALID",
                            "请核对 configJson。新模块规则只接受项目正式主归属 project-module:<moduleKey>。");
                }
            }
            result.put(field, entry.getValue());
        }
        return result;
    }
}
