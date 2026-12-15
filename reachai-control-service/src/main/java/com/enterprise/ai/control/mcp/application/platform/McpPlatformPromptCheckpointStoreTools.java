package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.McpPlatformProjectStorePort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformPromptRegistryPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformRunOpsPort;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.*;

/**
 * Platform MCP tools for P1 & P2 developer governance:
 * Prompt Registry (list, versions, diff, render, owner-approved publish & label promotion),
 * Workflow Execution step checkpoints & feedback inspection, EvalOps feedback import,
 * and Project Entity Store ({@code ReachStore}) inspection.
 */
final class McpPlatformPromptCheckpointStoreTools {

    static final List<Tool> TOOLS = List.of(
            new Tool("reachai_prompts_list",
                    "列出指定项目下的独立版本化提示词模板目录、最新版本号与环境标签指针（production / staging / canary）。",
                    PlatformPermissions.WORKFLOW_READ,
                    Map.of("projectCode", text("项目编码")),
                    List.of("projectCode")),
            new Tool("reachai_prompt_get",
                    "读取指定提示词模板的版本快照（可按 version 精确版本号或 label 环境标签读取，均省略时读取最新版本）。",
                    PlatformPermissions.WORKFLOW_READ,
                    Map.of("projectCode", text("项目编码"),
                            "promptKey", text("提示词唯一标识"),
                            "version", integer("可选，精确版本号"),
                            "label", text("可选，环境标签如 production / staging")),
                    List.of("projectCode", "promptKey")),
            new Tool("reachai_prompt_versions",
                    "读取指定提示词模板的全部不可变历史版本时间线、内容摘要与推荐模型参数。",
                    PlatformPermissions.WORKFLOW_READ,
                    Map.of("projectCode", text("项目编码"),
                            "promptKey", text("提示词唯一标识")),
                    List.of("projectCode", "promptKey")),
            new Tool("reachai_prompt_diff",
                    "对比同一提示词模板两个版本之间的 System/User/Messages 模板、变量 JSON Schema 与模型选项差异。",
                    PlatformPermissions.WORKFLOW_READ,
                    Map.of("projectCode", text("项目编码"),
                            "promptKey", text("提示词唯一标识"),
                            "fromVersion", integer("基准版本号"),
                            "toVersion", integer("目标版本号")),
                    List.of("projectCode", "promptKey", "fromVersion", "toVersion")),
            new Tool("reachai_prompt_render",
                    "按提示词的变量 JSON Schema 校验传入变量并在线渲染预览结果（只读试渲染，不调用大模型、不写库）。",
                    PlatformPermissions.WORKFLOW_READ,
                    Map.of("projectCode", text("项目编码"),
                            "promptKey", text("提示词唯一标识"),
                            "version", integer("可选，精确版本号"),
                            "label", text("可选，环境标签"),
                            "variables", Map.of("type", "object", "description", "渲染变量键值对象")),
                    List.of("projectCode", "promptKey")),
            new Tool("reachai_prompt_request_change",
                    "申请本人审核一次提示词注册表变更：发布不可变新版本（PUBLISH_VERSION）或切换环境标签指针（ASSIGN_LABEL）。冻结当前最新版本号与标签映射，批准后由原连接执行一次。",
                    PlatformPermissions.WORKFLOW_WRITE,
                    Map.of("operation", Map.of("type", "string", "enum", List.of("PUBLISH_VERSION", "ASSIGN_LABEL"), "description", "变更操作"),
                            "projectCode", text("项目编码"),
                            "promptKey", text("提示词唯一标识"),
                            "label", text("ASSIGN_LABEL 时的环境标签，如 production / staging / canary"),
                            "version", integer("ASSIGN_LABEL 时指向的目标已发布版本号"),
                            "fields", Map.of("type", "object", "description", "PUBLISH_VERSION 时的提示词字段，如 name、description、systemTemplate、userTemplate、messagesTemplate、variablesSchema、modelAlias、modelOptions、outputSchema、commitMessage、labels"),
                            "invocationId", text("本次申请的小写 UUID")),
                    List.of("operation", "projectCode", "promptKey", "invocationId"),
                    false),
            new Tool("reachai_prompt_execute_approved_change",
                    "执行本人已批准的一次提示词版本发布或环境标签切换；模板状态在审核期间发生变化时拒绝执行。结果未知时先查看版本列表。",
                    PlatformPermissions.WORKFLOW_WRITE,
                    Map.of("approvalId", text("已批准的审批单标识")),
                    List.of("approvalId"),
                    false),
            new Tool("reachai_workflow_execution_get",
                    "按 executionId 读取受控项目工作流运行的状态摘要、输出与关联 traceId。",
                    PlatformPermissions.RUNOPS_READ,
                    Map.of("projectCode", text("项目编码"),
                            "executionId", text("工作流运行标识（如 wfexec_...）")),
                    List.of("projectCode", "executionId")),
            new Tool("reachai_workflow_execution_trace",
                    "按 executionId 读取项目工作流运行的完整 OTLP Span 链路快照（含业务系统 SDK 追加的自定义子 Span）。",
                    PlatformPermissions.RUNOPS_READ,
                    Map.of("projectCode", text("项目编码"),
                            "executionId", text("工作流运行标识")),
                    List.of("projectCode", "executionId")),
            new Tool("reachai_workflow_execution_checkpoints",
                    "按 executionId 列出工作流每一步的持久化检查点时间线（步序号、阶段、节点、变量快照与外部副作用标记）。",
                    PlatformPermissions.RUNOPS_READ,
                    Map.of("projectCode", text("项目编码"),
                            "executionId", text("工作流运行标识")),
                    List.of("projectCode", "executionId")),
            new Tool("reachai_workflow_execution_checkpoint_get",
                    "按 executionId 与 checkpointId 读取单步检查点的完整上下文（含初始输入 params、var 业务变量、会话变量与节点输出快照）。",
                    PlatformPermissions.RUNOPS_READ,
                    Map.of("projectCode", text("项目编码"),
                            "executionId", text("工作流运行标识"),
                            "checkpointId", text("步级检查点标识（如 wfcp_...）")),
                    List.of("projectCode", "executionId", "checkpointId")),
            new Tool("reachai_workflow_execution_feedback",
                    "按 executionId 读取工作流运行的结构化评估反馈、平均得分与人工期望纠偏记录。",
                    PlatformPermissions.RUNOPS_READ,
                    Map.of("projectCode", text("项目编码"),
                            "executionId", text("工作流运行标识")),
                    List.of("projectCode", "executionId")),
            new Tool("reachai_eval_dataset_version_from_feedback",
                    "从工作流执行评估反馈（自动恢复首步检查点输入参数并融合纠偏答案）沉淀生成工作流评测集的新版本。结果未知时先读取评测集。",
                    PlatformPermissions.AGENT_EVALUATE,
                    Map.of("datasetId", integer("目标工作流评测集编号"),
                            "source", Map.of("type", "object", "description", "包含 projectCode、executionId 及可选 feedbackId、feedbackIds、maxScore、input、expected、changeNote")),
                    List.of("datasetId", "source"),
                    false),
            new Tool("reachai_project_store_namespaces",
                    "列出项目实体存储（ReachStore）中活跃的多级命名空间及各命名空间下的实体条目数。",
                    PlatformPermissions.PLATFORM_READ,
                    Map.of("projectCode", text("项目编码"),
                            "prefix", text("可选，命名空间前缀，如 customer"),
                            "maxDepth", integer("可选，聚合层级深度 1–6"),
                            "limit", integer("可选，返回数量 1–200")),
                    List.of("projectCode")),
            new Tool("reachai_project_store_search",
                    "在项目实体存储（ReachStore）中按命名空间前缀、JSON 字段过滤条件与关键词混合检索跨会话业务实体。",
                    PlatformPermissions.PLATFORM_READ,
                    Map.of("projectCode", text("项目编码"),
                            "namespacePrefix", text("可选，命名空间前缀路径，如 customer/vip"),
                            "query", text("可选，检索关键词"),
                            "filter", Map.of("type", "object", "description", "可选，精确匹配的 JSON 属性键值过滤，支持点号嵌套路径"),
                            "limit", integer("可选，返回数量 1–100，默认 10")),
                    List.of("projectCode")),
            new Tool("reachai_project_store_get",
                    "按项目编码、命名空间路径与实体键精确读取项目实体存储（ReachStore）中的单条 JSON 实体记录。",
                    PlatformPermissions.PLATFORM_READ,
                    Map.of("projectCode", text("项目编码"),
                            "namespace", text("命名空间路径，如 customer/cust_1024"),
                            "key", text("实体键")),
                    List.of("projectCode", "namespace", "key"))
    );

    private static final Set<String> TOOL_NAMES = TOOLS.stream()
            .map(Tool::name)
            .collect(Collectors.toUnmodifiableSet());

    private McpPlatformPromptCheckpointStoreTools() {
    }

    static boolean supports(String name) {
        return TOOL_NAMES.contains(name);
    }

    static ResponseEntity<?> dispatch(McpPlatformProtocolService ctx,
                                      ConnectionIdentity identity,
                                      String name,
                                      Map<String, Object> arguments) {
        return switch (name) {
            case "reachai_prompts_list" -> ctx.requirePromptGovernance().callPromptRead(
                    identity, McpPlatformPromptRegistryPort.Operation.LIST,
                    requiredText(arguments, "projectCode"), null, Map.of());
            case "reachai_prompt_get" -> {
                Map<String, Object> query = new LinkedHashMap<>();
                Long ver = optionalLong(arguments, "version");
                if (ver != null) query.put("version", ver.intValue());
                String label = optionalText(arguments, "label");
                if (label != null) query.put("label", label);
                yield ctx.requirePromptGovernance().callPromptRead(
                        identity, McpPlatformPromptRegistryPort.Operation.GET,
                        requiredText(arguments, "projectCode"),
                        requiredText(arguments, "promptKey"),
                        query);
            }
            case "reachai_prompt_versions" -> ctx.requirePromptGovernance().callPromptRead(
                    identity, McpPlatformPromptRegistryPort.Operation.VERSIONS,
                    requiredText(arguments, "projectCode"),
                    requiredText(arguments, "promptKey"),
                    Map.of());
            case "reachai_prompt_diff" -> ctx.requirePromptGovernance().callPromptRead(
                    identity, McpPlatformPromptRegistryPort.Operation.DIFF,
                    requiredText(arguments, "projectCode"),
                    requiredText(arguments, "promptKey"),
                    Map.of("fromVersion", (int) requiredLong(arguments, "fromVersion"),
                            "toVersion", (int) requiredLong(arguments, "toVersion")));
            case "reachai_prompt_render" -> {
                Map<String, Object> body = new LinkedHashMap<>();
                Long ver = optionalLong(arguments, "version");
                if (ver != null) body.put("version", ver.intValue());
                String label = optionalText(arguments, "label");
                if (label != null) body.put("label", label);
                Map<String, Object> vars = objectArgument(arguments, "variables");
                if (vars != null) body.put("variables", vars);
                yield ctx.requirePromptGovernance().callPromptRead(
                        identity, McpPlatformPromptRegistryPort.Operation.RENDER,
                        requiredText(arguments, "projectCode"),
                        requiredText(arguments, "promptKey"),
                        body);
            }
            case "reachai_prompt_request_change" -> {
                Long ver = optionalLong(arguments, "version");
                yield ctx.requirePromptGovernance().requestPromptChange(
                        identity,
                        requiredText(arguments, "operation"),
                        requiredText(arguments, "projectCode"),
                        requiredText(arguments, "promptKey"),
                        optionalText(arguments, "label"),
                        ver == null ? null : ver.intValue(),
                        objectArgument(arguments, "fields"),
                        invocationId(arguments));
            }
            case "reachai_prompt_execute_approved_change" -> ctx.requirePromptGovernance()
                    .executeApprovedPromptChange(identity, requiredText(arguments, "approvalId"));
            case "reachai_workflow_execution_get" -> ctx.runOps.direct(
                    identity, McpPlatformRunOpsPort.Operation.WORKFLOW_EXECUTION_GET,
                    requiredText(arguments, "executionId"), null,
                    Map.of("projectCode", requiredText(arguments, "projectCode")), null);
            case "reachai_workflow_execution_trace" -> ctx.runOps.direct(
                    identity, McpPlatformRunOpsPort.Operation.WORKFLOW_EXECUTION_TRACE,
                    requiredText(arguments, "executionId"), null,
                    Map.of("projectCode", requiredText(arguments, "projectCode")), null);
            case "reachai_workflow_execution_checkpoints" -> ctx.runOps.direct(
                    identity, McpPlatformRunOpsPort.Operation.WORKFLOW_EXECUTION_CHECKPOINTS,
                    requiredText(arguments, "executionId"), null,
                    Map.of("projectCode", requiredText(arguments, "projectCode")), null);
            case "reachai_workflow_execution_checkpoint_get" -> ctx.runOps.direct(
                    identity, McpPlatformRunOpsPort.Operation.WORKFLOW_EXECUTION_CHECKPOINT_GET,
                    requiredText(arguments, "executionId"),
                    requiredText(arguments, "checkpointId"),
                    Map.of("projectCode", requiredText(arguments, "projectCode")), null);
            case "reachai_workflow_execution_feedback" -> ctx.runOps.direct(
                    identity, McpPlatformRunOpsPort.Operation.WORKFLOW_EXECUTION_FEEDBACK,
                    requiredText(arguments, "executionId"), null,
                    Map.of("projectCode", requiredText(arguments, "projectCode")), null);
            case "reachai_eval_dataset_version_from_feedback" -> ctx.runOps.direct(
                    identity, McpPlatformRunOpsPort.Operation.EVAL_DATASET_VERSION_FROM_FEEDBACK,
                    String.valueOf(requiredLong(arguments, "datasetId")), null,
                    Map.of(), requiredObject(arguments, "source"));
            case "reachai_project_store_namespaces" -> {
                Map<String, Object> query = new LinkedHashMap<>();
                String prefix = optionalText(arguments, "prefix");
                if (prefix != null) query.put("prefix", prefix);
                Long maxDepth = optionalLong(arguments, "maxDepth");
                if (maxDepth != null) query.put("maxDepth", maxDepth.intValue());
                query.put("limit", boundedInt(arguments, "limit", 50, 200));
                yield ctx.requirePromptGovernance().callStoreRead(
                        identity, McpPlatformProjectStorePort.Operation.NAMESPACES,
                        requiredText(arguments, "projectCode"), query);
            }
            case "reachai_project_store_search" -> {
                Map<String, Object> body = new LinkedHashMap<>();
                String prefix = optionalText(arguments, "namespacePrefix");
                if (prefix != null) body.put("namespacePrefix", prefix);
                String q = optionalText(arguments, "query");
                if (q != null) body.put("query", q);
                Map<String, Object> filter = objectArgument(arguments, "filter");
                if (filter != null) body.put("filter", filter);
                body.put("limit", boundedInt(arguments, "limit", 10, 100));
                yield ctx.requirePromptGovernance().callStoreRead(
                        identity, McpPlatformProjectStorePort.Operation.SEARCH,
                        requiredText(arguments, "projectCode"), body);
            }
            case "reachai_project_store_get" -> ctx.requirePromptGovernance().callStoreRead(
                    identity, McpPlatformProjectStorePort.Operation.GET,
                    requiredText(arguments, "projectCode"),
                    Map.of("namespace", requiredText(arguments, "namespace"),
                            "key", requiredText(arguments, "key")));
            default -> throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform tool");
        };
    }
}
