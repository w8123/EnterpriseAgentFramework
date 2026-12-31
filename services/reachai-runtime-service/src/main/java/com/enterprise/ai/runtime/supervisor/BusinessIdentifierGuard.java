package com.enterprise.ai.runtime.supervisor;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A turn-local consistency check, not an authorization decision or an ID resolver. */
final class BusinessIdentifierGuard {
    static final String CODE = "IDENTIFIER_RECONFIRM";
    private static final String MARKER = "(?:编号|编码|标识(?:符)?|(?:IDs?|Codes?|Nos?\\.?|Numbers?)(?![a-zA-Z_]))";
    private static final Pattern LABEL = Pattern.compile("^([\\p{IsHan}]{2,24}?)\\s*(?:的)?\\s*" + MARKER,
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MENTION = Pattern.compile(MARKER, Pattern.CASE_INSENSITIVE);
    private static final Pattern KEY = Pattern.compile(
            "^([a-zA-Z][a-zA-Z0-9_-]{0,96}?)(?:Ids?|IDs?|Codes?|CODE|Nos?|NO|Numbers?|[_-](?:ids?|codes?|nos?|numbers?))$");
    private static final String TOKEN = "[a-zA-Z0-9_]+(?:[./:-][a-zA-Z0-9_]+)*";
    private static final Pattern NAMED = Pattern.compile(MARKER
            + "\\s*+(?:是|为|等于)?\\s*+[:=]?\\s*+#?\\s*+[\"'“‘]?" + TOKEN, Pattern.CASE_INSENSITIVE);
    private static final Pattern NEXT = Pattern.compile(
            "\\s*(?:、|,|和|与|及|以及|或|and\\b)\\s*[\"'“‘]?(" + TOKEN + ")(?![a-zA-Z0-9_年月日时分秒个次])",
            Pattern.CASE_INSENSITIVE);
    private record Key(String scope, String field) {}
    private final Map<Key, Set<String>> subjects = new HashMap<>();

    /** Only schema labels are shared, never values. Generic keys like "id" have no cross-tool meaning. */
    void remember(String scope, Map<String,Object> schema) {
        remember(scope, schema, 0);
    }

    private void remember(String scope, Map<?,?> schema, int depth) {
        if (scope == null || depth > 12) return;
        if (schema.get("items") instanceof Map<?,?> items) remember(scope, items, depth + 1);
        if (!(schema.get("properties") instanceof Map<?,?> fields)) return;
        fields.forEach((name, value) -> {
            if (!(name instanceof String field) || !(value instanceof Map<?,?> spec)) return;
            if (KEY.matcher(field).matches()) {
                var names = labels(field, spec);
                if (!names.isEmpty()) subjects.computeIfAbsent(new Key(scope, field), ignored -> new HashSet<>()).addAll(names);
            }
            remember(scope, spec, depth + 1);
        });
    }

    private static Set<String> labels(String field, Map<?,?> spec) {
        var names = new HashSet<String>();
        for (var label : List.of("description", "title")) {
            if (!(spec.get(label) instanceof String description)) continue;
            String first = description.strip();
            var match = LABEL.matcher(first);
            if (match.find()) names.add(match.group(1));
            else if (KEY.matcher(field).matches() && first.matches("[\\p{IsHan}]{2,16}")) names.add(first);
        }
        return names;
    }

    boolean conflicts(String question, String scope, Map<String,Object> schema, Map<String,Object> args) {
        if (question == null || question.isBlank() || args.isEmpty()) return false;
        String text = Normalizer.normalize(question, Normalizer.Form.NFKC);
        if (!MENTION.matcher(text).find()) return false;
        return check(text, scope, schema, args, 0);
    }

    private boolean check(String text, String scope, Map<?,?> schema, Object argument, int depth) {
        if (depth > 12) return false;
        if (argument instanceof List<?> elements && schema.get("items") instanceof Map<?,?> item) {
            for (var element : elements) if (check(text, scope, item, element, depth + 1)) return true;
        }
        if (!(argument instanceof Map<?,?> values) || !(schema.get("properties") instanceof Map<?,?> properties))
            return false;
        for (var entry : values.entrySet()) {
            if (!(entry.getKey() instanceof String field) || !(properties.get(field) instanceof Map<?,?> spec)) continue;
            Object value = entry.getValue();
            if (value instanceof Map || value instanceof List && spec.get("items") instanceof Map<?,?> child
                    && child.containsKey("properties")) {
                if (check(text, scope, spec, value, depth + 1)) return true;
                continue;
            }
            if (value == null || Boolean.TRUE.equals(spec.get("writeOnly")) || Boolean.TRUE.equals(spec.get("x-sensitive")))
                continue;
            var scalar = spec.get("items") instanceof Map<?,?> item ? item : spec;
            boolean numeric = "integer".equals(scalar.get("type"));
            var expected = explicit(text, scope, field, spec, numeric);
            if (expected.isEmpty()) continue;
            for (var part : value instanceof List<?> list ? list : List.of(value)) {
                if (!(part instanceof String || part instanceof Number)) continue;
                for (String token : part.toString().split("[,，、]")) {
                    String id = normalize(token.strip(), numeric);
                    if (!expected.contains(id)) return true;
                }
            }
        }
        return false;
    }

    private static String normalize(String token, boolean numeric) {
        return numeric && token.matches("0+[0-9]+") ? token.replaceFirst("^0+(?!$)", "") : token;
    }

    static boolean named(String question) { return NAMED.matcher(question).find(); }

    static boolean qualified(String field) { return KEY.matcher(field).matches(); }

    // Limit a row's association to a qualified identifier and the user's explicit subject.
    // An unqualified "id" in a different result is never a cross-operation join key.
    record Reference(String field, String value) {}
    Set<Reference> references(String text, String scope, Map<?,?> schema, Map<?,?> row) {
        var matched = new HashSet<Reference>();
        var properties = schema.get("properties") instanceof Map<?,?> fields ? fields : Map.of();
        for (var entry : row.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !qualified(key)
                    || !(entry.getValue() instanceof String || entry.getValue() instanceof Number)) continue;
            var spec = properties.get(key) instanceof Map<?,?> field ? field : Map.of();
            if (Boolean.TRUE.equals(spec.get("writeOnly")) || Boolean.TRUE.equals(spec.get("x-sensitive"))) continue;
            boolean numeric = "integer".equals(spec.get("type")) || entry.getValue() instanceof Number;
            var value = normalize(entry.getValue().toString().strip(), numeric);
            if (explicit(text, scope, key, spec, numeric).contains(value)) matched.add(new Reference(key, value));
        }
        return matched;
    }

    private Set<String> explicit(String text, String scope, String field, Map<?,?> spec, boolean numeric) {
        var labels = new HashSet<String>();
        var key = KEY.matcher(field);
        if (key.matches()) {
            labels.add("(?<![a-zA-Z0-9_])" + Pattern.quote(key.group(1)) + "[ _-]*+" + MARKER);
        } else if (field.matches("(?i)id|ids|code|no|number")) {
            labels.add("(?<![a-zA-Z0-9_\\p{IsHan}])" + Pattern.quote(field) + "(?=\\s*[:=])");
        }
        var named = labels(field, spec);
        if (named.isEmpty() && KEY.matcher(field).matches()) {
            var shared = subjects.getOrDefault(new Key(scope, field), Set.of());
            if (shared.size() == 1) named = shared;
        }
        for (var subject : named) labels.add(Pattern.quote(subject) + "\\s*+的?\\s*+" + MARKER);
        if (labels.isEmpty()) return Set.of();
        var expected = new HashSet<String>();
        var match = Pattern.compile("(?:" + String.join("|", labels) + ")\\s*+(?:是|为|等于)?\\s*+[:=]?\\s*+#?\\s*+[\"'“‘]?("
                + TOKEN + ")", Pattern.CASE_INSENSITIVE).matcher(text);
        while (match.find()) {
            expected.add(normalize(match.group(1), numeric));
            var next = NEXT.matcher(text).region(match.end(), text.length());
            while (next.lookingAt()) {
                expected.add(normalize(next.group(1), numeric));
                next.region(next.end(), text.length());
            }
        }
        return expected;
    }
}
