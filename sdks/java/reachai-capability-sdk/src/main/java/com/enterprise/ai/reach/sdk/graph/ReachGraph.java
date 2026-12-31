package com.enterprise.ai.reach.sdk.graph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Fluent Java 8 Code-First DSL for authoring ReachAI GraphSpec v2 workflows.
 *
 * <p>Produces native {@link ReachGraphSpec} definitions that synchronize directly to ReachAI
 * Runtime and pass the exact same release validation and execution kernel as Workflow Studio.</p>
 */
public final class ReachGraph {

    public static final String START = "START";
    public static final String END = "END";

    private ReachGraph() {
    }

    /** Full Workflow GraphSpec v2 builder (supports all deterministic, AI, loop, parallel and approval nodes). */
    public static Builder workflow(String code) {
        return new Builder(code);
    }

    private static final Set<String> VARIABLE_RESERVED = new LinkedHashSet<String>(Arrays.asList(
            "input", "message", "params", "sys", "env", "conversation", "nodeOutput", "lastOutput",
            "previousOutput", "route", "lastRoute", "var"));

    /** Same writable business and conversation paths as Runtime. */
    public static String variableTarget(Object raw) {
        if (!(raw instanceof String)) throw new IllegalArgumentException("VARIABLE_ASSIGN target must be a string");
        String target = ((String) raw).trim();
        if (target.startsWith("$.")) target = target.substring(2);
        String root = target.startsWith("conversation.") ? "conversation." : "var.";
        String path = target.startsWith(root) ? target.substring(root.length()) : target;
        for (String part : path.split("\\.", -1)) {
            if (!part.matches("[A-Za-z_][A-Za-z0-9_]*") || part.startsWith("__") || VARIABLE_RESERVED.contains(part)) {
                throw new IllegalArgumentException("Invalid VARIABLE_ASSIGN target: " + target);
            }
        }
        return root + path;
    }

    /** Validate only fields belonging to this node type. Also used for deserialized GraphSpec. */
    public static String invalidNodeField(String type, Map<String, Object> config) {
        switch (type) {
            case "TEMPLATE":
                if (config.containsKey("content")) return "content";
                break;
            case "VARIABLE_AGGREGATOR":
                if (config.containsKey("mode")) return "mode";
                break;
            case "IF_ELSE":
                for (String key : Arrays.asList("groups", "cases", "conditions")) {
                    if (config.containsKey(key)) return key;
                }
                break;
            case "PARAMETER_EXTRACT":
                for (String key : Arrays.asList("parameters", "mode", "input")) {
                    if (config.containsKey(key)) return key;
                }
                Object mode = config.get("extractMode");
                if (!"expression".equals(mode) && !"llm".equals(mode)) return "extractMode";
                break;
            case "INTENT_CLASSIFIER":
                if (config.containsKey("categories")) return "categories";
                if (config.containsKey("input")) return "input";
                break;
            case "DOCUMENT_EXTRACT":
                if (config.containsKey("source")) return "source";
                Object source = config.get("sourceExpression");
                if (!(source instanceof String) || !hasText((String) source)) return "sourceExpression";
                break;
            case "CODE":
                if (config.containsKey("language")) {
                    Object raw = config.get("language");
                    if (!(raw instanceof String) || !Arrays.asList("javascript", "python", "expression")
                            .contains(((String) raw).trim().toLowerCase(Locale.ROOT))) return "language";
                }
                break;
            case "KNOWLEDGE_WRITE":
                for (String key : Arrays.asList("title", "content", "writeMode", "mode", "tags")) {
                    if (config.containsKey(key)) return key;
                }
                break;
            case "HUMAN_APPROVAL":
                for (String key : Arrays.asList("assigneeMode", "approvers", "approverUserIds", "approverRoleCodes", "timeoutAction")) {
                    if (config.containsKey(key)) return key;
                }
                break;
            case "KNOWLEDGE_RETRIEVAL":
                if (config.containsKey("knowledgeBaseCode")) return "knowledgeBaseCode";
                if (config.containsKey("minScore")) return "minScore";
                Object codes = config.get("knowledgeBaseCodes");
                if (!(codes instanceof List) || ((List<?>) codes).isEmpty()) return "knowledgeBaseCodes";
                for (Object code : (List<?>) codes) {
                    if (!(code instanceof String) || !hasText((String) code)) return "knowledgeBaseCodes";
                }
                Object raw = config.get("similarityThreshold");
                if (raw != null) {
                    if (!(raw instanceof Number)) return "similarityThreshold";
                    double threshold = ((Number) raw).doubleValue();
                    if (!Double.isFinite(threshold) || threshold < 0 || threshold > 1) return "similarityThreshold";
                }
                break;
            default:
                break;
        }
        return null;
    }

    /** Shared by the DSL and local runner, including graphs supplied as JSON. */
    public static void validateVariableAssign(Map<String, Object> config) {
        Object assignments = config.getOrDefault("assignments", Collections.emptyMap());
        Object operations = config.getOrDefault("operations", Collections.emptyList());
        if (!(assignments instanceof Map) || !(operations instanceof List)) {
            throw new IllegalArgumentException("VARIABLE_ASSIGN requires an assignments object or operations array");
        }
        Map<?, ?> values = (Map<?, ?>) assignments;
        List<?> steps = (List<?>) operations;
        if (values.isEmpty() == steps.isEmpty()) {
            throw new IllegalArgumentException("VARIABLE_ASSIGN requires exactly one non-empty assignments or operations");
        }
        Set<String> targets = new LinkedHashSet<String>();
        for (Object key : values.keySet()) {
            if (!targets.add(variableTarget(key))) {
                throw new IllegalArgumentException("Repeated VARIABLE_ASSIGN target requires operations: " + key);
            }
        }
        for (Object step : steps) {
            if (!(step instanceof Map)) throw new IllegalArgumentException("Invalid VARIABLE_ASSIGN operation");
            Map<?, ?> op = (Map<?, ?>) step;
            variableTarget(op.get("target"));
            Object operator = op.containsKey("operator") ? op.get("operator") : "set";
            if (!(operator instanceof String) || !Arrays.asList("set", "clear", "append", "extend",
                    "increment", "decrement", "multiply", "divide")
                    .contains(((String) operator).trim().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Invalid VARIABLE_ASSIGN operator: " + operator);
            }
        }
    }

    /** Helper for building an IF_ELSE / LIST_OPERATOR / WHILE condition entry. */
    public static Map<String, Object> cond(String left, String operator, Object right) {
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("left", requireText(left, "condition left"));
        item.put("operator", requireText(operator, "condition operator"));
        if (right != null) {
            item.put("right", right);
        }
        return item;
    }

    /** Unary condition helper (e.g. {@code empty}, {@code not_empty}, {@code exists}). */
    public static Map<String, Object> cond(String left, String operator) {
        return cond(left, operator, null);
    }

    public static class Builder {
        private final String code;
        private String name;
        private String description;
        private String executionEngine = "GRAPH_SPEC";
        private String modelInstanceId;
        private long sourceRevision = 1L;
        private String explicitEntryNodeId;
        private final Set<String> explicitExitNodeIds = new LinkedHashSet<String>();
        private final Map<String, Object> env = new LinkedHashMap<String, Object>();
        private final List<Map<String, Object>> conversationVariables = new ArrayList<Map<String, Object>>();
        private Map<String, Object> inputSchema;
        private final Map<String, String> stateReducers = new LinkedHashMap<String, String>();
        private final List<NodeDraft> nodes = new ArrayList<NodeDraft>();
        private final List<EdgeDraft> edges = new ArrayList<EdgeDraft>();
        private final Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        private NodeDraft currentNode;

        private Builder(String code) {
            this.code = requireText(code, "agent graph code");
            this.name = this.code;
        }

        public Builder name(String name) {
            this.name = textOr(name, this.name);
            return this;
        }

        public Builder description(String description) {
            this.description = trimToNull(description);
            return this;
        }

        public Builder executionEngine(String executionEngine) {
            this.executionEngine = textOr(executionEngine, this.executionEngine).toUpperCase(Locale.ROOT);
            return this;
        }

        public Builder modelInstanceId(String modelInstanceId) {
            this.modelInstanceId = trimToNull(modelInstanceId);
            if (this.modelInstanceId != null) {
                for (NodeDraft node : nodes) {
                    if ("LLM".equals(node.type) && !node.config.containsKey("modelInstanceId")) {
                        node.config.put("modelInstanceId", this.modelInstanceId);
                    }
                }
            }
            return this;
        }

        public Builder systemPrompt(String systemPrompt) {
            return shortcut(requireCurrentNode(), "system", systemPrompt);
        }

        public Builder revision(long revision) {
            if (revision <= 0) throw new IllegalArgumentException("source revision must be positive");
            this.sourceRevision = revision;
            return this;
        }

        @SuppressWarnings("unchecked")
        private Builder shortcut(NodeDraft node, String role, String content) {
            if ("PARAMETER_EXTRACT".equals(node.type)) {
                node.config.put(role + "Prompt", trimToNull(content));
                return this;
            }
            if (!"LLM".equals(node.type)) throw new IllegalArgumentException("Prompt requires an LLM or PARAMETER_EXTRACT node");
            List<Map<String, Object>> messages = (List<Map<String, Object>>) node.config.computeIfAbsent(
                    "messages", key -> new ArrayList<Map<String, Object>>());
            Map<String, Object> selected = null;
            for (Map<String, Object> message : messages) {
                if (role.equals(message.get("role")) && !Boolean.FALSE.equals(message.get("enabled"))) {
                    selected = message;
                    if ("system".equals(role)) break;
                }
            }
            if (selected == null) {
                selected = new LinkedHashMap<String, Object>();
                selected.put("role", role);
                messages.add("system".equals(role) ? 0 : messages.size(), selected);
            }
            selected.put("content", content == null ? "" : content);
            return this;
        }

        public Builder metadata(String key, Object value) {
            if (hasText(key) && value != null) {
                metadata.put(key.trim(), value);
            }
            return this;
        }

        /** Declares a workflow-level environment variable accessible as {@code env.<key>}. */
        public Builder env(String key, Object value) {
            env.put(requireText(key, "env key"), value);
            return this;
        }

        /** Declares a multi-turn conversation variable accessible as {@code conversation.<name>}. */
        public Builder conversationVar(String name, String type) {
            return conversationVar(name, type, null, null);
        }

        /** Declares a multi-turn conversation variable with an initial default value. */
        public Builder conversationVar(String name, String type, Object defaultValue) {
            return conversationVar(name, type, defaultValue, null);
        }

        /** Declares a multi-turn conversation variable with optional default value and description. */
        public Builder conversationVar(String name, String type, Object defaultValue, String description) {
            String varName = requireText(name, "conversation variable name");
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("name", varName);
            item.put("type", textOr(type, "string"));
            if (defaultValue != null) {
                item.put("defaultValue", defaultValue);
            }
            if (hasText(description)) {
                item.put("description", description.trim());
            }
            for (int i = 0; i < conversationVariables.size(); i++) {
                if (varName.equals(conversationVariables.get(i).get("name"))) {
                    conversationVariables.set(i, item);
                    return this;
                }
            }
            conversationVariables.add(item);
            return this;
        }

        /** Sets the workflow-level JSON Schema request contract. */
        public Builder inputSchema(Map<String, Object> schema) {
            this.inputSchema = schema == null ? null : new LinkedHashMap<String, Object>(schema);
            return this;
        }

        /** Declares a field-level state reducer strategy (e.g. {@code append}, {@code add_messages}, {@code sum}, {@code merge_dict}). */
        public Builder stateReducer(String fieldName, String reducer) {
            stateReducers.put(
                    requireText(fieldName, "stateReducer fieldName"),
                    requireText(reducer, "stateReducer strategy").toLowerCase(Locale.ROOT));
            return this;
        }

        /** Explicitly sets the workflow entry node id. */
        public Builder entry(String nodeId) {
            this.explicitEntryNodeId = requireText(nodeId, "entry node id");
            return this;
        }

        /** Explicitly declares one or more workflow exit node ids. */
        public Builder exit(String... nodeIds) {
            if (nodeIds != null) {
                for (String id : nodeIds) {
                    if (hasText(id)) {
                        this.explicitExitNodeIds.add(id.trim());
                    }
                }
            }
            return this;
        }

        // ---------------- Node declarations ----------------

        public Builder userInput(String id) {
            currentNode = addNode(id, "USER_INPUT");
            currentNode.config.put("outputAlias", "params");
            currentNode.config.put("fields", new ArrayList<Map<String, Object>>());
            return this;
        }

        public Builder inputField(String name, String type, boolean required, String description) {
            return inputField(name, type, required, description, null);
        }

        @SuppressWarnings("unchecked")
        public Builder inputField(String name, String type, boolean required, String description, Object defaultValue) {
            NodeDraft node = requireCurrentNode("USER_INPUT");
            String fieldName = requireText(name, "input field name");
            List<Map<String, Object>> fields = (List<Map<String, Object>>) node.config.get("fields");
            if (fields == null) {
                fields = new ArrayList<Map<String, Object>>();
                node.config.put("fields", fields);
            }
            Map<String, Object> field = new LinkedHashMap<String, Object>();
            field.put("name", fieldName);
            field.put("type", textOr(type, "string"));
            field.put("required", Boolean.valueOf(required));
            if (hasText(description)) {
                field.put("description", description.trim());
            }
            field.put("source", "input." + fieldName);
            if (defaultValue != null) {
                field.put("defaultValue", defaultValue);
            }
            fields.add(field);
            return this;
        }

        public Builder llm(String id) {
            currentNode = addNode(id, "LLM");
            if (modelInstanceId != null) {
                currentNode.config.put("modelInstanceId", modelInstanceId);
            }
            return this;
        }

        public Builder llm(String id, String modelInstanceId, String userPrompt) {
            llm(id);
            currentNode.config.put("modelInstanceId", requireText(modelInstanceId, "model instance id"));
            return userPrompt(requireText(userPrompt, "user prompt"));
        }

        public Builder nodeModel(String modelInstanceId) {
            requireCurrentNode().config.put("modelInstanceId", requireText(modelInstanceId, "model instance id"));
            return this;
        }

        public Builder outputFormat(String format) {
            NodeDraft node = requireCurrentNode("LLM");
            String normalized = requireText(format, "outputFormat").toLowerCase(Locale.ROOT);
            node.config.put("outputFormat", normalized);
            if ("json".equals(normalized)) {
                node.config.put("structuredOutput", Boolean.TRUE);
            }
            return this;
        }

        public Builder structuredOutput(boolean enabled) {
            NodeDraft node = requireCurrentNode("LLM");
            node.config.put("structuredOutput", Boolean.valueOf(enabled));
            if (enabled) {
                node.config.put("outputFormat", "json");
            }
            return this;
        }

        public Builder strictJsonSchema(boolean enabled) {
            requireCurrentNode("LLM").config.put("strictJsonSchema", Boolean.valueOf(enabled));
            return this;
        }

        public Builder schemaRepairRetries(int retries) {
            requireCurrentNode("LLM").config.put("schemaRepairRetries", Integer.valueOf(Math.max(0, Math.min(2, retries))));
            return this;
        }

        public Builder streamReasoning(boolean enabled) {
            requireCurrentNode("LLM").config.put("streamReasoning", Boolean.valueOf(enabled));
            return this;
        }

        public Builder memory(boolean enabled) {
            return memory(enabled, 6);
        }

        public Builder memory(boolean enabled, int windowSize) {
            NodeDraft node = requireCurrentNode("LLM");
            node.config.put("memoryEnabled", Boolean.valueOf(enabled));
            if (enabled) {
                node.config.put("memoryWindowSize", Integer.valueOf(Math.max(1, Math.min(20, windowSize))));
            }
            return this;
        }

        public Builder promptTemplateMode(String mode) {
            NodeDraft node = requireCurrentNode("LLM");
            String normalized = "simple".equalsIgnoreCase(trimToNull(mode)) ? "simple" : "messages";
            node.config.put("promptTemplateMode", normalized);
            return this;
        }

        public Builder messages(List<?> messages) {
            NodeDraft node = requireCurrentNode("LLM");
            node.config.put("messages", copyMapList(messages));
            if (!node.config.containsKey("promptTemplateMode")) {
                node.config.put("promptTemplateMode", "messages");
            }
            return this;
        }

        public Builder promptMessage(String role, String content) {
            return promptMessage(role, content, true);
        }

        @SuppressWarnings("unchecked")
        public Builder promptMessage(String role, String content, boolean enabled) {
            NodeDraft node = requireCurrentNode("LLM");
            List<Map<String, Object>> list = (List<Map<String, Object>>) node.config.get("messages");
            if (list == null) {
                list = new ArrayList<Map<String, Object>>();
                node.config.put("messages", list);
            }
            Map<String, Object> msg = new LinkedHashMap<String, Object>();
            msg.put("id", "msg_" + (list.size() + 1));
            msg.put("role", textOr(role, "user").toLowerCase(Locale.ROOT));
            msg.put("content", content == null ? "" : content);
            msg.put("templateEngine", "mustache");
            msg.put("enabled", Boolean.valueOf(enabled));
            list.add(msg);
            if (!node.config.containsKey("promptTemplateMode")) {
                node.config.put("promptTemplateMode", "messages");
            }
            return this;
        }

        public Builder outputSchema(List<?> fields) {
            NodeDraft node = requireCurrentNode("LLM");
            node.config.put("outputFormat", "json");
            node.config.put("structuredOutput", Boolean.TRUE);
            node.config.put("outputSchema", copyMapList(fields));
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder outputSchemaField(String name, String type, boolean required, String description) {
            NodeDraft node = requireCurrentNode("LLM");
            node.config.put("outputFormat", "json");
            node.config.put("structuredOutput", Boolean.TRUE);
            List<Map<String, Object>> schema = (List<Map<String, Object>>) node.config.get("outputSchema");
            if (schema == null) {
                schema = new ArrayList<Map<String, Object>>();
                node.config.put("outputSchema", schema);
            }
            Map<String, Object> field = new LinkedHashMap<String, Object>();
            field.put("name", requireText(name, "output schema field name"));
            field.put("type", textOr(type, "string"));
            field.put("required", Boolean.valueOf(required));
            if (hasText(description)) {
                field.put("description", description.trim());
            }
            schema.add(field);
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder contextVariable(String path) {
            NodeDraft node = requireCurrentNode("LLM");
            List<String> vars = (List<String>) node.config.get("contextVariables");
            if (vars == null) {
                vars = new ArrayList<String>();
                node.config.put("contextVariables", vars);
            }
            vars.add(requireText(path, "context variable path"));
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder vision(String... imageVariablePaths) {
            NodeDraft node = requireCurrentNode("LLM");
            node.config.put("visionEnabled", Boolean.TRUE);
            List<String> inputs = (List<String>) node.config.get("visionInputs");
            if (inputs == null) {
                inputs = new ArrayList<String>();
                node.config.put("visionInputs", inputs);
            }
            if (imageVariablePaths != null) {
                for (String path : imageVariablePaths) {
                    if (hasText(path)) {
                        inputs.add(path.trim());
                    }
                }
            }
            return this;
        }

        public Builder agentTools(String... qualifiedToolNames) {
            return agentTools(4, qualifiedToolNames);
        }

        @SuppressWarnings("unchecked")
        public Builder agentTools(int maxToolIterations, String... qualifiedToolNames) {
            NodeDraft node = requireCurrentNode("LLM");
            List<Object> tools = (List<Object>) node.config.get("agentTools");
            if (tools == null) {
                tools = new ArrayList<Object>();
                node.config.put("agentTools", tools);
            }
            if (qualifiedToolNames != null) {
                for (String name : qualifiedToolNames) {
                    if (hasText(name)) {
                        tools.add(name.trim());
                    }
                }
            }
            node.config.put("maxToolIterations", Integer.valueOf(Math.max(1, Math.min(6, maxToolIterations))));
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder modelParam(String key, Object value) {
            NodeDraft node = requireCurrentNode();
            Map<String, Object> params = (Map<String, Object>) node.config.get("modelParams");
            if (params == null) {
                params = new LinkedHashMap<String, Object>();
                node.config.put("modelParams", params);
            }
            params.put(requireText(key, "modelParam key"), value);
            return this;
        }

        public Builder retrieve(String id, String knowledgeBaseCode, String queryExpression) {
            currentNode = addNode(id, "KNOWLEDGE_RETRIEVAL");
            currentNode.config.put("evidencePolicy", "REQUIRED");
            List<String> codes = new ArrayList<String>();
            codes.add(requireText(knowledgeBaseCode, "knowledge base code"));
            currentNode.config.put("knowledgeBaseCodes", codes);
            currentNode.config.put("query", requireText(queryExpression, "retrieval query"));
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder knowledgeBase(String knowledgeBaseCode) {
            NodeDraft node = requireCurrentNode("KNOWLEDGE_RETRIEVAL");
            List<String> codes = (List<String>) node.config.get("knowledgeBaseCodes");
            if (codes == null) {
                codes = new ArrayList<String>();
                node.config.put("knowledgeBaseCodes", codes);
            }
            String codeText = requireText(knowledgeBaseCode, "knowledge base code");
            if (!codes.contains(codeText)) {
                codes.add(codeText);
            }
            return this;
        }

        public Builder topK(int topK) {
            requireCurrentNode("KNOWLEDGE_RETRIEVAL").config.put("topK", Integer.valueOf(topK));
            return this;
        }

        public Builder similarityThreshold(double threshold) {
            requireCurrentNode("KNOWLEDGE_RETRIEVAL").config.put("similarityThreshold", Double.valueOf(threshold));
            return this;
        }

        public Builder searchMode(String searchMode) {
            requireCurrentNode("KNOWLEDGE_RETRIEVAL").config.put(
                    "searchMode", requireText(searchMode, "searchMode").toLowerCase(Locale.ROOT));
            return this;
        }

        public Builder evidencePolicy(String policy) {
            String value = requireText(policy, "evidencePolicy").toUpperCase(Locale.ROOT);
            if (!"OPTIONAL".equals(value) && !"REQUIRED".equals(value)) {
                throw new IllegalArgumentException("evidencePolicy must be REQUIRED or OPTIONAL");
            }
            requireCurrentNode("KNOWLEDGE_RETRIEVAL").config.put("evidencePolicy", value);
            return this;
        }

        public Builder rerankEnabled(boolean enabled) {
            requireCurrentNode("KNOWLEDGE_RETRIEVAL").config.put("rerankEnabled", Boolean.valueOf(enabled));
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder metadataFilters(List<?> filters) {
            NodeDraft node = requireCurrentNode("KNOWLEDGE_RETRIEVAL");
            List<Map<String, Object>> normalized = new ArrayList<Map<String, Object>>();
            if (filters != null) {
                for (Object item : filters) {
                    if (item instanceof Map<?, ?>) {
                        Map<String, Object> copy = new LinkedHashMap<String, Object>();
                        for (Map.Entry<?, ?> entry : ((Map<?, ?>) item).entrySet()) {
                            if (entry.getKey() != null) {
                                copy.put(String.valueOf(entry.getKey()), entry.getValue());
                            }
                        }
                        if (!copy.isEmpty()) {
                            normalized.add(copy);
                        }
                    }
                }
            }
            node.config.put("metadataFilters", normalized);
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder metadataFilter(String field, String operator, Object value) {
            NodeDraft node = requireCurrentNode("KNOWLEDGE_RETRIEVAL");
            List<Map<String, Object>> filters = (List<Map<String, Object>>) node.config.get("metadataFilters");
            if (filters == null) {
                filters = new ArrayList<Map<String, Object>>();
                node.config.put("metadataFilters", filters);
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("field", requireText(field, "metadataFilter field"));
            item.put("operator", textOr(operator, "equals"));
            if (value != null) {
                item.put("value", value);
            }
            filters.add(item);
            return this;
        }

        public Builder metadataFilterLogic(String logic) {
            requireCurrentNode("KNOWLEDGE_RETRIEVAL").config.put(
                    "metadataFilterLogic", requireText(logic, "metadataFilterLogic").toUpperCase(Locale.ROOT));
            return this;
        }

        /** Expands each retrieved hit with {@code 0..3} adjacent parent/neighbor chunks from the same document. */
        public Builder contextWindowChunks(int chunks) {
            if (chunks < 0 || chunks > 3) {
                throw new IllegalArgumentException("contextWindowChunks must be between 0 and 3");
            }
            requireCurrentNode("KNOWLEDGE_RETRIEVAL").config.put("contextWindowChunks", Integer.valueOf(chunks));
            return this;
        }

        /** Enables Multi-Query RRF expansion for the current KNOWLEDGE_RETRIEVAL node. */
        public Builder queryRewrite(boolean enabled) {
            return queryRewrite(enabled, null, null);
        }

        /** Enables Multi-Query RRF expansion with optional rewrite model instance ID and max query count (1..4). */
        public Builder queryRewrite(boolean enabled, String modelInstanceId, Integer maxQueries) {
            NodeDraft node = requireCurrentNode("KNOWLEDGE_RETRIEVAL");
            node.config.put("queryRewriteEnabled", Boolean.valueOf(enabled));
            if (hasText(modelInstanceId)) {
                node.config.put("queryRewriteModelInstanceId", modelInstanceId.trim());
            }
            if (maxQueries != null) {
                if (maxQueries.intValue() < 1 || maxQueries.intValue() > 4) {
                    throw new IllegalArgumentException("maxRewriteQueries must be between 1 and 4");
                }
                node.config.put("maxRewriteQueries", maxQueries);
            }
            return this;
        }

        public Builder knowledgeWrite(String id, String knowledgeBaseCode, String titleExpression, String contentExpression) {
            currentNode = addNode(id, "KNOWLEDGE_WRITE");
            currentNode.config.put("knowledgeBaseCode", requireText(knowledgeBaseCode, "knowledge base code"));
            if (hasText(titleExpression)) {
                currentNode.config.put("titleExpression", titleExpression.trim());
            }
            if (hasText(contentExpression)) {
                currentNode.config.put("contentExpression", contentExpression.trim());
            }
            return this;
        }

        /** Resolved against the authenticated registering project by ReachAI. */
        public Builder projectMethod(String id, String methodCode) {
            return projectMethod(id, methodCode, null);
        }

        public Builder projectMethod(String id, String methodCode, String implementationRevision) {
            tool(id);
            currentNode.ref.setName(requireText(methodCode, "business method code"));
            String revision = com.enterprise.ai.reach.sdk.capability.ReachCapabilityRevision.optional(implementationRevision);
            if (revision != null) currentNode.config.put("implementationRevision", revision);
            return this;
        }

        public Builder tool(String id) {
            currentNode = addNode(id, "TOOL");
            currentNode.ref.setKind("TOOL");
            return this;
        }

        public Builder ifElse(String id) {
            currentNode = addNode(id, "IF_ELSE");
            currentNode.config.put("conditionGroups", new ArrayList<Map<String, Object>>());
            currentNode.config.put("defaultRoute", "else");
            return this;
        }

        public Builder when(String routeId, String left, String operator, Object right) {
            return whenGroup(routeId, routeId, "AND", Collections.singletonList(cond(left, operator, right)));
        }

        public Builder when(String routeId, String left, String operator) {
            return when(routeId, left, operator, null);
        }

        @SuppressWarnings("unchecked")
        public Builder whenGroup(String routeId, String label, String logic, List<Map<String, Object>> conditions) {
            NodeDraft node = requireCurrentNode("IF_ELSE");
            List<Map<String, Object>> groups = (List<Map<String, Object>>) node.config.get("conditionGroups");
            if (groups == null) {
                groups = new ArrayList<Map<String, Object>>();
                node.config.put("conditionGroups", groups);
            }
            Map<String, Object> group = new LinkedHashMap<String, Object>();
            String id = requireText(routeId, "condition group routeId");
            group.put("id", id);
            group.put("label", textOr(label, id));
            group.put("logic", textOr(logic, "AND").toUpperCase(Locale.ROOT));
            group.put("conditions", conditions == null ? new ArrayList<Map<String, Object>>() : new ArrayList<Map<String, Object>>(conditions));
            groups.add(group);
            return this;
        }

        public Builder defaultRoute(String routeId) {
            requireCurrentNode().config.put("defaultRoute", requireText(routeId, "defaultRoute"));
            return this;
        }

        public Builder intentClassifier(String id, String strategy, String inputExpression) {
            currentNode = addNode(id, "INTENT_CLASSIFIER");
            currentNode.config.put("strategy", textOr(strategy, "HYBRID").toUpperCase(Locale.ROOT));
            currentNode.config.put("inputExpression", textOr(inputExpression, "input"));
            currentNode.config.put("classes", new ArrayList<Map<String, Object>>());
            currentNode.config.put("defaultRoute", "else");
            if (modelInstanceId != null) {
                currentNode.config.put("modelInstanceId", modelInstanceId);
            }
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder intentClass(String classId, String label, String description, String... keywords) {
            NodeDraft node = requireCurrentNode("INTENT_CLASSIFIER");
            List<Map<String, Object>> classes = (List<Map<String, Object>>) node.config.get("classes");
            if (classes == null) {
                classes = new ArrayList<Map<String, Object>>();
                node.config.put("classes", classes);
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            String id = requireText(classId, "intent class id");
            item.put("id", id);
            item.put("label", textOr(label, id));
            if (hasText(description)) {
                item.put("description", description.trim());
            }
            List<String> kw = new ArrayList<String>();
            if (keywords != null) {
                for (String k : keywords) {
                    if (hasText(k)) {
                        kw.add(k.trim());
                    }
                }
            }
            item.put("keywords", kw);
            classes.add(item);
            return this;
        }

        public Builder confidenceThreshold(double threshold) {
            requireCurrentNode("INTENT_CLASSIFIER").config.put("confidenceThreshold", Double.valueOf(threshold));
            return this;
        }

        public Builder llmPrompt(String prompt) {
            requireCurrentNode("INTENT_CLASSIFIER").config.put("llmPrompt", trimToNull(prompt));
            return this;
        }

        public Builder parameterExtract(String id, String extractMode, String inputExpression) {
            String mode = textOr(extractMode, "expression").toLowerCase(Locale.ROOT);
            if (!"expression".equals(mode) && !"llm".equals(mode)) throw new IllegalArgumentException("Invalid extractMode");
            currentNode = addNode(id, "PARAMETER_EXTRACT");
            currentNode.config.put("extractMode", mode);
            currentNode.config.put("inputExpression", textOr(inputExpression, "input"));
            currentNode.config.put("fields", new ArrayList<Map<String, Object>>());
            if ("llm".equals(mode) && modelInstanceId != null) {
                currentNode.config.put("modelInstanceId", modelInstanceId);
            }
            return this;
        }

        public Builder extractField(String name, String type, boolean required, String description) {
            return extractField(name, type, required, null, description, null);
        }

        @SuppressWarnings("unchecked")
        public Builder extractField(String name, String type, boolean required, String source, String description, Object defaultValue) {
            NodeDraft node = requireCurrentNode("PARAMETER_EXTRACT");
            List<Map<String, Object>> fields = (List<Map<String, Object>>) node.config.get("fields");
            if (fields == null) {
                fields = new ArrayList<Map<String, Object>>();
                node.config.put("fields", fields);
            }
            Map<String, Object> field = new LinkedHashMap<String, Object>();
            field.put("name", requireText(name, "extract field name"));
            field.put("type", textOr(type, "string"));
            field.put("required", Boolean.valueOf(required));
            if (hasText(source)) {
                field.put("source", source.trim());
            }
            if (hasText(description)) {
                field.put("description", description.trim());
            }
            if (defaultValue != null) {
                field.put("defaultValue", defaultValue);
            }
            fields.add(field);
            return this;
        }

        public Builder variableAssign(String id) {
            currentNode = addNode(id, "VARIABLE_ASSIGN");
            return this;
        }

        /** Distinct plain writes read one snapshot. Repeated targets and mixed calls run in call order. */
        @SuppressWarnings("unchecked")
        public Builder assign(String target, Object expression) {
            NodeDraft node = requireCurrentNode("VARIABLE_ASSIGN");
            String key = requireText(target, "assignment target");
            String normalized = variableTarget(key);
            Map<String, Object> assignments = (Map<String, Object>) node.config.get("assignments");
            if (node.config.containsKey("operations") || assignments != null
                    && assignments.keySet().stream().anyMatch(previous -> variableTarget(previous).equals(normalized))) {
                return assignOp(key, "set", expression);
            }
            if (assignments == null) {
                assignments = new LinkedHashMap<String, Object>();
                node.config.put("assignments", assignments);
            }
            assignments.put(key, expression);
            return this;
        }

        public Builder assignOp(String target, String operator) {
            return assignOp(target, operator, null);
        }

        @SuppressWarnings("unchecked")
        public Builder assignOp(String target, String operator, Object value) {
            NodeDraft node = requireCurrentNode("VARIABLE_ASSIGN");
            Map<String, Object> op = variableOperation(target, operator, value);
            List<Map<String, Object>> ops = (List<Map<String, Object>>) node.config.get("operations");
            if (ops == null) {
                ops = new ArrayList<Map<String, Object>>();
                Map<String, Object> assignments = (Map<String, Object>) node.config.remove("assignments");
                if (assignments != null) {
                    for (Map.Entry<String, Object> assignment : assignments.entrySet()) {
                        ops.add(variableOperation(assignment.getKey(), "set", assignment.getValue()));
                    }
                }
                node.config.put("operations", ops);
            }
            ops.add(op);
            return this;
        }

        private Map<String, Object> variableOperation(String target, String operator, Object value) {
            Map<String, Object> op = new LinkedHashMap<String, Object>();
            op.put("target", requireText(target, "operation target"));
            String name = requireText(operator, "operation operator").toLowerCase(Locale.ROOT);
            op.put("operator", name);
            if (value != null || "set".equals(name)) {
                op.put("value", value);
            }
            return op;
        }

        public Builder template(String id, String templateText) {
            currentNode = addNode(id, "TEMPLATE");
            currentNode.config.put("template", requireText(templateText, "template"));
            return this;
        }

        public Builder template(String templateText) {
            requireCurrentNode().config.put("template", requireText(templateText, "template"));
            return this;
        }

        public Builder variableAggregator(String id, String mode) {
            currentNode = addNode(id, "VARIABLE_AGGREGATOR");
            currentNode.config.put("aggregateMode", textOr(mode, "object").toLowerCase(Locale.ROOT));
            currentNode.config.put("items", new ArrayList<Map<String, Object>>());
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder aggregateItem(String name, String source) {
            NodeDraft node = requireCurrentNode("VARIABLE_AGGREGATOR");
            List<Map<String, Object>> items = (List<Map<String, Object>>) node.config.get("items");
            if (items == null) {
                items = new ArrayList<Map<String, Object>>();
                node.config.put("items", items);
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            if (hasText(name)) {
                item.put("name", name.trim());
            }
            item.put("source", requireText(source, "aggregate source"));
            items.add(item);
            return this;
        }

        public Builder httpRequest(String id, String method, String url) {
            currentNode = addNode(id, "HTTP_REQUEST");
            currentNode.config.put("method", textOr(method, "GET").toUpperCase(Locale.ROOT));
            currentNode.config.put("url", requireText(url, "HTTP url"));
            currentNode.config.put("bodyType", "none");
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder header(String key, String value) {
            NodeDraft node = requireCurrentNode("HTTP_REQUEST", "MCP_CALL");
            Map<String, Object> headers = (Map<String, Object>) node.config.get("headers");
            if (headers == null) {
                headers = new LinkedHashMap<String, Object>();
                node.config.put("headers", headers);
            }
            headers.put(requireText(key, "header name"), value == null ? "" : value);
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder queryParam(String key, String value) {
            NodeDraft node = requireCurrentNode("HTTP_REQUEST");
            Map<String, Object> params = (Map<String, Object>) node.config.get("queryParams");
            if (params == null) {
                params = new LinkedHashMap<String, Object>();
                node.config.put("queryParams", params);
            }
            params.put(requireText(key, "queryParam name"), value == null ? "" : value);
            return this;
        }

        public Builder body(String bodyType, String body) {
            NodeDraft node = requireCurrentNode("HTTP_REQUEST");
            node.config.put("bodyType", textOr(bodyType, "json").toLowerCase(Locale.ROOT));
            node.config.put("body", body == null ? "" : body);
            return this;
        }

        public Builder credentialRef(String credentialRef) {
            requireCurrentNode("HTTP_REQUEST", "MCP_CALL", "TOOL").config.put("credentialRef", trimToNull(credentialRef));
            return this;
        }

        public Builder httpTimeoutMs(int timeoutMs) {
            requireCurrentNode("HTTP_REQUEST").config.put("timeoutMs", Integer.valueOf(timeoutMs));
            return this;
        }

        public Builder retryAllowNonIdempotent(boolean allow) {
            requireCurrentNode("HTTP_REQUEST", "MCP_CALL").config.put("retryAllowNonIdempotent", Boolean.valueOf(allow));
            return this;
        }

        public Builder mcpCall(String id, String serverUrl, String toolName) {
            currentNode = addNode(id, "MCP_CALL");
            currentNode.config.put("serverUrl", requireText(serverUrl, "MCP serverUrl"));
            currentNode.config.put("toolName", requireText(toolName, "MCP toolName"));
            return this;
        }

        public Builder serverRef(String serverRef) {
            requireCurrentNode("MCP_CALL").config.put("serverRef", requireText(serverRef, "MCP serverRef"));
            return this;
        }

        public Builder mcpInput(String name, Object expressionOrValue) {
            NodeDraft node = requireCurrentNode("MCP_CALL");
            String inputName = requireText(name, "MCP input name");
            if (expressionOrValue instanceof String) {
                node.inputMapping.put(inputName, requireText((String) expressionOrValue, "MCP input expression"));
            } else {
                node.inputMapping.put(inputName, expressionOrValue);
            }
            return this;
        }

        public Builder mcpTimeoutMs(int timeoutMs) {
            requireCurrentNode("MCP_CALL").config.put("timeoutMs", Integer.valueOf(timeoutMs));
            return this;
        }

        public Builder pageAction(String id, String actionKey) {
            currentNode = addNode(id, "PAGE_ACTION");
            currentNode.config.put("actionKey", requireText(actionKey, "pageAction actionKey"));
            return this;
        }

        public Builder pageAction(String id, String pageKey, String actionKey) {
            return pageAction(id, pageKey, actionKey, null);
        }

        public Builder pageAction(String id, String pageKey, String actionKey, String title) {
            currentNode = addNode(id, "PAGE_ACTION");
            if (hasText(pageKey)) {
                currentNode.config.put("pageKey", pageKey.trim());
            }
            currentNode.config.put("actionKey", requireText(actionKey, "pageAction actionKey"));
            if (hasText(title)) {
                currentNode.config.put("title", title.trim());
            }
            return this;
        }

        public Builder projectCode(String projectCode) {
            requireCurrentNode("PAGE_ACTION").config.put("projectCode", requireText(projectCode, "pageAction projectCode"));
            return this;
        }

        public Builder routePattern(String routePattern) {
            requireCurrentNode("PAGE_ACTION").config.put("routePattern", requireText(routePattern, "pageAction routePattern"));
            return this;
        }

        public Builder actionTitle(String title) {
            requireCurrentNode("PAGE_ACTION").config.put("title", requireText(title, "pageAction title"));
            return this;
        }

        public Builder confirm(boolean confirm) {
            requireCurrentNode("PAGE_ACTION").config.put("confirm", Boolean.valueOf(confirm));
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder arg(String key, Object value) {
            NodeDraft node = requireCurrentNode("PAGE_ACTION");
            Map<String, Object> args = (Map<String, Object>) node.config.get("args");
            if (args == null) {
                args = new LinkedHashMap<String, Object>();
                node.config.put("args", args);
            }
            args.put(requireText(key, "pageAction arg key"), value);
            return this;
        }

        public Builder code(String id, String sourceCode) {
            currentNode = addNode(id, "CODE");
            currentNode.config.put("language", "javascript");
            currentNode.config.put("code", requireText(sourceCode, "code"));
            return this;
        }

        public Builder language(String language) {
            NodeDraft node = requireCurrentNode("CODE");
            String raw = requireText(language, "code language").toLowerCase(Locale.ROOT);
            if (!"javascript".equals(raw) && !"python".equals(raw) && !"expression".equals(raw)) {
                throw new IllegalArgumentException("Invalid CODE language");
            }
            node.config.put("language", raw);
            return this;
        }

        public Builder codeExpression(String id) {
            currentNode = addNode(id, "CODE");
            currentNode.config.put("language", "expression");
            currentNode.config.put("outputs", new LinkedHashMap<String, Object>());
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder codeInput(String name, String expression) {
            NodeDraft node = requireCurrentNode("CODE");
            Map<String, Object> inputs = (Map<String, Object>) node.config.get("inputs");
            if (inputs == null) {
                inputs = new LinkedHashMap<String, Object>();
                node.config.put("inputs", inputs);
            }
            inputs.put(requireText(name, "code input name"), requireText(expression, "code input expression"));
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder codeOutput(String name, String typeOrExpression) {
            NodeDraft node = requireCurrentNode("CODE");
            Map<String, Object> outputs = (Map<String, Object>) node.config.get("outputs");
            if (outputs == null) {
                outputs = new LinkedHashMap<String, Object>();
                node.config.put("outputs", outputs);
            }
            outputs.put(requireText(name, "code output name"), requireText(typeOrExpression, "code output type/expression"));
            return this;
        }

        public Builder codeTimeoutMs(int timeoutMs) {
            requireCurrentNode("CODE").config.put("timeoutMs", Integer.valueOf(timeoutMs));
            return this;
        }

        public Builder listOperator(String id, String sourceExpression) {
            currentNode = addNode(id, "LIST_OPERATOR");
            currentNode.config.put("source", requireText(sourceExpression, "list source"));
            currentNode.config.put("operations", new ArrayList<Map<String, Object>>());
            return this;
        }

        public Builder listFilter(String left, String operator, Object right) {
            return listFilter("AND", Collections.singletonList(cond(left, operator, right)));
        }

        @SuppressWarnings("unchecked")
        public Builder listFilter(String logic, List<Map<String, Object>> conditions) {
            NodeDraft node = requireCurrentNode("LIST_OPERATOR");
            List<Map<String, Object>> ops = (List<Map<String, Object>>) node.config.get("operations");
            Map<String, Object> op = new LinkedHashMap<String, Object>();
            op.put("type", "filter");
            op.put("logic", textOr(logic, "AND").toUpperCase(Locale.ROOT));
            op.put("conditions", conditions == null ? new ArrayList<Map<String, Object>>() : new ArrayList<Map<String, Object>>(conditions));
            ops.add(op);
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder listSort(String field, String order) {
            NodeDraft node = requireCurrentNode("LIST_OPERATOR");
            List<Map<String, Object>> ops = (List<Map<String, Object>>) node.config.get("operations");
            Map<String, Object> op = new LinkedHashMap<String, Object>();
            op.put("type", "sort");
            if (hasText(field)) {
                op.put("field", field.trim());
            }
            op.put("order", textOr(order, "asc").toLowerCase(Locale.ROOT));
            ops.add(op);
            return this;
        }

        public Builder listUnique() {
            return listUnique(null);
        }

        @SuppressWarnings("unchecked")
        public Builder listUnique(String field) {
            NodeDraft node = requireCurrentNode("LIST_OPERATOR");
            List<Map<String, Object>> ops = (List<Map<String, Object>>) node.config.get("operations");
            Map<String, Object> op = new LinkedHashMap<String, Object>();
            op.put("type", "unique");
            if (hasText(field)) {
                op.put("field", field.trim());
            }
            ops.add(op);
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder listLimit(int count) {
            NodeDraft node = requireCurrentNode("LIST_OPERATOR");
            List<Map<String, Object>> ops = (List<Map<String, Object>>) node.config.get("operations");
            Map<String, Object> op = new LinkedHashMap<String, Object>();
            op.put("type", "limit");
            op.put("count", Integer.valueOf(count));
            ops.add(op);
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder listOffset(int count) {
            NodeDraft node = requireCurrentNode("LIST_OPERATOR");
            List<Map<String, Object>> ops = (List<Map<String, Object>>) node.config.get("operations");
            Map<String, Object> op = new LinkedHashMap<String, Object>();
            op.put("type", "offset");
            op.put("count", Integer.valueOf(count));
            ops.add(op);
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder listPluck(String field) {
            NodeDraft node = requireCurrentNode("LIST_OPERATOR");
            List<Map<String, Object>> ops = (List<Map<String, Object>>) node.config.get("operations");
            Map<String, Object> op = new LinkedHashMap<String, Object>();
            op.put("type", "pluck");
            op.put("field", requireText(field, "pluck field"));
            ops.add(op);
            return this;
        }

        public Builder documentExtract(String id, String sourceExpression, String format) {
            currentNode = addNode(id, "DOCUMENT_EXTRACT");
            currentNode.config.put("sourceExpression", requireText(sourceExpression, "document sourceExpression"));
            currentNode.config.put("format", textOr(format, "text").toLowerCase(Locale.ROOT));
            currentNode.config.put("fields", new ArrayList<Map<String, Object>>());
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder extractDocField(String name, String type, String sourcePatternOrPath) {
            NodeDraft node = requireCurrentNode("DOCUMENT_EXTRACT");
            List<Map<String, Object>> fields = (List<Map<String, Object>>) node.config.get("fields");
            if (fields == null) {
                fields = new ArrayList<Map<String, Object>>();
                node.config.put("fields", fields);
            }
            Map<String, Object> field = new LinkedHashMap<String, Object>();
            field.put("name", requireText(name, "document extract field name"));
            field.put("type", textOr(type, "string"));
            if (hasText(sourcePatternOrPath)) {
                field.put("source", sourcePatternOrPath.trim());
            }
            fields.add(field);
            return this;
        }

        public Builder maxChars(int maxChars) {
            requireCurrentNode("DOCUMENT_EXTRACT").config.put("maxChars", Integer.valueOf(maxChars));
            return this;
        }

        public Builder fileInput(String id) {
            return fileInput(id, "params.file");
        }

        public Builder fileInput(String id, String sourceExpression) {
            currentNode = addNode(id, "FILE_INPUT");
            currentNode.config.put("sourceExpression", textOr(sourceExpression, "params.file"));
            return this;
        }

        public Builder fileOutput(String id) {
            return fileOutput(id, "report.txt", "lastOutput");
        }

        public Builder fileOutput(String id, String fileName, String sourceExpression) {
            currentNode = addNode(id, "FILE_OUTPUT");
            currentNode.config.put("fileName", textOr(fileName, "report.txt"));
            currentNode.config.put("sourceExpression", textOr(sourceExpression, "lastOutput"));
            return this;
        }

        public Builder fileSource(String sourceExpression) {
            requireCurrentNode("FILE_INPUT", "FILE_OUTPUT").config.put(
                    "sourceExpression", requireText(sourceExpression, "file sourceExpression"));
            return this;
        }

        public Builder fileName(String fileName) {
            requireCurrentNode("FILE_OUTPUT").config.put("fileName", requireText(fileName, "fileOutput fileName"));
            return this;
        }

        public Builder customNode(String id, String type) {
            currentNode = addNode(id, requireText(type, "node type").toUpperCase(Locale.ROOT));
            return this;
        }

        public Builder loopForEach(String id, String collection, String bodyEntry, String bodyExit, String... bodyNodeIds) {
            currentNode = addNode(id, "LOOP");
            currentNode.config.put("mode", "FOREACH");
            currentNode.config.put("collection", requireText(collection, "loop collection"));
            currentNode.config.put("itemAlias", "item");
            currentNode.config.put("indexAlias", "index");
            currentNode.config.put("outputAlias", id.trim() + "_results");
            currentNode.config.put("bodyOutput", "lastOutput");
            currentNode.config.put("maxIterations", Integer.valueOf(100));
            currentNode.config.put("parallelism", Integer.valueOf(1));
            currentNode.config.put("errorMode", "TERMINATE");
            currentNode.config.put("bodyEntry", requireText(bodyEntry, "loop bodyEntry"));
            currentNode.config.put("bodyExit", requireText(bodyExit, "loop bodyExit"));
            currentNode.config.put("bodyNodeIds", normalizeBodyIds(bodyEntry, bodyExit, bodyNodeIds));
            return this;
        }

        public Builder loopWhile(String id, String bodyEntry, String bodyExit, String... bodyNodeIds) {
            currentNode = addNode(id, "LOOP");
            currentNode.config.put("mode", "WHILE");
            currentNode.config.put("itemAlias", "item");
            currentNode.config.put("indexAlias", "index");
            currentNode.config.put("outputAlias", id.trim() + "_results");
            currentNode.config.put("bodyOutput", "lastOutput");
            currentNode.config.put("maxIterations", Integer.valueOf(10));
            currentNode.config.put("breakLogic", "AND");
            currentNode.config.put("breakConditions", new ArrayList<Map<String, Object>>());
            currentNode.config.put("bodyEntry", requireText(bodyEntry, "loop bodyEntry"));
            currentNode.config.put("bodyExit", requireText(bodyExit, "loop bodyExit"));
            currentNode.config.put("bodyNodeIds", normalizeBodyIds(bodyEntry, bodyExit, bodyNodeIds));
            return this;
        }

        public Builder itemAlias(String alias) {
            requireCurrentNode("LOOP").config.put("itemAlias", requireText(alias, "itemAlias"));
            return this;
        }

        public Builder indexAlias(String alias) {
            requireCurrentNode("LOOP").config.put("indexAlias", requireText(alias, "indexAlias"));
            return this;
        }

        public Builder bodyOutput(String expression) {
            requireCurrentNode("LOOP").config.put("bodyOutput", requireText(expression, "bodyOutput"));
            return this;
        }

        public Builder maxIterations(int maxIterations) {
            requireCurrentNode("LOOP").config.put("maxIterations", Integer.valueOf(maxIterations));
            return this;
        }

        public Builder parallelism(int parallelism) {
            requireCurrentNode("LOOP").config.put("parallelism", Integer.valueOf(parallelism));
            return this;
        }

        public Builder loopErrorMode(String errorMode) {
            String mode = requireText(errorMode, "loop errorMode").toUpperCase(Locale.ROOT);
            if (!Arrays.asList("TERMINATE", "SKIP", "KEEP").contains(mode)) {
                throw new IllegalArgumentException("Invalid loop errorMode");
            }
            requireCurrentNode("LOOP").config.put("errorMode", mode);
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder breakCondition(String left, String operator, Object right) {
            NodeDraft node = requireCurrentNode("LOOP");
            List<Map<String, Object>> conditions = (List<Map<String, Object>>) node.config.get("breakConditions");
            if (conditions == null) {
                conditions = new ArrayList<Map<String, Object>>();
                node.config.put("breakConditions", conditions);
            }
            conditions.add(cond(left, operator, right));
            return this;
        }

        public Builder breakLogic(String logic) {
            requireCurrentNode("LOOP").config.put("breakLogic", textOr(logic, "AND").toUpperCase(Locale.ROOT));
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder loopVariable(String name, Object initialValue) {
            NodeDraft node = requireCurrentNode("LOOP");
            List<Map<String, Object>> vars = (List<Map<String, Object>>) node.config.get("loopVariables");
            if (vars == null) {
                vars = new ArrayList<Map<String, Object>>();
                node.config.put("loopVariables", vars);
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("name", requireText(name, "loop variable name"));
            item.put("value", initialValue);
            vars.add(item);
            return this;
        }

        public Builder parallel(String id, int maxConcurrency, String failureMode) {
            currentNode = addNode(id, "PARALLEL");
            currentNode.config.put("maxConcurrency", Integer.valueOf(maxConcurrency));
            currentNode.config.put("failureMode", textOr(failureMode, "FAIL_FAST").toUpperCase(Locale.ROOT));
            return this;
        }

        /** Declares a LangGraph Send-style dynamic map-reduce {@code PARALLEL} fan-out node. */
        public Builder dynamicParallel(String id,
                                       String itemsExpression,
                                       String itemAlias,
                                       String indexAlias,
                                       int maxItems,
                                       int maxConcurrency,
                                       String joinNodeId) {
            currentNode = addNode(id, "PARALLEL");
            currentNode.config.put("mode", "DYNAMIC_MAP");
            currentNode.config.put("itemsExpression", requireText(itemsExpression, "dynamicParallel itemsExpression"));
            currentNode.config.put("itemAlias", textOr(itemAlias, "item"));
            currentNode.config.put("indexAlias", textOr(indexAlias, "index"));
            currentNode.config.put("maxItems", Integer.valueOf(Math.max(1, Math.min(64, maxItems))));
            currentNode.config.put("maxConcurrency", Integer.valueOf(Math.max(1, Math.min(8, maxConcurrency))));
            currentNode.config.put("failureMode", "FAIL_FAST");
            if (hasText(joinNodeId)) {
                currentNode.config.put("joinNodeId", joinNodeId.trim());
            }
            return this;
        }

        public Builder failureMode(String failureMode) {
            requireCurrentNode("PARALLEL").config.put(
                    "failureMode", requireText(failureMode, "parallel failureMode").toUpperCase(Locale.ROOT));
            return this;
        }

        public Builder subWorkflow(String id, String workflowId, long versionId) {
            currentNode = addNode(id, "SUB_WORKFLOW");
            currentNode.config.put("workflowId", requireText(workflowId, "subWorkflow workflowId"));
            currentNode.config.put("versionId", Long.valueOf(versionId));
            return this;
        }

        /** Allows a child {@code SUB_WORKFLOW} pause ({@code INTERACTION}/{@code HUMAN_APPROVAL}) to suspend and resume the parent workflow. */
        public Builder subWorkflowAllowPause(boolean allowPause) {
            requireCurrentNode("SUB_WORKFLOW").config.put("allowPause", Boolean.valueOf(allowPause));
            return this;
        }

        public Builder humanApproval(String id, String title, String prompt) {
            currentNode = addNode(id, "HUMAN_APPROVAL");
            currentNode.config.put("title", requireText(title, "approval title"));
            currentNode.config.put("prompt", requireText(prompt, "approval prompt"));
            return this;
        }

        public Builder timeoutSeconds(long seconds) {
            requireCurrentNode("HUMAN_APPROVAL").config.put("timeoutSeconds", Long.valueOf(seconds));
            return this;
        }

        public Builder approverMode(String mode) {
            requireCurrentNode("HUMAN_APPROVAL").config.put(
                    "approverMode", requireText(mode, "approverMode").toUpperCase(Locale.ROOT));
            return this;
        }

        public Builder approverUsers(String... usernames) {
            NodeDraft node = requireCurrentNode("HUMAN_APPROVAL");
            node.config.put("approverMode", "ASSIGNED");
            node.config.put("approverUsers", nonBlankList(usernames));
            return this;
        }

        public Builder approverRoles(String... roleCodes) {
            NodeDraft node = requireCurrentNode("HUMAN_APPROVAL");
            node.config.put("approverMode", "ASSIGNED");
            node.config.put("approverRoles", nonBlankList(roleCodes));
            return this;
        }

        public Builder allowRunnerApprove(boolean allow) {
            requireCurrentNode("HUMAN_APPROVAL").config.put("allowRunnerApprove", Boolean.valueOf(allow));
            return this;
        }

        public Builder onTimeout(String policy) {
            if (!"fail".equals(policy) && !"route_timeout".equals(policy)) {
                throw new IllegalArgumentException("onTimeout must be fail or route_timeout");
            }
            requireCurrentNode("HUMAN_APPROVAL").config.put("onTimeout", policy);
            return this;
        }

        public Builder notifyWebhookFormat(String format) {
            requireCurrentNode("HUMAN_APPROVAL").config.put(
                    "notifyWebhookFormat", requireText(format, "notifyWebhookFormat").toLowerCase(Locale.ROOT));
            return this;
        }

        public Builder notifyWebhookUrl(String url) {
            requireCurrentNode("HUMAN_APPROVAL").config.put("notifyWebhookUrl", requireText(url, "notifyWebhookUrl"));
            return this;
        }

        public Builder notifyWebhookSecret(String secret) {
            NodeDraft node = requireCurrentNode("HUMAN_APPROVAL");
            if (hasText(secret)) {
                node.config.put("notifyWebhookSecret", secret.trim());
            }
            return this;
        }

        public Builder interaction(String id, String interactionType, String title) {
            currentNode = addNode(id, "INTERACTION");
            currentNode.config.put("interactionType", hasText(interactionType)
                    ? interactionType.trim().replace('-', '_').toUpperCase(Locale.ROOT) : "COLLECT_INPUT");
            if (hasText(title)) {
                currentNode.config.put("title", title.trim());
            }
            return this;
        }

        /** Declares a REVIEW_EDIT human-in-the-loop form pre-populated from {@code dataExpression}. */
        public Builder reviewEdit(String id, String title, String dataExpression) {
            interaction(id, "REVIEW_EDIT", title);
            if (hasText(dataExpression)) {
                currentNode.config.put("dataExpression", dataExpression.trim());
            }
            return this;
        }

        public Builder interactionMessage(String message) {
            requireCurrentNode("INTERACTION").config.put("message", requireText(message, "interaction message"));
            return this;
        }

        public Builder interactionData(String dataExpression) {
            requireCurrentNode("INTERACTION").config.put("dataExpression", requireText(dataExpression, "dataExpression"));
            return this;
        }

        public Builder interactionComponent(String component) {
            requireCurrentNode("INTERACTION").config.put("component", requireText(component, "component"));
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder interactionField(String name, String type, boolean required, String description) {
            NodeDraft node = requireCurrentNode("INTERACTION");
            List<Map<String, Object>> fields = (List<Map<String, Object>>) node.config.get("fields");
            if (fields == null) {
                fields = new ArrayList<Map<String, Object>>();
                node.config.put("fields", fields);
            }
            Map<String, Object> field = new LinkedHashMap<String, Object>();
            field.put("name", requireText(name, "interaction field name"));
            field.put("type", textOr(type, "string"));
            field.put("required", Boolean.valueOf(required));
            if (hasText(description)) {
                field.put("description", description.trim());
            }
            fields.add(field);
            return this;
        }

        public Builder interactionOption(String value, String label) {
            return interactionOption(value, label, null);
        }

        @SuppressWarnings("unchecked")
        public Builder interactionOption(String value, String label, String route) {
            NodeDraft node = requireCurrentNode("INTERACTION");
            List<Map<String, Object>> options = (List<Map<String, Object>>) node.config.get("options");
            if (options == null) {
                options = new ArrayList<Map<String, Object>>();
                node.config.put("options", options);
            }
            Map<String, Object> opt = new LinkedHashMap<String, Object>();
            String val = requireText(value, "interaction option value");
            opt.put("value", val);
            opt.put("label", textOr(label, val));
            if (hasText(route)) {
                opt.put("route", route.trim());
            }
            options.add(opt);
            return this;
        }

        public Builder renderSchema(Map<String, Object> renderSchema) {
            NodeDraft node = requireCurrentNode("INTERACTION");
            if (renderSchema != null) {
                node.config.put("renderSchema", new LinkedHashMap<String, Object>(renderSchema));
            }
            return this;
        }

        public Builder interactionActions(List<?> actions) {
            requireCurrentNode("INTERACTION").config.put("actions", copyMapList(actions));
            return this;
        }

        public Builder interactionProtectedAction(String protectedAction) {
            requireCurrentNode("INTERACTION").config.put(
                    "protectedAction", requireText(protectedAction, "interaction protectedAction"));
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder interactionBinding(Map<?, ?> binding) {
            NodeDraft node = requireCurrentNode("INTERACTION");
            if (binding != null) {
                node.config.put("binding", (Map<String, Object>) deepCopyValue(binding));
            }
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder interactionDataSources(Map<?, ?> dataSources) {
            NodeDraft node = requireCurrentNode("INTERACTION");
            if (dataSources != null) {
                node.config.put("dataSources", (Map<String, Object>) deepCopyValue(dataSources));
            }
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder interactionBlocking(boolean blocking) {
            NodeDraft node = requireCurrentNode("INTERACTION");
            Map<String, Object> behavior = (Map<String, Object>) node.config.get("behavior");
            if (behavior == null) {
                behavior = new LinkedHashMap<String, Object>();
                node.config.put("behavior", behavior);
            }
            behavior.put("blocking", Boolean.valueOf(blocking));
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder interactionPresentationMode(String mode) {
            NodeDraft node = requireCurrentNode("INTERACTION");
            Map<String, Object> presentation = (Map<String, Object>) node.config.get("presentation");
            if (presentation == null) {
                presentation = new LinkedHashMap<String, Object>();
                node.config.put("presentation", presentation);
            }
            presentation.put("mode", requireText(mode, "presentation mode"));
            return this;
        }

        public Builder answer(String id) {
            currentNode = addNode(id, "ANSWER");
            return this;
        }

        public Builder answer(String id, String templateText) {
            answer(id);
            currentNode.config.put("template", requireText(templateText, "answer template"));
            return this;
        }

        public Builder directAnswer(boolean direct) {
            requireCurrentNode("ANSWER").config.put("directAnswer", Boolean.valueOf(direct));
            return this;
        }

        /** When true, streams/emits an intermediate reply and continues executing downstream nodes. */
        public Builder continueAfterAnswer(boolean continueAfter) {
            requireCurrentNode("ANSWER").config.put("continueAfterAnswer", Boolean.valueOf(continueAfter));
            return this;
        }

        // ---------------- Node-level common modifiers & policies ----------------

        public Builder nodeName(String name) {
            requireCurrentNode().name = trimToNull(name);
            return this;
        }

        public Builder nodeDescription(String description) {
            requireCurrentNode().description = trimToNull(description);
            return this;
        }

        public Builder qualifiedName(String qualifiedName) {
            NodeDraft node = requireCurrentNode();
            String text = requireText(qualifiedName, "qualified name");
            node.ref.setQualifiedName(text);
            node.ref.setName(text);
            return this;
        }

        public Builder systemPrompt(String id, String systemPrompt) {
            return shortcut(findNode(requireText(id, "node id")), "system", systemPrompt);
        }

        public Builder userPrompt(String userPrompt) {
            return shortcut(requireCurrentNode(), "user", userPrompt);
        }

        @SuppressWarnings("unchecked")
        public Builder input(String name, String expression) {
            NodeDraft node = requireCurrentNode();
            String inputName = requireText(name, "input name");
            String inputExpression = requireText(expression, "input expression");
            if ("SUB_WORKFLOW".equals(node.type) || "CODE".equals(node.type)) {
                Map<String, Object> inputs = (Map<String, Object>) node.config.get("inputs");
                if (inputs == null) {
                    inputs = new LinkedHashMap<String, Object>();
                    node.config.put("inputs", inputs);
                }
                inputs.put(inputName, inputExpression);
            } else {
                node.inputMapping.put(inputName, inputExpression);
            }
            return this;
        }

        public Builder outputAlias(String alias) {
            String text = trimToNull(alias);
            if (text != null) {
                requireCurrentNode().config.put("outputAlias", text);
            }
            return this;
        }

        public Builder from(String expression) {
            requireCurrentNode("INTENT_CLASSIFIER", "PARAMETER_EXTRACT").config.put(
                    "inputExpression", requireText(expression, "input expression"));
            return this;
        }

        public Builder config(String key, Object value) {
            NodeDraft node = requireCurrentNode();
            String field = requireText(key, "config key");
            Map<String, Object> updated = new LinkedHashMap<String, Object>(node.config);
            updated.put(field, value);
            String invalid = invalidNodeField(node.type, updated);
            if (invalid != null) throw new IllegalArgumentException(node.type + " invalid config." + invalid);
            node.config.put(field, value);
            return this;
        }

        public Builder retry(int maxAttempts, long backoffMs) {
            NodeDraft node = requireCurrentNode();
            ReachGraphSpec.RetryPolicy retry = new ReachGraphSpec.RetryPolicy();
            retry.setEnabled(Boolean.TRUE);
            retry.setMaxAttempts(Integer.valueOf(maxAttempts));
            retry.setBackoffMs(Long.valueOf(backoffMs));
            node.retry = retry;
            return this;
        }

        public Builder timeoutMs(long timeoutMs) {
            NodeDraft node = requireCurrentNode();
            if (node.errorPolicy == null) {
                node.errorPolicy = new ReachGraphSpec.ErrorPolicy();
            }
            node.errorPolicy.setTimeoutMs(Long.valueOf(timeoutMs));
            return this;
        }

        public Builder errorPolicy(String strategy, String fallbackNodeId, Map<String, Object> defaultOutput) {
            NodeDraft node = requireCurrentNode();
            if (node.errorPolicy == null) {
                node.errorPolicy = new ReachGraphSpec.ErrorPolicy();
            }
            node.errorPolicy.setStrategy(requireText(strategy, "errorPolicy strategy").toUpperCase(Locale.ROOT));
            if (hasText(fallbackNodeId)) {
                node.errorPolicy.setFallbackNodeId(fallbackNodeId.trim());
            }
            if (defaultOutput != null) {
                node.errorPolicy.setDefaultOutput(new LinkedHashMap<String, Object>(defaultOutput));
            }
            return this;
        }

        public Builder errorContinue(Map<String, Object> defaultOutput) {
            return errorPolicy("CONTINUE", null, defaultOutput);
        }

        public Builder errorFallback(String fallbackNodeId) {
            return errorPolicy("FALLBACK", requireText(fallbackNodeId, "fallbackNodeId"), null);
        }

        public Builder nodeInput(String id, String name, String type) {
            ReachGraphSpec.Port port = new ReachGraphSpec.Port();
            port.setId(requireText(id, "port id"));
            port.setName(textOr(name, id));
            port.setType(textOr(type, "any"));
            requireCurrentNode().inputs.add(port);
            return this;
        }

        public Builder nodeOutput(String id, String name, String type) {
            ReachGraphSpec.Port port = new ReachGraphSpec.Port();
            port.setId(requireText(id, "port id"));
            port.setName(textOr(name, id));
            port.setType(textOr(type, "any"));
            requireCurrentNode().outputs.add(port);
            return this;
        }

        // ---------------- Edges ----------------

        public Builder edge(String from, String to) {
            return edge(from, to, "always", null);
        }

        public Builder edge(String from, String to, String condition) {
            return edge(from, to, condition, null);
        }

        public Builder edge(String from, String to, String condition, String sourceHandle) {
            edges.add(new EdgeDraft(
                    requireText(from, "edge source"),
                    requireText(to, "edge target"),
                    textOr(condition, "always"),
                    trimToNull(sourceHandle),
                    null,
                    null));
            return this;
        }

        /** Declares a bounded controlled cyclic back-edge for iterative refinement or reflection loops. */
        public Builder cyclicEdge(String from, String to, String condition, int maxTraversals) {
            int bounded = Math.max(1, Math.min(32, maxTraversals));
            String normalizedCond = textOr(condition, "always");
            String sourceHandle = normalizedCond.startsWith("route:")
                    ? normalizedCond.substring("route:".length()) : null;
            edges.add(new EdgeDraft(
                    requireText(from, "edge source"),
                    requireText(to, "edge target"),
                    normalizedCond,
                    trimToNull(sourceHandle),
                    Boolean.TRUE,
                    Integer.valueOf(bounded)));
            return this;
        }

        public Builder routeEdge(String from, String routeId, String to) {
            String route = requireText(routeId, "routeId");
            String cond = route.startsWith("route:") ? route : "route:" + route;
            String handle = route.startsWith("route:") ? route.substring("route:".length()) : route;
            return edge(from, to, cond, handle);
        }

        public Builder elseEdge(String from, String to) {
            return routeEdge(from, "else", to);
        }

        public Builder errorEdge(String from, String to) {
            return edge(from, to, "error", null);
        }

        // ---------------- Build ----------------

        public ReachAgentGraph build() {
            validate();
            ReachGraphSpec spec = new ReachGraphSpec();
            if (!env.isEmpty()) {
                spec.setEnv(new LinkedHashMap<String, Object>(env));
            }
            if (!conversationVariables.isEmpty()) {
                List<Map<String, Object>> copiedVars = new ArrayList<Map<String, Object>>(conversationVariables.size());
                for (Map<String, Object> cv : conversationVariables) {
                    copiedVars.add(new LinkedHashMap<String, Object>(cv));
                }
                spec.setConversationVariables(copiedVars);
            }
            if (inputSchema != null) {
                spec.setInputSchema(new LinkedHashMap<String, Object>(inputSchema));
            }
            if (!stateReducers.isEmpty()) {
                Map<String, Object> schema = new LinkedHashMap<String, Object>();
                schema.put("reducers", new LinkedHashMap<String, String>(stateReducers));
                spec.setStateSchema(schema);
            }
            spec.setNodes(toNodes());
            spec.setEdges(toEdges(spec));
            if (hasText(explicitEntryNodeId)) {
                spec.setEntryNodeId(explicitEntryNodeId);
            }
            if (!explicitExitNodeIds.isEmpty()) {
                Set<String> mergedExits = new LinkedHashSet<String>(spec.getExitNodeIds());
                mergedExits.addAll(explicitExitNodeIds);
                spec.setExitNodeIds(new ArrayList<String>(mergedExits));
            }
            Set<String> loopBodies = collectLoopBodyNodeIds();
            if (!hasText(spec.getEntryNodeId())) {
                spec.setEntryNodeId(firstExecutableNodeId(loopBodies));
            }
            if (spec.getExitNodeIds().isEmpty()) {
                spec.getExitNodeIds().add(lastExecutableNodeId(loopBodies));
            }
            return definition(spec);
        }

        /** Use the native GraphSpec document directly when importing or mutating an existing spec. */
        public ReachAgentGraph definition(ReachGraphSpec spec) {
            if (spec == null || spec.getNodes() == null || spec.getNodes().isEmpty()) {
                throw new IllegalArgumentException("workflow graph must declare at least one node");
            }
            return new ReachAgentGraph(code, name, description, executionEngine, modelInstanceId, sourceRevision,
                    spec, metadata);
        }

        private NodeDraft addNode(String id, String type) {
            NodeDraft node = new NodeDraft(requireText(id, "node id"), type);
            nodes.add(node);
            return node;
        }

        private List<ReachGraphSpec.Node> toNodes() {
            List<ReachGraphSpec.Node> result = new ArrayList<ReachGraphSpec.Node>();
            for (NodeDraft draft : nodes) {
                if (!draft.inputMapping.isEmpty()) {
                    draft.config.put("inputMapping", new LinkedHashMap<String, Object>(draft.inputMapping));
                }
                ReachGraphSpec.Node node = new ReachGraphSpec.Node();
                node.setId(draft.id);
                node.setType(draft.type);
                node.setName(draft.name);
                node.setDescription(draft.description);
                if (hasRef(draft.ref)) {
                    node.setRef(draft.ref);
                }
                if (!draft.inputs.isEmpty()) {
                    node.setInputs(new ArrayList<ReachGraphSpec.Port>(draft.inputs));
                }
                if (!draft.outputs.isEmpty()) {
                    node.setOutputs(new ArrayList<ReachGraphSpec.Port>(draft.outputs));
                }
                node.setRetry(draft.retry);
                node.setErrorPolicy(draft.errorPolicy);
                node.setConfig(draft.config.isEmpty() ? null : new LinkedHashMap<String, Object>(draft.config));
                result.add(node);
            }
            return result;
        }

        private List<ReachGraphSpec.Edge> toEdges(ReachGraphSpec spec) {
            List<ReachGraphSpec.Edge> result = new ArrayList<ReachGraphSpec.Edge>();
            Set<String> exits = new LinkedHashSet<String>();
            for (EdgeDraft draft : edges) {
                if (START.equals(draft.from)) {
                    spec.setEntryNodeId(draft.to);
                    continue;
                }
                if (END.equals(draft.to)) {
                    exits.add(draft.from);
                    continue;
                }
                ReachGraphSpec.Edge edge = new ReachGraphSpec.Edge();
                edge.setFrom(draft.from);
                edge.setTo(draft.to);
                edge.setCondition(draft.condition);
                edge.setSourceHandle(draft.sourceHandle);
                edge.setAllowLoop(draft.allowLoop);
                edge.setMaxTraversals(draft.maxTraversals);
                result.add(edge);
            }
            if (!exits.isEmpty()) {
                spec.setExitNodeIds(new ArrayList<String>(exits));
            }
            return result;
        }

        private void validate() {
            Set<String> ids = new LinkedHashSet<String>();
            for (NodeDraft node : nodes) {
                if ("VARIABLE_ASSIGN".equals(node.type)) validateVariableAssign(node.config);
                String invalid = invalidNodeField(node.type, node.config);
                if (invalid != null) throw new IllegalArgumentException(node.type + " invalid config." + invalid);
                if (!ids.add(node.id)) {
                    throw new IllegalArgumentException("duplicate graph node id: " + node.id);
                }
            }
            if (nodes.isEmpty()) {
                throw new IllegalArgumentException("workflow must declare at least one node");
            }
            if (hasText(explicitEntryNodeId)) {
                requireEndpoint(ids, explicitEntryNodeId);
            }
            for (String exitId : explicitExitNodeIds) {
                requireEndpoint(ids, exitId);
            }
            for (EdgeDraft edge : edges) {
                requireEndpoint(ids, edge.from);
                requireEndpoint(ids, edge.to);
            }
        }

        private void requireEndpoint(Set<String> ids, String endpoint) {
            if (START.equals(endpoint) || END.equals(endpoint)) {
                return;
            }
            if (!ids.contains(endpoint)) {
                throw new IllegalArgumentException("unknown graph edge endpoint: " + endpoint);
            }
        }

        private NodeDraft requireCurrentNode() {
            if (currentNode == null) {
                throw new IllegalStateException("No current node. Call a node builder method first.");
            }
            return currentNode;
        }

        private NodeDraft requireCurrentNode(String... expectedTypes) {
            NodeDraft node = requireCurrentNode();
            if (expectedTypes != null && expectedTypes.length > 0) {
                for (String expectedType : expectedTypes) {
                    if (expectedType != null && expectedType.equals(node.type)) {
                        return node;
                    }
                }
                String expectedLabel = expectedTypes.length == 1
                        ? expectedTypes[0]
                        : Arrays.toString(expectedTypes);
                throw new IllegalStateException("Current node '" + node.id + "' has type " + node.type
                        + ", expected " + expectedLabel);
            }
            return node;
        }

        private NodeDraft findNode(String id) {
            for (NodeDraft node : nodes) {
                if (node.id.equals(id)) {
                    return node;
                }
            }
            throw new IllegalArgumentException("unknown graph node: " + id);
        }

        @SuppressWarnings("unchecked")
        private Set<String> collectLoopBodyNodeIds() {
            Set<String> bodyIds = new LinkedHashSet<String>();
            for (NodeDraft node : nodes) {
                if (!"LOOP".equals(node.type)) {
                    continue;
                }
                Object raw = node.config.get("bodyNodeIds");
                if (raw instanceof List<?>) {
                    for (Object item : (List<Object>) raw) {
                        if (item != null && hasText(String.valueOf(item))) {
                            bodyIds.add(String.valueOf(item).trim());
                        }
                    }
                }
            }
            return bodyIds;
        }

        private String firstExecutableNodeId(Set<String> loopBodies) {
            for (NodeDraft node : nodes) {
                if (!loopBodies.contains(node.id)) {
                    return node.id;
                }
            }
            return nodes.get(0).id;
        }

        private String lastExecutableNodeId(Set<String> loopBodies) {
            for (int i = nodes.size() - 1; i >= 0; i--) {
                if (!loopBodies.contains(nodes.get(i).id)) {
                    return nodes.get(i).id;
                }
            }
            return nodes.get(nodes.size() - 1).id;
        }
    }

    private static class NodeDraft {
        private final String id;
        private final String type;
        private String name;
        private String description;
        private final ReachGraphSpec.CapabilityRef ref = new ReachGraphSpec.CapabilityRef();
        private final List<ReachGraphSpec.Port> inputs = new ArrayList<ReachGraphSpec.Port>();
        private final List<ReachGraphSpec.Port> outputs = new ArrayList<ReachGraphSpec.Port>();
        private ReachGraphSpec.RetryPolicy retry;
        private ReachGraphSpec.ErrorPolicy errorPolicy;
        private final Map<String, Object> config = new LinkedHashMap<String, Object>();
        private final Map<String, Object> inputMapping = new LinkedHashMap<String, Object>();

        private NodeDraft(String id, String type) {
            this.id = id;
            this.type = type;
            this.name = id;
        }
    }

    private static class EdgeDraft {
        private final String from;
        private final String to;
        private final String condition;
        private final String sourceHandle;
        private final Boolean allowLoop;
        private final Integer maxTraversals;

        private EdgeDraft(String from, String to, String condition, String sourceHandle,
                          Boolean allowLoop, Integer maxTraversals) {
            this.from = normalizeEndpoint(from);
            this.to = normalizeEndpoint(to);
            this.condition = condition;
            this.sourceHandle = sourceHandle;
            this.allowLoop = allowLoop;
            this.maxTraversals = maxTraversals;
        }
    }

    private static List<String> normalizeBodyIds(String bodyEntry, String bodyExit, String... bodyNodeIds) {
        Set<String> set = new LinkedHashSet<String>();
        set.add(requireText(bodyEntry, "loop bodyEntry"));
        if (bodyNodeIds != null) {
            for (String item : bodyNodeIds) {
                if (hasText(item)) {
                    set.add(item.trim());
                }
            }
        }
        set.add(requireText(bodyExit, "loop bodyExit"));
        return new ArrayList<String>(set);
    }

    private static List<String> nonBlankList(String... values) {
        List<String> list = new ArrayList<String>();
        if (values != null) {
            for (String value : values) {
                if (hasText(value)) {
                    list.add(value.trim());
                }
            }
        }
        return list;
    }

    private static boolean hasRef(ReachGraphSpec.CapabilityRef ref) {
        return ref != null && (hasText(ref.getKind()) || hasText(ref.getName()) || hasText(ref.getQualifiedName()));
    }

    private static String normalizeEndpoint(String value) {
        String text = requireText(value, "graph endpoint");
        if ("start".equalsIgnoreCase(text)) {
            return START;
        }
        if ("end".equalsIgnoreCase(text)) {
            return END;
        }
        return text;
    }

    private static String requireText(String value, String label) {
        if (!hasText(value)) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }

    private static String textOr(String value, String fallback) {
        return hasText(value) ? value.trim() : fallback;
    }

    private static String trimToNull(String value) {
        return hasText(value) ? value.trim() : null;
    }

    private static List<Map<String, Object>> copyMapList(List<?> items) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        if (items != null) {
            for (Object item : items) {
                if (item instanceof Map<?, ?>) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> copied = (Map<String, Object>) deepCopyValue(item);
                    if (!copied.isEmpty()) {
                        result.add(copied);
                    }
                }
            }
        }
        return result;
    }

    private static Object deepCopyValue(Object value) {
        if (value instanceof Map<?, ?>) {
            Map<String, Object> copy = new LinkedHashMap<String, Object>();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                if (entry.getKey() != null) {
                    copy.put(String.valueOf(entry.getKey()), deepCopyValue(entry.getValue()));
                }
            }
            return copy;
        }
        if (value instanceof List<?>) {
            List<Object> copy = new ArrayList<Object>();
            for (Object elem : (List<?>) value) {
                copy.add(deepCopyValue(elem));
            }
            return copy;
        }
        return value;
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }
}
