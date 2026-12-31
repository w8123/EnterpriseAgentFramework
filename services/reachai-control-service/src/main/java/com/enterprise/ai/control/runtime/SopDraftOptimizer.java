package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient.SopSample;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Offline comparison of two narrow, deterministic graph edits against actual decisions.
 * No historical input, employee credential or write is ever replayed.
 */
final class SopDraftOptimizer {
    private SopDraftOptimizer() {}

    // A repeated adjustment must also explain the majority of the entire observed cohort.
    private static boolean supported(long matching, int total) {
        return matching >= 3 && matching * 2 > total;
    }

    record Change(String field, String before, String after) {}
    record Comparison(String traceId, String status, long latencyMs, String before, String after, String outcome) {}
    record Candidate(String nodeName, String graph, List<Change> changes, List<Comparison> historicalCases,
                     String summary, String benefit, String risk, String blockedReason) {
        boolean allowed() { return blockedReason == null; }
    }

    static Candidate blocked(String name, String reason) {
        return new Candidate(name, null, List.of(), List.of(), "保留当前流程", "暂不估算",
                "请在 Studio 中核对节点和业务约束。", reason);
    }

    static Candidate propose(JsonNode graph, String id, String action, List<SopSample> history) {
        if (!(graph.path("nodes") instanceof ArrayNode nodes) || !(graph.path("edges") instanceof ArrayNode edges)
                || graph.path("schemaVersion").asInt() != 2) return blocked(id, "只支持完整的 GraphSpec 2 流程。");
        var byId = new HashMap<String,ObjectNode>();
        for (var node : nodes) {
            if (!(node instanceof ObjectNode row) || !row.path("id").isTextual()
                    || byId.put(row.path("id").asText(), row) != null) {
                return blocked(id, "流程节点标识不完整。");
            }
            var config = node.path("config");
            if (("LIST_OPERATOR".equals(node.path("type").asText()) && config.has("listConfig"))
                    || ("ANSWER".equals(node.path("type").asText()) && config.has("answerConfig"))) {
                return blocked(id, "节点配置必须直接写入 config。");
            }
        }
        ObjectNode target = byId.get(id);
        if (target == null) return blocked(id, "当前版本没有这个节点。");
        String name = target.path("name").asText(id);
        if (!recommended(target) || !pureTail(graph, edges, byId, id)) {
            return blocked(name, "只处理建议执行的纯计算步骤，审批、写入、固定步骤和它们的上游保持原样。");
        }
        if ("SKIP".equals(action) && "TEMPLATE".equals(target.path("type").asText())) {
            return removeUnusedTemplate(graph, nodes, edges, target, id, name, history);
        }
        if ("ADJUST".equals(action) && "LIST_OPERATOR".equals(target.path("type").asText())) {
            return adjustList(graph, target, name, history);
        }
        return blocked(name, "该建议需要开发者核对业务含义，不能从当前证据确定安全修改。");
    }

    private static boolean recommended(JsonNode node) {
        JsonNode config = node.path("config");
        return config.isObject() && (!config.has("sopRequirement")
                || "RECOMMENDED".equals(config.path("sopRequirement").textValue()))
                && !node.hasNonNull("errorPolicy") && !node.hasNonNull("retry") && !node.hasNonNull("ref");
    }

    /** Fail closed for branches, cycles or downstream consumers other than simple computations and an answer. */
    private static boolean pureTail(JsonNode graph, ArrayNode edges, Map<String,ObjectNode> nodes, String id) {
        var visited = new HashSet<String>();
        var exits = graph.path("exitNodeIds");
        if (!exits.isArray() || exits.size() != 1) return false;
        String cursor = id;
        while (visited.add(cursor)) {
            JsonNode node = nodes.get(cursor);
            if (node == null) return false;
            String type = node.path("type").asText();
            if ("ANSWER".equals(type)) {
                return cursor.equals(exits.get(0).textValue()) && links(edges, cursor, "from").isEmpty()
                        && !node.path("config").path("continueAfterAnswer").asBoolean();
            }
            if (!Set.of("TEMPLATE", "LIST_OPERATOR").contains(type) || !recommended(node)) return false;
            var next = links(edges, cursor, "from");
            if (next.size() != 1 || !plainEdge(next.get(0))) return false;
            cursor = next.get(0).path("to").asText();
        }
        return false;
    }

    private static List<ObjectNode> links(ArrayNode edges, String id, String key) {
        var result = new ArrayList<ObjectNode>();
        for (var edge : edges) {
            if (edge instanceof ObjectNode row && id.equals(row.path(key).textValue())) result.add(row);
        }
        return result;
    }

    // Match RuntimeWorkflowValidationSupport.hasUnconditionalEdge before bypassing a node.
    private static boolean plainEdge(ObjectNode edge) {
        var condition = edge.path("condition");
        if (!condition.isMissingNode() && !condition.isNull() && !condition.isTextual()) return false;
        String route = condition.asText("").trim();
        if (route.regionMatches(true, 0, "route:", 0, 6)) route = route.substring(6).trim();
        return !edge.path("allowLoop").asBoolean() && !edge.hasNonNull("maxTraversals")
                && (route.isEmpty() || "always".equalsIgnoreCase(route) || "success".equalsIgnoreCase(route));
    }

    private static Candidate removeUnusedTemplate(JsonNode graph, ArrayNode nodes, ArrayNode edges, ObjectNode target,
                                                   String id, String name, List<SopSample> history) {
        var incoming = links(edges, id, "to");
        var outgoing = links(edges, id, "from").get(0);
        String next = outgoing.path("to").asText();
        if (id.equals(graph.path("entryNodeId").asText()) || incoming.size() != 1 || !plainEdge(incoming.get(0))
                || target.path("config").hasNonNull("outputAlias") || target.path("outputs").size() > 0
                || target.path("config").path("publicUserOutput").asBoolean()) {
            return blocked(name, "入口、分支、输出映射或面向用户的内容需人工核对。");
        }
        long skipped = history.stream().filter(sample -> sample.changed() && "COMPLETED".equals(sample.status())).count();
        if (!supported(skipped, history.size())) {
            return blocked(name, "共 " + history.size() + " 次运行，成功跳过 " + skipped + " 次。至少需 3 次且超过全部样本的一半。");
        }
        // The caller supplied a private copy of the saved graph. Layout is overlaid by node ID in Studio.
        String previous = incoming.get(0).path("from").asText();
        incoming.get(0).put("to", next);
        for (int i = nodes.size() - 1; i >= 0; i--) if (nodes.get(i) == target) nodes.remove(i);
        for (int i = edges.size() - 1; i >= 0; i--) if (edges.get(i) == outgoing) edges.remove(i);
        String remaining = graph.toString();
        if (Pattern.compile("(?<![A-Za-z0-9_-])" + Pattern.quote(id) + "(?![A-Za-z0-9_-])").matcher(remaining).find()
                || remaining.contains("lastOutput") || remaining.contains("previousOutput")
                || remaining.contains("nodeOutput[") || remaining.contains("nodeOutput }}")) {
            return blocked(name, "其他节点仍可能引用此模板的结果，保留原路径。");
        }
        var change = new Change("执行路径", previous + " → " + id + " → " + next, previous + " → " + next);
        return compare(name, remaining, change, history, null,
                "移除历史上跳过且下游没有引用的可选模板，直接连接前后步骤。",
                "发布后所有调用都不再运行此模板。请核对是否仍需要展示该步骤或保留它的执行记录。");
    }

    private static Candidate adjustList(JsonNode graph, ObjectNode target, String name, List<SopSample> history) {
        var ops = target.path("config").path("operations");
        if (!ops.isArray() || ops.size() != 1 || !(ops.get(0) instanceof ObjectNode op)
                || !"limit".equals(op.path("type").textValue()) || !op.path("count").isIntegralNumber()
                || !op.path("count").canConvertToInt() || op.path("count").intValue() < 1
                || op.path("count").intValue() > 200) {
            return blocked(name, "仅支持单个固定数量的列表截取操作。");
        }
        var values = new HashMap<Integer,Integer>();
        int recorded = 0;
        for (var sample : history) {
            Integer limit = sample.listLimit();
            if (sample.changed() && "COMPLETED".equals(sample.status()) && limit != null && limit >= 1 && limit <= 200) {
                values.merge(limit, 1, Integer::sum);
                recorded++;
            }
        }
        int old = op.path("count").intValue();
        for (var entry : values.entrySet()) {
            int count = entry.getKey();
            if (!supported(entry.getValue(), history.size()) || old == count) continue;
            op.put("count", count);
            return compare(name, graph.toString(), new Change("列表默认条数", String.valueOf(old), String.valueOf(count)),
                    history, count, "在 " + recorded + " 次有明确条数的成功调整中，" + entry.getValue()
                            + " 次采用 " + count + " 条。建议将它设为默认值。",
                    "默认返回范围会改变，也影响 SDK 直调及严格执行。应核对结果完整性、信息展示范围和其他智能体的使用场景。");
        }
        return blocked(name, "同一新条数的成功调整须至少 3 次且超过全部运行的一半。未调整和缺失参数的样本也计入总数。");
    }

    private static Candidate compare(String name, String graph, Change change, List<SopSample> history,
                                     Integer limit, String summary, String risk) {
        var cases = new ArrayList<Comparison>();
        int improved = 0;
        for (SopSample sample : history) {
            boolean match = sample.changed() && "COMPLETED".equals(sample.status())
                    && (limit == null || limit.equals(sample.listLimit()));
            if (match) improved++;
            String before = !sample.changed() ? "未记录该调整" : limit == null ? "运行时跳过模板"
                    : sample.listLimit() == null ? "历史条数未记录" : "运行时调至 " + sample.listLimit() + " 条";
            String after = limit == null ? "免执行此模板" : "默认 " + limit + " 条";
            if (cases.size() < 20) cases.add(new Comparison(sample.traceId(), sample.status(), sample.latencyMs(),
                    before, after, match ? "IMPROVED" : "REVIEW"));
        }
        return new Candidate(name, graph, List.of(change), List.copyOf(cases), summary,
                "在 " + history.size() + " 次历史运行中，新步骤与 " + improved
                        + " 次成功调整一致，可减少相应的临时调整。仅离线对照节点，不代表实际耗时或业务结果。", risk, null);
    }
}
