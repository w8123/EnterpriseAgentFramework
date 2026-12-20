package com.enterprise.ai.common.page;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Additional constraints for reviewed reads only. Do not broaden draft or write contracts. */
public final class ReviewedPageReadInput {
    private ReviewedPageReadInput() {}
    // Recognize the portable bounded decimal grammar without compiling an untrusted regex.
    private static final Pattern DIGITS = Pattern.compile("\\^\\[0-9]\\{([1-9][0-9]?),([1-9][0-9]?)}\\$");
    private static final Set<String> EXTRA = Set.of("minimum","maximum","pattern","enum","x-enumLabels");

    public static boolean validSchema(JsonNode schema) {
        if (schema == null || !schema.isObject() || !schema.path("properties").isObject()) return false;
        JsonNode base = schema.deepCopy();
        for (JsonNode raw : base.path("properties")) {
            if (!(raw instanceof ObjectNode f) || !validConstraints(f)) return false;
            f.remove(EXTRA);
        }
        return TrustedPageDraftInputContract.validSchema(base);
    }

    private static boolean validConstraints(JsonNode f) {
        String type = f.path("type").asText();
        if (f.has("pattern")) {
            var matcher = DIGITS.matcher(f.path("pattern").asText(""));
            if (!"string".equals(type) || !matcher.matches()
                    || Integer.parseInt(matcher.group(1)) > Integer.parseInt(matcher.group(2))) return false;
        }
        if (f.has("minimum") || f.has("maximum")) {
            if (!"number".equals(type) && !"integer".equals(type)) return false;
            for (String key : Set.of("minimum","maximum")) {
                if (f.has(key) && (!f.get(key).isNumber() || !Double.isFinite(f.get(key).doubleValue())
                        || "integer".equals(type) && !f.get(key).isIntegralNumber())) return false;
            }
            if (f.has("minimum") && f.has("maximum")
                    && f.get("minimum").decimalValue().compareTo(f.get("maximum").decimalValue()) > 0) return false;
        }
        JsonNode values = f.get("enum"), labels = f.get("x-enumLabels");
        if (values == null) return labels == null;
        if (!values.isArray() || values.isEmpty() || values.size() > 100
                || labels != null && (!labels.isArray() || labels.size() != values.size())) return false;
        Set<String> keys = new HashSet<>(), names = new HashSet<>();
        for (int i = 0; i < values.size(); i++) {
            var v = values.get(i);
            boolean valid = switch (type) {
                case "integer" -> v.isIntegralNumber() && v.canConvertToLong();
                case "number" -> v.isNumber() && Double.isFinite(v.doubleValue());
                case "boolean" -> v.isBoolean();
                case "string" -> v.isTextual() && TrustedPageDraftInputContract.literal(v.textValue())
                        && v.textValue().codePointCount(0,v.textValue().length()) >= f.path("minLength").asInt(0)
                        && v.textValue().codePointCount(0,v.textValue().length()) <= f.path("maxLength").asInt(4096);
                default -> false;
            };
            if (!valid || !keys.add(v.isNumber() ? v.decimalValue().stripTrailingZeros().toString() : v.asText())
                    || !within(f,v.asText())) return false;
            if (labels != null) {
                String label = labels.get(i).textValue();
                if (!TrustedPageDraftInputContract.literal(label) || label.length() > 48
                        || label.codePoints().anyMatch(Character::isISOControl) || !names.add(label)) return false;
            }
        }
        return true;
    }

    private static boolean within(JsonNode field, String literal) {
        if (field.has("pattern")) {
            var matcher = DIGITS.matcher(field.path("pattern").asText(""));
            if (!matcher.matches() || literal.length() < Integer.parseInt(matcher.group(1))
                    || literal.length() > Integer.parseInt(matcher.group(2))
                    || !literal.chars().allMatch(c -> c >= '0' && c <= '9')) return false;
        }
        if (field.has("minimum") || field.has("maximum")) {
            BigDecimal n = new BigDecimal(literal);
            if (field.has("minimum") && n.compareTo(field.get("minimum").decimalValue()) < 0
                    || field.has("maximum") && n.compareTo(field.get("maximum").decimalValue()) > 0) return false;
        }
        return true;
    }

    /** Invoked after type and length validation against the pinned input schema. */
    public static boolean permits(JsonNode field, Object value) {
        if (!within(field, String.valueOf(value))) return false;
        if (!field.has("enum")) return true;
        for (var option : field.path("enum")) {
            if (option.isNumber() && value instanceof Number n) {
                if (option.decimalValue().compareTo(new BigDecimal(n.toString())) == 0) return true;
            } else if (option.asText().equals(String.valueOf(value))) return true;
        }
        return false;
    }
}
