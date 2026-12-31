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

/** RunOps diagnostics, traces, replay, run candidates, automations, and Agent evaluation Platform MCP tools. */
final class McpPlatformRunAutomationEvalTools {

    static final List<Tool> TOOLS = List.of(
            new Tool("reachai_automations_list", "查看有权访问的自动化（定时或一次性运行 Agent/Workflow 的任务）及其状态、修订和下次触发时间。",
                    PlatformPermissions.AUTOMATION_READ, Map.of("projectCode", text("项目编码"), "status", text("状态"),
                    "keyword", text("搜索词"), "limit", integer("数量，1–200")), List.of()),
            new Tool("reachai_automation_readiness", "查看自动化调度是否可用（调度器、执行账号等就绪情况）。",
                    PlatformPermissions.AUTOMATION_READ, Map.of(), List.of()),
            new Tool("reachai_automation_get", "读取一个自动化的配置、当前版本、历史版本和最近运行。",
                    PlatformPermissions.AUTOMATION_READ, Map.of("automationKey", text("自动化标识 aut_…")), List.of("automationKey")),
            new Tool("reachai_automation_occurrences", "列出自动化的运行记录，可按状态筛选。",
                    PlatformPermissions.AUTOMATION_READ, Map.of("automationKey", text("自动化标识"), "status", text("状态"),
                    "limit", integer("数量，1–200")), List.of("automationKey")),
            new Tool("reachai_automation_pause", "暂停自动化，与页面上的「暂停」相同；须提交刚读到的修订号，修订变化时返回 AUTOMATION_REVISION_CONFLICT。恢复需要申请本人审核。",
                    PlatformPermissions.AUTOMATION_WRITE, Map.of("automationKey", text("自动化标识"), "expectedRevision", integer("当前修订号")),
                    List.of("automationKey", "expectedRevision"), false),
            new Tool("reachai_automation_run_now", "立即运行一次自动化，与页面上的「立即运行」相同，按生效版本的授权和身份策略执行目标。结果未知时先查看运行记录，不要直接再次运行。",
                    PlatformPermissions.AUTOMATION_OPERATE, Map.of("automationKey", text("自动化标识"),
                    "expectedRevision", integer("当前修订号"), "invocationId", text("操作 UUID，同一请求保持不变")),
                    List.of("automationKey", "expectedRevision", "invocationId"), false),
            new Tool("reachai_automation_occurrence_retry", "仅在 retryAllowed 为 true 时才能用原版本和原始输入重试。结果未知时先核对业务回执。",
                    PlatformPermissions.AUTOMATION_OPERATE, Map.of("automationKey", text("自动化标识"), "occurrenceId", integer("运行编号")),
                    List.of("automationKey", "occurrenceId"), false),
            new Tool("reachai_automation_occurrence_cancel", "取消一次待执行或等待重试的自动化运行。",
                    PlatformPermissions.AUTOMATION_OPERATE, Map.of("automationKey", text("自动化标识"), "occurrenceId", integer("运行编号"),
                    "reason", text("原因")), List.of("automationKey", "occurrenceId"), false),
            new Tool("reachai_automation_request_change", "申请本人审核一次自动化变更：新建、修改、恢复或归档。启用后按版本授权无人值守运行，需要本人批准。换人授权和 Webhook 配置请前往自动化中心。修改时 fields 是完整的新配置（先用 reachai_automation_get 读取），执行时按审核时的修订提交。",
                    PlatformPermissions.AUTOMATION_WRITE, Map.of("operation", Map.of("type", "string", "enum", List.of("CREATE", "UPDATE", "RESUME", "ARCHIVE"), "description", "操作"),
                    "automationKey", text("自动化标识；新建时不传"),
                    "fields", Map.of("type", "object", "additionalProperties", false, "description", "新建或修改的完整配置，结构与自动化页面相同",
                            "properties", Map.of("name", text("名称"), "description", text("说明"), "projectId", integer("项目编号"),
                                    "projectCode", text("项目编码"), "activate", Map.of("type", "boolean", "description", "保存后立即启用"),
                                    "target", Map.of("type", "object", "description", "type（AGENT/WORKFLOW）、id、versionId"),
                                    "schedule", Map.of("type", "object", "description", "type、cronExpression 或 fireAt、timeZone、misfirePolicy 等"),
                                    "executionPolicy", Map.of("type", "object", "description", "必填 requireEmployee 布尔值，true 委托原员工，false 仅使用服务账号。可选并发、超时与重试策略"),
                                    "draftVersionId", integer("编辑已有草稿时传入读取到的草稿版本编号"),
                                    "input", Map.of("type", "object", "description", "每次运行的输入"))),
                    "invocationId", text("本次申请的小写 UUID")), List.of("operation", "invocationId"), false),
            new Tool("reachai_automation_execute_approved_change", "执行本人已批准的一次自动化变更；自动化已被改动时拒绝。结果未知时查询原审批并重新读取自动化，不新建申请重试。",
                    PlatformPermissions.AUTOMATION_WRITE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_run_diagnostics", "运行中心诊断：按失败原因聚类，并比较各版本的成功率；按项目授权。",
                    PlatformPermissions.RUNOPS_READ, Map.of("projectCode", text("项目编码"), "status", text("状态"), "agentId", text("Agent 标识"),
                    "keyword", text("搜索词"), "limit", integer("数量，1–100"), "days", integer("最近天数，1–90")), List.of()),
            new Tool("reachai_run_compare", "对比两次运行的摘要、步骤、工具调用和守卫决策差异；两次运行都要有读取权限。",
                    PlatformPermissions.RUNOPS_READ, Map.of("traceId", text("基准运行"), "candidateTraceId", text("对比运行")),
                    List.of("traceId", "candidateTraceId")),
            new Tool("reachai_run_request_replay", "申请本人审核一次运行重放：用新的输入再次执行该运行的已发布 Agent 版本，以你的身份运行，工具可能产生真实副作用，所以需要本人批准。原始输入不保存，必须提供 messageOverride。",
                    PlatformPermissions.RUNOPS_OPERATE, Map.of("traceId", text("要重放的运行"), "messageOverride", Map.of("type", "string", "maxLength", 8000, "description", "重放输入，最多 8000 字"),
                    "sessionId", text("会话标识，可选"), "invocationId", text("本次申请的小写 UUID")),
                    List.of("traceId", "messageOverride", "invocationId"), false),
            new Tool("reachai_run_execute_approved_replay", "执行本人已批准的一次运行重放；结果未知时查询原审批并在最近运行中查找，不新建申请重试。",
                    PlatformPermissions.RUNOPS_OPERATE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_eval_dataset_create", "新建评测数据集，按目标 Agent 的项目授权；评测运行在只读沙箱中执行。结果未知时先读取数据集列表，不要直接再次创建。",
                    PlatformPermissions.AGENT_EVALUATE, Map.of("dataset", McpPlatformInputSchemas.dataset(true)),
                    List.of("dataset"), false),
            new Tool("reachai_eval_dataset_version_create", "为评测数据集新建一个版本（用例列表）。结果未知时先读取数据集，不要直接再次创建。",
                    PlatformPermissions.AGENT_EVALUATE, Map.of("datasetId", integer("数据集编号"),
                    "version", McpPlatformInputSchemas.dataset(false)), List.of("datasetId", "version"), false),
            new Tool("reachai_eval_dataset_version_from_trace", "从运行记录生成数据集的新版本。结果未知时先读取数据集。",
                    PlatformPermissions.AGENT_EVALUATE, Map.of("datasetId", integer("数据集编号"),
                    "source", McpPlatformInputSchemas.evalSource(false)), List.of("datasetId", "source"), false),
            new Tool("reachai_eval_experiment_create", "新建并启动一次评测实验（会消耗模型调用，但在只读沙箱中执行，不产生业务副作用）。结果未知时先读取实验列表。",
                    PlatformPermissions.AGENT_EVALUATE, Map.of("experiment", McpPlatformInputSchemas.experiment()),
                    List.of("experiment"), false),
            new Tool("reachai_eval_experiment_cancel", "取消进行中的评测实验，可以安全地再次执行。",
                    PlatformPermissions.AGENT_EVALUATE, Map.of("experimentId", integer("实验编号")), List.of("experimentId"), false),
            new Tool("reachai_eval_experiment_items", "分页读取评测实验的逐条结果。",
                    PlatformPermissions.AGENT_EVALUATE, Map.of("experimentId", integer("实验编号"), "variantId", integer("变体编号，可选"),
                    "page", integer("页码，从 1 开始"), "pageSize", integer("每页数量，1–100")), List.of("experimentId")),
            new Tool("reachai_run_workflow_candidate_eligibility", "检查一次运行能否沉淀成 Workflow 候选（已完成的 Agent 运行、恰好一次规划和一次 Workflow 调用、无审批和拒绝等），返回阻塞原因和依据。",
                    PlatformPermissions.RUNOPS_READ, Map.of("traceId", text("运行追踪标识")), List.of("traceId")),
            new Tool("reachai_run_workflow_candidate_create", "为符合条件的运行创建（或复用已有的）Workflow 候选编码任务，产出只是草稿 Workflow，不会发布或挂到 Agent。需要运行所属项目的平台或 Workflow 写权限，创建人记为当前账号。结果未知时先列出 AI 编码任务。",
                    PlatformPermissions.RUNOPS_READ, Map.of("traceId", text("运行追踪标识"), "executorProvider", text("执行方，默认 CODEX")), List.of("traceId"), false),
            new Tool("reachai_eval_evaluator_suites", "查看 EvalOps v2 裁判套件及版本列表（需要全局评测权限）。",
                    PlatformPermissions.AGENT_EVALUATE, Map.of(), List.of()),
            new Tool("reachai_eval_readiness", "查看 Agent 评测所需模型与依赖是否就绪，不运行评测。",
                    PlatformPermissions.AGENT_EVALUATE, Map.of(), List.of()),
            new Tool("reachai_eval_datasets", "查看评测数据集；传 agentId 时按该 Agent 的项目授权，否则需要全局评测权限。",
                    PlatformPermissions.AGENT_EVALUATE, Map.of("agentId", text("可选，评测目标 Agent 标识")), List.of()),
            new Tool("reachai_eval_dataset_get", "读取一个评测数据集及其版本，按数据集所属项目授权。",
                    PlatformPermissions.AGENT_EVALUATE, Map.of("datasetId", integer("数据集编号")), List.of("datasetId")),
            new Tool("reachai_eval_experiments", "查看评测实验及状态；传 agentId 时按该 Agent 的项目授权，否则需要全局评测权限。",
                    PlatformPermissions.AGENT_EVALUATE, Map.of("agentId", text("可选，评测目标 Agent 标识")), List.of()),
            new Tool("reachai_eval_experiment_get", "读取一个评测实验的配置、进度与汇总结果，按所属项目授权；查询不会重新运行。",
                    PlatformPermissions.AGENT_EVALUATE, Map.of("experimentId", integer("实验编号")), List.of("experimentId")),
            new Tool("reachai_run_overview", "运行概览聚合统计：按时间窗口（1–90 天）全量统计运行总次数、运行类型构成、使用人数、已记录 Token、时段趋势、TOP Agent、按项目汇总及当前待处理的挂起运行，不受列表 100 条上限截断；按全局或已授权项目范围统计。",
                    PlatformPermissions.RUNOPS_READ, Map.of(
                    "projectCode", text("可选，项目编码；不传时汇总全部已授权项目"),
                    "days", integer("最近天数，1–90，默认 1")), List.of()),
            new Tool("reachai_runs_list", "查询运行记录，可按项目、状态和 Agent 筛选。",
                    PlatformPermissions.RUNOPS_READ, Map.of(
                    "projectCode", text("项目编码"), "status", text("运行状态"), "agentId", text("Agent 标识"),
                    "keyword", text("搜索词"), "limit", integer("返回数量，1–100"), "days", integer("查询天数，1–365")), List.of()),
            new Tool("reachai_run_get", "读取一次运行的详情及排查信息。",
                    PlatformPermissions.RUNOPS_READ, Map.of("traceId", text("运行 Trace 标识")), List.of("traceId")),
            new Tool("reachai_trace_get", "读取一次运行的原始轨迹（每一步的输入输出与耗时），与轨迹详情页相同；按运行所属项目授权。",
                    PlatformPermissions.RUNOPS_READ, Map.of("traceId", text("运行 Trace 标识")), List.of("traceId")),
            new Tool("reachai_runtime_human_approvals", "查看运行中等待人工确认的步骤（调试与试运行中的人工审批节点）；按 Agent 所属项目授权。只读，确认仍由人在调试页面操作。",
                    PlatformPermissions.AGENT_DEBUG, Map.of("agentId", text("Agent 标识"), "userId", text("运行用户"), "limit", integer("数量，1–200")), List.of())
    );

    private static final Set<String> TOOL_NAMES = TOOLS.stream()
            .map(Tool::name)
            .collect(Collectors.toUnmodifiableSet());

    private McpPlatformRunAutomationEvalTools() {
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
            case "reachai_run_workflow_candidate_eligibility" -> ctx.runCandidates.eligibility(identity, requiredText(arguments, "traceId"));
            case "reachai_run_workflow_candidate_create" -> ctx.runCandidates.create(identity, requiredText(arguments, "traceId"), optionalText(arguments, "executorProvider"));
            case "reachai_run_diagnostics" -> {
                    Map<String, Object> query = new LinkedHashMap<>();
                    for (String field : List.of("projectCode", "status", "agentId", "keyword")) query.put(field, optionalText(arguments, field));
                    query.put("limit", boundedInt(arguments, "limit", 50, 100)); query.put("days", boundedInt(arguments, "days", 7, 90));
                    yield ctx.runOps.direct(identity, McpPlatformRunOpsPort.Operation.DIAGNOSTICS, null, null, query, null);
                }
            case "reachai_run_compare" -> ctx.runOps.direct(identity, McpPlatformRunOpsPort.Operation.COMPARE,
                        requiredText(arguments, "traceId"), requiredText(arguments, "candidateTraceId"), Map.of(), null);
            case "reachai_run_request_replay" -> ctx.runOps.requestReplay(identity, requiredText(arguments, "traceId"),
                        requiredText(arguments, "messageOverride", 8000), optionalText(arguments, "sessionId"), invocationId(arguments));
            case "reachai_run_execute_approved_replay" -> ctx.runOps.executeReplay(identity, requiredText(arguments, "approvalId"));
            case "reachai_eval_dataset_create" -> ctx.runOps.direct(identity, McpPlatformRunOpsPort.Operation.EVAL_DATASET_CREATE,
                        null, null, Map.of(), requiredObject(arguments, "dataset"));
            case "reachai_eval_dataset_version_create" -> ctx.runOps.direct(identity, McpPlatformRunOpsPort.Operation.EVAL_DATASET_VERSION_CREATE,
                        String.valueOf(requiredLong(arguments, "datasetId")), null, Map.of(), requiredObject(arguments, "version"));
            case "reachai_eval_dataset_version_from_trace" -> ctx.runOps.direct(identity, McpPlatformRunOpsPort.Operation.EVAL_DATASET_VERSION_FROM_TRACE,
                        String.valueOf(requiredLong(arguments, "datasetId")), null, Map.of(), requiredObject(arguments, "source"));
            case "reachai_eval_experiment_create" -> ctx.runOps.direct(identity, McpPlatformRunOpsPort.Operation.EVAL_EXPERIMENT_CREATE,
                        null, null, Map.of(), requiredObject(arguments, "experiment"));
            case "reachai_eval_experiment_cancel" -> ctx.runOps.direct(identity, McpPlatformRunOpsPort.Operation.EVAL_EXPERIMENT_CANCEL,
                        String.valueOf(requiredLong(arguments, "experimentId")), null, Map.of(), null);
            case "reachai_eval_experiment_items" -> {
                    Map<String, Object> query = new LinkedHashMap<>();
                    query.put("page", boundedInt(arguments, "page", 1, 10000)); query.put("pageSize", boundedInt(arguments, "pageSize", 50, 100));
                    Long variant = optionalLong(arguments, "variantId");
                    yield ctx.runOps.direct(identity, McpPlatformRunOpsPort.Operation.EVAL_EXPERIMENT_ITEMS,
                            String.valueOf(requiredLong(arguments, "experimentId")), variant == null ? null : String.valueOf(variant), query, null);
                }
            case "reachai_automations_list" -> {
                    Map<String, Object> query = new LinkedHashMap<>();
                    query.put("projectCode", optionalText(arguments, "projectCode")); query.put("status", optionalText(arguments, "status"));
                    query.put("keyword", optionalText(arguments, "keyword")); query.put("limit", boundedInt(arguments, "limit", 50, 200));
                    yield ctx.automations.call(actor, McpPlatformAutomationPort.Operation.LIST, null, null, query, null);
                }
            case "reachai_automation_readiness" -> ctx.automations.call(actor, McpPlatformAutomationPort.Operation.READINESS, null, null, Map.of(), null);
            case "reachai_automation_get" -> ctx.automations.call(actor, McpPlatformAutomationPort.Operation.GET, requiredText(arguments, "automationKey"), null, Map.of(), null);
            case "reachai_automation_occurrences" -> {
                    Map<String, Object> query = new LinkedHashMap<>();
                    query.put("status", optionalText(arguments, "status")); query.put("limit", boundedInt(arguments, "limit", 50, 200));
                    yield ctx.automations.call(actor, McpPlatformAutomationPort.Operation.OCCURRENCES, requiredText(arguments, "automationKey"), null, query, null);
                }
            case "reachai_automation_pause" -> ctx.automationChanges.pause(identity, requiredText(arguments, "automationKey"), requiredLong(arguments, "expectedRevision"));
            case "reachai_automation_run_now" -> ctx.automationChanges.operate(identity, McpPlatformAutomationPort.Operation.RUN,
                        requiredText(arguments, "automationKey"), null, Map.of("requestId", invocationId(arguments),
                                "expectedRevision", requiredLong(arguments, "expectedRevision")));
            case "reachai_automation_occurrence_retry" -> ctx.automationChanges.operate(identity, McpPlatformAutomationPort.Operation.RETRY,
                        requiredText(arguments, "automationKey"), requiredLong(arguments, "occurrenceId"), null);
            case "reachai_automation_occurrence_cancel" -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    if (optionalText(arguments, "reason") != null) body.put("reason", optionalText(arguments, "reason"));
                    yield ctx.automationChanges.operate(identity, McpPlatformAutomationPort.Operation.CANCEL,
                            requiredText(arguments, "automationKey"), requiredLong(arguments, "occurrenceId"), body);
                }
            case "reachai_automation_request_change" -> ctx.automationChanges.request(identity,
                        McpPlatformAutomationService.Change.valueOf(enumText(arguments, "operation", Set.of("CREATE", "UPDATE", "RESUME", "ARCHIVE"))),
                        optionalText(arguments, "automationKey"), objectArgument(arguments, "fields"), invocationId(arguments));
            case "reachai_automation_execute_approved_change" -> ctx.automationChanges.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_eval_readiness" -> ctx.reads.evalReadiness(actor);
            case "reachai_eval_evaluator_suites" -> ctx.reads.listEvalEvaluatorSuites(actor);
            case "reachai_eval_datasets" -> ctx.reads.listEvalDatasets(actor, optionalText(arguments, "agentId"));
            case "reachai_eval_dataset_get" -> ctx.reads.getEvalDataset(actor, requiredLong(arguments, "datasetId"));
            case "reachai_eval_experiments" -> ctx.reads.listEvalExperiments(actor, optionalText(arguments, "agentId"));
            case "reachai_eval_experiment_get" -> ctx.reads.getEvalExperiment(actor, requiredLong(arguments, "experimentId"));
            case "reachai_run_overview" -> ctx.reads.getRunOpsOverview(actor, optionalText(arguments, "projectCode"),
                        boundedInt(arguments, "days", 1, 90));
            case "reachai_runs_list" -> ctx.reads.listRunOps(actor, optionalText(arguments, "projectCode"),
                        optionalText(arguments, "status"), optionalText(arguments, "agentId"),
                        optionalText(arguments, "keyword"), boundedInt(arguments, "limit", 50, 100),
                        boundedInt(arguments, "days", 7, 365));
            case "reachai_run_get" -> ctx.reads.getRunOpsDetail(actor, requiredText(arguments, "traceId"));
            case "reachai_trace_get" -> ctx.reads.getTrace(actor, requiredText(arguments, "traceId"));
            case "reachai_runtime_human_approvals" -> ctx.reads.listHumanApprovals(actor, optionalText(arguments, "agentId"),
                        optionalText(arguments, "userId"), boundedInt(arguments, "limit", 50, 200));
            default -> throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform tool");
        };
    }
}
