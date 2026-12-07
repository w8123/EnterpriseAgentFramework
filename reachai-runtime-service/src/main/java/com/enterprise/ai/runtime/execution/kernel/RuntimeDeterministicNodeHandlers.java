package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecUserInputContract;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.context.WorkflowOutputAliasWriter;
import com.enterprise.ai.runtime.execution.context.WorkflowVariableNamespaces;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Deterministic GraphSpec node semantics.
 *
 * <p>These handlers do not call models, capabilities, browsers, or remote services. Keeping them
 * outside the orchestration engine makes their context mutations and outputs independently
 * testable while the registry remains the executable node-type truth source.</p>
 */
final class RuntimeDeterministicNodeHandlers {

    private final ObjectMapper objectMapper;
    private final RuntimeNodeValueResolver valueResolver;

    RuntimeDeterministicNodeHandlers(ObjectMapper objectMapper, RuntimeNodeValueResolver valueResolver) {
        this.objectMapper = objectMapper;
        this.valueResolver = valueResolver;
    }

    RuntimeGraphSpecExecutionResult executeUserInput(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        Map<String, Object> context = execution.variables();
        String input = valueResolver.userInputText(context);
        writeUserInputParams(node, context, input);
        return success(node, "USER_INPUT", input, nodeMetadata(node, "USER_INPUT"));
    }

    RuntimeGraphSpecExecutionResult executeCondition(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        Map<String, Object> context = execution.variables();
        Map<String, Object> config = conditionConfig(node);
        Object rawGroups = firstPresent(config.get("conditionGroups"),
                firstPresent(config.get("groups"), config.get("cases")));
        String route = null;
        if (rawGroups instanceof List<?> groups) {
            for (Object rawGroup : groups) {
                if (!(rawGroup instanceof Map<?, ?> group)) {
                    continue;
                }
                String groupId = text(group.get("id"));
                if (!StringUtils.hasText(groupId)) {
                    continue;
                }
                String logic = firstText(text(group.get("logic")), text(group.get("logicalOperator")), "AND");
                Object rawConditions = group.get("conditions");
                if (!(rawConditions instanceof List<?> conditions) || conditions.isEmpty()) {
                    continue;
                }
                boolean matched = "OR".equalsIgnoreCase(logic)
                        ? conditions.stream().anyMatch(condition -> evaluateCondition(condition, context))
                        : conditions.stream().allMatch(condition -> evaluateCondition(condition, context));
                if (matched) {
                    route = groupId;
                    break;
                }
            }
        }
        route = firstText(route, text(config.get("defaultRoute")), "else");
        context.put("route", route);
        context.put("lastRoute", route);
        Map<String, Object> metadata = nodeMetadata(node, "IF_ELSE");
        metadata.put("route", route);
        metadata.put("lastRoute", route);
        Map<String, Object> conditionStep = step("execute-node", node.getId());
        conditionStep.put("route", route);
        return new RuntimeGraphSpecExecutionResult(
                true,
                "RUNTIME_GRAPH_EXECUTED",
                route,
                node.getId(),
                "IF_ELSE",
                List.of(conditionStep),
                metadata);
    }

    RuntimeGraphSpecExecutionResult executeAnswer(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        Map<String, Object> context = execution.variables();
        Map<String, Object> config = mergedConfig(node, "answerConfig");
        String template = firstText(
                text(config.get("template")),
                text(config.get("answer")),
                text(config.get("content")),
                text(config.get("message")));
        String answer = !StringUtils.hasText(template)
                ? firstText(text(context.get("message")), text(context.get("input")),
                "GraphSpec ANSWER node completed")
                : valueResolver.renderTemplate(template, context);
        boolean continueAfterAnswer = Boolean.TRUE.equals(config.get("continueAfterAnswer"))
                || "true".equalsIgnoreCase(text(config.get("continueAfterAnswer")));
        Map<String, Object> metadata = nodeMetadata(node, "ANSWER");
        metadata.put("publicUserOutput", true);
        if (continueAfterAnswer) {
            metadata.put("continueAfterAnswer", true);
            if (execution.eventSink() != null && StringUtils.hasText(answer)) {
                Map<String, Object> deltaPayload = new LinkedHashMap<>();
                deltaPayload.put("nodeId", node.getId());
                deltaPayload.put("nodeType", "ANSWER");
                deltaPayload.put("nodeName", firstText(node.getName(), node.getId()));
                deltaPayload.put("publicUserOutput", true);
                deltaPayload.put("intermediateAnswer", true);
                execution.eventSink().onNodeDelta(node.getId(), "ANSWER", answer, deltaPayload);
            }
        }
        return success(node, "ANSWER", answer, metadata);
    }

    RuntimeGraphSpecExecutionResult executeVariableAssign(GraphSpec.Node node,
                                                          RuntimeNodeExecutionContext execution) {
        Map<String, Object> context = execution.variables();
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        List<Map<String, Object>> operations = variableOperations(config.get("operations"));
        Map<String, Object> assignments = mapValue(config.get("assignments"));
        if (operations.isEmpty() && (assignments == null || assignments.isEmpty())) {
            return failure("RUNTIME_GRAPH_ASSIGNMENTS_REQUIRED",
                    "VARIABLE_ASSIGN requires non-empty assignments or operations", node.getId(), "VARIABLE_ASSIGN");
        }
        Map<String, Object> resolved = new LinkedHashMap<>();
        Map<String, String> normalizedTargets = new LinkedHashMap<>();
        Map<String, Object> workingContext = new LinkedHashMap<>(context);
        if (context.get(WorkflowVariableNamespaces.VAR_ROOT) instanceof Map<?, ?> existingVars) {
            @SuppressWarnings("unchecked")
            Map<String, Object> varsCopy = RuntimeContextCopies.copy((Map<String, Object>) existingVars);
            workingContext.put(WorkflowVariableNamespaces.VAR_ROOT, varsCopy);
        }
        if (context.get(WorkflowVariableNamespaces.CONVERSATION_ROOT) instanceof Map<?, ?> existingConv) {
            @SuppressWarnings("unchecked")
            Map<String, Object> convCopy = RuntimeContextCopies.copy((Map<String, Object>) existingConv);
            workingContext.put(WorkflowVariableNamespaces.CONVERSATION_ROOT, convCopy);
        }
        try {
            if (!operations.isEmpty()) {
                for (Map<String, Object> op : operations) {
                    String rawTarget = text(op.get("target"));
                    if (!StringUtils.hasText(rawTarget)) {
                        throw new IllegalArgumentException("operation target is required");
                    }
                    String normalized = WorkflowVariableNamespaces.normalizeBusinessWriteTarget(rawTarget);
                    String operator = firstText(text(op.get("operator")), "set").toLowerCase(Locale.ROOT);
                    Object currentVal = valueResolver.resolveContextValue(normalized, workingContext);
                    Object operand = "clear".equals(operator)
                            ? null
                            : valueResolver.renderInputValue(op.get("value"), workingContext);
                    Object nextValue = applyVariableOperator(operator, currentVal, operand);
                    resolved.put(normalized, nextValue);
                    normalizedTargets.put(rawTarget, normalized);
                    WorkflowOutputAliasWriter.writeBusinessPath(workingContext, normalized, nextValue);
                }
            } else {
                for (Map.Entry<String, Object> entry : assignments.entrySet()) {
                    String normalized = WorkflowVariableNamespaces.normalizeBusinessWriteTarget(entry.getKey());
                    Object value = valueResolver.renderInputValue(entry.getValue(), context);
                    resolved.put(normalized, value);
                    normalizedTargets.put(entry.getKey(), normalized);
                }
            }
            for (Map.Entry<String, Object> entry : resolved.entrySet()) {
                WorkflowOutputAliasWriter.writeBusinessPath(context, entry.getKey(), entry.getValue());
            }
        } catch (IllegalArgumentException ex) {
            return failure("RUNTIME_GRAPH_ASSIGNMENT_INVALID",
                    "VARIABLE_ASSIGN failed for node " + node.getId() + ": " + ex.getMessage(),
                    node.getId(), "VARIABLE_ASSIGN");
        }
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("assignments", resolved);
        structured.put("targets", normalizedTargets);
        Map<String, Object> metadata = nodeMetadata(node, "VARIABLE_ASSIGN");
        metadata.put("structuredOutput", structured);
        metadata.put("traceSummary", Map.of("assignmentCount", resolved.size()));
        return success(node, "VARIABLE_ASSIGN", serialize(structured), metadata);
    }

    private List<Map<String, Object>> variableOperations(Object raw) {
        if (!(raw instanceof List<?> items)) {
            return List.of();
        }
        List<Map<String, Object>> ops = new ArrayList<>();
        for (Object item : items) {
            Map<String, Object> map = mapValue(item);
            if (map != null && !map.isEmpty()) {
                ops.add(map);
            }
        }
        return ops;
    }

    private Object applyVariableOperator(String operator, Object current, Object operand) {
        return switch (operator) {
            case "set", "overwrite" -> operand;
            case "clear" -> {
                if (current instanceof List<?>) yield new ArrayList<>();
                if (current instanceof Map<?, ?>) yield new LinkedHashMap<>();
                if (current instanceof CharSequence) yield "";
                yield null;
            }
            case "append" -> {
                List<Object> list = new ArrayList<>();
                if (current instanceof Collection<?> existing) {
                    list.addAll(existing);
                } else if (current != null) {
                    list.add(current);
                }
                list.add(operand);
                yield list;
            }
            case "extend" -> {
                List<Object> list = new ArrayList<>();
                if (current instanceof Collection<?> existing) {
                    list.addAll(existing);
                } else if (current != null) {
                    list.add(current);
                }
                if (operand instanceof Collection<?> additions) {
                    list.addAll(additions);
                } else if (operand != null) {
                    list.add(operand);
                }
                yield list;
            }
            case "increment", "add" -> applyArithmetic(current, operand == null ? 1 : operand, "add");
            case "decrement", "subtract" -> applyArithmetic(current, operand == null ? 1 : operand, "subtract");
            case "multiply" -> applyArithmetic(current, operand, "multiply");
            case "divide" -> applyArithmetic(current, operand, "divide");
            default -> throw new IllegalArgumentException("unsupported variable operator: " + operator);
        };
    }

    private Number applyArithmetic(Object current, Object operand, String op) {
        double left = current == null ? 0D : requireNumeric(current, "current value");
        double right = requireNumeric(operand, "operand");
        double result = switch (op) {
            case "add" -> left + right;
            case "subtract" -> left - right;
            case "multiply" -> left * right;
            case "divide" -> {
                if (Double.compare(right, 0D) == 0) {
                    throw new IllegalArgumentException("division by zero");
                }
                yield left / right;
            }
            default -> throw new IllegalArgumentException("unsupported arithmetic operator: " + op);
        };
        if (Double.isFinite(result) && result == Math.rint(result)
                && result >= Long.MIN_VALUE && result <= Long.MAX_VALUE
                && isIntegral(current) && isIntegral(operand) && !"divide".equals(op)) {
            return (long) result;
        }
        return result;
    }

    private double requireNumeric(Object value, String label) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof CharSequence cs && StringUtils.hasText(cs)) {
            try {
                return Double.parseDouble(cs.toString().trim());
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        throw new IllegalArgumentException(label + " must be numeric: " + value);
    }

    private boolean isIntegral(Object value) {
        if (value == null) return true;
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return true;
        }
        if (value instanceof CharSequence cs) {
            return cs.toString().trim().matches("-?\\d+");
        }
        return false;
    }

    RuntimeGraphSpecExecutionResult executeTemplate(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        String template = firstText(text(config.get("template")), text(config.get("content")));
        if (!StringUtils.hasText(template)) {
            return failure("RUNTIME_GRAPH_TEMPLATE_REQUIRED", "TEMPLATE requires template",
                    node.getId(), "TEMPLATE");
        }
        // Missing variables render as empty string — the same contract used by ANSWER and LLM.
        String rendered = firstText(valueResolver.renderTemplate(template, execution.variables()), "");
        Map<String, Object> metadata = nodeMetadata(node, "TEMPLATE");
        metadata.put("structuredOutput", rendered);
        metadata.put("traceSummary", Map.of("length", rendered.length()));
        return success(node, "TEMPLATE", rendered, metadata);
    }

    RuntimeGraphSpecExecutionResult executeVariableAggregator(GraphSpec.Node node,
                                                              RuntimeNodeExecutionContext execution) {
        Map<String, Object> context = execution.variables();
        Map<String, Object> config = aggregateConfig(node);
        String mode = firstText(text(config.get("aggregateMode")), text(config.get("mode")), "object")
                .toLowerCase(Locale.ROOT);
        Object rawItems = config.get("items");
        if (!(rawItems instanceof List<?> items) || items.isEmpty()) {
            return failure("RUNTIME_GRAPH_AGGREGATE_ITEMS_REQUIRED",
                    "VARIABLE_AGGREGATOR requires items", node.getId(), "VARIABLE_AGGREGATOR");
        }
        List<Map<String, Object>> normalizedItems = new ArrayList<>();
        for (Object raw : items) {
            Map<String, Object> item = mapValue(raw);
            if (item == null) {
                continue;
            }
            String name = firstText(text(item.get("name")), "value");
            String source = firstText(text(item.get("source")), text(item.get("expression")), "lastOutput");
            Object value = valueResolver.renderInputValue(source, context);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", name);
            row.put("source", source);
            row.put("value", value);
            normalizedItems.add(row);
        }
        Map<String, Object> metadata = nodeMetadata(node, "VARIABLE_AGGREGATOR");
        Object structured;
        String answer;
        switch (mode) {
            case "array" -> {
                List<Object> values = normalizedItems.stream().map(item -> item.get("value")).toList();
                structured = values;
                answer = serialize(values);
            }
            case "first_non_empty" -> {
                Object picked = null;
                String pickedName = null;
                String pickedSource = null;
                for (Map<String, Object> item : normalizedItems) {
                    Object candidate = item.get("value");
                    if (!isEmptyValue(candidate)) {
                        picked = candidate;
                        pickedName = String.valueOf(item.get("name"));
                        pickedSource = String.valueOf(item.get("source"));
                        break;
                    }
                }
                structured = picked;
                answer = picked == null
                        ? ""
                        : (picked instanceof CharSequence text ? text.toString() : serialize(picked));
                if (pickedName != null) metadata.put("pickedName", pickedName);
                if (pickedSource != null) metadata.put("pickedSource", pickedSource);
            }
            case "text" -> {
                String template = firstText(text(config.get("template")), "");
                if (!StringUtils.hasText(template)) {
                    StringBuilder builder = new StringBuilder();
                    for (Map<String, Object> item : normalizedItems) {
                        if (!builder.isEmpty()) {
                            builder.append('\n');
                        }
                        builder.append(item.get("value") == null ? "" : item.get("value"));
                    }
                    answer = builder.toString();
                } else {
                    Map<String, Object> local = new LinkedHashMap<>(context);
                    for (Map<String, Object> item : normalizedItems) {
                        local.put(String.valueOf(item.get("name")), item.get("value"));
                    }
                    answer = firstText(valueResolver.renderTemplate(template, local), "");
                }
                structured = answer;
            }
            default -> {
                Map<String, Object> object = new LinkedHashMap<>();
                for (Map<String, Object> item : normalizedItems) {
                    object.put(String.valueOf(item.get("name")), item.get("value"));
                }
                structured = object;
                answer = serialize(object);
            }
        }
        metadata.put("structuredOutput", structured);
        metadata.put("aggregateMode", mode);
        metadata.put("traceSummary", Map.of("mode", mode, "itemCount", normalizedItems.size()));
        return success(node, "VARIABLE_AGGREGATOR", answer, metadata);
    }

    /**
     * {@code params} is a reserved Runtime namespace. USER_INPUT is its designated writer, so this
     * deliberately bypasses the business output-alias writer while preserving flattened lookups.
     */
    private void writeUserInputParams(GraphSpec.Node node, Map<String, Object> context, String rawInput) {
        List<GraphSpecUserInputContract.InputField> fields = GraphSpecUserInputContract.inputFields(node);
        if (fields.isEmpty()) {
            return;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        Map<String, Object> existing = mapValue(context.get(WorkflowVariableNamespaces.PARAMS_ROOT));
        if (existing != null) {
            params.putAll(existing);
        }
        for (GraphSpecUserInputContract.InputField field : fields) {
            if (!StringUtils.hasText(field.name())) {
                continue;
            }
            // The editor defaults fields to input.message. Published callers already bind
            // named JSON values under params; do not replace objects, false/0 or null with text.
            // Explicit author-selected sources still resolve normally below.
            // input.<name> names that same caller-bound value (Studio trial, Workflow-as-Tool), so
            // keep it rather than falling back to the raw message text.
            String source = field.source() == null ? "" : field.source().trim();
            if (existing != null && existing.containsKey(field.name())
                    && (!StringUtils.hasText(source) || "input.message".equals(source)
                    || ("input." + field.name()).equals(source))) {
                continue;
            }
            // Structured callers (Studio and published Workflow tools) distinguish an omitted
            // optional field from the user's message. Do not fill an absent named value from
            // that message or turn it into an empty string. Explicit named input and defaults
            // still take precedence; required fields retain their existing fallback behavior.
            if (!field.required() && existing != null && !existing.containsKey(field.name())
                    && (!StringUtils.hasText(source) || "input.message".equals(source)
                    || ("input." + field.name()).equals(source))) {
                boolean explicitNamedInput = ("input." + field.name()).equals(source)
                        && (context.containsKey(source)
                        || context.get("input") instanceof Map<?, ?> input && input.containsKey(field.name()));
                if (!explicitNamedInput) {
                    if (hasInputDefault(field.defaultValue())) params.put(field.name(), field.defaultValue());
                    continue;
                }
            }
            Object value = resolveUserInputFieldValue(field, context, rawInput);
            if (value == null && hasInputDefault(field.defaultValue())) {
                value = field.defaultValue();
            }
            params.put(field.name(), value == null ? "" : value);
        }
        context.put(WorkflowVariableNamespaces.PARAMS_ROOT, params);
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            context.put(WorkflowVariableNamespaces.PARAMS_ROOT + "." + entry.getKey(), entry.getValue());
        }
    }

    private static boolean hasInputDefault(Object value) {
        return value != null && (!(value instanceof CharSequence text) || StringUtils.hasText(text));
    }

    private Object resolveUserInputFieldValue(GraphSpecUserInputContract.InputField field,
                                              Map<String, Object> context,
                                              String rawInput) {
        String source = field.source() == null ? "" : field.source().trim();
        if (!StringUtils.hasText(source)
                || "input".equals(source)
                || "input.message".equals(source)
                || "message".equals(source)
                || "userInput".equals(source)
                || "query".equals(source)) {
            return rawInput;
        }
        Object value = valueResolver.resolveContextValue(source, context);
        if (value != null) {
            return value;
        }
        if (("input." + field.name()).equals(source)) {
            Object namedValue = valueResolver.resolveContextValue(field.name(), context);
            if (namedValue == null) {
                namedValue = valueResolver.resolveContextValue("inputParams." + field.name(), context);
            }
            if (namedValue != null) {
                return namedValue;
            }
            return rawInput;
        }
        return null;
    }

    private Map<String, Object> aggregateConfig(GraphSpec.Node node) {
        return mergedConfig(node, "aggregateConfig");
    }

    private Map<String, Object> conditionConfig(GraphSpec.Node node) {
        return mergedConfig(node, "conditionConfig");
    }

    private Map<String, Object> mergedConfig(GraphSpec.Node node, String nestedKey) {
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        Map<String, Object> nested = mapValue(config.get(nestedKey));
        if (nested == null || nested.isEmpty()) {
            return config;
        }
        Map<String, Object> merged = new LinkedHashMap<>(nested);
        config.forEach((key, value) -> {
            if (!nestedKey.equals(key) && value != null) {
                merged.put(key, value);
            }
        });
        return merged;
    }

    /** Shared AND/OR evaluation used by IF_ELSE groups and LOOP WHILE break conditions. */
    boolean evaluateConditionGroup(List<?> conditions, String logic, Map<String, Object> context) {
        if (conditions == null || conditions.isEmpty()) {
            return false;
        }
        return "OR".equalsIgnoreCase(logic)
                ? conditions.stream().anyMatch(condition -> evaluateCondition(condition, context))
                : conditions.stream().allMatch(condition -> evaluateCondition(condition, context));
    }

    private boolean evaluateCondition(Object value, Map<String, Object> context) {
        if (!(value instanceof Map<?, ?> condition)) {
            return false;
        }
        Object rawLeft = condition.get("left") != null ? condition.get("left") : condition.get("variable");
        Object rawRight = condition.get("right") != null ? condition.get("right") : condition.get("value");
        Object left = resolveConditionOperand(rawLeft, context, true);
        Object right = resolveConditionOperand(rawRight, context, false);
        String operator = firstText(text(condition.get("operator")), "equals").toLowerCase(Locale.ROOT);
        return switch (operator) {
            case "exists", "not_empty" -> !isEmptyValue(left);
            case "empty" -> isEmptyValue(left);
            case "equals", "eq" -> valuesEqual(left, right);
            case "not_equals", "neq" -> !valuesEqual(left, right);
            case "contains" -> containsValue(left, right);
            case "not_contains" -> !containsValue(left, right);
            case "gt" -> left != null && right != null && compareValues(left, right) > 0;
            case "gte" -> left != null && right != null && compareValues(left, right) >= 0;
            case "lt" -> left != null && right != null && compareValues(left, right) < 0;
            case "lte" -> left != null && right != null && compareValues(left, right) <= 0;
            case "starts_with" -> left != null && right != null && String.valueOf(left).startsWith(String.valueOf(right));
            case "ends_with" -> left != null && right != null && String.valueOf(left).endsWith(String.valueOf(right));
            case "in" -> inList(left, right);
            case "not_in" -> !inList(left, right);
            case "regex" -> matchesRegex(left, right);
            case "is_number" -> left instanceof Number
                    || left instanceof CharSequence text && StringUtils.hasText(text) && numberValue(left) != null;
            case "is_text" -> left instanceof CharSequence;
            case "is_list" -> left instanceof Collection<?> || left != null && left.getClass().isArray();
            case "is_object" -> left instanceof Map<?, ?>;
            case "is_boolean" -> left instanceof Boolean
                    || left instanceof CharSequence text && ("true".equalsIgnoreCase(text.toString().trim())
                    || "false".equalsIgnoreCase(text.toString().trim()));
            default -> false;
        };
    }

    static final java.util.Set<String> CONDITION_OPERATORS = java.util.Set.of(
            "exists", "not_empty", "empty", "equals", "eq", "not_equals", "neq", "contains", "not_contains",
            "gt", "gte", "lt", "lte", "starts_with", "ends_with", "in", "not_in", "regex",
            "is_number", "is_text", "is_list", "is_object", "is_boolean");
    private static final int REGEX_MAX_PATTERN = 200;
    private static final int REGEX_MAX_INPUT = 10_000;

    /** {@code right} may be a list, a JSON array text, or comma separated text. */
    private boolean inList(Object left, Object right) {
        if (left == null || right == null) return false;
        Collection<?> options;
        if (right instanceof Collection<?> collection) {
            options = collection;
        } else {
            String text = String.valueOf(right).trim();
            List<Object> parsed = null;
            if (text.startsWith("[")) {
                try {
                    parsed = objectMapper.readValue(text, new com.fasterxml.jackson.core.type.TypeReference<List<Object>>() { });
                } catch (Exception ignored) {
                    parsed = null;
                }
            }
            if (parsed == null) {
                parsed = new ArrayList<>();
                for (String part : text.split("[,，]")) {
                    if (StringUtils.hasText(part)) parsed.add(part.trim());
                }
            }
            options = parsed;
        }
        return options.stream().anyMatch(option -> valuesEqual(left, option));
    }

    private boolean matchesRegex(Object left, Object right) {
        if (left == null || right == null) return false;
        String pattern = String.valueOf(right);
        String input = String.valueOf(left);
        if (pattern.length() > REGEX_MAX_PATTERN || input.length() > REGEX_MAX_INPUT) return false;
        try {
            return java.util.regex.Pattern.compile(pattern).matcher(input).find();
        } catch (java.util.regex.PatternSyntaxException ex) {
            return false;
        }
    }

    private Object resolveConditionOperand(Object value,
                                           Map<String, Object> context,
                                           boolean expressionByDefault) {
        if (!(value instanceof String raw)) {
            return value;
        }
        String candidate = raw.trim();
        if (candidate.contains("{{")) {
            return valueResolver.renderInputValue(candidate, context);
        }
        boolean looksLikeExpression = expressionByDefault
                || candidate.startsWith("$.")
                || candidate.startsWith("params.")
                || candidate.startsWith("nodeOutput.")
                || candidate.startsWith("state.")
                || candidate.startsWith("var.")
                || candidate.startsWith("conversation.")
                || candidate.startsWith("env.")
                || candidate.startsWith("sys.")
                || candidate.startsWith("item.")
                || context.containsKey(candidate);
        if (!looksLikeExpression) {
            return raw;
        }
        Object resolved = valueResolver.resolveContextValue(candidate, context);
        return resolved == null && !expressionByDefault ? raw : resolved;
    }

    private boolean isEmptyValue(Object value) {
        if (value == null) return true;
        if (value instanceof CharSequence text) return !StringUtils.hasText(text);
        if (value instanceof Collection<?> collection) return collection.isEmpty();
        if (value instanceof Map<?, ?> map) return map.isEmpty();
        if (value.getClass().isArray()) return java.lang.reflect.Array.getLength(value) == 0;
        return false;
    }

    private boolean valuesEqual(Object left, Object right) {
        if (left == null || right == null) return left == right;
        Double leftNumber = numberValue(left);
        Double rightNumber = numberValue(right);
        if (leftNumber != null && rightNumber != null) {
            return Double.compare(leftNumber, rightNumber) == 0;
        }
        return String.valueOf(left).equals(String.valueOf(right));
    }

    private boolean containsValue(Object left, Object right) {
        if (left == null || right == null) return false;
        if (left instanceof Collection<?> collection) {
            return collection.stream().anyMatch(item -> valuesEqual(item, right));
        }
        if (left instanceof Map<?, ?> map) {
            return map.containsKey(right) || map.containsValue(right);
        }
        return String.valueOf(left).contains(String.valueOf(right));
    }

    private int compareValues(Object left, Object right) {
        Double leftNumber = numberValue(left);
        Double rightNumber = numberValue(right);
        if (leftNumber != null && rightNumber != null) {
            return Double.compare(leftNumber, rightNumber);
        }
        if (left == null || right == null) {
            return left == right ? 0 : left == null ? -1 : 1;
        }
        return String.valueOf(left).compareTo(String.valueOf(right));
    }

    private Double numberValue(Object value) {
        if (value instanceof Number number) return number.doubleValue();
        if (value != null) {
            try {
                return Double.parseDouble(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                // Fall through to string comparison.
            }
        }
        return null;
    }

    private RuntimeGraphSpecExecutionResult success(GraphSpec.Node node,
                                                    String nodeType,
                                                    String answer,
                                                    Map<String, Object> metadata) {
        return new RuntimeGraphSpecExecutionResult(
                true,
                "RUNTIME_GRAPH_EXECUTED",
                answer,
                node.getId(),
                nodeType,
                List.of(step("execute-node", node.getId())),
                metadata);
    }

    private RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId, String nodeType) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (StringUtils.hasText(nodeId)) {
            metadata.put("nodeId", nodeId);
        }
        if (StringUtils.hasText(nodeType)) {
            metadata.put("nodeType", nodeType);
        }
        return new RuntimeGraphSpecExecutionResult(false, code, answer, nodeId, nodeType, List.of(), metadata);
    }

    private Map<String, Object> nodeMetadata(GraphSpec.Node node, String nodeType) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", node.getId());
        metadata.put("nodeType", nodeType);
        return metadata;
    }

    private Map<String, Object> step(String name, String detail) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("name", name);
        step.put("detail", detail);
        return step;
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return String.valueOf(value);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    private Object firstPresent(Object first, Object fallback) {
        return first != null ? first : fallback;
    }

    private String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }
}
