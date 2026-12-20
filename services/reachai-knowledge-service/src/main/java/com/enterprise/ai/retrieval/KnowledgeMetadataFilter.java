package com.enterprise.ai.retrieval;

import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Deterministic metadata filter applied to knowledge retrieval candidates before topK truncation.
 */
public record KnowledgeMetadataFilter(String field, String operator, String value) {

    public static final int MAX_FILTERS = 20;

    public static boolean matchesAll(List<KnowledgeMetadataFilter> filters,
                                     String logic,
                                     Map<String, String> attributes) {
        if (filters == null || filters.isEmpty()) {
            return true;
        }
        boolean orLogic = "OR".equalsIgnoreCase(logic == null ? "" : logic.trim());
        int evaluated = 0;
        for (KnowledgeMetadataFilter filter : filters) {
            if (filter == null || !StringUtils.hasText(filter.field())) {
                continue;
            }
            evaluated++;
            boolean matched = filter.matches(attributes);
            if (orLogic && matched) {
                return true;
            }
            if (!orLogic && !matched) {
                return false;
            }
        }
        return evaluated == 0 || !orLogic;
    }

    public boolean matches(Map<String, String> attributes) {
        if (!StringUtils.hasText(field)) {
            return true;
        }
        String normalizedField = field.trim();
        String actualRaw = attributes == null ? null : attributes.get(normalizedField);
        String actual = actualRaw == null ? "" : actualRaw.trim();
        String expected = value == null ? "" : value.trim();
        String op = StringUtils.hasText(operator) ? operator.trim().toLowerCase(Locale.ROOT) : "equals";
        boolean ignoreCase = "fileType".equalsIgnoreCase(normalizedField)
                || "elementType".equalsIgnoreCase(normalizedField);
        String a = ignoreCase ? actual.toLowerCase(Locale.ROOT) : actual;
        String e = ignoreCase ? expected.toLowerCase(Locale.ROOT) : expected;
        return switch (op) {
            case "equals", "eq", "=" -> a.equals(e);
            case "not_equals", "ne", "!=" -> !a.equals(e);
            case "contains" -> !e.isEmpty() && actual.toLowerCase(Locale.ROOT).contains(expected.toLowerCase(Locale.ROOT));
            case "not_contains" -> e.isEmpty() || !actual.toLowerCase(Locale.ROOT).contains(expected.toLowerCase(Locale.ROOT));
            case "starts_with" -> !e.isEmpty() && actual.toLowerCase(Locale.ROOT).startsWith(expected.toLowerCase(Locale.ROOT));
            case "in" -> {
                if (e.isEmpty()) yield false;
                for (String token : expected.split("[,，\\n]+")) {
                    String candidate = token.trim();
                    if (candidate.isEmpty()) continue;
                    String c = ignoreCase ? candidate.toLowerCase(Locale.ROOT) : candidate;
                    if (a.equals(c)) yield true;
                }
                yield false;
            }
            default -> a.equals(e);
        };
    }
}
