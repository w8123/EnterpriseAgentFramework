package com.enterprise.ai.agent.graph;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Shared SOP declaration rules. A declaration can narrow permission, never confer it. */
public final class GraphSpecSop {
    public static final String KEY = "sopRequirement";
    public static final String RECOMMENDED = "RECOMMENDED";
    public static final String REQUIRED = "REQUIRED";
    public static final String FIXED = "FIXED";
    private static final Set<String> LEVELS = Set.of(RECOMMENDED, REQUIRED, FIXED);

    private GraphSpecSop() { }

    public static String requirement(GraphSpec.Node node) {
        Map<String, Object> cfg = node.getConfig() == null ? Map.of() : node.getConfig();
        boolean eligible = switch (AgentGraphNodeType.normalize(node.getType())) {
            case "TEMPLATE", "PARAMETER_EXTRACT", "LIST_OPERATOR", "VARIABLE_AGGREGATOR" -> true;
            case "LLM" -> {
                var llm = node.configOrEmpty();
                yield !(llm.get("agentTools") instanceof List<?> tools && !tools.isEmpty())
                        && text(llm.get("modelOperation")).isEmpty()
                        && !Boolean.TRUE.equals(llm.get("publicUserOutput"));
            }
            case "KNOWLEDGE_RETRIEVAL" ->
                    "OPTIONAL".equals(node.configOrEmpty().get("evidencePolicy"));
            case "TOOL" -> {
                String ref = GraphSpecToolContract.resolve(node);
                yield ref != null && !ref.startsWith("http-api:") && !ref.startsWith("internal-read:")
                        && !cfg.containsKey("httpApiAssetId") && !BusinessReadBinding.present(node)
                        && (node.getRef() == null || !"HTTP_API".equals(node.getRef().getAssetType()))
                        && (text(cfg.get("sideEffect")).isEmpty() || readOnly(cfg.get("sideEffect")));
            }
            default -> false;
        };
        if (!cfg.containsKey(KEY)) return eligible ? RECOMMENDED : FIXED;
        if (!(cfg.get(KEY) instanceof String level) || !LEVELS.contains(level)) {
            throw new IllegalArgumentException("sopRequirement 只能为 RECOMMENDED、REQUIRED 或 FIXED");
        }
        if (!eligible && !FIXED.equals(level)) {
            throw new IllegalArgumentException("此步骤只能固定执行，不能降低 SOP 约束");
        }
        return level;
    }

    public static boolean readOnly(Object sideEffect) {
        return Set.of("READ", "READ_ONLY").contains(text(sideEffect).toUpperCase(Locale.ROOT));
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
