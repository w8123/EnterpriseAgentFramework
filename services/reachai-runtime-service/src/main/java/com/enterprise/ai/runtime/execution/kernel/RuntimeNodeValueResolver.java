package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.execution.context.WorkflowVariableNamespaces;
import org.springframework.util.StringUtils;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves Runtime variables and templates with one shared semantic contract.
 *
 * <p>Node handlers must use this component instead of growing private variants. In particular,
 * structured {@code input} remains addressable by path (including dot and bracket array indices
 * such as {@code hits.0.content} or {@code hits[0].content}) while generic user-input text falls
 * back to the transport message, bare business variables resolve through the {@code var} namespace,
 * and templates support safe deterministic pipe filters and bounded {@code if}/{@code for} blocks.</p>
 */
final class RuntimeNodeValueResolver {

    private static final com.fasterxml.jackson.databind.ObjectMapper TEMPLATE_JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    private static final Pattern SIMPLE_PATH_TOKEN = Pattern.compile("\\{\\{\\s*(\\$?\\.?[A-Za-z0-9_.\\-\\[\\]]+)\\s*}}");
    private static final Pattern TEMPLATE_EXPR_TOKEN = Pattern.compile("\\{\\{\\s*([^{}]+?)\\s*}}");
    private static final Pattern CONTROL_TAG = Pattern.compile("\\{%\\s*(.*?)\\s*%}", Pattern.DOTALL);
    private static final Pattern FOR_HEADER = Pattern.compile("^for\\s+([A-Za-z_][A-Za-z0-9_]*)\\s+in\\s+(.+)$");
    private static final Pattern NUMERIC_INDEX = Pattern.compile("^\\d+$");

    private static final int MAX_TEMPLATE_DEPTH = 4;
    private static final int MAX_TEMPLATE_FOR_ITERATIONS = 500;
    private static final int MAX_TEMPLATE_OUTPUT_CHARS = 1_000_000;

    record PresentValue(boolean present, Object value) {
        static PresentValue missing() { return new PresentValue(false, null); }
    }

    /** API binding is own-key based: an absent optional input differs from an explicit null. */
    PresentValue renderPresentInputValue(Object value, Map<String, Object> context) {
        if (value instanceof String expression) {
            if (expression.isBlank()) return PresentValue.missing(); // unconfigured author mapping
            Matcher simpleToken = SIMPLE_PATH_TOKEN.matcher(expression.trim());
            if (simpleToken.matches()) return resolvePresentToken(simpleToken.group(1), context);
            Matcher exprToken = TEMPLATE_EXPR_TOKEN.matcher(expression);
            if (exprToken.matches() && exprToken.group(1).contains("|")) {
                return new PresentValue(true, evaluateExpression(exprToken.group(1), context, false));
            }
            if (!expression.contains("{{") && !expression.contains("{%") && isContextExpression(expression, context)) {
                return presentContextValue(expression, context);
            }
            if (!expression.contains("{%")) {
                Matcher scan = SIMPLE_PATH_TOKEN.matcher(expression.trim());
                while (scan.find()) {
                    if (!resolvePresentToken(scan.group(1), context).present()) {
                        return PresentValue.missing();
                    }
                }
            }
        }
        return new PresentValue(true, renderInputValue(value, context));
    }

    private PresentValue presentContextValue(String expression, Map<String, Object> context) {
        if (context == null || !StringUtils.hasText(expression)) {
            return PresentValue.missing();
        }
        String path = expression.trim();
        if (path.startsWith("$.")) path = path.substring(2);
        if (context.containsKey(path)) return new PresentValue(true, context.get(path));
        List<String> segments = splitPathSegments(path);
        if (segments.isEmpty()) return PresentValue.missing();
        if (segments.size() == 1 && !WorkflowVariableNamespaces.isReservedRoot(segments.get(0))) {
            String key = segments.get(0);
            String alias = WorkflowVariableNamespaces.VAR_ROOT + "." + key;
            if (context.containsKey(alias)) return new PresentValue(true, context.get(alias));
            if (context.get(WorkflowVariableNamespaces.VAR_ROOT) instanceof Map<?, ?> variables && variables.containsKey(key)) {
                return new PresentValue(true, variables.get(key));
            }
        }
        return traverseFromContext(context, segments);
    }

    Object renderInputValue(Object value, Map<String, Object> context) {
        if (value instanceof Map<?, ?> rawMap) {
            Map<String, Object> rendered = new LinkedHashMap<>();
            rawMap.forEach((key, item) -> rendered.put(String.valueOf(key), renderInputValue(item, context)));
            return rendered;
        }
        if (value instanceof List<?> rawList) {
            return rawList.stream().map(item -> renderInputValue(item, context)).toList();
        }
        if (value instanceof String template) {
            String trimmed = template.trim();
            Matcher singleToken = SIMPLE_PATH_TOKEN.matcher(trimmed);
            if (singleToken.matches()) {
                return resolveSingleToken(singleToken.group(1), context);
            }
            Matcher exprToken = TEMPLATE_EXPR_TOKEN.matcher(trimmed);
            if (exprToken.matches() && !trimmed.contains("{%")) {
                return evaluateExpression(exprToken.group(1), context, false);
            }
            if (!template.contains("{{") && !template.contains("{%") && isContextExpression(template, context)) {
                return resolveContextValue(template, context);
            }
            return renderTemplate(template, context);
        }
        return value;
    }

    String renderTemplate(String template, Map<String, Object> context) {
        if (!StringUtils.hasText(template)) {
            return null;
        }
        Map<String, Object> safeContext = context == null ? Map.of() : context;
        if (!template.contains("{%")) {
            return interpolateTokens(template, safeContext);
        }
        return renderControlBlocks(template, safeContext, 0, new int[]{0});
    }

    private String interpolateTokens(String template, Map<String, Object> context) {
        Matcher matcher = TEMPLATE_EXPR_TOKEN.matcher(template);
        StringBuilder rendered = new StringBuilder(template.length());
        int lastEnd = 0;
        while (matcher.find()) {
            rendered.append(template, lastEnd, matcher.start());
            String expr = matcher.group(1);
            String replacement = renderExpressionAsText(expr, context);
            rendered.append(replacement == null ? "" : replacement);
            if (rendered.length() > MAX_TEMPLATE_OUTPUT_CHARS) {
                return rendered.substring(0, MAX_TEMPLATE_OUTPUT_CHARS);
            }
            lastEnd = matcher.end();
        }
        rendered.append(template, lastEnd, template.length());
        return rendered.toString();
    }

    /**
     * The page-embed transport may attach an empty structured {@code input} object while carrying
     * the natural-language request in {@code message}. Structured input remains available through
     * explicit paths such as {@code input.orderNo}.
     */
    String userInputText(Map<String, Object> context) {
        String userInput = context == null ? null : text(context.get("userInput"));
        if (StringUtils.hasText(userInput)) {
            return userInput;
        }
        Object rawInput = context == null ? null : context.get("input");
        if (!(rawInput instanceof Map<?, ?>) && !(rawInput instanceof Collection<?>)) {
            String input = text(rawInput);
            if (StringUtils.hasText(input)) {
                return input;
            }
        }
        String message = context == null ? null : text(context.get("message"));
        if (StringUtils.hasText(message)) {
            return message;
        }
        if (isEmptyStructuredInput(rawInput)) {
            return "";
        }
        return firstText(text(rawInput), "");
    }

    /** Query, classifier and extractor inputs share the same transport aliases and template semantics. */
    String inputText(String expression, Map<String, Object> context) {
        if (!StringUtils.hasText(expression)) return userInputText(context);
        if (expression.contains("{{")) return firstText(renderTemplate(expression, context), "");
        return switch (expression.trim()) {
            case "input", "userInput", "query" -> userInputText(context);
            default -> Objects.toString(resolveContextValue(expression, context), "");
        };
    }

    Object resolveContextValue(String expression, Map<String, Object> context) {
        if (context == null) {
            return null;
        }
        String path = expression == null ? "" : expression.trim();
        Matcher wrapped = SIMPLE_PATH_TOKEN.matcher(path);
        if (wrapped.matches()) {
            path = wrapped.group(1).trim();
        } else {
            Matcher exprWrapped = TEMPLATE_EXPR_TOKEN.matcher(path);
            if (exprWrapped.matches()) {
                return evaluateExpression(exprWrapped.group(1), context, false);
            }
        }
        if (path.startsWith("$.")) {
            path = path.substring(2);
        }
        if (!StringUtils.hasText(path)) {
            return null;
        }
        Object value = context.get(path);
        if (value == null && ("query".equals(path) || "userInput".equals(path))) {
            value = userInputText(context);
        }
        List<String> segments = splitPathSegments(path);
        if (value == null && segments.size() == 1
                && !WorkflowVariableNamespaces.isReservedRoot(segments.get(0))) {
            String key = segments.get(0);
            value = context.get(WorkflowVariableNamespaces.VAR_ROOT + "." + key);
            if (value == null && context.get(WorkflowVariableNamespaces.VAR_ROOT) instanceof Map<?, ?> variables) {
                value = variables.get(key);
            }
        }
        if (value == null && segments.size() > 1) {
            // Check composite dotted key prefix before index traversal (e.g. context has "nodeOutput.n1" -> list)
            PresentValue traversed = traverseFromContext(context, segments);
            if (traversed.present()) {
                value = traversed.value();
            }
        }
        return value;
    }

    private PresentValue traverseFromContext(Map<String, Object> context, List<String> segments) {
        // First try flattened prefix keys like "nodeOutput.kb" or "var.items" before pure nested maps.
        if (segments.size() >= 2) {
            String twoPart = segments.get(0) + "." + segments.get(1);
            if (context.containsKey(twoPart)) {
                return traverseSegments(context.get(twoPart), segments.subList(2, segments.size()));
            }
        }
        PresentValue direct = traverseSegments(context, segments);
        if (direct.present()) {
            return direct;
        }
        String first = segments.get(0);
        if (!WorkflowVariableNamespaces.isReservedRoot(first)) {
            Object varVal = context.get(WorkflowVariableNamespaces.VAR_ROOT + "." + first);
            if (varVal == null && context.get(WorkflowVariableNamespaces.VAR_ROOT) instanceof Map<?, ?> variables
                    && variables.containsKey(first)) {
                varVal = variables.get(first);
            }
            if (varVal != null) {
                return traverseSegments(varVal, segments.subList(1, segments.size()));
            }
        }
        return PresentValue.missing();
    }

    private PresentValue traverseSegments(Object root, List<String> segments) {
        Object current = root;
        for (String segment : segments) {
            if (current == null) {
                return PresentValue.missing();
            }
            if (current instanceof Map<?, ?> map) {
                if (!map.containsKey(segment)) {
                    return PresentValue.missing();
                }
                current = map.get(segment);
            } else if (current instanceof List<?> list) {
                if (!NUMERIC_INDEX.matcher(segment).matches()) {
                    return PresentValue.missing();
                }
                int idx;
                try {
                    idx = Integer.parseInt(segment);
                } catch (NumberFormatException ex) {
                    return PresentValue.missing();
                }
                if (idx < 0 || idx >= list.size()) {
                    return PresentValue.missing();
                }
                current = list.get(idx);
            } else if (current.getClass().isArray()) {
                if (!NUMERIC_INDEX.matcher(segment).matches()) {
                    return PresentValue.missing();
                }
                int idx;
                try {
                    idx = Integer.parseInt(segment);
                } catch (NumberFormatException ex) {
                    return PresentValue.missing();
                }
                int len = Array.getLength(current);
                if (idx < 0 || idx >= len) {
                    return PresentValue.missing();
                }
                current = Array.get(current, idx);
            } else {
                return PresentValue.missing();
            }
        }
        return new PresentValue(true, current);
    }

    static List<String> splitPathSegments(String path) {
        if (!StringUtils.hasText(path)) {
            return List.of();
        }
        List<String> segments = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int len = path.length();
        for (int i = 0; i < len; i++) {
            char c = path.charAt(i);
            if (c == '.') {
                if (!current.isEmpty()) {
                    segments.add(current.toString());
                    current.setLength(0);
                }
            } else if (c == '[') {
                if (!current.isEmpty()) {
                    segments.add(current.toString());
                    current.setLength(0);
                }
                int close = path.indexOf(']', i + 1);
                if (close < 0) {
                    current.append(path.substring(i));
                    break;
                }
                String inner = path.substring(i + 1, close).trim();
                if ((inner.startsWith("'") && inner.endsWith("'") && inner.length() >= 2)
                        || (inner.startsWith("\"") && inner.endsWith("\"") && inner.length() >= 2)) {
                    inner = inner.substring(1, inner.length() - 1);
                }
                if (!inner.isEmpty()) {
                    segments.add(inner);
                }
                i = close;
            } else {
                current.append(c);
            }
        }
        if (!current.isEmpty()) {
            segments.add(current.toString());
        }
        return segments;
    }

    private Object resolveSingleToken(String token, Map<String, Object> context) {
        return resolvePresentToken(token, context).value();
    }

    // Template transport tokens have their own semantics. Only ordinary paths require a key.
    private PresentValue resolvePresentToken(String token, Map<String, Object> context) {
        return switch (token) {
            case "input" -> {
                Object raw = context == null ? null : context.get("input");
                yield new PresentValue(true, raw != null && !isEmptyStructuredInput(raw) ? raw : userInputText(context));
            }
            case "userInput", "query" -> new PresentValue(true, userInputText(context));
            case "message" -> new PresentValue(true,
                    firstText(text(context == null ? null : context.get("message")), userInputText(context)));
            case "lastOutput", "previousOutput" -> {
                Object raw = context == null ? null : context.get(token);
                yield new PresentValue(true, raw != null ? raw : userInputText(context));
            }
            default -> presentContextValue(token, context);
        };
    }

    private String resolveToken(String token, Map<String, Object> context) {
        String resolved = switch (token) {
            case "input", "userInput", "query" -> userInputText(context);
            case "message" -> firstText(text(context.get("message")), userInputText(context));
            case "lastOutput", "previousOutput" ->
                    firstText(templateText(context.get(token)), userInputText(context));
            default -> templateText(resolveContextValue(token, context));
        };
        return resolved == null ? "" : resolved;
    }

    private String renderExpressionAsText(String expression, Map<String, Object> context) {
        if (!StringUtils.hasText(expression)) {
            return "";
        }
        String trimmed = expression.trim();
        if (!trimmed.contains("|")) {
            return resolveToken(trimmed, context);
        }
        Object evaluated = evaluateExpression(trimmed, context, true);
        if (evaluated == null) {
            return "";
        }
        if (evaluated instanceof String str) {
            return str;
        }
        String rendered = templateText(evaluated);
        return rendered == null ? "" : rendered;
    }

    private Object evaluateExpression(String expression, Map<String, Object> context, boolean textMode) {
        List<String> parts = splitPipeExpression(expression);
        if (parts.isEmpty()) {
            return null;
        }
        String base = parts.get(0).trim();
        Object value;
        if (isQuotedLiteral(base) || isNumericLiteral(base) || "true".equalsIgnoreCase(base)
                || "false".equalsIgnoreCase(base) || "null".equalsIgnoreCase(base)) {
            value = parseLiteral(base);
        } else if (textMode && parts.size() == 1) {
            return resolveToken(base, context);
        } else {
            value = resolveSingleToken(base, context);
        }
        for (int i = 1; i < parts.size(); i++) {
            value = applyFilter(value, parts.get(i).trim(), context);
        }
        return value;
    }

    private Object applyFilter(Object value, String filterSpec, Map<String, Object> context) {
        if (!StringUtils.hasText(filterSpec)) {
            return value;
        }
        String name = filterSpec;
        List<Object> args = List.of();
        int parenStart = filterSpec.indexOf('(');
        if (parenStart > 0 && filterSpec.endsWith(")")) {
            name = filterSpec.substring(0, parenStart).trim();
            String rawArgs = filterSpec.substring(parenStart + 1, filterSpec.length() - 1).trim();
            args = parseFilterArgs(rawArgs, context);
        }
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "default" -> {
                boolean missing = value == null || (value instanceof CharSequence cs && cs.isEmpty());
                if (missing) {
                    yield args.isEmpty() ? "" : args.get(0);
                }
                yield value;
            }
            case "length", "count", "size" -> {
                if (value == null) yield 0;
                if (value instanceof CharSequence cs) yield cs.length();
                if (value instanceof Collection<?> col) yield col.size();
                if (value instanceof Map<?, ?> map) yield map.size();
                if (value.getClass().isArray()) yield Array.getLength(value);
                yield 0;
            }
            case "join" -> {
                String sep = args.isEmpty() ? ", " : String.valueOf(args.get(0));
                if (value instanceof Collection<?> col) {
                    List<String> items = new ArrayList<>();
                    for (Object item : col) {
                        items.add(item == null ? "" : String.valueOf(item));
                    }
                    yield String.join(sep, items);
                }
                if (value != null && value.getClass().isArray()) {
                    int len = Array.getLength(value);
                    List<String> items = new ArrayList<>();
                    for (int idx = 0; idx < len; idx++) {
                        Object item = Array.get(value, idx);
                        items.add(item == null ? "" : String.valueOf(item));
                    }
                    yield String.join(sep, items);
                }
                yield value == null ? "" : String.valueOf(value);
            }
            case "upper" -> value == null ? "" : String.valueOf(value).toUpperCase(Locale.ROOT);
            case "lower" -> value == null ? "" : String.valueOf(value).toLowerCase(Locale.ROOT);
            case "trim" -> value == null ? "" : String.valueOf(value).trim();
            case "json" -> {
                try {
                    yield TEMPLATE_JSON.writeValueAsString(value);
                } catch (Exception ex) {
                    yield String.valueOf(value);
                }
            }
            case "first" -> {
                if (value instanceof List<?> list) yield list.isEmpty() ? null : list.get(0);
                if (value instanceof Collection<?> col) yield col.isEmpty() ? null : col.iterator().next();
                if (value != null && value.getClass().isArray()) {
                    yield Array.getLength(value) == 0 ? null : Array.get(value, 0);
                }
                yield value;
            }
            case "last" -> {
                if (value instanceof List<?> list) yield list.isEmpty() ? null : list.get(list.size() - 1);
                if (value instanceof Collection<?> col) {
                    Object last = null;
                    for (Object item : col) last = item;
                    yield last;
                }
                if (value != null && value.getClass().isArray()) {
                    int len = Array.getLength(value);
                    yield len == 0 ? null : Array.get(value, len - 1);
                }
                yield value;
            }
            case "truncate" -> {
                String text = value == null ? "" : String.valueOf(value);
                int max = args.isEmpty() ? 100 : toInt(args.get(0), 100);
                if (max < 0) max = 0;
                yield text.length() <= max ? text : text.substring(0, max);
            }
            default -> value;
        };
    }

    private List<String> splitPipeExpression(String expression) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        int parenDepth = 0;
        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (quote != 0) {
                current.append(c);
                if (c == quote && (i == 0 || expression.charAt(i - 1) != '\\')) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
                current.append(c);
            } else if (c == '(') {
                parenDepth++;
                current.append(c);
            } else if (c == ')') {
                if (parenDepth > 0) parenDepth--;
                current.append(c);
            } else if (c == '|' && parenDepth == 0) {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        parts.add(current.toString());
        return parts;
    }

    private List<Object> parseFilterArgs(String rawArgs, Map<String, Object> context) {
        if (!StringUtils.hasText(rawArgs)) {
            return List.of();
        }
        List<Object> args = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < rawArgs.length(); i++) {
            char c = rawArgs.charAt(i);
            if (quote != 0) {
                current.append(c);
                if (c == quote && (i == 0 || rawArgs.charAt(i - 1) != '\\')) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
                current.append(c);
            } else if (c == ',') {
                args.add(resolveArgToken(current.toString().trim(), context));
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        args.add(resolveArgToken(current.toString().trim(), context));
        return args;
    }

    private Object resolveArgToken(String token, Map<String, Object> context) {
        if (isQuotedLiteral(token) || isNumericLiteral(token) || "true".equalsIgnoreCase(token)
                || "false".equalsIgnoreCase(token) || "null".equalsIgnoreCase(token)) {
            return parseLiteral(token);
        }
        return resolveContextValue(token, context);
    }

    private String renderControlBlocks(String template, Map<String, Object> context, int depth, int[] iterationBudget) {
        if (depth > MAX_TEMPLATE_DEPTH || !template.contains("{%")) {
            return interpolateTokens(template, context);
        }
        StringBuilder out = new StringBuilder(template.length());
        int pos = 0;
        while (pos < template.length()) {
            Matcher openMatcher = CONTROL_TAG.matcher(template);
            if (!openMatcher.find(pos)) {
                out.append(interpolateTokens(template.substring(pos), context));
                break;
            }
            if (openMatcher.start() > pos) {
                out.append(interpolateTokens(template.substring(pos, openMatcher.start()), context));
            }
            String tag = openMatcher.group(1).trim();
            if (tag.startsWith("if ")) {
                int endIdx = findMatchingBlockEnd(template, openMatcher.end(), "if", "endif");
                if (endIdx < 0) {
                    out.append(interpolateTokens(template.substring(openMatcher.start()), context));
                    break;
                }
                int closeTagEnd = template.indexOf("%}", endIdx) + 2;
                String inner = template.substring(openMatcher.end(), endIdx);
                String selected = evaluateIfBlock(tag.substring(3).trim(), inner, context);
                if (selected != null) {
                    out.append(renderControlBlocks(selected, context, depth + 1, iterationBudget));
                }
                pos = closeTagEnd;
            } else if (tag.startsWith("for ")) {
                int endIdx = findMatchingBlockEnd(template, openMatcher.end(), "for", "endfor");
                if (endIdx < 0) {
                    out.append(interpolateTokens(template.substring(openMatcher.start()), context));
                    break;
                }
                int closeTagEnd = template.indexOf("%}", endIdx) + 2;
                String inner = template.substring(openMatcher.end(), endIdx);
                Matcher forMatcher = FOR_HEADER.matcher(tag);
                if (forMatcher.matches()) {
                    String itemVar = forMatcher.group(1).trim();
                    String listExpr = forMatcher.group(2).trim();
                    List<?> items = toIterableList(resolveContextValue(listExpr, context));
                    int total = items.size();
                    for (int idx = 0; idx < total; idx++) {
                        if (++iterationBudget[0] > MAX_TEMPLATE_FOR_ITERATIONS) {
                            break;
                        }
                        Map<String, Object> childScope = new LinkedHashMap<>(context);
                        childScope.put(itemVar, items.get(idx));
                        Map<String, Object> loopMeta = new LinkedHashMap<>();
                        loopMeta.put("index0", idx);
                        loopMeta.put("index", idx + 1);
                        loopMeta.put("first", idx == 0);
                        loopMeta.put("last", idx == total - 1);
                        loopMeta.put("length", total);
                        childScope.put("loop", loopMeta);
                        out.append(renderControlBlocks(inner, childScope, depth + 1, iterationBudget));
                        if (out.length() > MAX_TEMPLATE_OUTPUT_CHARS) {
                            return out.substring(0, MAX_TEMPLATE_OUTPUT_CHARS);
                        }
                    }
                }
                pos = closeTagEnd;
            } else {
                // Unknown or stray tag: skip gracefully without blowing up.
                pos = openMatcher.end();
            }
            if (out.length() > MAX_TEMPLATE_OUTPUT_CHARS) {
                return out.substring(0, MAX_TEMPLATE_OUTPUT_CHARS);
            }
        }
        return out.toString();
    }

    private int findMatchingBlockEnd(String template, int fromIndex, String openKeyword, String closeKeyword) {
        int nesting = 0;
        Matcher matcher = CONTROL_TAG.matcher(template);
        int cursor = fromIndex;
        while (matcher.find(cursor)) {
            String tag = matcher.group(1).trim();
            if (tag.startsWith(openKeyword + " ")) {
                nesting++;
            } else if (tag.equals(closeKeyword)) {
                if (nesting == 0) {
                    return matcher.start();
                }
                nesting--;
            }
            cursor = matcher.end();
        }
        return -1;
    }

    private String evaluateIfBlock(String firstCondition, String inner, Map<String, Object> context) {
        List<String> conditions = new ArrayList<>();
        List<String> bodies = new ArrayList<>();
        String elseBody = null;

        conditions.add(firstCondition);
        int nesting = 0;
        int segmentStart = 0;
        boolean inElse = false;
        Matcher matcher = CONTROL_TAG.matcher(inner);
        while (matcher.find()) {
            String tag = matcher.group(1).trim();
            if (tag.startsWith("if ") || tag.startsWith("for ")) {
                nesting++;
            } else if (tag.equals("endif") || tag.equals("endfor")) {
                if (nesting > 0) nesting--;
            } else if (nesting == 0 && !inElse && tag.startsWith("elif ")) {
                bodies.add(inner.substring(segmentStart, matcher.start()));
                conditions.add(tag.substring(5).trim());
                segmentStart = matcher.end();
            } else if (nesting == 0 && !inElse && tag.equals("else")) {
                bodies.add(inner.substring(segmentStart, matcher.start()));
                inElse = true;
                segmentStart = matcher.end();
            }
        }
        if (inElse) {
            elseBody = inner.substring(segmentStart);
        } else {
            bodies.add(inner.substring(segmentStart));
        }

        for (int i = 0; i < conditions.size() && i < bodies.size(); i++) {
            if (evaluateTemplateCondition(conditions.get(i), context)) {
                return bodies.get(i);
            }
        }
        return elseBody;
    }

    private boolean evaluateTemplateCondition(String expr, Map<String, Object> context) {
        if (!StringUtils.hasText(expr)) {
            return false;
        }
        String trimmed = expr.trim();
        if (trimmed.startsWith("not ")) {
            return !evaluateTemplateCondition(trimmed.substring(4), context);
        }
        for (String op : new String[]{"==", "!=", ">=", "<=", ">", "<", " contains ", " in "}) {
            int idx = indexOfOperatorOutsideQuotes(trimmed, op);
            if (idx > 0) {
                Object left = resolveConditionOperand(trimmed.substring(0, idx).trim(), context);
                Object right = resolveConditionOperand(trimmed.substring(idx + op.length()).trim(), context);
                return compareCondition(left, op.trim(), right);
            }
        }
        return isTruthy(resolveConditionOperand(trimmed, context));
    }

    private int indexOfOperatorOutsideQuotes(String expr, String op) {
        char quote = 0;
        for (int i = 0; i <= expr.length() - op.length(); i++) {
            char c = expr.charAt(i);
            if (quote != 0) {
                if (c == quote && (i == 0 || expr.charAt(i - 1) != '\\')) quote = 0;
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (expr.regionMatches(i, op, 0, op.length())) {
                return i;
            }
        }
        return -1;
    }

    private Object resolveConditionOperand(String token, Map<String, Object> context) {
        if (isQuotedLiteral(token) || isNumericLiteral(token) || "true".equalsIgnoreCase(token)
                || "false".equalsIgnoreCase(token) || "null".equalsIgnoreCase(token)) {
            return parseLiteral(token);
        }
        return evaluateExpression(token, context, false);
    }

    private boolean compareCondition(Object left, String op, Object right) {
        return switch (op) {
            case "==" -> valuesEqual(left, right);
            case "!=" -> !valuesEqual(left, right);
            case ">" -> compareNumbers(left, right) > 0;
            case ">=" -> compareNumbers(left, right) >= 0;
            case "<" -> compareNumbers(left, right) < 0;
            case "<=" -> compareNumbers(left, right) <= 0;
            case "contains" -> {
                if (left instanceof Collection<?> col) yield col.contains(right);
                if (left != null && right != null) yield String.valueOf(left).contains(String.valueOf(right));
                yield false;
            }
            case "in" -> {
                if (right instanceof Collection<?> col) yield col.contains(left);
                if (left != null && right != null) yield String.valueOf(right).contains(String.valueOf(left));
                yield false;
            }
            default -> false;
        };
    }

    private boolean valuesEqual(Object left, Object right) {
        if (Objects.equals(left, right)) return true;
        if (left instanceof Number a && right instanceof Number b) {
            return Double.compare(a.doubleValue(), b.doubleValue()) == 0;
        }
        return left != null && right != null && String.valueOf(left).equals(String.valueOf(right));
    }

    private int compareNumbers(Object left, Object right) {
        Double a = toDoubleOrNull(left);
        Double b = toDoubleOrNull(right);
        if (a == null || b == null) {
            return String.valueOf(left).compareTo(String.valueOf(right));
        }
        return Double.compare(a, b);
    }

    private boolean isTruthy(Object value) {
        if (value == null) return false;
        if (value instanceof Boolean b) return b;
        if (value instanceof Number n) return Double.compare(n.doubleValue(), 0D) != 0;
        if (value instanceof CharSequence cs) return StringUtils.hasText(cs) && !"false".equalsIgnoreCase(cs.toString().trim());
        if (value instanceof Collection<?> col) return !col.isEmpty();
        if (value instanceof Map<?, ?> map) return !map.isEmpty();
        if (value.getClass().isArray()) return Array.getLength(value) > 0;
        return true;
    }

    private List<?> toIterableList(Object value) {
        if (value == null) return List.of();
        if (value instanceof List<?> list) return list;
        if (value instanceof Collection<?> col) return new ArrayList<>(col);
        if (value.getClass().isArray()) {
            int len = Array.getLength(value);
            List<Object> list = new ArrayList<>(len);
            for (int i = 0; i < len; i++) list.add(Array.get(value, i));
            return list;
        }
        return List.of();
    }

    private boolean isQuotedLiteral(String token) {
        return token.length() >= 2 && ((token.startsWith("'") && token.endsWith("'"))
                || (token.startsWith("\"") && token.endsWith("\"")));
    }

    private boolean isNumericLiteral(String token) {
        return token.matches("-?\\d+(\\.\\d+)?");
    }

    private Object parseLiteral(String token) {
        if (isQuotedLiteral(token)) {
            return token.substring(1, token.length() - 1)
                    .replace("\\'", "'")
                    .replace("\\\"", "\"")
                    .replace("\\n", "\n");
        }
        if ("true".equalsIgnoreCase(token)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(token)) return Boolean.FALSE;
        if ("null".equalsIgnoreCase(token)) return null;
        if (token.matches("-?\\d+")) {
            try {
                return Long.parseLong(token);
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        if (token.matches("-?\\d+\\.\\d+")) {
            try {
                return Double.parseDouble(token);
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return token;
    }

    private static Double toDoubleOrNull(Object value) {
        if (value instanceof Number n) return n.doubleValue();
        if (value instanceof CharSequence cs) {
            try {
                return Double.parseDouble(cs.toString().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static int toInt(Object value, int fallback) {
        if (value instanceof Number n) return n.intValue();
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private boolean isContextExpression(String value, Map<String, Object> context) {
        if (!StringUtils.hasText(value)) {
            return false;
        }
        String candidate = value.trim();
        if (context.containsKey(candidate)) {
            return true;
        }
        if (candidate.startsWith("$.")) {
            candidate = candidate.substring(2);
        }
        List<String> segments = splitPathSegments(candidate);
        String root = segments.isEmpty() ? candidate : segments.get(0);
        boolean bareBusinessVariable = context.get(WorkflowVariableNamespaces.VAR_ROOT) instanceof Map<?, ?> variables
                && variables.containsKey(root);
        Object rootValue = context.get(root);
        return rootValue instanceof Map<?, ?>
                || rootValue instanceof List<?>
                || candidate.startsWith("input.")
                || candidate.startsWith("params.")
                || candidate.startsWith("nodeOutput.")
                || candidate.startsWith("var.")
                || candidate.startsWith("conversation.")
                || candidate.startsWith("sys.")
                || candidate.startsWith("env.")
                || candidate.startsWith("item.")
                || "input".equals(candidate)
                || "message".equals(candidate)
                || "lastOutput".equals(candidate)
                || "previousOutput".equals(candidate)
                || (StringUtils.hasText(root)
                && !WorkflowVariableNamespaces.isReservedRoot(root)
                && (context.containsKey(WorkflowVariableNamespaces.VAR_ROOT + "." + root)
                || bareBusinessVariable));
    }

    private boolean isEmptyStructuredInput(Object value) {
        return (value instanceof Map<?, ?> map && map.isEmpty())
                || (value instanceof Collection<?> collection && collection.isEmpty());
    }

    /**
     * Template tokens are read by people (ANSWER/TEMPLATE) and models (LLM prompts): structured node
     * output renders as JSON instead of Java's {@code {code=0, data=[...]}} toString.
     */
    private String templateText(Object value) {
        if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
            try {
                return TEMPLATE_JSON.writeValueAsString(value);
            } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
                // fall through to the plain text form
            }
        }
        return text(value);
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
