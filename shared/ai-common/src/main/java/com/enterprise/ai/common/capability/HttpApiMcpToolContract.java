package com.enterprise.ai.common.capability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Deterministic MCP / Agent tool projection and argument binding for an accepted {@code HTTP_API} contract.
 *
 * <p>Preserves {@code capability_http_api_asset} as the sole contract owner without creating a duplicate
 * Tool table. Flat JSON arguments are projected whenever path, query, and object-body field names are
 * pairwise disjoint and do not collide with structural envelope keys; colliding or non-object bodies
 * fall back deterministically to structured {@code pathParams}, {@code queryParams}, and {@code body}
 * properties, while execution accepts both flat and structured shapes and delegates final validation to
 * {@link HttpApiRequestPolicy#bind(JsonNode, Map, Map, Object, ObjectMapper)}.</p>
 */
public final class HttpApiMcpToolContract {

    private static final Set<String> RESERVED_ENVELOPE_KEYS = Set.of("pathParams", "queryParams", "body");
    private static final Pattern INTEGER_TEXT = Pattern.compile("^-?\\d{1,18}$");
    private static final Pattern NUMBER_TEXT = Pattern.compile("^-?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d{1,4})?$");

    private HttpApiMcpToolContract() {
    }

    /**
     * Derives a readable, MCP-valid ({@code [a-zA-Z][a-zA-Z0-9_-]{0,127}}), collision-resistant default
     * tool name from HTTP method, route template, and the trailing short identity hash of {@code qualifiedName}.
     */
    public static String defaultToolName(String httpMethod, String routeTemplate, String qualifiedName) {
        String method = (httpMethod == null || httpMethod.isBlank() ? "http" : httpMethod.trim().toLowerCase(Locale.ROOT))
                .replaceAll("[^a-z0-9]", "");
        if (method.isEmpty() || !Character.isLetter(method.charAt(0))) {
            method = "http";
        }
        StringBuilder slug = new StringBuilder(method);
        if (routeTemplate != null && !routeTemplate.isBlank()) {
            for (String rawSegment : routeTemplate.trim().split("/")) {
                if (rawSegment == null || rawSegment.isBlank()) {
                    continue;
                }
                String segment = rawSegment.trim();
                if (segment.startsWith("{") && segment.endsWith("}") && segment.length() > 2) {
                    String param = cleanToken(segment.substring(1, segment.length() - 1));
                    if (!param.isEmpty()) {
                        slug.append("_by_").append(param);
                    }
                } else {
                    String cleaned = cleanToken(segment);
                    if (!cleaned.isEmpty()) {
                        slug.append('_').append(cleaned);
                    }
                }
            }
        }
        String suffix = shortHashSuffix(qualifiedName);
        int maxBase = suffix.isEmpty() ? 128 : (128 - 1 - suffix.length());
        String base = slug.toString().replaceAll("_+", "_").replaceAll("^_+|_+$", "");
        if (base.isEmpty() || !Character.isLetter(base.charAt(0))) {
            base = "api_" + base;
        }
        if (base.length() > maxBase) {
            base = base.substring(0, maxBase).replaceAll("_+$", "");
        }
        return suffix.isEmpty() ? base : base + "_" + suffix;
    }

    /** Maps canonical {@code sideEffect} to the trusted MCP risk level ({@code READ}, {@code WRITE}, {@code IRREVERSIBLE}). */
    public static String riskLevel(JsonNode acceptedContract) {
        String sideEffect = acceptedContract == null ? "" : acceptedContract.path("sideEffect").asText("");
        return switch (sideEffect.trim().toUpperCase(Locale.ROOT)) {
            case "NONE", "READ_ONLY" -> "READ";
            case "IDEMPOTENT_WRITE", "WRITE" -> "WRITE";
            case "IRREVERSIBLE" -> "IRREVERSIBLE";
            default -> throw new IllegalArgumentException("HTTP API 副作用级别无法确认: " + sideEffect);
        };
    }

    /**
     * Projects an accepted HTTP API contract into a JSON Schema object suitable for MCP {@code tools/list}
     * and Agent tool calling, optionally enriching parameter descriptions from semantic card {@code argHints}.
     */
    public static ObjectNode inputSchema(JsonNode acceptedContract,
                                         Map<String, String> parameterDescriptions,
                                         ObjectMapper mapper) {
        String unsupported = HttpApiRequestPolicy.unsupportedReason(acceptedContract);
        if (unsupported != null) {
            throw new IllegalArgumentException(unsupported);
        }
        Map<String, String> hints = parameterDescriptions == null ? Map.of() : parameterDescriptions;
        ShapeAnalysis shape = analyze(acceptedContract);

        ObjectNode root = mapper.createObjectNode();
        root.put("type", "object");
        ObjectNode properties = root.putObject("properties");
        Set<String> required = new LinkedHashSet<>();

        if (shape.flatPathAndQuery()) {
            for (JsonNode param : shape.pathParameters()) {
                String name = param.path("name").asText();
                properties.set(name, parameterSchema(param, hints.get(name), "路径参数", mapper));
                required.add(name);
            }
            for (JsonNode param : shape.queryParameters()) {
                String name = param.path("name").asText();
                properties.set(name, parameterSchema(param, hints.get(name), null, mapper));
                if (param.path("required").asBoolean(false)) {
                    required.add(name);
                }
            }
        } else {
            if (!shape.pathParameters().isEmpty()) {
                ObjectNode pathObj = properties.putObject("pathParams");
                pathObj.put("type", "object");
                pathObj.put("description", "URL 路径参数");
                ObjectNode pathProps = pathObj.putObject("properties");
                ArrayNode pathReq = pathObj.putArray("required");
                for (JsonNode param : shape.pathParameters()) {
                    String name = param.path("name").asText();
                    pathProps.set(name, parameterSchema(param, hints.get(name), null, mapper));
                    pathReq.add(name);
                }
                required.add("pathParams");
            }
            if (!shape.queryParameters().isEmpty()) {
                ObjectNode queryObj = properties.putObject("queryParams");
                queryObj.put("type", "object");
                queryObj.put("description", "URL 查询参数");
                ObjectNode queryProps = queryObj.putObject("properties");
                ArrayNode queryReq = mapper.createArrayNode();
                for (JsonNode param : shape.queryParameters()) {
                    String name = param.path("name").asText();
                    queryProps.set(name, parameterSchema(param, hints.get(name), null, mapper));
                    if (param.path("required").asBoolean(false)) {
                        queryReq.add(name);
                    }
                }
                if (!queryReq.isEmpty()) {
                    queryObj.set("required", queryReq);
                    required.add("queryParams");
                }
            }
        }

        if (shape.hasBody()) {
            JsonNode bodyDecl = acceptedContract.get("requestBody");
            JsonNode bodySchema = bodyDecl.path("schema");
            boolean bodyRequired = bodyDecl.path("required").asBoolean(false);
            if (shape.flatBodyFields()) {
                JsonNode bodyProps = bodySchema.path("properties");
                var fields = bodyProps.fields();
                while (fields.hasNext()) {
                    var entry = fields.next();
                    properties.set(entry.getKey(), enrichFieldSchema(entry.getValue(), hints.get(entry.getKey()), mapper));
                }
                if (bodyRequired && bodySchema.path("required").isArray()) {
                    for (JsonNode reqField : bodySchema.path("required")) {
                        if (reqField.isTextual()) {
                            required.add(reqField.asText());
                        }
                    }
                }
            } else {
                ObjectNode projectedBody = bodySchema.isObject() && !bodySchema.isEmpty()
                        ? ((ObjectNode) bodySchema).deepCopy()
                        : defaultUnconstrainedBodySchema(acceptedContract, mapper);
                if (!projectedBody.has("description") && hints.containsKey("body")) {
                    projectedBody.put("description", hints.get("body"));
                }
                properties.set("body", projectedBody);
                if (bodyRequired) {
                    required.add("body");
                }
            }
        }

        if (!required.isEmpty()) {
            ArrayNode reqNode = root.putArray("required");
            required.forEach(reqNode::add);
        }
        return root;
    }

    /**
     * Unpacks MCP / Agent tool arguments into {@code pathParams}, {@code queryParams}, and {@code body},
     * applying schema-driven scalar/single-element-array normalization, optional read-only pagination defaults,
     * and full {@link HttpApiRequestPolicy#bind(JsonNode, Map, Map, Object, ObjectMapper)} validation.
     */
    public static BoundInvocation bindArguments(JsonNode acceptedContract,
                                                Map<String, Object> rawArguments,
                                                boolean injectReadOnlyPagingDefaults,
                                                ObjectMapper mapper) {
        String unsupported = HttpApiRequestPolicy.unsupportedReason(acceptedContract);
        if (unsupported != null) {
            throw new IllegalArgumentException(unsupported);
        }
        Map<String, Object> args = rawArguments == null ? Map.of() : rawArguments;
        ShapeAnalysis shape = analyze(acceptedContract);

        Map<String, JsonNode> pathSchemas = new LinkedHashMap<>();
        for (JsonNode p : shape.pathParameters()) {
            pathSchemas.put(p.path("name").asText(), p.path("schema"));
        }
        Map<String, JsonNode> querySchemas = new LinkedHashMap<>();
        for (JsonNode p : shape.queryParameters()) {
            querySchemas.put(p.path("name").asText(), p.path("schema"));
        }
        JsonNode bodyDecl = shape.hasBody() ? acceptedContract.get("requestBody") : null;
        JsonNode bodySchema = bodyDecl == null ? null : bodyDecl.get("schema");
        Map<String, JsonNode> bodyFieldSchemas = new LinkedHashMap<>();
        if (bodySchema != null && bodySchema.path("properties").isObject()) {
            bodySchema.path("properties").fields().forEachRemaining(e -> bodyFieldSchemas.put(e.getKey(), e.getValue()));
        }

        Map<String, Object> pathParams = new LinkedHashMap<>();
        Map<String, Object> queryParams = new LinkedHashMap<>();
        Map<String, Object> bodyObject = new LinkedHashMap<>();
        boolean explicitWholeBody = false;
        Object wholeBodyValue = null;

        // 1. Accept structured envelope maps when the envelope key is not itself a declared flat parameter.
        if (args.get("pathParams") instanceof Map<?, ?> nestedPath && !isDeclaredFlatKey("pathParams", pathSchemas, querySchemas, bodyFieldSchemas, shape)) {
            nestedPath.forEach((k, v) -> {
                if (!(k instanceof String name)) throw new IllegalArgumentException("路径参数名必须是字符串");
                putOnce(pathParams, name, coerceValue(v, pathSchemas.get(name)));
            });
        }
        if (args.get("queryParams") instanceof Map<?, ?> nestedQuery && !isDeclaredFlatKey("queryParams", pathSchemas, querySchemas, bodyFieldSchemas, shape)) {
            nestedQuery.forEach((k, v) -> {
                if (!(k instanceof String name)) throw new IllegalArgumentException("查询参数名必须是字符串");
                putOnce(queryParams, name, coerceValue(v, querySchemas.get(name)));
            });
        }
        if (shape.hasBody() && args.containsKey("body")
                && (!shape.flatBodyFields() || !isDeclaredFlatKey("body", pathSchemas, querySchemas, bodyFieldSchemas, shape))) {
            explicitWholeBody = true;
            wholeBodyValue = coerceValue(args.get("body"), bodySchema);
        }

        // 2. Route flat arguments and dotted envelope keys ("pathParams.x", "queryParams.x", "body.x").
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            String key = entry.getKey();
            if (key == null) throw new IllegalArgumentException("HTTP API 参数名不能为空");
            Object val = entry.getValue();
            if ("pathParams".equals(key) && val instanceof Map<?, ?> && !isDeclaredFlatKey("pathParams", pathSchemas, querySchemas, bodyFieldSchemas, shape)) {
                continue;
            }
            if ("queryParams".equals(key) && val instanceof Map<?, ?> && !isDeclaredFlatKey("queryParams", pathSchemas, querySchemas, bodyFieldSchemas, shape)) {
                continue;
            }
            if ("body".equals(key) && explicitWholeBody) {
                continue;
            }
            if (key.startsWith("pathParams.") && key.length() > "pathParams.".length()
                    && !pathSchemas.containsKey(key) && !querySchemas.containsKey(key) && !bodyFieldSchemas.containsKey(key)) {
                String sub = key.substring("pathParams.".length());
                putOnce(pathParams, sub, coerceValue(val, pathSchemas.get(sub)));
                continue;
            }
            if (key.startsWith("queryParams.") && key.length() > "queryParams.".length()
                    && !pathSchemas.containsKey(key) && !querySchemas.containsKey(key) && !bodyFieldSchemas.containsKey(key)) {
                String sub = key.substring("queryParams.".length());
                putOnce(queryParams, sub, coerceValue(val, querySchemas.get(sub)));
                continue;
            }
            if (shape.hasBody() && key.startsWith("body.") && key.length() > "body.".length()
                    && !pathSchemas.containsKey(key) && !querySchemas.containsKey(key) && !bodyFieldSchemas.containsKey(key)) {
                if (explicitWholeBody) throw new IllegalArgumentException("完整 body 不能与正文参数同时传入");
                String sub = key.substring("body.".length());
                putOnce(bodyObject, sub, coerceValue(val, bodyFieldSchemas.get(sub)));
                continue;
            }

            if (pathSchemas.containsKey(key) && querySchemas.containsKey(key)) {
                throw new IllegalArgumentException("路径和查询参数同名，请分别使用 pathParams 和 queryParams");
            }
            if (pathSchemas.containsKey(key)) {
                putOnce(pathParams, key, coerceValue(val, pathSchemas.get(key)));
            } else if (querySchemas.containsKey(key)) {
                putOnce(queryParams, key, coerceValue(val, querySchemas.get(key)));
            } else if (shape.hasBody() && canRouteToObjectBody(key, bodySchema, bodyFieldSchemas)) {
                if (explicitWholeBody) throw new IllegalArgumentException("完整 body 不能与正文参数同时传入");
                putOnce(bodyObject, key, coerceValue(val, bodyFieldSchemas.get(key)));
            } else if (!shape.hasBody() || explicitWholeBody) {
                // Delegate unknown parameter rejection to HttpApiRequestPolicy.bind with a clear diagnostic.
                putOnce(queryParams, key, val);
            } else {
                putOnce(bodyObject, key, val);
            }
        }

        boolean write = HttpApiRequestPolicy.requiresWriteConfirmation(acceptedContract.path("sideEffect").asText());
        if (injectReadOnlyPagingDefaults && !write) {
            fillReadOnlyPagingDefaults(acceptedContract, queryParams, bodySchema, bodyObject, explicitWholeBody);
        }

        Object effectiveBody = null;
        if (shape.hasBody()) {
            if (explicitWholeBody) {
                effectiveBody = wholeBodyValue;
            } else if (!bodyObject.isEmpty()) {
                effectiveBody = bodyObject;
            } else if (bodyDecl.path("required").asBoolean(false)
                    && "object".equals(bodySchema == null ? "" : bodySchema.path("type").asText())) {
                effectiveBody = Map.of();
            }
        }

        HttpApiRequestPolicy.BoundRequest bound = HttpApiRequestPolicy.bind(
                acceptedContract, pathParams, queryParams, effectiveBody, mapper);
        return new BoundInvocation(bound, Map.copyOf(stripNulls(pathParams)), Map.copyOf(stripNulls(queryParams)), bound.jsonBody());
    }

    /**
     * Injects conservative page-1 / size-10 defaults ONLY when the contract declares a paired pagination
     * parameter set (both page-index and page-size) and the caller omitted them.
     */
    private static void fillReadOnlyPagingDefaults(JsonNode contract,
                                                   Map<String, Object> queryParams,
                                                   JsonNode bodySchema,
                                                   Map<String, Object> bodyObject,
                                                   boolean explicitWholeBody) {
        String queryPage = null;
        String querySize = null;
        for (JsonNode parameter : contract.path("parameters")) {
            String name = parameter.path("name").asText("");
            String type = parameter.path("schema").path("type").asText("");
            if ("PATH".equals(parameter.path("location").asText()) || name.isEmpty()
                    || !("integer".equals(type) || "number".equals(type))) {
                continue;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (queryPage == null && lower.matches("page|pageno|pagenum|pagenumber|pageindex|current|currentpage")) {
                queryPage = name;
            } else if (querySize == null && lower.matches("pagesize|size|limit|rows|perpage|per_page|page_size")) {
                querySize = name;
            }
        }
        if (queryPage != null && querySize != null) {
            if (isAbsent(queryParams.get(queryPage))) {
                queryParams.put(queryPage, 1);
            }
            if (isAbsent(queryParams.get(querySize))) {
                queryParams.put(querySize, 10);
            }
            return;
        }
        if (!explicitWholeBody && bodySchema != null && "object".equals(bodySchema.path("type").asText())
                && bodySchema.path("properties").isObject()) {
            String bodyPage = null;
            String bodySize = null;
            var fields = bodySchema.path("properties").fields();
            while (fields.hasNext()) {
                var field = fields.next();
                String name = field.getKey();
                String type = field.getValue().path("type").asText("");
                if (!("integer".equals(type) || "number".equals(type))) {
                    continue;
                }
                String lower = name.toLowerCase(Locale.ROOT);
                if (bodyPage == null && lower.matches("page|pageno|pagenum|pagenumber|pageindex|current|currentpage")) {
                    bodyPage = name;
                } else if (bodySize == null && lower.matches("pagesize|size|limit|rows|perpage|per_page|page_size")) {
                    bodySize = name;
                }
            }
            if (bodyPage != null && bodySize != null) {
                if (isAbsent(bodyObject.get(bodyPage))) {
                    bodyObject.put(bodyPage, 1);
                }
                if (isAbsent(bodyObject.get(bodySize))) {
                    bodyObject.put(bodySize, 10);
                }
            }
        }
    }

    private static boolean isAbsent(Object value) {
        return value == null || (value instanceof String text && text.isBlank());
    }

    @SuppressWarnings("unchecked")
    private static Object coerceValue(Object value, JsonNode schema) {
        if (value == null || schema == null || !schema.isObject() || schema.isEmpty()) {
            return value;
        }
        String type = schema.path("type").asText("");
        switch (type) {
            case "array" -> {
                JsonNode itemSchema = schema.get("items");
                if (value instanceof List<?> list) {
                    List<Object> coerced = new ArrayList<>(list.size());
                    for (Object item : list) {
                        coerced.add(coerceValue(item, itemSchema));
                    }
                    return coerced;
                }
                // Universal schema-driven single-value-as-array coercion for LLM tool calls.
                if (!(value instanceof Map<?, ?>)) {
                    return List.of(coerceValue(value, itemSchema));
                }
                return value;
            }
            case "integer" -> {
                if (value instanceof String text && INTEGER_TEXT.matcher(text.trim()).matches()) {
                    try {
                        return Long.valueOf(text.trim());
                    } catch (NumberFormatException ignored) {
                        return value;
                    }
                }
                return value;
            }
            case "number" -> {
                if (value instanceof String text && NUMBER_TEXT.matcher(text.trim()).matches()) {
                    try {
                        return new BigDecimal(text.trim());
                    } catch (NumberFormatException ignored) {
                        return value;
                    }
                }
                return value;
            }
            case "boolean" -> {
                if (value instanceof String text) {
                    String trimmed = text.trim();
                    if ("true".equalsIgnoreCase(trimmed)) return Boolean.TRUE;
                    if ("false".equalsIgnoreCase(trimmed)) return Boolean.FALSE;
                }
                return value;
            }
            case "object" -> {
                if (value instanceof Map<?, ?> rawMap && schema.path("properties").isObject()) {
                    Map<String, Object> out = new LinkedHashMap<>();
                    JsonNode props = schema.path("properties");
                    ((Map<Object, Object>) rawMap).forEach((k, v) -> {
                        if (k != null) {
                            String field = String.valueOf(k);
                            out.put(field, coerceValue(v, props.get(field)));
                        }
                    });
                    return out;
                }
                return value;
            }
            default -> {
                return value;
            }
        }
    }

    private static void putOnce(Map<String, Object> target, String key, Object value) {
        if (target.containsKey(key)) throw new IllegalArgumentException("HTTP API 参数重复指定: " + key);
        target.put(key, value);
    }

    private static boolean isDeclaredFlatKey(String key,
                                             Map<String, JsonNode> pathSchemas,
                                             Map<String, JsonNode> querySchemas,
                                             Map<String, JsonNode> bodyFieldSchemas,
                                             ShapeAnalysis shape) {
        if (shape.flatPathAndQuery() && (pathSchemas.containsKey(key) || querySchemas.containsKey(key))) {
            return true;
        }
        return shape.flatBodyFields() && bodyFieldSchemas.containsKey(key);
    }

    private static boolean canRouteToObjectBody(String key, JsonNode bodySchema, Map<String, JsonNode> bodyFieldSchemas) {
        if (bodyFieldSchemas.containsKey(key)) {
            return true;
        }
        if (bodySchema == null || !bodySchema.isObject()) {
            return false;
        }
        if (bodySchema.isEmpty()) {
            return true;
        }
        if (!"object".equals(bodySchema.path("type").asText())) {
            return false;
        }
        JsonNode additional = bodySchema.get("additionalProperties");
        return additional != null && (!additional.isBoolean() || additional.booleanValue());
    }

    private static ShapeAnalysis analyze(JsonNode contract) {
        List<JsonNode> pathParams = new ArrayList<>();
        List<JsonNode> queryParams = new ArrayList<>();
        Set<String> pathNames = new LinkedHashSet<>();
        Set<String> queryNames = new LinkedHashSet<>();
        for (JsonNode param : contract.path("parameters")) {
            String location = param.path("location").asText("");
            String name = param.path("name").asText("");
            if ("PATH".equals(location)) {
                pathParams.add(param);
                pathNames.add(name);
            } else if ("QUERY".equals(location)) {
                queryParams.add(param);
                queryNames.add(name);
            }
        }
        boolean flatPathAndQuery = Collections.disjoint(pathNames, queryNames)
                && Collections.disjoint(pathNames, RESERVED_ENVELOPE_KEYS)
                && Collections.disjoint(queryNames, RESERVED_ENVELOPE_KEYS);

        JsonNode bodyDecl = contract.get("requestBody");
        boolean hasBody = bodyDecl != null && !bodyDecl.isNull();
        boolean flatBodyFields = false;
        if (hasBody && flatPathAndQuery && "application/json".equals(HttpApiRequestPolicy.bodyContentType(contract))) {
            JsonNode schema = bodyDecl.path("schema");
            JsonNode props = schema.path("properties");
            JsonNode additional = schema.get("additionalProperties");
            boolean allowAdditional = additional != null && (!additional.isBoolean() || additional.booleanValue());
            if ("object".equals(schema.path("type").asText()) && props.isObject() && !props.isEmpty() && !allowAdditional) {
                Set<String> bodyNames = new LinkedHashSet<>();
                props.fieldNames().forEachRemaining(bodyNames::add);
                flatBodyFields = Collections.disjoint(bodyNames, pathNames)
                        && Collections.disjoint(bodyNames, queryNames)
                        && Collections.disjoint(bodyNames, RESERVED_ENVELOPE_KEYS);
            }
        }
        return new ShapeAnalysis(List.copyOf(pathParams), List.copyOf(queryParams), flatPathAndQuery, hasBody, flatBodyFields);
    }

    private static ObjectNode parameterSchema(JsonNode param, String hint, String fallbackDescription, ObjectMapper mapper) {
        JsonNode rawSchema = param.get("schema");
        ObjectNode node = rawSchema != null && rawSchema.isObject()
                ? ((ObjectNode) rawSchema).deepCopy()
                : mapper.createObjectNode().put("type", "string");
        if (!node.has("description")) {
            if (hint != null && !hint.isBlank()) {
                node.put("description", hint.trim());
            } else if (fallbackDescription != null) {
                node.put("description", fallbackDescription);
            }
        }
        return node;
    }

    private static JsonNode enrichFieldSchema(JsonNode fieldSchema, String hint, ObjectMapper mapper) {
        if (fieldSchema == null || !fieldSchema.isObject()) {
            return mapper.createObjectNode().put("type", "string");
        }
        ObjectNode copy = ((ObjectNode) fieldSchema).deepCopy();
        if (!copy.has("description") && hint != null && !hint.isBlank()) {
            copy.put("description", hint.trim());
        }
        return copy;
    }

    private static ObjectNode defaultUnconstrainedBodySchema(JsonNode contract, ObjectMapper mapper) {
        ObjectNode node = mapper.createObjectNode();
        if ("text/plain".equals(HttpApiRequestPolicy.bodyContentType(contract))) {
            node.put("type", "string");
        } else {
            node.put("type", "object");
            node.put("additionalProperties", true);
        }
        return node;
    }

    private static Map<String, Object> stripNulls(Map<String, Object> source) {
        Map<String, Object> out = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            if (k != null && v != null) {
                out.put(k, v);
            }
        });
        return out;
    }

    private static String cleanToken(String raw) {
        if (raw == null) return "";
        return raw.trim()
                .replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
    }

    private static String shortHashSuffix(String qualifiedName) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            return "";
        }
        int colon = qualifiedName.lastIndexOf(':');
        String tail = colon >= 0 ? qualifiedName.substring(colon + 1).trim() : qualifiedName.trim();
        if (tail.matches("[0-9a-fA-F]{8,64}")) {
            return tail.substring(0, 8).toLowerCase(Locale.ROOT);
        }
        return "";
    }

    private record ShapeAnalysis(List<JsonNode> pathParameters,
                                 List<JsonNode> queryParameters,
                                 boolean flatPathAndQuery,
                                 boolean hasBody,
                                 boolean flatBodyFields) {
    }

    public record BoundInvocation(HttpApiRequestPolicy.BoundRequest request,
                                  Map<String, Object> pathParams,
                                  Map<String, Object> queryParams,
                                  Object jsonBody) {
    }
}
