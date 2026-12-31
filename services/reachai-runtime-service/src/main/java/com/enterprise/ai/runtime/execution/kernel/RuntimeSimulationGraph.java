package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.BusinessReadBinding;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecToolContract;
import com.enterprise.ai.common.resources.SdkWorkflowResourceAccess;
import com.enterprise.ai.runtime.execution.interaction.WorkflowApprovalAssignment;
import com.enterprise.ai.runtime.execution.policy.WorkflowSimulation;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.execution.kernel.RuntimeWorkflowSimulation.require;

/** Validate every branch before entering the executor. The engine still decides the actual route. */
final class RuntimeSimulationGraph {
    private static final Set<String> LOCAL = Set.of("ANSWER", "TEMPLATE", "VARIABLE_ASSIGN",
            "VARIABLE_AGGREGATOR", "LIST_OPERATOR");
    private static final Set<String> READ = Set.of("READ", "READ_ONLY", "NONE");
    private static final Set<String> WRITE = Set.of("WRITE", "IDEMPOTENT_WRITE", "IRREVERSIBLE");
    private static final Set<String> CHOICES = Set.of("approved", "rejected");

    private final WorkflowSimulation plan;
    private final Map<String, GraphSpec.Node> nodes;
    private final Map<String, Map<String, String>> edges = new HashMap<>();
    private final Set<String> gates = new HashSet<>();
    private final Set<String> tools = new HashSet<>();

    RuntimeSimulationGraph(ExecutableGraph graph, String project, WorkflowSimulation plan) {
        this.plan = plan;
        nodes = graph.nodesById();
        for (var node : graph.graph().getNodes()) {
            String id = node.getId();
            require(id.equals(id.trim()), "节点标识不能包含首尾空格");
            require("ANSWER".equals(node.getType()) == graph.exitNodeIds().contains(id),
                    "每条模拟路径都必须以独立的回复节点结束");
            require(!node.configOrEmpty().containsKey(SdkWorkflowResourceAccess.FIELD), "模拟不支持外部资源授权");
            require(node.getRetry() == null || !Boolean.TRUE.equals(node.getRetry().getEnabled()), "模拟不允许节点重试");
            var policy = node.getErrorPolicy();
            require(policy == null || !StringUtils.hasText(policy.getStrategy())
                    || "TERMINATE".equalsIgnoreCase(policy.getStrategy()), "失败后必须停止，不能继续或执行备用分支");
            switch (node.getType()) {
                case "HUMAN_APPROVAL" -> {
                    var mode = String.valueOf(node.configOrEmpty().getOrDefault("approverMode", "RUNNER"));
                    require("ASSIGNED".equalsIgnoreCase(mode) || "RUNNER".equalsIgnoreCase(mode), "未知的审批人模式");
                    Object webhook = node.configOrEmpty().get("notifyWebhookUrl");
                    require(webhook == null || !StringUtils.hasText(String.valueOf(webhook)), "模拟不支持外部审批通知");
                    var assignment = WorkflowApprovalAssignment.fromNodeConfig(node.configOrEmpty());
                    require(assignment == null || !assignment.isEmpty(), "指定审批人不能为空");
                    require("fail".equalsIgnoreCase(String.valueOf(node.configOrEmpty().getOrDefault("onTimeout", "fail"))),
                            "模拟仅支持审批超时后停止");
                    gates.add(id);
                }
                case "TOOL" -> checkTool(node, project);
                case "USER_INPUT" -> require(id.equals(graph.executionEntryNodeId()), "用户输入必须位于入口");
                case "ANSWER" -> require(!Boolean.parseBoolean(String.valueOf(node.configOrEmpty().get("continueAfterAnswer"))),
                        "模拟回复后不能继续执行");
                default -> require(LOCAL.contains(node.getType()), "流程包含不支持隔离评测的节点");
            }
            edges.put(id, new HashMap<>());
        }
        require(!gates.isEmpty(), "隔离审批评测必须包含人工审批");
        require(tools.equals(plan.tools().keySet()), "模拟工具清单与流程节点不匹配");
        require(gates.containsAll(plan.approvals().keySet()) && CHOICES.containsAll(plan.approvals().values()),
                "审批计划包含未知节点或决定");
        require(graph.graph().getEdges() != null, "模拟审批缺少批准和拒绝分支");
        for (var edge : graph.graph().getEdges()) {
            String condition = edge.getCondition();
            require(StringUtils.hasText(condition) && !Boolean.TRUE.equals(edge.getAllowLoop()), "必须明确路由且不能循环");
            if (condition.startsWith("route:") && gates.contains(edge.getFrom())) condition = condition.substring(6);
            var links = edges.get(edge.getFrom());
            require(links != null && nodes.containsKey(edge.getTo()) && links.putIfAbsent(condition, edge.getTo()) == null,
                    "模拟不支持重复路由或并行分支");
        }
        edges.forEach((id, links) -> {
            var expected = gates.contains(id) ? CHOICES : graph.exitNodeIds().contains(id) ? Set.of() : Set.of("always");
            require(expected.equals(links.keySet()), "审批必须有明确的批准和拒绝分支，其他步骤只能有一条固定后继");
        });
        verifyAllPaths(graph.executionEntryNodeId());
    }

    private void checkTool(GraphSpec.Node node, String project) {
        var name = GraphSpecToolContract.resolve(node);
        var tool = plan.tools().get(node.getId());
        require(tool != null && StringUtils.hasText(name) && name.equals(tool.qualifiedName())
                        && name.equals(node.getRef().getQualifiedName())
                        && (!StringUtils.hasText(node.getRef().getProjectCode()) || project.equals(node.getRef().getProjectCode())),
                "业务操作与当前项目的已核对工具不一致");
        require(!BusinessReadBinding.present(node) && !name.startsWith("internal-read:"), "模拟不支持跨项目内部查询");
        var ref = node.getRef();
        if (name.startsWith("http-api:") || node.configOrEmpty().containsKey("httpApiAssetId")
                || "HTTP_API".equals(ref.getAssetType())) {
            // Owner validation happens at snapshot capture. Never open a connection or look up a credential here.
            require(name.startsWith("http-api:") && "HTTP_API".equals(ref.getAssetType())
                            && ref.getDefinitionId() != null && ref.getDefinitionId() > 0
                            && ref.getAssetId() != null && ref.getAssetId() > 0
                            && ref.getContractHash() != null && ref.getContractHash().matches("[0-9a-f]{64}")
                            && node.configOrEmpty().get("httpApiAssetId") instanceof Number asset
                            && asset.longValue() == ref.getAssetId() && asset.doubleValue() == asset.longValue(),
                    "HTTP API 缺少已固定的来源或契约信息");
        } else {
            require("BUSINESS_METHOD".equals(ref.getAssetType()) && project.equals(ref.getProjectCode())
                            && ref.getAssetId() != null && ref.getAssetId() > 0,
                    "业务方法缺少已固定的项目或来源");
        }
        require(tool.sideEffect() != null && (READ.contains(tool.sideEffect()) || WRITE.contains(tool.sideEffect())),
                "无法确认工具读写属性");
        require(tool.errorCode() == null || WorkflowSimulation.TOOL_FAILURE.equals(tool.errorCode()), "未知的模拟失败码");
        tools.add(node.getId());
    }

    /** Every write has a distinct, immediately preceding approval. Refusals cannot rejoin the success path. */
    private void verifyAllPaths(String entry) {
        var main = new LinkedHashSet<String>();
        String previous = null;
        for (String id = entry; id != null; id = next(id)) {
            require(main.add(id), "模拟不能重复执行节点");
            if (tools.contains(id) && WRITE.contains(plan.tools().get(id).sideEffect())) {
                require(gates.contains(previous), "每个写操作前都必须有独立审批");
            }
            previous = id;
        }
        var visited = new HashSet<>(main);
        for (String gate : gates) {
            require(main.contains(gate), "审批必须位于主流程");
            var branch = new HashSet<String>();
            for (String id = edges.get(gate).get("rejected"); id != null; id = next(id)) {
                require(!main.contains(id) && branch.add(id) && LOCAL.contains(nodes.get(id).getType()),
                        "拒绝后只能在本地生成取消回复，不允许继续业务操作");
                visited.add(id);
            }
        }
        require(nodes.keySet().equals(visited), "模拟不能遗漏不可达节点");
    }

    private String next(String id) {
        return edges.get(id).get(gates.contains(id) ? "approved" : "always");
    }

    /** An independent expectation catches divergence in the real edge router and premature success. */
    List<String> expected(String id) {
        var path = new ArrayList<String>();
        while (id != null) {
            path.add(id);
            if (tools.contains(id) && plan.tools().get(id).errorCode() != null) break;
            if (gates.contains(id)) {
                String choice = plan.approvals().get(id);
                require(choice != null, "缺少本次审批决定");
                id = edges.get(id).get(choice);
            } else {
                id = next(id);
            }
        }
        return List.copyOf(path);
    }
}
