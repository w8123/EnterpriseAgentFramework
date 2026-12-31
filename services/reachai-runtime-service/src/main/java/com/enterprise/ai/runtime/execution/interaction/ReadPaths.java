package com.enterprise.ai.runtime.execution.interaction;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;
import static com.enterprise.ai.runtime.execution.interaction.ReadValidationException.Rule.*;

/** Shared input names and projection pointers accepted by the read contract. */
public final class ReadPaths {
    private ReadPaths() {}

    // The exception is limited to verified numeric leaves in display columns.
    public static boolean counterName(String name) {
        return name.matches("(?i)(?:(?:total|input|output|cached|prompt|completion)[_-]?tokens|token[_-]?count)");
    }

    public static String metricPointer(JsonNode spec, String key, JsonNode rows) {
        String path = spec.path(key).asText("");
        if (!path.startsWith("/") || !counterName(path.substring(1))) return pointer(spec, key);
        if (!rows.isArray() || rows.isEmpty()) throw new ReadValidationException(NON_SCALAR);
        for (var row : rows) {
            if (!counter(row.at(path))) throw new ReadValidationException(RESTRICTED_FIELD);
        }
        return path;
    }

    public static boolean counter(JsonNode cell) {
        return cell != null && cell.isIntegralNumber() && cell.canConvertToLong() && cell.longValue() >= 0;
    }

    public static String pointer(JsonNode spec, String key) {
        if (!spec.path(key).isTextual()) throw new ReadValidationException(PATH_SYNTAX);
        String path = spec.get(key).textValue();
        if (path.length() > 250 || !path.isEmpty() && !path.startsWith("/")
                || path.split("/", -1).length > 10) throw new ReadValidationException(PATH_SYNTAX);
        for (var part : path.split("/")) {
            if (privateName(part) || "_measures".equals(part)) throw new ReadValidationException(RESTRICTED_FIELD);
        }
        return path;
    }

    public static boolean privateName(String name) {
        return name.matches("(?i).*(password|passwd|secret|token|credential|authorization|cookie|api[_-]?key|private[_-]?key|密码|口令|密钥|验证码).*");
    }

    public static String checkKey(String key) {
        if (privateName(key) || !key.matches("[a-zA-Z][a-zA-Z0-9_]{0,49}") ||
                Set.of("constructor", "prototype", "choiceRef", "toString", "valueOf", "hasOwnProperty").contains(key))
            throw new ReadValidationException(INPUT_NAME);
        return key;
    }

}
