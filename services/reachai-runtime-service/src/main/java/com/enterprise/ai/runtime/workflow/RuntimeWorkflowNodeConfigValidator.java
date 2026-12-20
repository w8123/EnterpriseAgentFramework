package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.context.WorkflowVariableNamespaces;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.firstPresent;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.firstText;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.hasRouteEdge;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.hasUnconditionalEdge;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.intValue;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.isUnsetNumeric;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.mapValue;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.routeCondition;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.routesEquivalent;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.strictDoubleValue;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.strictIntValue;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.text;

/** Validates node parameters and execution policies without resolving catalog resources. */
final class RuntimeWorkflowNodeConfigValidator {

    void validateOutputAlias(GraphSpec.Node node,
                             Map<String, String> aliases,
                             RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        String alias = text(config.get("outputAlias"));
        if (!StringUtils.hasText(alias)) {
            return;
        }
        if (!WorkflowVariableNamespaces.isValidAlias(alias)) {
            report.error("GRAPH_OUTPUT_ALIAS_INVALID", node.getId(),
                    "outputAlias must be a simple identifier");
            return;
        }
        if (WorkflowVariableNamespaces.isReservedAlias(alias)) {
            // USER_INPUT may intentionally use params; allow only that reserved alias.
            String type = AgentGraphNodeType.normalize(node.getType());
            if (!("USER_INPUT".equals(type) && "params".equals(alias))) {
                report.error("GRAPH_OUTPUT_ALIAS_RESERVED", node.getId(),
                        "outputAlias must not use reserved name: " + alias);
                return;
            }
        }
        String previous = aliases.putIfAbsent(alias, node.getId());
        if (previous != null) {
            report.error("GRAPH_OUTPUT_ALIAS_DUPLICATE", node.getId(),
                    "Duplicate outputAlias '" + alias + "' also used by node " + previous);
        }
    }

    private static final Set<String> TIMEOUT_UNSUPPORTED_TYPES = Set.of(
            "USER_INPUT", "INTERACTION", "HUMAN_APPROVAL", "PAGE_ACTION", "ANSWER");

    void validateErrorPolicy(GraphSpec.Node node,
                             Set<String> nodeIds,
                             RuntimeWorkflowReleaseValidationResult.Builder report) {
        GraphSpec.ErrorPolicy policy = node.getErrorPolicy();
        if (policy != null && policy.getTimeoutMs() != null) {
            long timeout = policy.getTimeoutMs();
            String nodeType = AgentGraphNodeType.normalize(node.getType());
            if (TIMEOUT_UNSUPPORTED_TYPES.contains(nodeType)) {
                report.error("GRAPH_TIMEOUT_NOT_ALLOWED", node.getId(),
                        "ErrorPolicy.timeoutMs is not supported for node type: " + nodeType);
            } else if (timeout < 1_000L || timeout > 600_000L) {
                report.error("GRAPH_TIMEOUT_INVALID", node.getId(),
                        "ErrorPolicy.timeoutMs must be between 1000 and 600000");
            }
        }
        if (policy == null || !StringUtils.hasText(policy.getStrategy())) {
            return;
        }
        String strategy = policy.getStrategy().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("TERMINATE", "CONTINUE", "FALLBACK").contains(strategy)) {
            report.error("GRAPH_ERROR_POLICY_INVALID", node.getId(),
                    "ErrorPolicy.strategy must be TERMINATE, CONTINUE or FALLBACK");
            return;
        }
        if ("FALLBACK".equals(strategy)) {
            String fallback = text(policy.getFallbackNodeId());
            if (!StringUtils.hasText(fallback) || !nodeIds.contains(fallback)) {
                report.error("GRAPH_FALLBACK_NODE_MISSING", node.getId(),
                        "ErrorPolicy FALLBACK requires an existing fallbackNodeId");
            } else if (fallback.equals(node.getId())) {
                report.error("GRAPH_FALLBACK_SELF", node.getId(),
                        "ErrorPolicy FALLBACK must not point to the same node");
            }
        }
    }

    void validateRetryPolicy(GraphSpec.Node node,
                             RuntimeWorkflowReleaseValidationResult.Builder report) {
        GraphSpec.RetryPolicy retry = node.getRetry();
        if (retry == null || !Boolean.TRUE.equals(retry.getEnabled())) {
            return;
        }
        String nodeType = AgentGraphNodeType.normalize(node.getType());
        Optional<AgentGraphNodeType> type = AgentGraphNodeType.find(nodeType);
        if (type.isEmpty() || !type.get().retryable()) {
            report.error("GRAPH_RETRY_NOT_ALLOWED", node.getId(),
                    "RetryPolicy.enabled is not allowed for non-retryable node type: " + nodeType);
        }
        Integer maxAttempts = retry.getMaxAttempts();
        if (maxAttempts == null || maxAttempts < 1 || maxAttempts > 5) {
            report.error("GRAPH_RETRY_ATTEMPTS_INVALID", node.getId(),
                    "RetryPolicy.maxAttempts must be between 1 and 5");
        }
        Long backoff = retry.getBackoffMs();
        if (backoff != null && (backoff < 0 || backoff > 10_000L)) {
            report.error("GRAPH_RETRY_BACKOFF_INVALID", node.getId(),
                    "RetryPolicy.backoffMs must be between 0 and 10000");
        }
        if ("HTTP_REQUEST".equals(nodeType)) {
            Map<String, Object> effective = mergedConfig(node, "httpConfig");
            String method = firstText(text(effective.get("method")), "GET").toUpperCase(Locale.ROOT);
            boolean idempotent = "GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method);
            boolean allowNonIdempotent = Boolean.TRUE.equals(effective.get("retryAllowNonIdempotent"))
                    || "true".equalsIgnoreCase(text(effective.get("retryAllowNonIdempotent")));
            if (!idempotent && !allowNonIdempotent) {
                report.error("GRAPH_HTTP_RETRY_NON_IDEMPOTENT", node.getId(),
                        "HTTP_REQUEST retry for non-idempotent method requires retryAllowNonIdempotent=true");
            }
        }
        if ("MCP_CALL".equals(nodeType) && maxAttempts != null && maxAttempts > 1) {
            Map<String, Object> effective = mergedConfig(node, "mcpConfig");
            boolean allowNonIdempotent = Boolean.TRUE.equals(effective.get("retryAllowNonIdempotent"))
                    || "true".equalsIgnoreCase(text(effective.get("retryAllowNonIdempotent")));
            if (!allowNonIdempotent) {
                report.error("GRAPH_MCP_RETRY_NON_IDEMPOTENT", node.getId(),
                        "MCP_CALL retry with maxAttempts > 1 requires retryAllowNonIdempotent=true");
            }
        }
    }

    private static final Set<String> VARIABLE_ASSIGN_OPERATORS = Set.of(
            "set", "overwrite", "append", "extend", "clear",
            "increment", "add", "decrement", "subtract", "multiply", "divide");

    void validateVariableAssign(GraphSpec.Node node,
                                RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        Map<String, Object> assignments = mapValue(config.get("assignments"));
        List<?> operations = config.get("operations") instanceof List<?> list ? list : List.of();
        if (assignments.isEmpty() && operations.isEmpty()) {
            report.error("GRAPH_ASSIGNMENTS_REQUIRED", node.getId(),
                    "VARIABLE_ASSIGN requires non-empty assignments or operations");
            return;
        }
        for (String target : assignments.keySet()) {
            try {
                WorkflowVariableNamespaces.normalizeBusinessWriteTarget(target);
            } catch (IllegalArgumentException ex) {
                report.error("GRAPH_ASSIGNMENT_TARGET_INVALID", node.getId(),
                        "Invalid assignment target '" + target + "': " + ex.getMessage());
            }
        }
        for (Object rawOp : operations) {
            Map<String, Object> op = mapValue(rawOp);
            String target = text(op.get("target"));
            if (!StringUtils.hasText(target)) {
                report.error("GRAPH_ASSIGNMENT_TARGET_INVALID", node.getId(),
                        "VARIABLE_ASSIGN operation target is required");
            } else {
                try {
                    WorkflowVariableNamespaces.normalizeBusinessWriteTarget(target);
                } catch (IllegalArgumentException ex) {
                    report.error("GRAPH_ASSIGNMENT_TARGET_INVALID", node.getId(),
                            "Invalid assignment target '" + target + "': " + ex.getMessage());
                }
            }
            String operator = firstText(text(op.get("operator")), "set").toLowerCase(Locale.ROOT);
            if (!VARIABLE_ASSIGN_OPERATORS.contains(operator)) {
                report.error("GRAPH_ASSIGNMENT_OPERATOR_INVALID", node.getId(),
                        "Unsupported VARIABLE_ASSIGN operator: " + operator);
            }
        }
    }

    private static final Set<String> LIST_OPERATIONS = Set.of("filter", "sort", "unique", "limit", "offset", "pluck");
    static final Set<String> CONDITION_OPERATORS = Set.of(
            "exists", "not_empty", "empty", "equals", "eq", "not_equals", "neq", "contains", "not_contains",
            "gt", "gte", "lt", "lte", "starts_with", "ends_with", "in", "not_in", "regex",
            "is_number", "is_text", "is_list", "is_object", "is_boolean");
    private static final java.util.regex.Pattern CODE_INPUT_NAME = java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");
    private static final java.util.regex.Pattern CODE_MAIN_DECLARATION = java.util.regex.Pattern.compile(
            "(?s).*(?:function\\s+main\\s*\\(|(?:const|let|var)\\s+main\\s*=\\s*(?:function\\b|\\([^)]*\\)\\s*=>|[A-Za-z_$][A-Za-z0-9_$]*\\s*=>)).*");

    private static Map<String, Object> mergedConfig(GraphSpec.Node node, String nestedKey) {
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        Map<String, Object> merged = new java.util.LinkedHashMap<>(mapValue(config.get(nestedKey)));
        config.forEach((key, value) -> {
            if (!nestedKey.equals(key) && value != null) merged.put(key, value);
        });
        return merged;
    }

    private static final java.util.regex.Pattern CODE_PYTHON_MAIN_DECLARATION =
            java.util.regex.Pattern.compile("(?s).*\\bdef\\s+main\\s*\\(.*");
    private static final java.util.regex.Pattern SANDBOX_ENV_ID_PATTERN =
            java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    void validateCode(GraphSpec.Node node, RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = mergedConfig(node, "codeConfig");
        String executionMode = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                .normalizeCodeExecutionMode(config.get("executionMode"));
        boolean pluginProcess = Boolean.TRUE.equals(config.get("pluginProcess"));
        if (config.containsKey("pluginProcess") && (!pluginProcess || !"LIGHT".equals(executionMode)
                || !"javascript".equals(text(config.get("language"))))) {
            report.error("GRAPH_PLUGIN_PROCESS_INVALID", node.getId(), "插件进程仅支持轻量 JavaScript 计算");
            return;
        }
        if (!com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.CODE_EXECUTION_MODES.contains(executionMode)) {
            report.error("GRAPH_CODE_EXECUTION_MODE_INVALID", node.getId(),
                    "代码节点 executionMode 仅支持 LIGHT、SANDBOX 或 MANAGED");
        }
        if ("MANAGED".equals(executionMode)) {
            if (!com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.validManagedTask(config)) {
                report.error("GRAPH_MANAGED_TASK_INVALID", node.getId(), "请选择托管执行器并填写 1 到 8000 字的任务目标");
            }
            return;
        }
        String envId = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                .normalizeEnvironmentId(config.get("environmentId"));
        if (StringUtils.hasText(envId) && !SANDBOX_ENV_ID_PATTERN.matcher(envId).matches()) {
            report.error("GRAPH_CODE_ENVIRONMENT_INVALID", node.getId(),
                    "代码节点沙箱环境 ID 格式不合法：" + envId);
        }
        boolean sandboxMode = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                .CODE_EXECUTION_SANDBOX.equals(executionMode);
        String language = firstText(text(config.get("language")), "expression");
        boolean isJavascript = "javascript".equalsIgnoreCase(language) || "js".equalsIgnoreCase(language);
        boolean isPython = "python".equalsIgnoreCase(language)
                || "python3".equalsIgnoreCase(language)
                || "py".equalsIgnoreCase(language);
        if (isJavascript || isPython) {
            String code = text(config.get("code"));
            if (!StringUtils.hasText(code)) {
                report.error("GRAPH_CODE_REQUIRED", node.getId(), "代码节点需要填写代码");
                return;
            }
            int maxCodeLen = pluginProcess ? 12_000 : sandboxMode ? 60_000 : 20_000;
            if (code.length() > maxCodeLen) {
                report.error("GRAPH_CODE_TOO_LONG", node.getId(), "代码超过 " + maxCodeLen + " 个字符");
            }
            if (isJavascript && !CODE_MAIN_DECLARATION.matcher(code).matches()) {
                report.error("GRAPH_CODE_MAIN_MISSING", node.getId(), "代码里需要定义 function main(inputs) { ... }");
            }
            if (isPython && !CODE_PYTHON_MAIN_DECLARATION.matcher(code).matches()) {
                report.error("GRAPH_CODE_MAIN_MISSING", node.getId(), "Python 代码里需要定义 def main(inputs): ...");
            }
            if (config.get("inputs") instanceof Map<?, ?> inputs) {
                for (Object key : inputs.keySet()) {
                    if (!CODE_INPUT_NAME.matcher(String.valueOf(key)).matches()) {
                        report.error("GRAPH_CODE_INPUT_NAME_INVALID", node.getId(), "输入变量名不合法：" + key);
                    }
                }
            }
            Object rawTimeout = config.get("timeoutMs");
            if (!sandboxMode && !isUnsetNumeric(rawTimeout)) {
                Integer timeout = strictIntValue(rawTimeout);
                if (timeout == null || timeout < 100 || timeout > (pluginProcess ? 1000 : 10_000)) {
                    report.error("GRAPH_CODE_TIMEOUT_INVALID", node.getId(), pluginProcess
                            ? "插件运行时限需要在 0.1 到 1 秒之间" : "代码运行时限需要在 0.1 到 10 秒之间");
                }
            }
            return;
        }
        if (sandboxMode) {
            report.error("GRAPH_CODE_SANDBOX_LANGUAGE_INVALID", node.getId(),
                    "独立沙箱模式仅支持 Python 或 JavaScript 代码");
            return;
        }
        if (!"expression".equalsIgnoreCase(language)) {
            report.error("GRAPH_CODE_LANGUAGE_INVALID", node.getId(), "代码节点只支持 javascript、python 或 expression");
            return;
        }
        if (!(config.get("outputs") instanceof Map<?, ?> outputs) || outputs.isEmpty()) {
            report.error("GRAPH_CODE_OUTPUTS_REQUIRED", node.getId(), "表达式模式至少需要一个输出字段");
        }
    }

    void validateSkill(GraphSpec.Node node, RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = mergedConfig(node, "skillConfig");
        Long skillId = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.positiveLong(config.get("skillId"));
        Long skillVersionId = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                .positiveLong(config.get("skillVersionId"));
        if (skillId == null) {
            report.error("GRAPH_SKILL_ID_REQUIRED", node.getId(), "Skill 节点需要选择有效的 skillId");
        }
        if (skillVersionId == null) {
            report.error("GRAPH_SKILL_VERSION_ID_REQUIRED", node.getId(),
                    "Skill 节点需要固定一个已发布的版本 skillVersionId");
        }
        String mode = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                .normalizeSkillMode(config.get("mode"));
        if (mode == null || !com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.SKILL_MODES.contains(mode)) {
            report.error("GRAPH_SKILL_MODE_INVALID", node.getId(), "Skill 节点 mode 必须为 SCRIPT 或 AI");
            return;
        }
        String envId = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                .normalizeEnvironmentId(config.get("environmentId"));
        if (StringUtils.hasText(envId) && !SANDBOX_ENV_ID_PATTERN.matcher(envId).matches()) {
            report.error("GRAPH_SKILL_ENVIRONMENT_INVALID", node.getId(),
                    "Skill 节点沙箱环境 ID 格式不合法：" + envId);
        }
        if (config.get("inputs") != null && !(config.get("inputs") instanceof Map<?, ?>)) {
            report.error("GRAPH_SKILL_INPUTS_INVALID", node.getId(), "Skill 节点的 inputs 需要是对象映射");
        }
        if (com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.SKILL_MODE_SCRIPT.equals(mode)) {
            String scriptPath = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                    .normalizeRelativeScriptPath(config.get("scriptPath"));
            String runtime = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                    .resolveRuntimeForScriptPath(scriptPath);
            if (scriptPath == null || runtime == null) {
                report.error("GRAPH_SKILL_SCRIPT_PATH_INVALID", node.getId(),
                        "SCRIPT 模式的 Skill 节点需要填写合法的包内脚本路径（支持 .py/.js/.mjs/.cjs/.sh/.bash）");
            }
        } else {
            if (!StringUtils.hasText(text(config.get("prompt")))) {
                report.error("GRAPH_SKILL_PROMPT_REQUIRED", node.getId(),
                        "AI 模式的 Skill 节点需要填写任务提示词 prompt");
            }
            Object rawMaxIter = config.get("maxIterations");
            if (!isUnsetNumeric(rawMaxIter)) {
                Integer maxIter = strictIntValue(rawMaxIter);
                if (maxIter == null
                        || maxIter < com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.SKILL_MIN_ITERATIONS
                        || maxIter > com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.SKILL_MAX_ITERATIONS) {
                    report.error("GRAPH_SKILL_MAX_ITERATIONS_INVALID", node.getId(),
                            "AI 模式 Skill 节点的 maxIterations 必须在 1 到 6 之间");
                }
            }
        }
    }

    private static final Set<String> APPROVAL_ON_TIMEOUT_POLICIES = Set.of(
            "", "fail", "expire", "reject", "route_timeout", "timeout");
    private static final Set<String> APPROVAL_WEBHOOK_FORMATS = Set.of(
            "standard", "feishu", "dingtalk", "wecom");

    void validateHumanApproval(GraphSpec.Node node, Map<String, Object> config,
                               List<GraphSpec.Edge> edges,
                               RuntimeWorkflowReleaseValidationResult.Builder report) {
        com.enterprise.ai.runtime.execution.interaction.WorkflowApprovalAssignment assignment =
                com.enterprise.ai.runtime.execution.interaction.WorkflowApprovalAssignment.fromNodeConfig(config);
        if (assignment != null && assignment.isEmpty()) {
            report.error("GRAPH_APPROVAL_ASSIGNEE_REQUIRED", node.getId(), "人工确认选择了「指定审批人」，请至少选一个人员或角色");
        }
        String mode = config == null ? null : firstText(text(config.get("approverMode")), text(config.get("assigneeMode")));
        if (StringUtils.hasText(mode) && !"RUNNER".equalsIgnoreCase(mode) && !"ASSIGNED".equalsIgnoreCase(mode)) {
            report.error("GRAPH_APPROVAL_MODE_INVALID", node.getId(), "人工确认审批人模式仅支持 RUNNER 或 ASSIGNED：" + mode);
        }
        Object timeout = config == null ? null : config.get("timeoutSeconds");
        if (timeout != null) {
            long seconds;
            try {
                seconds = Long.parseLong(String.valueOf(timeout).trim());
            } catch (NumberFormatException ex) {
                seconds = -1;
            }
            if (seconds < 60 || seconds > com.enterprise.ai.runtime.execution.interaction.WorkflowApprovalAssignment.MAX_TTL_SECONDS) {
                report.error("GRAPH_APPROVAL_TIMEOUT_INVALID", node.getId(), "人工确认的等待时间需要在 1 分钟到 30 天之间");
            }
        }
        String onTimeout = config == null ? null : firstText(text(config.get("onTimeout")), text(config.get("timeoutAction")));
        String normalizedOnTimeout = onTimeout == null ? "" : onTimeout.trim().toLowerCase(Locale.ROOT);
        if (!APPROVAL_ON_TIMEOUT_POLICIES.contains(normalizedOnTimeout)) {
            report.error("GRAPH_APPROVAL_TIMEOUT_POLICY_INVALID", node.getId(),
                    "人工确认超时策略不支持：" + onTimeout);
        } else if (("route_timeout".equals(normalizedOnTimeout) || "timeout".equals(normalizedOnTimeout))
                && !hasRouteEdge(edges, node.getId(), "timeout")) {
            report.error("GRAPH_APPROVAL_TIMEOUT_ROUTE_MISSING", node.getId(),
                    "人工确认开启了超时走超时分支，但缺少 route:timeout 出边");
        }
        String notifyUrl = config == null ? null : text(config.get("notifyWebhookUrl"));
        if (StringUtils.hasText(notifyUrl)) {
            boolean validUri = false;
            try {
                java.net.URI uri = java.net.URI.create(notifyUrl.trim());
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
                validUri = ("http".equals(scheme) || "https".equals(scheme))
                        && StringUtils.hasText(uri.getHost())
                        && !StringUtils.hasText(uri.getUserInfo());
            } catch (Exception ignored) {
                validUri = false;
            }
            if (!validUri) {
                report.error("GRAPH_APPROVAL_WEBHOOK_URL_INVALID", node.getId(),
                        "人工确认通知 Webhook URL 必须为合法的 http/https 地址");
            }
        }
        String notifyFormat = config == null ? null : text(config.get("notifyWebhookFormat"));
        if (StringUtils.hasText(notifyFormat)
                && !APPROVAL_WEBHOOK_FORMATS.contains(notifyFormat.trim().toLowerCase(Locale.ROOT))) {
            report.error("GRAPH_APPROVAL_WEBHOOK_FORMAT_INVALID", node.getId(),
                    "人工确认通知格式仅支持 standard、feishu、dingtalk、wecom");
        }
    }

    void validateListOperator(GraphSpec.Node node, RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = mergedConfig(node, "listConfig");
        if (!StringUtils.hasText(text(config.get("source")))) {
            report.error("GRAPH_LIST_SOURCE_REQUIRED", node.getId(), "列表处理需要选择一个列表");
        }
        if (config.get("operations") instanceof List<?> operations) {
            for (Object raw : operations) {
                Map<String, Object> operation = mapValue(raw);
                String type = firstText(text(operation.get("type")), "").toLowerCase(Locale.ROOT);
                if (!LIST_OPERATIONS.contains(type)) {
                    report.error("GRAPH_LIST_OPERATION_INVALID", node.getId(), "不支持的列表操作：" + type);
                } else if ("pluck".equals(type) && !StringUtils.hasText(text(operation.get("field")))) {
                    report.error("GRAPH_LIST_FIELD_REQUIRED", node.getId(), "「提取字段」需要填写字段名");
                } else if ("filter".equals(type) && operation.get("conditions") instanceof List<?> filterConditions) {
                    for (Object rawCond : filterConditions) {
                        String op = text(mapValue(rawCond).get("operator"));
                        if (StringUtils.hasText(op) && !CONDITION_OPERATORS.contains(op.toLowerCase(Locale.ROOT))) {
                            report.error("GRAPH_LIST_FILTER_OPERATOR_INVALID", node.getId(),
                                    "列表筛选条件使用了不支持的运算符：" + op);
                        }
                    }
                } else if (Set.of("limit", "offset").contains(type)) {
                    int count = intValue(operation.get("count"), -1);
                    if (count < 0) {
                        report.error("GRAPH_LIST_COUNT_INVALID", node.getId(), "「取前 N 项 / 跳过」需要一个不小于 0 的数字");
                    }
                }
            }
        } else if (config.get("operations") != null) {
            report.error("GRAPH_LIST_OPERATION_INVALID", node.getId(), "operations 需要是列表");
        }
    }

    private static final Set<String> DOCUMENT_EXTRACT_FORMATS = Set.of("text", "markdown", "json");
    private static final int DOCUMENT_EXTRACT_MAX_REGEX_LENGTH = 512;
    private static final java.util.regex.Pattern DOCUMENT_PATH_EXPR = java.util.regex.Pattern.compile(
            "^(?:[A-Za-z_][A-Za-z0-9_]*|\\d+|\\[\\d+\\])(\\.[A-Za-z0-9_]+|\\[\\d+\\])*$");

    void validateFileNode(GraphSpec.Node node, RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = mergedConfig(node, "fileConfig");
        if (!StringUtils.hasText(text(config.get("sourceExpression")))) {
            report.error("GRAPH_FILE_SOURCE_REQUIRED", node.getId(), "文件节点需要配置来源变量");
        }
        if ("FILE_OUTPUT".equals(node.getType())) {
            try {
                com.enterprise.ai.runtime.sandbox.OfficeReports.validateName(text(config.get("fileName")));
            } catch (IllegalArgumentException invalid) {
                report.error("GRAPH_FILE_NAME_INVALID", node.getId(), "请输入合法的 txt、json、csv、xlsx 或 docx 文件名");
            }
            report.warn("GRAPH_FILE_OUTPUT", node.getId(), "文件将保存到当前项目的员工报表箱，需以员工身份运行");
        }
    }

    void validateDocumentExtract(GraphSpec.Node node, RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = mergedConfig(node, "documentExtractConfig");
        String source = firstText(text(config.get("sourceExpression")), text(config.get("source")));
        if (!StringUtils.hasText(source)) {
            report.error("GRAPH_DOCUMENT_SOURCE_REQUIRED", node.getId(), "文档抽取需要配置 sourceExpression");
        }
        String format = firstText(text(config.get("format")), "text").toLowerCase(Locale.ROOT);
        if (!DOCUMENT_EXTRACT_FORMATS.contains(format)) {
            report.error("GRAPH_DOCUMENT_FORMAT_INVALID", node.getId(), "文档抽取格式必须为 text、markdown 或 json");
        }
        if (config.get("fields") instanceof List<?> fields) {
            Set<String> names = new LinkedHashSet<>();
            for (Object raw : fields) {
                Map<String, Object> field = mapValue(raw);
                String name = text(field.get("name"));
                if (!StringUtils.hasText(name)) {
                    report.error("GRAPH_DOCUMENT_FIELD_NAME_EMPTY", node.getId(), "文档抽取字段名不能为空");
                } else if (!names.add(name.toLowerCase(Locale.ROOT))) {
                    report.error("GRAPH_DOCUMENT_FIELD_NAME_DUPLICATE", node.getId(), "文档抽取字段名重复：" + name);
                }
                String fieldSource = text(field.get("source"));
                if (StringUtils.hasText(fieldSource)) {
                    String regex = fieldSource;
                    if (regex.length() >= 2 && regex.startsWith("/") && regex.endsWith("/")) {
                        regex = regex.substring(1, regex.length() - 1);
                    }
                    if (regex.length() > DOCUMENT_EXTRACT_MAX_REGEX_LENGTH) {
                        report.error("GRAPH_DOCUMENT_FIELD_SOURCE_TOO_LONG", node.getId(),
                                "文档抽取字段正则表达式或路径长度不能超过 512 个字符：" + firstText(name, "unnamed"));
                    } else if (!DOCUMENT_PATH_EXPR.matcher(fieldSource).matches()) {
                        try {
                            java.util.regex.Pattern.compile(regex, java.util.regex.Pattern.MULTILINE);
                        } catch (java.util.regex.PatternSyntaxException ex) {
                            report.error("GRAPH_DOCUMENT_FIELD_REGEX_INVALID", node.getId(),
                                    "文档抽取字段正则表达式不合法（" + firstText(name, "unnamed") + "）：" + ex.getDescription());
                        }
                    }
                }
            }
        }
    }

    /** Returns the pinned (workflowId, versionId) or null after reporting what is missing. */
    String[] validateSubWorkflowReference(GraphSpec.Node node, String parentWorkflowId,
                                          RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> raw = node.getConfig() == null ? Map.of() : node.getConfig();
        Map<String, Object> nested = mapValue(raw.get("subWorkflowConfig"));
        for (String key : List.of("workflowId", "versionId")) {
            if (raw.get(key) != null && nested.get(key) != null
                    && !java.util.Objects.equals(text(raw.get(key)), text(nested.get(key)))) {
                report.error("GRAPH_SUB_WORKFLOW_REFERENCE_CONFLICT", node.getId(), "子流程版本配置冲突，请重新选择");
                return null;
            }
        }
        Map<String, Object> config = mergedConfig(node, "subWorkflowConfig");
        String workflowId = text(config.get("workflowId"));
        String versionId = text(config.get("versionId"));
        if (!StringUtils.hasText(workflowId)) {
            report.error("GRAPH_SUB_WORKFLOW_REQUIRED", node.getId(), "子流程需要选择一个工作流");
            return null;
        }
        if (workflowId.equals(parentWorkflowId)) {
            report.error("GRAPH_SUB_WORKFLOW_CYCLE", node.getId(), "子流程不能调用工作流自己");
            return null;
        }
        if (!StringUtils.hasText(versionId) || !versionId.matches("\\d{1,18}")) {
            report.error("GRAPH_SUB_WORKFLOW_VERSION_REQUIRED", node.getId(), "子流程需要固定一个已发布版本");
            return null;
        }
        if (config.get("inputs") != null && !(config.get("inputs") instanceof Map<?, ?>)) {
            report.error("GRAPH_SUB_WORKFLOW_INPUTS_INVALID", node.getId(), "子流程的输入需要是「名称 → 值」");
        }
        return new String[]{workflowId, versionId};
    }

    void validateKnowledgeWrite(GraphSpec.Node node, RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = mergedConfig(node, "knowledgeWriteConfig");
        if (!StringUtils.hasText(text(config.get("knowledgeBaseCode")))) {
            report.error("GRAPH_KNOWLEDGE_WRITE_KB_REQUIRED", node.getId(), "写知识库需要选择一个知识库");
        }
    }

    void validateTemplateNode(GraphSpec.Node node,
                              RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        String template = firstText(text(config.get("template")), text(config.get("content")));
        if (!StringUtils.hasText(template)) {
            report.error("GRAPH_TEMPLATE_REQUIRED", node.getId(), "TEMPLATE requires template");
        }
    }

    void validateVariableAggregator(GraphSpec.Node node,
                                    RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> effective = mergedConfig(node, "aggregateConfig");
        String mode = firstText(text(effective.get("aggregateMode")), text(effective.get("mode")), "object")
                .toLowerCase(Locale.ROOT);
        if (!Set.of("object", "array", "text", "first_non_empty").contains(mode)) {
            report.error("GRAPH_AGGREGATE_MODE_INVALID", node.getId(),
                    "VARIABLE_AGGREGATOR mode must be object, array, text or first_non_empty");
        }
        Object items = effective.get("items");
        if (!(items instanceof List<?> list) || list.isEmpty()) {
            report.error("GRAPH_AGGREGATE_ITEMS_REQUIRED", node.getId(),
                    "VARIABLE_AGGREGATOR requires items");
            return;
        }
        Set<String> names = new LinkedHashSet<>();
        for (Object rawItem : list) {
            Map<String, Object> item = mapValue(rawItem);
            String source = firstText(text(item.get("source")), text(item.get("expression")));
            if (!StringUtils.hasText(source)) {
                report.error("GRAPH_AGGREGATE_ITEM_SOURCE_REQUIRED", node.getId(),
                        "VARIABLE_AGGREGATOR item.source is required");
            }
            if ("object".equals(mode)) {
                String name = text(item.get("name"));
                if (!StringUtils.hasText(name)) {
                    report.error("GRAPH_AGGREGATE_ITEM_NAME_REQUIRED", node.getId(),
                            "VARIABLE_AGGREGATOR object mode requires unique item.name");
                } else if (!names.add(name.trim().toLowerCase(Locale.ROOT))) {
                    report.error("GRAPH_AGGREGATE_ITEM_NAME_DUPLICATE", node.getId(),
                            "VARIABLE_AGGREGATOR duplicate item.name: " + name);
                }
            }
        }
    }

    private static final int KNOWLEDGE_MAX_METADATA_FILTERS = 20;
    private static final Set<String> KNOWLEDGE_METADATA_FILTER_FIELDS = Set.of(
            "fileName", "fileType", "fileId", "knowledgeBaseCode", "elementType", "sectionPath", "title");
    private static final Set<String> KNOWLEDGE_METADATA_FILTER_OPERATORS = Set.of(
            "equals", "eq", "=", "not_equals", "ne", "!=", "contains", "not_contains", "starts_with", "in");

    void validateKnowledgeRetrieval(GraphSpec.Node node,
                                    Map<String, GraphSpec.Node> byId,
                                    List<GraphSpec.Edge> edges,
                                    RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> effective = mergedConfig(node, "knowledgeConfig");
        Object codes = effective.get("knowledgeBaseCodes");
        boolean hasCodes = (codes instanceof List<?> list && list.stream().anyMatch(item -> StringUtils.hasText(text(item))))
                || StringUtils.hasText(text(effective.get("knowledgeBaseCode")));
        if (!hasCodes) {
            report.error("GRAPH_KNOWLEDGE_BASE_REQUIRED", node.getId(),
                    "KNOWLEDGE_RETRIEVAL requires knowledgeBaseCodes");
        }
        String query = text(effective.get("query"));
        if (!StringUtils.hasText(query)) {
            report.error("GRAPH_KNOWLEDGE_QUERY_REQUIRED", node.getId(),
                    "KNOWLEDGE_RETRIEVAL requires query");
        }
        Object rawTopK = effective.get("topK");
        if (!isUnsetNumeric(rawTopK)) {
            Integer topK = strictIntValue(rawTopK);
            if (topK == null || topK < 1 || topK > 20) {
                report.error("GRAPH_KNOWLEDGE_TOPK_INVALID", node.getId(),
                        "KNOWLEDGE_RETRIEVAL topK must be between 1 and 20");
            }
        }
        Object rawThreshold = firstPresent(effective.get("similarityThreshold"), effective.get("minScore"));
        if (!isUnsetNumeric(rawThreshold)) {
            Double value = strictDoubleValue(rawThreshold);
            if (value == null || value < 0D || value > 1D) {
                report.error("GRAPH_KNOWLEDGE_THRESHOLD_INVALID", node.getId(),
                        "KNOWLEDGE_RETRIEVAL similarityThreshold must be between 0 and 1");
            }
        }
        String searchMode = firstText(text(effective.get("searchMode")), "hybrid").toLowerCase(Locale.ROOT);
        if (!Set.of("vector", "keyword", "hybrid").contains(searchMode)) {
            report.error("GRAPH_KNOWLEDGE_SEARCH_MODE_INVALID", node.getId(),
                    "KNOWLEDGE_RETRIEVAL searchMode must be vector, keyword or hybrid");
        }
        String rawFilterLogic = text(effective.get("metadataFilterLogic"));
        if (StringUtils.hasText(rawFilterLogic)
                && !"AND".equalsIgnoreCase(rawFilterLogic)
                && !"OR".equalsIgnoreCase(rawFilterLogic)) {
            report.error("GRAPH_KNOWLEDGE_METADATA_LOGIC_INVALID", node.getId(),
                    "KNOWLEDGE_RETRIEVAL metadataFilterLogic must be AND or OR");
        }
        Object rawFilters = effective.get("metadataFilters");
        if (rawFilters != null) {
            if (!(rawFilters instanceof List<?> filterList)) {
                report.error("GRAPH_KNOWLEDGE_METADATA_FILTER_INVALID", node.getId(),
                        "KNOWLEDGE_RETRIEVAL metadataFilters must be a list");
            } else {
                if (filterList.size() > KNOWLEDGE_MAX_METADATA_FILTERS) {
                    report.error("GRAPH_KNOWLEDGE_METADATA_FILTER_LIMIT_EXCEEDED", node.getId(),
                            "KNOWLEDGE_RETRIEVAL metadataFilters cannot exceed " + KNOWLEDGE_MAX_METADATA_FILTERS + " items");
                }
                for (Object item : filterList) {
                    if (!(item instanceof Map<?, ?> filterMap)) {
                        report.error("GRAPH_KNOWLEDGE_METADATA_FILTER_INVALID", node.getId(),
                                "KNOWLEDGE_RETRIEVAL metadataFilter item must be an object");
                        continue;
                    }
                    String field = text(filterMap.get("field"));
                    if (!StringUtils.hasText(field) || !KNOWLEDGE_METADATA_FILTER_FIELDS.contains(field)) {
                        report.error("GRAPH_KNOWLEDGE_METADATA_FIELD_INVALID", node.getId(),
                                "KNOWLEDGE_RETRIEVAL metadataFilter uses unsupported field: " + field);
                    }
                    String op = firstText(text(filterMap.get("operator")), "equals").toLowerCase(Locale.ROOT);
                    if (!KNOWLEDGE_METADATA_FILTER_OPERATORS.contains(op)) {
                        report.error("GRAPH_KNOWLEDGE_METADATA_OPERATOR_INVALID", node.getId(),
                                "KNOWLEDGE_RETRIEVAL metadataFilter uses unsupported operator: " + op);
                    }
                }
            }
        }
        String rawEvidencePolicy = text(effective.get("evidencePolicy"));
        String evidencePolicy = StringUtils.hasText(rawEvidencePolicy)
                ? rawEvidencePolicy.toUpperCase(Locale.ROOT)
                : "OPTIONAL";
        if (!Set.of("REQUIRED", "OPTIONAL").contains(evidencePolicy)) {
            report.error("GRAPH_KNOWLEDGE_EVIDENCE_POLICY_INVALID", node.getId(),
                    "KNOWLEDGE_RETRIEVAL evidencePolicy must be REQUIRED or OPTIONAL");
            return;
        }
        if (!StringUtils.hasText(rawEvidencePolicy)) {
            report.warn("GRAPH_KNOWLEDGE_EVIDENCE_POLICY_LEGACY", node.getId(),
                    "Legacy KNOWLEDGE_RETRIEVAL has no evidencePolicy and keeps OPTIONAL fallback semantics");
        }
        if ("REQUIRED".equals(evidencePolicy)) {
            if (!hasRouteEdge(edges, node.getId(), "evidence")) {
                report.error("GRAPH_KNOWLEDGE_EVIDENCE_ROUTE_MISSING", node.getId(),
                        "REQUIRED KNOWLEDGE_RETRIEVAL must have route:evidence outgoing edge");
            }
            if (!hasRouteEdge(edges, node.getId(), "no_evidence")) {
                report.error("GRAPH_KNOWLEDGE_NO_EVIDENCE_ROUTE_MISSING", node.getId(),
                        "REQUIRED KNOWLEDGE_RETRIEVAL must have route:no_evidence outgoing edge");
            }
            if (hasUnconditionalEdge(edges, node.getId())) {
                report.error("GRAPH_KNOWLEDGE_EVIDENCE_FALLBACK_UNSAFE", node.getId(),
                        "REQUIRED KNOWLEDGE_RETRIEVAL must not have always/success fallback edges");
            }
            edges.stream()
                    .filter(edge -> edge != null && node.getId().equals(text(edge.getFrom())))
                    .filter(edge -> routesEquivalent("no_evidence", routeCondition(edge.getCondition())))
                    .forEach(edge -> {
                        GraphSpec.Node target = byId.get(text(edge.getTo()));
                        if (target == null || !"ANSWER".equalsIgnoreCase(text(target.getType()))) {
                            report.error("GRAPH_KNOWLEDGE_NO_EVIDENCE_TARGET_UNSAFE", node.getId(),
                                    "route:no_evidence must target a deterministic ANSWER node");
                        }
                    });
        }
    }

    void validateHttpRequest(GraphSpec.Node node,
                             RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        Map<String, Object> nested = mapValue(config.get("httpConfig"));
        if (config.containsKey("marketRef") || nested.containsKey("marketRef")) {
            report.error("GRAPH_HTTP_API_MARKET_BINDING_REQUIRED", node.getId(),
                    "旧市场 HTTP_REQUEST 引用不能作为受控 API 绑定；请从市场显式接入项目，在 API 详情验证后通过 API 节点重新选择并映射");
        }
        Map<String, Object> effective = mergedConfig(node, "httpConfig");
        String url = text(effective.get("url"));
        if (!StringUtils.hasText(url)) {
            report.error("GRAPH_HTTP_URL_REQUIRED", node.getId(), "HTTP_REQUEST requires url");
        }
        String method = firstText(text(effective.get("method")), "GET").toUpperCase(Locale.ROOT);
        if (!Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS").contains(method)) {
            report.error("GRAPH_HTTP_METHOD_INVALID", node.getId(),
                    "HTTP_REQUEST method is unsupported: " + method);
        }
        String bodyType = firstText(text(effective.get("bodyType")), "none").toLowerCase(Locale.ROOT);
        if (!Set.of("none", "json", "text", "form-urlencoded", "x-www-form-urlencoded",
                "form-data", "multipart", "multipart/form-data").contains(bodyType)) {
            report.error("GRAPH_HTTP_BODY_TYPE_INVALID", node.getId(),
                    "HTTP_REQUEST bodyType must be none, json, text, form-urlencoded, form-data, multipart or multipart/form-data");
        }
        Object rawTimeout = effective.get("timeoutMs");
        if (!isUnsetNumeric(rawTimeout)) {
            Integer timeoutMs = strictIntValue(rawTimeout);
            if (timeoutMs == null || timeoutMs < WorkflowHttpClient.MIN_TIMEOUT_MS
                    || timeoutMs > WorkflowHttpClient.MAX_TIMEOUT_MS) {
                report.error("GRAPH_HTTP_TIMEOUT_INVALID", node.getId(),
                        "HTTP_REQUEST timeoutMs must be between "
                                + WorkflowHttpClient.MIN_TIMEOUT_MS + " and " + WorkflowHttpClient.MAX_TIMEOUT_MS);
            }
        }
    }

    void validateMcpCall(GraphSpec.Node node,
                         RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = mergedConfig(node, "mcpConfig");
        String serverUrl = text(config.get("serverUrl"));
        if (!StringUtils.hasText(serverUrl)) {
            String serverRef = text(config.get("serverRef"));
            if (StringUtils.hasText(serverRef)
                    && (serverRef.toLowerCase(Locale.ROOT).startsWith("http://")
                    || serverRef.toLowerCase(Locale.ROOT).startsWith("https://")
                    || serverRef.contains("{{"))) {
                serverUrl = serverRef;
            }
        }
        if (!StringUtils.hasText(serverUrl)) {
            report.error("GRAPH_MCP_SERVER_URL_REQUIRED", node.getId(),
                    "MCP_CALL requires serverUrl (http:// or https://)");
        } else if (!serverUrl.contains("{{")
                && !serverUrl.toLowerCase(Locale.ROOT).startsWith("http://")
                && !serverUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
            report.error("GRAPH_MCP_SERVER_URL_INVALID", node.getId(),
                    "MCP_CALL serverUrl must start with http:// or https://");
        }
        String toolName = text(config.get("toolName"));
        if (!StringUtils.hasText(toolName)) {
            report.error("GRAPH_MCP_TOOL_NAME_REQUIRED", node.getId(),
                    "MCP_CALL requires toolName");
        }
        Object rawTimeout = config.get("timeoutMs");
        if (!isUnsetNumeric(rawTimeout)) {
            Integer timeoutMs = strictIntValue(rawTimeout);
            if (timeoutMs == null || timeoutMs < WorkflowHttpClient.MIN_TIMEOUT_MS
                    || timeoutMs > WorkflowHttpClient.MAX_TIMEOUT_MS) {
                report.error("GRAPH_MCP_TIMEOUT_INVALID", node.getId(),
                        "MCP_CALL timeoutMs must be between "
                                + WorkflowHttpClient.MIN_TIMEOUT_MS + " and " + WorkflowHttpClient.MAX_TIMEOUT_MS);
            }
        }
    }

    boolean classifierRequiresModelInstance(Map<String, Object> config) {
        String strategy = firstText(text(config.get("strategy")), "KEYWORD");
        return "LLM".equalsIgnoreCase(strategy) || "HYBRID".equalsIgnoreCase(strategy);
    }

    void validateConditionRoutes(GraphSpec.Node node,
                                 Map<String, Object> config,
                                 List<GraphSpec.Edge> edges,
                                 RuntimeWorkflowReleaseValidationResult.Builder report) {
        Object rawGroups = firstPresent(config.get("conditionGroups"),
                firstPresent(config.get("groups"), config.get("cases")));
        if (!(rawGroups instanceof List<?> groups) || groups.isEmpty()) {
            report.warn("GRAPH_CONDITION_GROUPS_EMPTY", node.getId(),
                    "IF_ELSE has no conditionGroups/cases configured and will always route to defaultRoute");
        } else {
            for (Object rawGroup : groups) {
                Map<String, Object> group = mapValue(rawGroup);
                String groupId = text(group.get("id"));
                if (StringUtils.hasText(groupId) && !hasRouteEdge(edges, node.getId(), groupId)) {
                    report.error("GRAPH_CONDITION_GROUP_ROUTE_MISSING", node.getId(),
                            "IF_ELSE condition group has no matching outgoing edge: " + groupId);
                }
                if (group.get("conditions") instanceof List<?> conditions) {
                    for (Object rawCond : conditions) {
                        Map<String, Object> cond = mapValue(rawCond);
                        String left = firstText(text(cond.get("left")), text(cond.get("variable")));
                        if (!StringUtils.hasText(left)) {
                            report.error("GRAPH_CONDITION_LEFT_REQUIRED", node.getId(),
                                    "IF_ELSE condition requires a non-empty left operand");
                        }
                        String op = text(cond.get("operator"));
                        if (StringUtils.hasText(op) && !CONDITION_OPERATORS.contains(op.toLowerCase(Locale.ROOT))) {
                            report.error("GRAPH_CONDITION_OPERATOR_INVALID", node.getId(),
                                    "IF_ELSE condition uses unsupported operator: " + op);
                        }
                    }
                }
            }
        }
        String defaultRoute = firstText(text(config.get("defaultRoute")), "else");
        if (!hasRouteEdge(edges, node.getId(), defaultRoute)) {
            report.error("GRAPH_CONDITION_DEFAULT_ROUTE_MISSING", node.getId(),
                    "IF_ELSE default route has no matching outgoing edge: " + defaultRoute);
        }
    }

    void validateToolReference(GraphSpec.Node node,
                               String nodeType,
                               RuntimeWorkflowReleaseValidationResult.Builder report) {
        if (!StringUtils.hasText(resolveToolReference(node))) {
            report.error("GRAPH_TOOL_REF_REQUIRED", node.getId(),
                    nodeType + " requires ref.qualifiedName/name or a configured qualifiedName/ref/toolName");
        }
    }

    private String resolveToolReference(GraphSpec.Node node) {
        if (node.getRef() != null) {
            String reference = firstText(
                    text(node.getRef().getQualifiedName()),
                    text(node.getRef().getName()));
            if (StringUtils.hasText(reference)) {
                return reference;
            }
        }
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        Map<String, Object> nested = mapValue(config.get("toolConfig"));
        return firstText(
                text(config.get("qualifiedName")),
                configuredReference(config.get("ref")),
                text(config.get("toolName")),
                nested.isEmpty() ? null : text(nested.get("qualifiedName")),
                nested.isEmpty() ? null : configuredReference(nested.get("ref")),
                nested.isEmpty() ? null : text(nested.get("toolName")));
    }

    private String configuredReference(Object rawReference) {
        Map<String, Object> reference = mapValue(rawReference);
        if (!reference.isEmpty()) {
            return firstText(
                    text(reference.get("qualifiedName")),
                    text(reference.get("name")),
                    reference.get("ref") instanceof Map<?, ?>
                            ? configuredReference(reference.get("ref"))
                            : text(reference.get("ref")),
                    text(reference.get("toolName")));
        }
        return text(rawReference);
    }

    private static final Set<String> LLM_SCHEMA_TYPES = Set.of("string", "number", "integer", "boolean", "object", "array");

    void validateConversationVariables(List<Map<String, Object>> conversationVariables,
                                       RuntimeWorkflowReleaseValidationResult.Builder report) {
        if (conversationVariables == null || conversationVariables.isEmpty()) {
            return;
        }
        Set<String> seenNames = new LinkedHashSet<>();
        for (Map<String, Object> decl : conversationVariables) {
            if (decl == null) {
                report.error("GRAPH_CONVERSATION_VAR_NAME_INVALID", null,
                        "Conversation variable declaration cannot be null");
                continue;
            }
            String name = text(decl.get("name"));
            if (!StringUtils.hasText(name) || !WorkflowVariableNamespaces.isValidAlias(name)) {
                report.error("GRAPH_CONVERSATION_VAR_NAME_INVALID", null,
                        "Conversation variable name must be a valid identifier: " + name);
            } else if (WorkflowVariableNamespaces.isReservedAlias(name) || "item".equals(name)) {
                report.error("GRAPH_CONVERSATION_VAR_NAME_RESERVED", null,
                        "Conversation variable name must not use reserved namespace: " + name);
            } else if (!seenNames.add(name)) {
                report.error("GRAPH_CONVERSATION_VAR_DUPLICATE", null,
                        "Duplicate conversation variable name: " + name);
            }
            Object rawType = decl.get("type");
            if (rawType != null) {
                String normalizedType = text(rawType).toLowerCase(Locale.ROOT);
                if (!StringUtils.hasText(normalizedType) || !LLM_SCHEMA_TYPES.contains(normalizedType)) {
                    report.error("GRAPH_CONVERSATION_VAR_TYPE_INVALID", null,
                            "Unsupported conversation variable type: " + rawType);
                }
            }
        }
    }

    void validateLlm(GraphSpec.Node node,
                     RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = mergedConfig(node, "llmConfig");
        String outputFormat = text(config.get("outputFormat"));
        if (StringUtils.hasText(outputFormat) && !Set.of("text", "json").contains(outputFormat.toLowerCase(Locale.ROOT))) {
            report.error("GRAPH_LLM_OUTPUT_FORMAT_INVALID", node.getId(),
                    "LLM outputFormat must be text or json");
        }
        boolean structuredRequested = Boolean.TRUE.equals(config.get("structuredOutput"))
                || "true".equalsIgnoreCase(text(config.get("structuredOutput")))
                || "json".equalsIgnoreCase(outputFormat);
        Object rawSchema = config.get("outputSchema");
        if (structuredRequested && rawSchema instanceof List<?> fields && !fields.isEmpty()) {
            Set<String> names = new LinkedHashSet<>();
            for (Object item : fields) {
                Map<String, Object> field = mapValue(item);
                String name = text(field.get("name"));
                if (!StringUtils.hasText(name)) {
                    report.error("GRAPH_LLM_SCHEMA_FIELD_NAME_EMPTY", node.getId(),
                            "LLM outputSchema field name is required");
                } else if (!names.add(name.toLowerCase(Locale.ROOT))) {
                    report.error("GRAPH_LLM_SCHEMA_FIELD_NAME_DUPLICATE", node.getId(),
                            "Duplicate LLM outputSchema field name: " + name);
                }
                String type = text(field.get("type"));
                if (StringUtils.hasText(type) && !LLM_SCHEMA_TYPES.contains(type.toLowerCase(Locale.ROOT))) {
                    report.error("GRAPH_LLM_SCHEMA_FIELD_TYPE_INVALID", node.getId(),
                            "Unsupported LLM outputSchema field type: " + type);
                }
            }
        }
    }

    void validateParameterExtract(GraphSpec.Node node,
                                  Map<String, Object> config,
                                  RuntimeWorkflowReleaseValidationResult.Builder report) {
        Object rawFields = firstPresent(config.get("fields"), config.get("parameters"));
        if (!(rawFields instanceof List<?> fields) || fields.isEmpty()) {
            report.error("GRAPH_PARAMETER_FIELDS_REQUIRED", node.getId(),
                    "PARAMETER_EXTRACT requires at least one target field");
            return;
        }
        Set<String> names = new LinkedHashSet<>();
        for (Object item : fields) {
            String name = text(mapValue(item).get("name"));
            if (!StringUtils.hasText(name)) {
                report.error("GRAPH_PARAMETER_FIELD_NAME_EMPTY", node.getId(),
                        "PARAMETER_EXTRACT field name is required");
            } else if (!names.add(name.toLowerCase(Locale.ROOT))) {
                report.error("GRAPH_PARAMETER_FIELD_NAME_DUPLICATE", node.getId(),
                        "Duplicate PARAMETER_EXTRACT field name: " + name);
            }
        }
        String explicitMode = firstText(text(config.get("extractMode")), text(config.get("mode")));
        String mode = StringUtils.hasText(explicitMode)
                ? explicitMode
                : (StringUtils.hasText(text(config.get("modelInstanceId"))) || StringUtils.hasText(text(config.get("instruction")))
                        ? "LLM" : "expression");
        String inputExpression = firstText(text(config.get("inputExpression")), text(config.get("input")), "input");
        String userPrompt = text(config.get("userPrompt"));
        if ("LLM".equalsIgnoreCase(mode)
                && inputExpression.startsWith("nodeOutput.")
                && StringUtils.hasText(userPrompt)
                && !compactWhitespace(userPrompt).contains(compactWhitespace(inputExpression))) {
            report.error("GRAPH_PARAMETER_USER_PROMPT_INPUT_MISSING", node.getId(),
                    "PARAMETER_EXTRACT userPrompt overrides inputExpression; include {{ "
                            + inputExpression + " }} in userPrompt or leave userPrompt empty");
        }
    }

    private String compactWhitespace(String value) {
        return value == null ? "" : value.replaceAll("\\s+", "");
    }

    void validateIntentClassifier(GraphSpec.Node node,
                                  Map<String, Object> config,
                                  List<GraphSpec.Edge> edges,
                                  RuntimeWorkflowReleaseValidationResult.Builder report) {
        Object rawClasses = firstPresent(config.get("classes"), config.get("categories"));
        List<?> classes = rawClasses instanceof List<?> items ? items : List.of();
        if (classes.isEmpty()) {
            report.error("GRAPH_CLASSIFIER_CLASSES_REQUIRED", node.getId(),
                    "INTENT_CLASSIFIER requires at least one class");
        }

        Set<String> classIds = new LinkedHashSet<>();
        Set<String> normalizedClassIds = new LinkedHashSet<>();
        for (Object item : classes) {
            Map<String, Object> classConfig = mapValue(item);
            String classId = text(classConfig.get("id"));
            if (!StringUtils.hasText(classId)) {
                report.error("GRAPH_CLASSIFIER_CLASS_ID_EMPTY", node.getId(),
                        "INTENT_CLASSIFIER class id is required");
                continue;
            }
            if (!normalizedClassIds.add(classId.toLowerCase(Locale.ROOT))) {
                report.error("GRAPH_CLASSIFIER_CLASS_ID_DUPLICATE", node.getId(),
                        "Duplicate INTENT_CLASSIFIER class id: " + classId);
                continue;
            }
            classIds.add(classId);
        }

        for (String classId : classIds) {
            if (!hasRouteEdge(edges, node.getId(), classId)) {
                report.error("GRAPH_CLASSIFIER_CLASS_ROUTE_MISSING", node.getId(),
                        "INTENT_CLASSIFIER class has no matching outgoing edge: " + classId);
            }
        }
        String defaultRoute = firstText(text(config.get("defaultRoute")), "else");
        if (!hasRouteEdge(edges, node.getId(), defaultRoute)) {
            report.error("GRAPH_CLASSIFIER_DEFAULT_ROUTE_MISSING", node.getId(),
                    "INTENT_CLASSIFIER default route has no matching outgoing edge: " + defaultRoute);
        }
    }
}
