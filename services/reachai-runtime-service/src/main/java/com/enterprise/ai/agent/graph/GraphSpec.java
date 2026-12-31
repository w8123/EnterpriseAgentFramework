package com.enterprise.ai.agent.graph;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.Singular;

import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GraphSpec {

    @Builder.Default
    private Integer schemaVersion = 2;

    private Map<String, Object> inputSchema;

    private Map<String, Object> stateSchema;

    /** Workflow-level constants readable as env.NAME; never secrets (use Workflow credentials for those). */
    private Map<String, Object> env;

    /** Multi-turn conversation variables readable/writable as conversation.NAME across turns. */
    private List<Map<String, Object>> conversationVariables;

    @Singular
    private List<Node> nodes;

    @Singular
    private List<Edge> edges;

    private String entryNodeId;

    private List<String> exitNodeIds;

    public List<String> getExitNodeIds() {
        return exitNodeIds == null ? List.of() : exitNodeIds;
    }

    @JsonAnySetter
    private void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("Unsupported GraphSpec field: " + field);
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Node {
        private String id;
        private String type;
        private String name;
        private String description;
        private CapabilityRef ref;
        @Singular
        private List<Port> inputs;
        @Singular
        private List<Port> outputs;
        private Map<String, Object> inputSchema;
        private Map<String, Object> outputSchema;
        private RetryPolicy retry;
        private ErrorPolicy errorPolicy;
        private Map<String, Object> config;

        public Map<String, Object> configOrEmpty() {
            return config == null ? Map.of() : config;
        }

        /** TOOL and PAGE_ACTION use exactly one input source. Omission never forwards prior output. */
        @SuppressWarnings("unchecked")
        public Map<String, Object> actionInputs() {
            var cfg = configOrEmpty();
            Object source = cfg.get("inputMapping") instanceof Map<?, ?> mapping && !mapping.isEmpty()
                    ? mapping : cfg.get("args");
            return source instanceof Map<?, ?> ? (Map<String, Object>) source : Map.of();
        }

        /** Reject retired or malformed fields before publication or any node execution, including debug runs. */
        public String unsupportedConfigField() {
            return unsupportedConfigField(AgentGraphNodeType.find(type).orElse(null), config);
        }

        public static String unsupportedConfigField(AgentGraphNodeType kind, Map<String, ?> config) {
            if (kind == null) return null;
            if (config == null || config.isEmpty()) {
                return kind == AgentGraphNodeType.PARAMETER_EXTRACT ? "extractMode" : null;
            }
            if (kind == AgentGraphNodeType.VARIABLE_ASSIGN) return unsupportedVariableAssignField(config);
            List<String> aliases = switch (kind) {
                case LLM -> List.of("systemPrompt", "userPrompt", "prompt", "options", "temperature", "maxTokens", "topP");
                case TEMPLATE -> List.of("content");
                case VARIABLE_AGGREGATOR -> List.of("mode");
                case IF_ELSE -> List.of("groups", "cases");
                case PARAMETER_EXTRACT -> List.of("parameters", "mode", "input");
                case INTENT_CLASSIFIER -> List.of("categories", "input");
                case LOOP -> List.of("itemExpression", "loopKey");
                case PAGE_ACTION -> List.of("route", "confirmRequired");
                case INTERACTION -> List.of("mode", "type", "renderer", "actionKey", "schema");
                case TOOL -> List.of("qualifiedName", "ref", "toolName", "arguments");
                case HUMAN_APPROVAL -> List.of("assigneeMode", "approvers", "approverUserIds", "approverRoleCodes", "timeoutAction");
                case KNOWLEDGE_WRITE -> List.of("title", "content", "writeMode", "mode", "tags");
                default -> List.of();
            };
            for (String alias : aliases) {
                if (config.containsKey(alias)) return alias;
            }
            if (kind == AgentGraphNodeType.INTERACTION && config.get("renderSchema") instanceof Map<?, ?> schema
                    && schema.containsKey("schema")) return "renderSchema.schema";
            if (kind == AgentGraphNodeType.USER_INPUT && config.get("fields") instanceof List<?> fields) {
                for (Object field : fields) {
                    if (!(field instanceof Map<?, ?> map)) continue;
                    if (map.containsKey("key")) return "fields.key";
                    if (map.get("type") instanceof String type) {
                        String fieldType = GraphSpecUserInputContract.normalizeType(type);
                        if ("text".equals(fieldType) || "bool".equals(fieldType)) return "fields.type";
                    }
                }
            }
            if (kind == AgentGraphNodeType.LOOP && config.containsKey("loopVariables")
                    && !(config.get("loopVariables") instanceof List<?>)) return "loopVariables";
            if (kind == AgentGraphNodeType.PARAMETER_EXTRACT
                    && !"expression".equals(config.get("extractMode")) && !"llm".equals(config.get("extractMode"))) {
                return "extractMode";
            }
            if (kind == AgentGraphNodeType.VARIABLE_AGGREGATOR && config.get("items") instanceof List<?> items) {
                for (Object item : items) {
                    if (item instanceof Map<?, ?> map && map.containsKey("expression")) return "items.expression";
                }
            }
            if (kind == AgentGraphNodeType.IF_ELSE && config.get("conditionGroups") instanceof List<?> groups) {
                for (Object group : groups) {
                    if (group instanceof Map<?, ?> map && map.get("conditions") instanceof List<?> conditions) {
                        for (Object condition : conditions) {
                            if (condition instanceof Map<?, ?> entry && entry.containsKey("variable")) {
                                return "conditionGroups.conditions.variable";
                            }
                        }
                    }
                }
            }
            if (kind == AgentGraphNodeType.HUMAN_APPROVAL && config.containsKey("onTimeout")
                    && !"fail".equals(config.get("onTimeout")) && !"route_timeout".equals(config.get("onTimeout"))) {
                return "onTimeout";
            }
            if (kind == AgentGraphNodeType.PAGE_ACTION) {
                if (config.containsKey("confirm") && !(config.get("confirm") instanceof Boolean)) return "confirm";
                if (config.containsKey("routePattern") && !(config.get("routePattern") instanceof String)) return "routePattern";
            }
            if (kind == AgentGraphNodeType.INTERACTION && config.containsKey("interactionType")
                    && !(config.get("interactionType") instanceof String)) return "interactionType";
            if (kind == AgentGraphNodeType.TOOL || kind == AgentGraphNodeType.PAGE_ACTION) {
                if (config.containsKey("inputMapping") && !(config.get("inputMapping") instanceof Map<?, ?>)) return "inputMapping";
                if (config.containsKey("args") && !(config.get("args") instanceof Map<?, ?>)) return "args";
            }
            // Market HTTP is an independent binding contract. MarketBinding validates its full shape and pin.
            if (kind == AgentGraphNodeType.HTTP_REQUEST && config.get("httpConfig") instanceof Map<?, ?> http
                    && http.containsKey("marketBinding")) return null;
            String field = switch (kind) {
                case FILE_INPUT, FILE_OUTPUT -> "fileConfig";
                case LIST_OPERATOR -> "listConfig";
                case TEMPLATE, VARIABLE_ASSIGN -> null;
                default -> kind.canvasKind() + "Config";
            };
            return field != null && config.containsKey(field) ? field : null;
        }

        private static final Set<String> VARIABLE_ASSIGN_OPERATORS = Set.of(
                "set", "append", "extend", "clear", "increment", "decrement", "multiply", "divide");

        /** Reject ambiguous writes before any node runs, including when errorPolicy would continue. */
        public static String unsupportedVariableAssignField(Map<String, ?> config) {
            Object assignments = config.get("assignments");
            Object operations = config.get("operations");
            if (config.containsKey("assignments") && !(assignments instanceof Map<?, ?>)) return "assignments";
            if (config.containsKey("operations") && !(operations instanceof List<?>)) return "operations";
            if (operations instanceof List<?> steps && !steps.isEmpty()) {
                if (assignments instanceof Map<?, ?> values && !values.isEmpty()) {
                    return "assignments + config.operations";
                }
                for (int i = 0; i < steps.size(); i++) {
                    if (!(steps.get(i) instanceof Map<?, ?> op)) return "operations[" + i + "]";
                    if (!(op.get("target") instanceof String target) || target.isBlank()) {
                        return "operations[" + i + "].target";
                    }
                    if (op.containsKey("operator") && (!(op.get("operator") instanceof String name)
                            || !VARIABLE_ASSIGN_OPERATORS.contains(name.trim().toLowerCase(Locale.ROOT)))) {
                        return "operations[" + i + "].operator";
                    }
                }
            }
            return null;
        }

        @JsonAnySetter
        private void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Unsupported GraphSpec node field: " + field);
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Edge {
        private String id;
        private String from;
        private String to;
        private String condition;
        private String sourceHandle;
        private String targetHandle;
        private Integer priority;
        /** Explicitly permits a bounded back-edge cycle (e.g. generate -> review/evaluate -> revise). */
        private Boolean allowLoop;
        /** Maximum traversals permitted for an {@code allowLoop} edge in one execution (default 5, 1..32). */
        private Integer maxTraversals;

        @JsonAnySetter
        private void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Unsupported GraphSpec edge field: " + field);
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public static class CapabilityRef {
        private String kind;
        private String name;
        private String qualifiedName;
        private Long definitionId;
        private String projectCode;
        private String contractHash;
        private String assetType;
        private Long assetId;
        private Long acceptedRevisionId;
        private String businessContractHash;
        private String bindingHash;
        private String executionRevision;

        @JsonAnySetter
        private void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Unsupported GraphSpec capability ref field: " + field);
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Port {
        private String id;
        private String name;
        private String type;
        private Boolean required;
        private String schema;
        private String source;

        @JsonAnySetter
        private void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Unsupported GraphSpec port field: " + field);
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RetryPolicy {
        private Boolean enabled;
        private Integer maxAttempts;
        private Long backoffMs;

        @JsonAnySetter
        private void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Unsupported GraphSpec retry field: " + field);
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ErrorPolicy {
        private String strategy;
        private String fallbackNodeId;
        private Map<String, Object> defaultOutput;
        /** Per-attempt time limit (1s..600s); a timed-out business call is an unknown outcome and terminates. */
        private Long timeoutMs;

        @JsonAnySetter
        private void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Unsupported GraphSpec error policy field: " + field);
        }
    }

}
