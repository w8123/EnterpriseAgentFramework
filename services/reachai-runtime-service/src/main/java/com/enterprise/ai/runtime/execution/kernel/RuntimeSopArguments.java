package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecSop;
import com.enterprise.ai.agent.graph.GraphSpecToolContract;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.execution.kernel.RuntimeSopPlan.config;

/** Bounded, literal-only edits. Never merge a model-supplied map into node configuration or variables. */
final class RuntimeSopArguments {
    private static final Set<String> QUERY = Set.of("q", "query", "keyword", "keywords", "search", "searchTerm");
    private static final Set<String> PAGE = Set.of("page", "pageNo", "pageNum", "pageIndex", "pageSize", "limit", "offset");

    private RuntimeSopArguments() { }

    static boolean verifiedRead(GraphSpec.Node node, RuntimeCapabilityCatalogClient catalog) {
        String name = GraphSpecToolContract.resolve(node);
        if (catalog == null || name == null || node.getRef() == null || name.startsWith("http-api:")
                || name.startsWith("internal-read:") || config(node).containsKey("httpApiAssetId")
                || config(node).containsKey("businessBinding")
                || !"BUSINESS_METHOD".equals(node.getRef().getAssetType())) return false;
        try {
            Map<String, Object> definition = catalog.getToolDefinition(name);
            return GraphSpecToolContract.matchesBusinessMethodPin(node, definition)
                    && Boolean.TRUE.equals(definition.get("enabled"))
                    && name.equals(definition.get("qualifiedName"))
                    && "READY".equals(definition.get("sourceAvailability"))
                    && "BUSINESS_METHOD".equals(definition.get("assetType"))
                    && GraphSpecSop.readOnly(definition.get("sideEffect"));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static List<String> keys(GraphSpec.Node node) {
        return switch (node.getType()) {
            case "TOOL" -> {
                var fields = node.actionInputs();
                yield fields.keySet().stream().filter(k -> QUERY.contains(k) || PAGE.contains(k))
                        .filter(k -> adjustable(fields.get(k))).toList();
            }
            case "KNOWLEDGE_RETRIEVAL" -> List.of("topK");
            case "LIST_OPERATOR" -> operations(node).stream()
                    .filter(Map.class::isInstance).map(op -> String.valueOf(((Map<?, ?>) op).get("type")))
                    .filter(type -> "limit".equals(type) || "offset".equals(type)).distinct().toList();
            default -> List.of();
        };
    }

    private static boolean adjustable(Object source) {
        if (source == null || source instanceof Number) return true;
        if (!(source instanceof String text)) return false;
        String path = text.replace("{{", "").replace("}}", "").trim();
        if (path.startsWith("params.")) path = path.substring(7);
        return QUERY.contains(path) || PAGE.contains(path) || path.equals("input") || path.equals("userInput")
                || path.equals("message") || path.isBlank() || path.matches("[0-9]{1,5}");
    }

    private static List<?> operations(GraphSpec.Node node) {
        Object ops = node.configOrEmpty().get("operations");
        return ops instanceof List<?> list ? list : List.of();
    }

    static boolean valid(List<String> allowed, Map<String, Object> args) {
        if (args.size() > 8) return false;
        for (var entry : args.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (key == null || !allowed.contains(key)) return false;
            if (QUERY.contains(key)) {
                if (!(value instanceof String query) || query.isBlank() || query.length() > 256
                        || query.contains("{{") || query.contains("{%") || query.chars().anyMatch(Character::isISOControl)) return false;
            } else {
                int max = switch (key) {
                    case "topK" -> 20;
                    case "limit", "pageSize" -> 200;
                    default -> 10_000;
                };
                int min = Set.of("offset", "pageIndex").contains(key) ? 0 : 1;
                if (!(value instanceof Integer || value instanceof Long)
                        || ((Number) value).longValue() < min || ((Number) value).longValue() > max) return false;
            }
        }
        return true;
    }

    static GraphSpec.Node apply(GraphSpec.Node node, Map<String, Object> args) {
        if ("TOOL".equals(node.getType())) return new ReadMethod(node, args);
        if (args.isEmpty()) return node;
        Map<String, Object> cfg = new LinkedHashMap<>(config(node));
        if ("LIST_OPERATOR".equals(node.getType())) {
            var updated = new ArrayList<>();
            for (Object op : operations(node)) {
                if (op instanceof Map<?, ?> row && row.get("type") instanceof String type && args.containsKey(type)) {
                    var copy = new LinkedHashMap<Object, Object>(row);
                    copy.put("count", args.get(type));
                    updated.add(copy);
                } else updated.add(op);
            }
            cfg.put("operations", updated);
        } else if ("KNOWLEDGE_RETRIEVAL".equals(node.getType())) {
            cfg.put("topK", args.get("topK"));
        }
        return new GraphSpec.Node(node.getId(), node.getType(), node.getName(), node.getDescription(), node.getRef(),
                node.getInputs(), node.getOutputs(), node.getInputSchema(), node.getOutputSchema(),
                node.getRetry(), node.getErrorPolicy(), cfg);
    }

    /** Only the server can construct this temporary invocation. It is never written to GraphSpec or the checkpoint. */
    static final class ReadMethod extends GraphSpec.Node {
        final Map<String, Object> literals;

        private ReadMethod(GraphSpec.Node node, Map<String, Object> literals) {
            super(node.getId(), node.getType(), node.getName(), node.getDescription(), node.getRef(),
                    node.getInputs(), node.getOutputs(), node.getInputSchema(), node.getOutputSchema(),
                    node.getRetry(), node.getErrorPolicy(), node.getConfig());
            this.literals = Map.copyOf(literals);
        }
    }
}
