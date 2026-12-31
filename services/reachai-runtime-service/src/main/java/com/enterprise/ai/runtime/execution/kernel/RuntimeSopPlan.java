package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecSop;
import com.enterprise.ai.agent.graph.GraphSpecToolContract;
import com.enterprise.ai.runtime.execution.WorkflowSopPolicy.Node;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionType;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import static com.enterprise.ai.agent.graph.GraphSpecSop.FIXED;
import static com.enterprise.ai.agent.graph.GraphSpecSop.RECOMMENDED;
import static com.enterprise.ai.agent.graph.GraphSpecSop.REQUIRED;

/** Derives guidance from GraphSpec only. Canvas layout and caller-supplied plans are never consulted. */
public final class RuntimeSopPlan {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Pattern OUTPUT = Pattern.compile("\\bnodeOutput\\.([A-Za-z0-9_-]+)");
    private static final Pattern WHOLE_NAMESPACE = Pattern.compile("\\b(?:nodeOutput|var)\\b(?!\\.)");
    private static final Set<String> NEGATIVE = Set.of("rejected", "reject", "cancel", "timeout", "deny");
    private static final Set<String> POTENTIAL_WRITES = Set.of("HTTP_REQUEST", "MCP_CALL", "KNOWLEDGE_WRITE",
            "PAGE_ACTION", "FILE_OUTPUT", "SKILL", "CODE", "SUB_WORKFLOW", "LOOP", "PARALLEL");
    private final Map<String, List<String>> predecessors = new HashMap<>();
    private final Map<String, List<String>> edges = new HashMap<>();
    private final Map<String, String> linear = new HashMap<>();
    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final List<Node> plan;
    private final Set<String> mandatory;
    private final Set<String> readMethods = new HashSet<>();
    private final Predicate<GraphSpec.Node> verifiedRead;

    public static List<Node> describe(String graphSpecJson) {
        try {
            var graph = new GraphSpecCompiler(MAPPER).compile(graphSpecJson, null);
            GraphSpecToolContract.requirePublishedPins(graphSpecJson, MAPPER);
            return new RuntimeSopPlan(graph, null).plan;
        } catch (GraphSpecCompilationException invalid) {
            throw new IllegalArgumentException("智能模式需要有效的已发布 GraphSpec，校验失败 " + invalid.code());
        }
    }

    /** Drafts are checked before owner pins are applied. Tool eligibility is rechecked at publish and dispatch. */
    public static void validateRequiredPaths(GraphSpec graph) {
        if (graph.getNodes().stream().noneMatch(node -> node != null
                && REQUIRED.equals(config(node).get(GraphSpecSop.KEY)))) return;
        try {
            var compiled = new GraphSpecCompiler(MAPPER).compileGraph(graph, null);
            new RuntimeSopPlan(compiled, null);
        } catch (GraphSpecCompilationException invalid) {
            throw new IllegalArgumentException("请先检查工作流的节点、入口、出口和连线");
        }
    }

    RuntimeSopPlan(ExecutableGraph graph, Predicate<GraphSpec.Node> verifiedRead) {
        this.verifiedRead = verifiedRead;
        Map<String, String> levels = new HashMap<>();
        Set<String> barriers = new HashSet<>();
        Set<String> writes = new HashSet<>();
        Set<String> unknownMethods = new HashSet<>();
        Set<String> guards = new LinkedHashSet<>();
        Set<String> approvals = new HashSet<>();
        Set<String> negativeTargets = new HashSet<>();
        Set<String> exits = new HashSet<>(graph.exitNodeIds());
        Map<String, String> aliases = new HashMap<>();
        Map<String, List<GraphSpec.Edge>> outgoing = new HashMap<>();
        for (GraphSpec.Edge edge : graph.graph().getEdges() == null ? List.<GraphSpec.Edge>of() : graph.graph().getEdges()) {
            outgoing.computeIfAbsent(edge.getFrom().trim(), key -> new ArrayList<>()).add(edge);
        }
        for (var node : graph.graph().getNodes()) {
            String id = node.getId();
            if (!id.equals(id.trim())) throw new IllegalArgumentException("智能模式不支持首尾有空格的步骤 ID");
            String level = GraphSpecSop.requirement(node);
            if (REQUIRED.equals(level)) guards.add(id);
            String approvalRoute = approvalRoute(node);
            if (approvalRoute != null) {
                guards.add(id);
                approvals.add(id);
            }
            if ("ANSWER".equals(node.getType()) && !Boolean.parseBoolean(String.valueOf(
                    node.configOrEmpty().get("continueAfterAnswer")))) exits.add(id);
            boolean method = "TOOL".equals(node.getType());
            boolean read = method && (verifiedRead == null
                    ? GraphSpecSop.readOnly(config(node).get("sideEffect")) : verifiedRead.test(node));
            if (read && verifiedRead != null) readMethods.add(id);
            if (method && !read) level = FIXED;
            // During draft review the catalog may not have pinned an effect yet. An unknown
            // method remains fixed here and is checked again with the live owner before execution.
            if (method && verifiedRead == null && config(node).get("sideEffect") == null) unknownMethods.add(id);
            if (method && !read || POTENTIAL_WRITES.contains(node.getType())) writes.add(id);
            levels.put(id, level);
            if (config(node).get("outputAlias") instanceof String alias) aliases.put(alias.trim(), id);
            if ("PARAMETER_EXTRACT".equals(node.getType())) {
                var extraction = node.configOrEmpty();
                Object fields = extraction.get("fields");
                    if (fields instanceof List<?> rows) {
                    for (Object field : rows) {
                        if (field instanceof Map<?, ?> map && map.get("name") instanceof String name) {
                            aliases.put(name.trim(), id);
                        }
                    }
                }
            }
            var links = outgoing.getOrDefault(id, List.of());
            var policy = node.getErrorPolicy();
            String strategy = policy == null ? null : policy.getStrategy();
            boolean failClosed = strategy == null || strategy.isBlank() || "TERMINATE".equalsIgnoreCase(strategy.trim());
            if (!failClosed && guards.contains(id)) {
                throw new IllegalArgumentException("必经步骤不能在失败时跳过或回退到其他分支 " + id);
            }
            boolean approved = false;
            for (var edge : links) {
                String route = route(edge);
                if (approvalRoute != null && NEGATIVE.contains(route)) {
                    negativeTargets.add(edge.getTo().trim());
                } else {
                    approved |= route.equals(approvalRoute);
                    if (guards.contains(id) && (EdgeConditions.matches(edge.getCondition(), EdgeConditions.ERROR)
                            || "PARAMETER_EXTRACT".equals(node.getType()) && EdgeConditions.matches(edge.getCondition(), EdgeConditions.EMPTY))) {
                        throw new IllegalArgumentException("必经步骤不能通过失败分支继续执行 " + id);
                    }
                    connect(id, edge.getTo().trim());
                }
            }
            if (approvalRoute != null && !approved && !exits.contains(id)) {
                throw new IllegalArgumentException("智能模式需要明确的审批通过路径 " + id);
            }
            if (!failClosed && policy.getFallbackNodeId() != null) connect(id, policy.getFallbackNodeId().trim());
            if (links.size() == 1 && plain(links.get(0)) && failClosed && !exits.contains(id)) {
                linear.put(id, links.get(0).getTo().trim());
            } else if (!exits.contains(id) || !links.isEmpty() || !failClosed) {
                barriers.add(id);
            }
            // Do not change state that could steer a branch, affect an approval or feed a write.
            if (FIXED.equals(level) && !"ANSWER".equals(node.getType())) barriers.add(id);
        }
        validatePaths(graph.declaredEntryNodeId(), exits, guards, approvals, writes, unknownMethods, negativeTargets);
        mandatory = Set.copyOf(guards);
        Set<String> locked = traverse(barriers, predecessors, null);
        Set<String> consumed = new HashSet<>();
        Map<String, List<String>> dependencies = new LinkedHashMap<>();
        for (var node : graph.graph().getNodes()) {
            List<String> refs = references(node, aliases, graph.nodesById().keySet());
            dependencies.put(node.getId(), refs);
            consumed.addAll(refs);
        }
        Set<String> order = traverse(List.of(graph.declaredEntryNodeId()), edges, null);
        order.addAll(dependencies.keySet());
        for (var id : order) {
            var node = graph.nodesById().get(id);
            if (node == null) throw new IllegalArgumentException("智能模式包含不可用的步骤 " + id);
            var level = locked.contains(id) ? FIXED : levels.get(id);
            if (RECOMMENDED.equals(level) && (consumed.contains(id) || !linear.containsKey(id))) level = REQUIRED;
            nodes.put(id, new Node(id, node.getType(), node.getName() == null ? id : node.getName(),
                    level, dependencies.get(id), FIXED.equals(level) ? List.of() : RuntimeSopArguments.keys(node)));
        }
        plan = List.copyOf(nodes.values());
    }

    private void validatePaths(String entry, Set<String> exits, Set<String> guards, Set<String> approvals,
                               Set<String> writes, Set<String> unknownMethods, Set<String> negativeTargets) {
        Set<String> reachable = traverse(List.of(entry), edges, null);
        if (exits.stream().noneMatch(reachable::contains)) {
            throw new IllegalArgumentException("智能模式缺少从入口到出口的有效路径");
        }
        if (traverse(negativeTargets, edges, null).stream().anyMatch(writes::contains)) {
            throw new IllegalArgumentException("拒绝或超时分支不能进入写入或无法验证副作用的步骤");
        }
        if (!approvals.isEmpty()) {
            var pending = new ArrayDeque<String>();
            var seen = new HashSet<String>();
            pending.add(entry);
            while (!pending.isEmpty()) {
                String id = pending.remove();
                if (!seen.add(id) || approvals.contains(id)) continue;
                if (writes.contains(id) && !unknownMethods.contains(id)) {
                    throw new IllegalArgumentException("审批前不能进入写入或无法验证副作用的步骤 " + id);
                }
                pending.addAll(edges.getOrDefault(id, List.of()));
            }
        }
        for (String guard : guards) {
            Set<String> bypass = traverse(List.of(entry), edges, guard);
            if (!reachable.contains(guard) || exits.stream().anyMatch(bypass::contains)) {
                throw new IllegalArgumentException("智能模式存在绕过必经步骤的路径 " + guard);
            }
            if (approvals.contains(guard)) {
                Set<String> after = traverse(List.of(guard), edges, null);
                if (writes.stream().anyMatch(id -> after.contains(id) && bypass.contains(id))) {
                    throw new IllegalArgumentException("写入步骤存在绕过审批的路径 " + guard);
                }
            }
        }
    }

    private static String approvalRoute(GraphSpec.Node node) {
        if ("HUMAN_APPROVAL".equals(node.getType())) return "approved";
        if (!"INTERACTION".equals(node.getType())) return null;
        return switch (WorkflowInteractionType.resolve(node.configOrEmpty())) {
            case CONFIRM_ACTION -> "confirm";
            case REVIEW_EDIT -> "submit";
            default -> null;
        };
    }

    private static String route(GraphSpec.Edge edge) {
        String condition = edge.getCondition() == null ? "" : edge.getCondition().trim().toLowerCase(Locale.ROOT);
        return condition.startsWith("route:") ? condition.substring(6).trim() : condition;
    }

    private static boolean plain(GraphSpec.Edge edge) {
        return !Boolean.TRUE.equals(edge.getAllowLoop()) && (edge.getCondition() == null
                || edge.getCondition().isBlank() || EdgeConditions.matches(edge.getCondition(), EdgeConditions.UNCONDITIONAL));
    }

    private void connect(String from, String to) {
        edges.computeIfAbsent(from, k -> new ArrayList<>()).add(to);
        predecessors.computeIfAbsent(to, k -> new ArrayList<>()).add(from);
    }

    private static Set<String> traverse(Iterable<String> start, Map<String, List<String>> adjacency, String omit) {
        Set<String> visited = new LinkedHashSet<>();
        var queue = new ArrayDeque<String>();
        start.forEach(queue::add);
        while (!queue.isEmpty()) {
            String id = queue.remove();
            if (id.equals(omit) || !visited.add(id)) continue;
            queue.addAll(adjacency.getOrDefault(id, List.of()));
        }
        return visited;
    }

    private List<String> references(GraphSpec.Node node, Map<String, String> aliases, Set<String> ids) {
        Map<String, Object> cfg = config(node);
        String values = cfg + " " + node.getInputs();
        var refs = new LinkedHashSet<String>();
        var match = OUTPUT.matcher(values);
        while (match.find()) {
            if (ids.contains(match.group(1))) refs.add(match.group(1));
            else refs.addAll(traverse(predecessors.getOrDefault(node.getId(), List.of()), predecessors, node.getId()));
        }
        var words = WORD.matcher(values);
        while (words.find()) {
            String producer = aliases.get(words.group());
            if (producer != null && !producer.equals(node.getId())) refs.add(producer);
        }
        var before = predecessors.getOrDefault(node.getId(), List.of());
        boolean implicit = "VARIABLE_AGGREGATOR".equals(node.getType()) || "LLM".equals(node.getType());
        if (implicit || values.contains("lastOutput")) refs.addAll(before);
        if (values.contains("previousOutput")) {
            refs.addAll(before);
            before.forEach(id -> refs.addAll(predecessors.getOrDefault(id, List.of())));
        }
        if (WHOLE_NAMESPACE.matcher(values).find()
                || values.contains("prompt:")) refs.addAll(traverse(before, predecessors, node.getId()));
        return List.copyOf(refs);
    }

    static Map<String, Object> config(GraphSpec.Node node) {
        return node.getConfig() == null ? Map.of() : node.getConfig();
    }

    List<Node> nodes() { return plan; }
    Set<String> mandatory() { return mandatory; }
    boolean readMethod(String id) { return readMethods.contains(id); }
    boolean canSkip(GraphSpec.Node node) {
        return RECOMMENDED.equals(nodes.get(node.getId()).requirement()) && linear.containsKey(node.getId())
                && (!"TOOL".equals(node.getType()) || verifiedRead != null && verifiedRead.test(node));
    }
    Node node(String id) { return nodes.get(id); }
    String next(String id) { return linear.get(id); }
}
