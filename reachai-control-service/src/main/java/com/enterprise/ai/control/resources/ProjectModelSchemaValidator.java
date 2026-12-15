package com.enterprise.ai.control.resources;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strict JSON Schema parsing, validation, and OpenAI response_format builder for project chat calls.
 */
final class ProjectModelSchemaValidator {

    private ProjectModelSchemaValidator() {
    }

    static Map<String, Object> buildResponseFormatOption(String responseFormat,
                                                         JsonNode jsonSchema,
                                                         boolean strictJsonSchema,
                                                         ObjectMapper mapper) {
        if (jsonSchema != null && jsonSchema.isObject()) {
            Map<String, Object> schemaSpec = new LinkedHashMap<>();
            schemaSpec.put("name", "reachai_structured_output");
            schemaSpec.put("strict", strictJsonSchema);
            schemaSpec.put("schema", mapper.convertValue(jsonSchema, Map.class));
            return Map.of("type", "json_schema", "json_schema", schemaSpec);
        }
        if ("json_object".equals(responseFormat) || "json".equals(responseFormat)) {
            return Map.of("type", "json_object");
        }
        return null;
    }

    static String buildSchemaSystemDirective(JsonNode jsonSchema, ObjectMapper mapper) {
        try {
            return "Return ONLY one valid JSON value conforming strictly to this JSON Schema (no markdown fences or extra prose): "
                    + mapper.writeValueAsString(jsonSchema);
        } catch (IOException ex) {
            return "Return ONLY one valid JSON object.";
        }
    }

    static JsonNode extractAndValidateJson(String rawContent,
                                           JsonNode schema,
                                           boolean strictAdditionalProperties,
                                           ObjectMapper mapper) {
        if (rawContent == null || rawContent.isBlank()) {
            throw new IllegalArgumentException("Model returned empty content instead of JSON");
        }
        String candidate = stripMarkdownFence(rawContent.trim());
        JsonNode parsed;
        try {
            parsed = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(candidate);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Invalid JSON syntax: " + ex.getMessage());
        }
        if (parsed == null || parsed.isNull()) {
            throw new IllegalArgumentException("Expected a non-null JSON value");
        }
        if (schema != null && schema.isObject()) {
            List<String> errors = new ArrayList<>();
            validateNode(parsed, schema, "$", strictAdditionalProperties, errors);
            if (!errors.isEmpty()) {
                throw new IllegalArgumentException(String.join("; ", errors));
            }
        } else if (!parsed.isObject()) {
            throw new IllegalArgumentException("Expected a JSON object");
        }
        return parsed;
    }

    private static String stripMarkdownFence(String raw) {
        if (!raw.startsWith("```")) {
            return raw;
        }
        int firstNewline = raw.indexOf('\n');
        int closingFence = raw.lastIndexOf("```");
        if (firstNewline > 0 && closingFence > firstNewline) {
            return raw.substring(firstNewline + 1, closingFence).trim();
        }
        return raw;
    }

    private static void validateNode(JsonNode value,
                                     JsonNode schema,
                                     String path,
                                     boolean strictAdditionalProperties,
                                     List<String> errors) {
        if (errors.size() >= 10 || schema == null || !schema.isObject()) {
            return;
        }
        String expectedType = schema.hasNonNull("type") ? schema.get("type").asText() : null;
        if (expectedType != null && !matchesType(value, expectedType)) {
            errors.add(path + " expected type '" + expectedType + "' but got '" + actualType(value) + "'");
            return;
        }
        if (schema.has("enum") && schema.get("enum").isArray()) {
            boolean matched = false;
            for (JsonNode allowed : schema.get("enum")) {
                if (allowed.equals(value)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                errors.add(path + " value is not in allowed enum values");
            }
        }
        if ("object".equals(expectedType) || (expectedType == null && value.isObject() && schema.has("properties"))) {
            if (!value.isObject()) {
                errors.add(path + " expected object");
                return;
            }
            if (schema.has("required") && schema.get("required").isArray()) {
                for (JsonNode req : schema.get("required")) {
                    if (req.isTextual()) {
                        String prop = req.asText();
                        if (!value.has(prop) || value.get(prop).isNull()) {
                            errors.add(path + "." + prop + " is required");
                        }
                    }
                }
            }
            JsonNode props = schema.get("properties");
            boolean forbidExtras = schema.has("additionalProperties") && schema.get("additionalProperties").isBoolean()
                    ? !schema.get("additionalProperties").booleanValue()
                    : (strictAdditionalProperties && props != null && props.isObject());
            Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                JsonNode propSchema = props != null && props.isObject() ? props.get(entry.getKey()) : null;
                if (propSchema == null) {
                    if (forbidExtras) {
                        errors.add(path + "." + entry.getKey() + " is not an allowed property");
                    }
                } else if (!entry.getValue().isNull()) {
                    validateNode(entry.getValue(), propSchema, path + "." + entry.getKey(),
                            strictAdditionalProperties, errors);
                }
            }
        } else if ("array".equals(expectedType) && value.isArray() && schema.has("items") && schema.get("items").isObject()) {
            JsonNode itemSchema = schema.get("items");
            for (int i = 0; i < value.size(); i++) {
                validateNode(value.get(i), itemSchema, path + "[" + i + "]", strictAdditionalProperties, errors);
            }
        }
    }

    private static boolean matchesType(JsonNode value, String expected) {
        return switch (expected) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isTextual();
            case "integer" -> value.isIntegralNumber();
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            case "null" -> value.isNull();
            default -> true;
        };
    }

    private static String actualType(JsonNode value) {
        if (value == null || value.isNull()) return "null";
        if (value.isObject()) return "object";
        if (value.isArray()) return "array";
        if (value.isTextual()) return "string";
        if (value.isIntegralNumber()) return "integer";
        if (value.isNumber()) return "number";
        if (value.isBoolean()) return "boolean";
        return "unknown";
    }
}
