package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import org.springframework.util.StringUtils;

import java.util.Comparator;
import java.util.Locale;

/** Evaluates GraphSpec edge conditions and strict route semantics for node transitions. */
final class RuntimeGraphEdgeRouter {

    private RuntimeGraphEdgeRouter() {
    }

    record NextNodeResolution(boolean matched, String nodeId, GraphSpec.Edge edge) {
        static NextNodeResolution unmatched() {
            return new NextNodeResolution(false, null, null);
        }

        static NextNodeResolution node(String nodeId) {
            return new NextNodeResolution(true, nodeId, null);
        }

        static NextNodeResolution edge(GraphSpec.Edge edge) {
            return new NextNodeResolution(true, text(edge.getTo()), edge);
        }
    }

    static NextNodeResolution resolveNextNode(GraphSpec graph,
                                              String nodeId,
                                              RuntimeGraphSpecExecutionResult nodeResult) {
        if (graph.getEdges() == null || graph.getEdges().isEmpty()) {
            return NextNodeResolution.unmatched();
        }
        String route = resultRoute(nodeResult);
        boolean outputEmpty = RuntimeOutputEmptiness.isEmpty(nodeResult);
        GraphSpec.Edge matchedEdge = graph.getEdges().stream()
                .filter(edge -> edge != null && nodeId.equals(text(edge.getFrom())))
                .filter(edge -> StringUtils.hasText(edge.getTo()))
                .filter(edge -> edgeMatchRank(edge, route, outputEmpty) < Integer.MAX_VALUE)
                .sorted(Comparator
                        .comparingInt((GraphSpec.Edge edge) -> edgeMatchRank(edge, route, outputEmpty))
                        .thenComparing(edge -> edge.getPriority() == null ? Integer.MAX_VALUE : edge.getPriority()))
                .findFirst()
                .orElse(null);
        return matchedEdge != null ? NextNodeResolution.edge(matchedEdge) : NextNodeResolution.unmatched();
    }

    static String resultRoute(RuntimeGraphSpecExecutionResult nodeResult) {
        if (nodeResult == null || nodeResult.metadata() == null) return null;
        Object value = nodeResult.metadata().get("route");
        if (value == null) value = nodeResult.metadata().get("lastRoute");
        return text(value);
    }

    static boolean isStrictInteractionRoute(String route) {
        if (!StringUtils.hasText(route)) return false;
        String normalized = route.trim().toLowerCase(Locale.ROOT);
        return "confirm".equals(normalized)
                || "reject".equals(normalized)
                || "approved".equals(normalized)
                || "rejected".equals(normalized)
                || "timeout".equals(normalized)
                || "cancel".equals(normalized)
                || "approve".equals(normalized)
                || "deny".equals(normalized);
    }

    static boolean isStrictKnowledgeEvidenceRoute(RuntimeGraphSpecExecutionResult result) {
        Object route = result == null || result.metadata() == null ? null : result.metadata().get("route");
        return result != null
                && "KNOWLEDGE_RETRIEVAL".equals(result.nodeType())
                && result.metadata() != null
                && "REQUIRED".equalsIgnoreCase(String.valueOf(result.metadata().get("evidencePolicy")))
                && route instanceof String routeText
                && StringUtils.hasText(routeText);
    }

    static boolean isStrictKnowledgeNoEvidenceRoute(RuntimeGraphSpecExecutionResult result) {
        return isStrictKnowledgeEvidenceRoute(result)
                && "no_evidence".equalsIgnoreCase(resultRouteValue(result));
    }

    static String resultRouteValue(RuntimeGraphSpecExecutionResult result) {
        if (result == null || result.metadata() == null) return null;
        Object route = result.metadata().get("route");
        return route instanceof String routeText ? routeText : null;
    }

    static boolean hasExactRouteEdge(GraphSpec graph, String nodeId, String route) {
        if (graph.getEdges() == null || !StringUtils.hasText(route)) return false;
        for (GraphSpec.Edge edge : graph.getEdges()) {
            if (edge == null || !nodeId.equals(text(edge.getFrom()))) continue;
            String condition = text(edge.getCondition());
            if (!StringUtils.hasText(condition)) continue;
            String expectedRoute = condition.regionMatches(true, 0, "route:", 0, "route:".length())
                    ? condition.substring("route:".length()).trim()
                    : condition;
            if (route.equalsIgnoreCase(expectedRoute)) return true;
        }
        return false;
    }

    static int edgeMatchRank(GraphSpec.Edge edge, String route, boolean outputEmpty) {
        String condition = text(edge.getCondition());
        boolean unconditional = !StringUtils.hasText(condition)
                || "always".equalsIgnoreCase(condition)
                || "success".equalsIgnoreCase(condition);
        if (!StringUtils.hasText(route) || !route.equalsIgnoreCase(condition)) {
            if (EdgeConditions.matches(condition, EdgeConditions.EMPTY)) {
                return outputEmpty ? 0 : Integer.MAX_VALUE;
            }
            if (EdgeConditions.matches(condition, EdgeConditions.NOT_EMPTY)) {
                return outputEmpty ? Integer.MAX_VALUE : 0;
            }
        }
        if (StringUtils.hasText(route) && StringUtils.hasText(condition)) {
            String expectedRoute = condition.regionMatches(true, 0, "route:", 0, "route:".length())
                    ? condition.substring("route:".length()).trim()
                    : condition;
            if (route.equalsIgnoreCase(expectedRoute)) return 0;
            if (("else".equalsIgnoreCase(condition) || "default".equalsIgnoreCase(condition))
                    && ("else".equalsIgnoreCase(route) || "default".equalsIgnoreCase(route))) {
                return 0;
            }
        }
        return unconditional ? 1 : Integer.MAX_VALUE;
    }

    private static String text(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value);
        return StringUtils.hasText(s) ? s.trim() : null;
    }
}
