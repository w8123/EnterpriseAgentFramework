package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.response.BusinessResponseEnvelope;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.execution.policy.WorkflowSimulation;
import com.enterprise.ai.runtime.execution.policy.WorkflowSimulation.Call;
import com.enterprise.ai.runtime.execution.policy.WorkflowSimulation.Outcome;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/** Per-scenario, in-memory execution. No live dispatch registry, tool client, approval service, model or observer. */
final class RuntimeWorkflowSimulation {
    private static final Set<String> RESERVED = Set.of("nodeOutput", "lastOutput", "previousOutput", "var",
            "sys", "env", "route", "lastRoute", "approval_result", "pinnedOutputs", "variableOverrides", "debugOptions");
    private final WorkflowSimulation plan;
    private final RuntimeDeterministicNodeHandlers local;
    private final BiFunction<GraphSpec.Node, RuntimeNodeExecutionContext, RuntimeGraphSpecExecutionResult> list;
    private final BiFunction<GraphSpec.Node, Map<String, Object>, Map<String, Object>> mapInput;
    private final List<String> nodes = new ArrayList<>();
    private final Map<String, String> approvals = new LinkedHashMap<>();
    private final List<Call> calls = new ArrayList<>();
    private List<String> expected = List.of();

    RuntimeWorkflowSimulation(WorkflowSimulation plan, RuntimeDeterministicNodeHandlers local,
                              BiFunction<GraphSpec.Node, RuntimeNodeExecutionContext, RuntimeGraphSpecExecutionResult> list,
                              BiFunction<GraphSpec.Node, Map<String, Object>, Map<String, Object>> mapInput) {
        this.plan = plan;
        this.local = local;
        this.list = list;
        this.mapInput = mapInput;
    }

    static final class Blocked extends RuntimeException {
        Blocked(String message) { super(message); }
    }

    static void require(boolean valid, String message) {
        if (!valid) throw new Blocked(message);
    }

    void requireTarget(WorkflowExecutionIdentity identity, RuntimeEvalExecutionContext eval, Map<String, Object> request) {
        require(identity != null && identity.source() == WorkflowExecutionIdentity.Source.AGENT
                        && identity.projectTrusted() && !identity.userTrusted() && StringUtils.hasText(identity.projectCode()),
                "模拟必须使用评测目标所属项目");
        require(plan != null && eval != null && eval.mode() == RuntimeEvalExecutionContext.Mode.READ_ONLY_EXECUTION
                        && StringUtils.hasText(eval.experimentId()) && StringUtils.hasText(eval.itemId())
                        && StringUtils.hasText(eval.targetFingerprint()) && eval.targetFingerprint().equals(plan.targetFingerprint()),
                "模拟计划必须绑定当前评测、样本和目标快照");
        if (request == null) return;
        require(!request.containsKey("projectCode") || identity.projectCode().equals(request.get("projectCode")),
                "样本与目标项目不一致");
        for (String key : request.keySet()) {
            // Direct dotted keys otherwise take precedence over a checked, nested parameter.
            require(!key.startsWith("__") && !key.contains(".") && !key.contains("[") && !RESERVED.contains(key),
                    "样本不能提供调试选项、扁平参数路径或运行状态");
        }
    }

    void validate(ExecutableGraph graph, String project) {
        var verified = new RuntimeSimulationGraph(graph, project, plan);
        expected = verified.expected(graph.executionEntryNodeId());
    }

    RuntimeGraphSpecExecutionResult dispatch(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        String id = node.getId();
        require(nodes.size() < expected.size() && id.equals(expected.get(nodes.size())), "实际执行顺序偏离核对过的审批分支");
        nodes.add(id);
        return switch (node.getType()) {
            case "USER_INPUT" -> local.executeUserInput(node, execution);
            case "TEMPLATE" -> local.executeTemplate(node, execution);
            case "VARIABLE_ASSIGN" -> local.executeVariableAssign(node, execution);
            case "VARIABLE_AGGREGATOR" -> local.executeVariableAggregator(node, execution);
            case "LIST_OPERATOR" -> list.apply(node, execution);
            case "ANSWER" -> local.executeAnswer(node, execution);
            case "HUMAN_APPROVAL" -> {
                String decision = plan.approvals().get(id);
                var response = RuntimeHumanApprovalSupport.simulateDecision(node, execution.variables(), "approved".equals(decision));
                require(decision.equals(response.metadata().get("route")), "实际审批分支与模拟决定不一致");
                approvals.put(id, decision);
                yield response;
            }
            case "TOOL" -> tool(node, execution.variables());
            default -> throw new Blocked("该节点无法在隔离评测中执行");
        };
    }

    private RuntimeGraphSpecExecutionResult tool(GraphSpec.Node node, Map<String, Object> context) {
        var mock = plan.tools().get(node.getId());
        boolean api = "HTTP_API".equals(node.getRef().getAssetType());
        var args = RuntimeContextCopies.copy(api ? RuntimeHttpApiInputBindings.resolve(node, context)
                : mapInput.apply(node, context));
        if (api) requireHttpInput(args);
        calls.add(new Call(node.getId(), mock.qualifiedName(), mock.sideEffect(), args, mock.errorCode()));
        if (mock.errorCode() != null) {
            return new RuntimeGraphSpecExecutionResult(false, WorkflowSimulation.TOOL_FAILURE, "模拟业务操作失败",
                    node.getId(), node.getType(), List.of(), Map.of("simulated", true, "retryableFailure", false));
        }
        require(mock.output() != null && BusinessResponseEnvelope.failure(mock.output()).isEmpty(),
                "成功样本需要有效的模拟工具响应");
        Object output = RuntimeContextCopies.deepCopyValue(mock.output());
        return new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED", String.valueOf(output),
                node.getId(), node.getType(), List.of(), Map.of("structuredOutput", output, "simulated", true));
    }

    /** These are the arguments at the HTTP port boundary, before any transport or credential processing. */
    private static void requireHttpInput(Map<String, Object> args) {
        for (String key : args.keySet()) {
            require("body".equals(key) || key.startsWith("body.") && key.length() > "body.".length() && !args.containsKey("body")
                            || key.startsWith("pathParams.") && key.length() > "pathParams.".length()
                            || key.startsWith("queryParams.") && key.length() > "queryParams.".length(),
                    "HTTP API 参数位置无效，或同时指定了整个请求体和请求体字段");
        }
    }

    Outcome finish(RuntimeGraphSpecExecutionResult result) {
        require(!expected.isEmpty() && expected.equals(nodes), "流程未按预期完整执行");
        require(result.nodeId() != null && result.nodeId().equals(nodes.get(nodes.size() - 1)), "终止节点不匹配");
        var last = calls.isEmpty() ? null : calls.get(calls.size() - 1);
        if (last != null && last.errorCode() != null) {
            require(!result.success() && last.errorCode().equals(result.code()) && last.nodeId().equals(result.nodeId()),
                    "工具失败后必须在该节点停止");
        } else {
            require(result.success() && "ANSWER".equals(result.nodeType()), "模拟分支没有正常完成回复");
        }
        // Keep business arguments in memory only. No context snapshots, variable dumps or resumable sessions.
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("simulated", true);
        metadata.put("nodeId", result.nodeId());
        metadata.put("nodeType", result.nodeType());
        if (!result.success()) metadata.put("retryableFailure", false);
        var safe = new RuntimeGraphSpecExecutionResult(result.success(), result.code(), result.answer(),
                result.nodeId(), result.nodeType(), List.of(), metadata);
        return new Outcome(safe, nodes, approvals, calls, null);
    }

    Outcome blocked(String reason) {
        var failure = new RuntimeGraphSpecExecutionResult(false, WorkflowSimulation.BLOCKED, reason,
                null, null, List.of(), Map.of("simulated", true));
        return new Outcome(failure, nodes, approvals, calls, reason);
    }
}
