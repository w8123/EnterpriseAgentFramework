package com.enterprise.ai.capability.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Only the documented business vocabulary may be stored. Errors never echo submitted values. */
final class SemanticInput {
    static final int QUALIFIED_NAME_LIMIT = 320;
    private static final Set<String> RESERVED = Set.of("constructor", "prototype", "choiceRef", "toString",
            "valueOf", "hasOwnProperty");
    private static final Pattern FIELD = Pattern.compile("[a-zA-Z][a-zA-Z0-9_-]{0,63}");
    private static final Pattern SECRET_NAME = Pattern.compile(
            "(?i)(?:password|passwd|pwd|secret|(?:app|client)[_-]?secret|(?:api|access|private)[_-]?key|"
                    + "authorization|x-reachai-[a-z0-9-]*key|cookie|(?:access[_-]?|refresh[_-]?)?token|密钥|密码|令牌)");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(?:\\bBearer\\s+\\S+|\\bsk-[\\w-]{10,}|-----BEGIN [\\w ]*PRIVATE KEY|"
                    + "(?:rpi|rai)_[0-9a-f]{24,}|(?:ghp_|github_pat_|AKIA)[\\w-]{12,}|\\beyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+|"
                    + "://[^\\s/:]+:[^\\s/]+@|" + SECRET_NAME.pattern() + "[\"']?\\s*[:=：]\\s*\\S+)");

    private SemanticInput() {}

    static void require(boolean ok, String field) {
        if (!ok) throw new IllegalArgumentException("业务语义字段无效或超出限制：" + field);
    }

    static String safe(String value, int max) {
        require(value != null && !value.isBlank() && value.length() <= max
                && value.codePoints().noneMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t' && c != '\r'), "文本");
        if (SECRET.matcher(value).find()) throw new IllegalArgumentException("业务语义中不能包含密钥或凭据");
        return value;
    }

    static String required(JsonNode item, String key, int max) {
        require(item.path(key).isTextual(), key);
        return safe(item.get(key).textValue(), max);
    }

    static String id(JsonNode row, String key, int max) {
        String value = required(row, key, max);
        require(value.matches("[\\p{L}\\p{N}_:.@-]+") && !value.equals(".") && !value.equals(".."), key);
        return value;
    }

    static void optional(JsonNode row, int limit, String... keys) {
        for (String key : keys) {
            if (row.hasNonNull(key)) required(row, key, limit);
        }
    }

    static ObjectNode fields(JsonNode row, String... allowed) {
        require(row != null && row.isObject(), "对象");
        var names = Set.of(allowed);
        row.fieldNames().forEachRemaining(key -> require(names.contains(key), "未知字段"));
        return (ObjectNode) row;
    }

    static List<JsonNode> list(JsonNode row, String field, int max) {
        if (!row.has(field)) return List.of();
        var items = row.path(field);
        require(items.isArray() && items.size() <= max, field);
        return java.util.stream.StreamSupport.stream(items.spliterator(), false).toList();
    }

    static List<String> strings(JsonNode row, String field, int count, int length) {
        return list(row, field, count).stream().map(item -> safe(item.textValue(), length)).toList();
    }

    static LinkedHashMap<String, ObjectNode> index(Iterable<JsonNode> items, String key, int length) {
        var result = new LinkedHashMap<String, ObjectNode>();
        for (var row : items) {
            require(row.isObject(), key);
            String value = id(row, key, length);
            require(result.put(value, (ObjectNode) row) == null, "重复的 " + key);
        }
        return result;
    }

    static void domain(ObjectNode value) {
        fields(value, "key", "name", "status", "summary", "pageRoutes", "pageKeys");
        required(value, "name", 120);
        require(Set.of("CONNECTED", "UNCONNECTED").contains(required(value, "status", 16)), "status");
        optional(value, 600, "summary");
        strings(value, "pageRoutes", 64, 300);
        var pages = strings(value, "pageKeys", 64, 300);
        require(new HashSet<>(pages).size() == pages.size(), "pageKeys");
    }

    static void glossary(ObjectNode value, boolean console) {
        fields(value, "key", "term", "aliases", "category", "codeMapping", "definition", "humanLocked",
                "unit", "measureKind", "changeMode", "polarity", "objectKeys", "targetTermKey", "evidence");
        required(value, "term", 120);
        strings(value, "aliases", 32, 120);
        require(Set.of("DIMENSION", "METRIC", "STATUS", "RULE").contains(required(value, "category", 16)), "category");
        optional(value, 1200, "definition");
        if ("METRIC".equals(value.path("category").asText())) {
            if (value.has("unit")) required(value, "unit", 160);
            choice(value, "measureKind", "FLOW", "STOCK", "RATIO");
            choice(value, "changeMode", "PERCENTAGE_POINT", "RELATIVE_PERCENT", "ABSOLUTE");
            choice(value, "polarity", "HIGHER_BETTER", "LOWER_BETTER", "NEUTRAL");
            if ("PERCENTAGE_POINT".equals(value.path("changeMode").asText()) && value.has("measureKind"))
                require("RATIO".equals(value.path("measureKind").asText()), "百分点变化仅适用于比率");
            var objects = strings(value, "objectKeys", 64, 96);
            require(new HashSet<>(objects).size() == objects.size(), "objectKeys");
            if (value.has("targetTermKey")) {
                id(value, "targetTermKey", 96);
                require(value.has("evidence"), "目标值关联依据");
            }
        } else {
            for (String field : List.of("unit", "measureKind", "changeMode", "polarity", "objectKeys", "targetTermKey"))
                require(!value.has(field), "仅 METRIC 词条可声明指标属性");
        }
        optionalEvidence(value);
        if (value.hasNonNull("codeMapping")) {
            if (value.get("codeMapping").isTextual()) required(value, "codeMapping", 512);
            else codes(value.get("codeMapping"));
        }
        lock(value, console);
    }

    static void businessObject(ObjectNode value, boolean console) {
        fields(value, "key", "name", "aliases", "domainKey", "summary", "identifiers", "humanLocked", "perspectives");
        id(value, "key", 96);
        required(value, "name", 120);
        var aliases = strings(value, "aliases", 16, 120);
        require(new HashSet<>(aliases).size() == aliases.size(), "objects.aliases");
        if (value.has("domainKey")) id(value, "domainKey", 96);
        optional(value, 600, "summary");
        var identifiers = index(list(value, "identifiers", 16), "key", 96);
        require(!identifiers.isEmpty(), "objects.identifiers");
        for (var item : identifiers.values()) {
            fields(item, "key", "name", "description", "lookupOnly");
            required(item, "name", 120);
            optional(item, 400, "description");
            require(!item.has("lookupOnly") || item.get("lookupOnly").isBoolean(), "lookupOnly");
        }
        for (var item : index(list(value, "perspectives", 32), "key", 96).values()) {
            fields(item, "key", "name", "aliases", "metricKeys", "evidence");
            required(item, "name", 120);
            var labels = strings(item, "aliases", 16, 120);
            require(new HashSet<>(labels).size() == labels.size(), "perspectives.aliases");
            var metrics = strings(item, "metricKeys", 64, 96);
            require(!metrics.isEmpty() && new HashSet<>(metrics).size() == metrics.size(), "perspectives.metricKeys");
            optionalEvidence(item);
        }
        lock(value, console);
    }

    static void optionalEvidence(JsonNode row) {
        if (!row.has("evidence")) return;
        require(!list(row, "evidence", 8).isEmpty(), "evidence");
        evidence(row);
    }

    private static void choice(JsonNode value, String name, String... allowed) {
        if (value.has(name)) require(Set.of(allowed).contains(required(value, name, 32)), name);
    }

    static boolean hasMetrics(JsonNode row) {
        for (var field : row.path("fieldSemantics")) if (field.has("termKey")) return true;
        return false;
    }

    static boolean lock(ObjectNode value, boolean console) {
        require(!value.has("humanLocked") || value.get("humanLocked").isBoolean(), "humanLocked");
        boolean locked = console && value.path("humanLocked").asBoolean(true);
        value.put("humanLocked", locked);
        return locked;
    }

    static void dispute(ObjectNode value) {
        for (String key : List.of("selectedOption", "resolutionNote", "resolvedBy", "resolvedAtMs")) {
            require(!value.hasNonNull(key), key);
            value.remove(key);
        }
        fields(value, "id", "module", "title", "question", "options", "recommendedOption", "status", "evidence",
                "qualifiedNames");
        if (value.has("qualifiedNames")) {
            var names = strings(value, "qualifiedNames", 150, QUALIFIED_NAME_LIMIT);
            require(!names.isEmpty() && new HashSet<>(names).size() == names.size(), "qualifiedNames");
        }
        required(value, "title", 240);
        required(value, "question", 1200);
        optional(value, 120, "module");
        require(!value.has("status") || "OPEN".equals(value.path("status").textValue()), "status");
        value.put("status", "OPEN");
        var choices = new HashSet<String>();
        for (var item : list(value, "options", 16)) {
            fields(item, "key", "label", "effect");
            require(choices.add(id(item, "key", 96)), "options.key");
            required(item, "label", 240);
            optional(item, 800, "effect");
        }
        require(choices.size() >= 2, "options");
        if (value.hasNonNull("recommendedOption"))
            require(choices.contains(required(value, "recommendedOption", 96)), "recommendedOption");
        evidence(value);
    }

    static void card(ObjectNode value) {
        fields(value, "summary", "termKeys", "coveredMetrics", "argHints", "fieldSemantics", "caveats", "pageLocations",
                "evidence", "usages", "accepts", "provides", "ioContractHash");
        require(!value.isEmpty(), "card");
        if (value.has("ioContractHash"))
            require(required(value, "ioContractHash", 64).matches("[0-9a-f]{64}"), "ioContractHash");
        bindings(value);
        optional(value, 1000, "summary");
        strings(value, "coveredMetrics", 200, 120);
        var terms = strings(value, "termKeys", 200, 96);
        require(new HashSet<>(terms).size() == terms.size(), "termKeys");
        strings(value, "caveats", 40, 1200);
        for (var hint : list(value, "argHints", 100)) {
            fields(hint, "name", "description", "required", "fixedValue", "codeMap", "termKey");
            var name = required(hint, "name", 160);
            if (hint.has("termKey")) {
                require(!SECRET_NAME.matcher(name).find(), "termKey");
                id(hint, "termKey", 96);
            }
            optional(hint, 600, "description");
            require(!hint.has("required") || hint.get("required").isBoolean(), "required");
            if (hint.hasNonNull("fixedValue")) {
                require(!SECRET_NAME.matcher(name).find() && hint.get("fixedValue").isValueNode(), "fixedValue");
                safe(hint.get("fixedValue").asText(), 256);
            }
            if (hint.hasNonNull("codeMap")) {
                require(!SECRET_NAME.matcher(name).find(), "codeMap");
                codes(hint.get("codeMap"));
            }
        }
        var metricPaths = new HashSet<String>();
        for (var field : list(value, "fieldSemantics", 200)) {
            fields(field, "path", "label", "unit", "note", "object", "granularity",
                    "termKey", "timeGrain", "timeScope", "timePath", "timeArg", "labelPath", "scopePath", "reasonPath", "evidence");
            if (field.has("object")) id(field, "object", 96);
            optional(field, 120, "granularity");
            required(field, "path", 300);
            optional(field, 160, "label", "unit");
            optional(field, 800, "note");
            optionalEvidence(field);
            if (field.has("termKey")) {
                id(field, "termKey", 96);
                path(field, "path", true);
                String metricPath = field.path("path").asText();
                require(!metricPath.endsWith("[]") && metricPaths.add(metricPath), "同一指标字段路径只能绑定一次");
                require(field.has("evidence") || !list(value, "evidence", 40).isEmpty(), "指标字段依据");
                choice(field, "timeGrain", "DAY", "MONTH", "QUARTER", "YEAR");
                choice(field, "timeScope", "PERIOD", "CUMULATIVE", "END", "ROLLING");
                if (field.has("timeArg")) argumentName(required(field, "timeArg", 160));
                for (String key : List.of("timePath", "labelPath", "scopePath", "reasonPath"))
                    if (field.has(key)) path(field, key, false);
            } else {
                for (String key : List.of("timeGrain", "timeScope", "timePath", "timeArg", "labelPath", "scopePath", "reasonPath"))
                    require(!field.has(key), "指标字段缺少 termKey");
            }
        }
        for (var page : list(value, "pageLocations", 40)) {
            fields(page, "pageKey", "routePath", "breadcrumb", "cardTitle", "operationGuide");
            optional(page, 300, "pageKey", "routePath", "cardTitle");
            optional(page, 1000, "operationGuide");
            if (page.path("breadcrumb").isArray()) strings(page, "breadcrumb", 20, 120);
            else optional(page, 500, "breadcrumb");
            require(page.hasNonNull("pageKey") || page.hasNonNull("routePath") || page.hasNonNull("breadcrumb"), "pageLocations");
        }
        for (var usage : index(list(value, "usages", 64), "key", 96).values()) usage(usage);
        evidence(value);
        require(value.toString().length() <= 48_000, "card");
    }

    private static void usage(ObjectNode row) {
        fields(row, "key", "title", "description", "aliases", "fixedArgs", "requiredArgs", "evidence",
                "contractHash", "accepts", "provides");
        bindings(row);
        required(row, "title", 160);
        optional(row, 600, "description");
        if (row.has("contractHash"))
            require(required(row, "contractHash", 64).matches("[0-9a-f]{64}"), "usages.contractHash");
        var aliases = strings(row, "aliases", 16, 120);
        require(new HashSet<>(aliases).size() == aliases.size(), "usages.aliases");
        var names = new HashSet<String>();
        for (String name : strings(row, "requiredArgs", 32, 160))
            require(names.add(argumentName(name)), "usages.requiredArgs");
        if (row.has("fixedArgs")) {
            var args = row.get("fixedArgs");
            require(args.isObject() && args.size() <= 32, "usages.fixedArgs");
            args.fields().forEachRemaining(entry -> {
                require(names.add(argumentName(entry.getKey())), "固定值和待补参数不能重复");
                var value = entry.getValue();
                require(value.isTextual() || value.isBoolean() || value.isNumber() && Double.isFinite(value.asDouble()),
                        "usages.fixedArgs");
                safe(value.asText(), 256);
            });
        }
        require(!list(row, "evidence", 8).isEmpty(), "usages.evidence");
        evidence(row);
    }

    private static void bindings(ObjectNode row) {
        var parameters = new HashSet<String>();
        for (var input : list(row, "accepts", 32)) {
            fields(input, "parameter", "object", "identifier", "multiple", "relation", "condition", "evidence");
            String parameter = argumentName(required(input, "parameter", 160));
            require(parameters.add(parameter) && !row.path("fixedArgs").has(parameter), "accepts.parameter");
            require(!input.has("multiple") || input.get("multiple").isBoolean(), "multiple");
            if (input.has("relation"))
                require(Set.of("IDENTIFIER", "SCOPED_LINK").contains(required(input, "relation", 16)), "relation");
            optional(input, 400, "condition");
            bindingEvidence(row, input);
        }
        var outputs = new HashSet<List<JsonNode>>();
        for (var output : list(row, "provides", 32)) {
            fields(output, "path", "object", "identifier", "labelPath", "whenField", "whenValue", "evidence");
            bindingEvidence(row, output);
            path(output, "path", true);
            if (output.has("labelPath")) path(output, "labelPath", false);
            require(output.has("whenField") == output.has("whenValue"), "whenField / whenValue");
            if (output.has("whenField")) {
                path(output, "whenField", false);
                var value = output.get("whenValue");
                if (value.isTextual()) safe(value.textValue(), 120);
                else require(value.isBoolean() || value.isNumber() && Double.isFinite(value.asDouble()), "whenValue");
            }
            require(outputs.add(List.of(output.get("path"), output.get("object"), output.get("identifier"),
                    output.path("whenField"), output.path("whenValue"))), "重复的 provides");
        }
    }

    private static void bindingEvidence(ObjectNode owner, JsonNode binding) {
        id(binding, "object", 96);
        id(binding, "identifier", 96);
        if (binding.has("evidence")) {
            require(!list(binding, "evidence", 8).isEmpty(), "绑定依据");
            evidence(binding);
        } else require(!list(owner, "evidence", 40).isEmpty(), "绑定依据");
    }

    static void path(JsonNode row, String key, boolean arrays) {
        String[] parts = required(row, key, arrays ? 200 : 120).split("\\.", -1);
        require(parts.length <= (arrays ? 6 : 3), key);
        for (String part : parts) {
            if (arrays && part.endsWith("[]")) part = part.substring(0, part.length() - 2);
            require(FIELD.matcher(part).matches() && !RESERVED.contains(part) && !SECRET_NAME.matcher(part).find()
                    && !part.toLowerCase(java.util.Locale.ROOT).contains("credential"), key);
        }
    }

    static String argumentName(String name) {
        // Runtime's ReadPaths.checkKey must accept each component before it can bind a usage.
        require(safe(name, 160).matches("[a-zA-Z][a-zA-Z0-9_]{0,49}(?:\\.[a-zA-Z][a-zA-Z0-9_]{0,49}){0,3}")
                && !SECRET_NAME.matcher(name).find() && !name.toLowerCase(java.util.Locale.ROOT).contains("credential"),
                "usages 参数名");
        for (String part : name.split("\\."))
            require(!RESERVED.contains(part), "usages 参数名");
        return name;
    }

    private static void evidence(JsonNode row) {
        for (var item : list(row, "evidence", 40)) {
            if (item.isTextual()) safe(item.textValue(), 600);
            else {
                fields(item, "repo", "path", "symbol", "lines");
                required(item, "path", 512);
                optional(item, 300, "repo", "symbol");
                if (item.path("lines").isArray()) {
                    for (var line : list(item, "lines", 40)) require(line.isIntegralNumber() && line.asLong() > 0, "lines");
                } else if (!item.path("lines").isIntegralNumber()) optional(item, 120, "lines");
            }
        }
    }

    private static void codes(JsonNode map) {
        require(map.isObject() && map.size() <= 200, "编码映射");
        map.fields().forEachRemaining(pair -> {
            require(!SECRET_NAME.matcher(safe(pair.getKey(), 120)).find(), "编码映射");
            safe(pair.getValue().textValue(), 300);
        });
    }
}
