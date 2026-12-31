package com.enterprise.ai.runtime.decision;

import com.enterprise.ai.runtime.decision.DecisionEngines.Decision;
import com.enterprise.ai.runtime.decision.DecisionEngines.Failure;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Choices come from the current platform step. Tool schemas and authority are checked again by its executor. */
final class DecisionProtocol {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(48).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final TypeReference<Map<String,Object>> MAP = new TypeReference<>() {};
    private static final Pattern SENSITIVE_KEY = Pattern.compile(
            "(?i)authorization|cookie|password|passwd|secret|credential|api[-_]?key|access[-_]?key|private[-_]?key"
                    + "|token$|^x-eaf-|密码|密钥|口令|验证码");
    private static final Pattern SENSITIVE_TEXT = Pattern.compile(
            "(?i)\\b(?:bearer|basic)\\s+[a-z0-9._~+/=-]{8,}|\\bsk-[a-z0-9_-]{12,}|-----BEGIN [A-Z0-9 ]*PRIVATE KEY"
                    + "|\\b(?:authorization|api[-_]?key|password|passwd|secret|token|access[-_]?token|cookie)"
                    + "[\"']?\\s*[:=]\\s*[\"']?[^\\s,;}\"']+");
    private static final String RULES = """
            Propose exactly one next action from the current allowedActions, following the current context only.
            Never use native tools, files, web, commands or credentials. Only Runtime can execute or approve an action.
            Return a single JSON object {"action":"...","arguments":{},"answer":""} with those three keys and no prose.
            Use an object for arguments. If the transport requires a string, JSON-encode that object exactly once.
            Use the user's language. Never invent missing input, identifiers, approvals or results.
            """;

    static String prompt(Map<String,Object> context, List<String> actions) {
        if (context == null || actions.isEmpty() || actions.size() > 256
                || actions.stream().anyMatch(action -> !action.matches("[a-zA-Z0-9_.:-]{1,128}")))
            throw new Failure("CONTEXT");
        try {
            JsonNode projection = JSON.valueToTree(context);
            // Only the host's authorized descriptions/summaries belong here. Reject accidental credential fields
            // before the transport is started, including in nested objects and serialized snippets.
            checkProjection(projection, 0);
            String prompt = RULES + JSON.writeValueAsString(Map.of("allowedActions", actions, "context", projection));
            if (prompt.getBytes(StandardCharsets.UTF_8).length > 256 * 1024) throw new Failure("CONTEXT");
            return prompt;
        } catch (IOException | IllegalArgumentException invalid) {
            throw new Failure("CONTEXT");
        }
    }

    private static void checkProjection(JsonNode node, int depth) {
        if (depth > 48 || node.isBinary() || node.isPojo()
                || node.isTextual() && SENSITIVE_TEXT.matcher(node.textValue()).find()) throw new Failure("CONTEXT");
        if (node.isObject()) {
            node.fields().forEachRemaining(field -> {
                if (SENSITIVE_KEY.matcher(field.getKey()).find()) throw new Failure("CONTEXT");
                checkProjection(field.getValue(), depth + 1);
            });
        } else if (node.isArray()) {
            node.forEach(child -> checkProjection(child, depth + 1));
        }
    }

    static Decision parse(String text, List<String> actions) {
        if (text == null || text.length() > 24_000) throw new Failure("DECISION");
        try {
            var object = JSON.readTree(text);
            if (object == null || !object.isObject() || object.size() != 3 || !object.path("action").isTextual()
                    || !object.path("answer").isTextual()) throw new Failure("DECISION");
            String action = object.path("action").textValue();
            if (!actions.contains(action)) throw new Failure("DECISION");
            var args = object.path("arguments");
            if (args.isTextual()) args = JSON.readTree(args.textValue());
            if (args == null || !args.isObject()) throw new Failure("DECISION");
            var values = JSON.convertValue(args, MAP);
            return new Decision(action, Collections.unmodifiableMap(values), object.path("answer").textValue().strip());
        } catch (IOException | IllegalArgumentException invalid) {
            throw new Failure("DECISION");
        }
    }
}
