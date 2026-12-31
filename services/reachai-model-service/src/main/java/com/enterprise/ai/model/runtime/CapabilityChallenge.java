package com.enterprise.ai.model.runtime;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.service.ChatRequest;
import com.enterprise.ai.model.service.ChatResponse;
import com.enterprise.ai.model.service.ModelStreamEvent;
import com.fasterxml.jackson.databind.*;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/** Synthetic challenges. No business messages or tool executors enter this path. */
record CapabilityChallenge(String feature, String code, ChatRequest request) {
    static CapabilityChallenge create(String feature, ObjectMapper json) {
        String code = Integer.toString(ThreadLocalRandom.current().nextInt(100000, 999999));
        var builder = ChatRequest.builder();
        String prompt = "Reply with these digits only: " + code;
        switch (feature) {
            case "tools", "parallel" -> {
                var tool = Map.of("type","function","function", Map.of(
                        "name","report_code", "description","Report one requested code.",
                        "parameters", Map.of("type","object", "required",List.of("code"),
                                "properties",Map.of("code",Map.of("type","string")),
                                "additionalProperties",false)));
                builder.tools(json.valueToTree(List.of(tool)));
                prompt = "Call report_code with the string " + code + ". Do not reply in text.";
                if (feature.equals("parallel")) {
                    builder.options(Map.of("parallel_tool_calls", true));
                    prompt += " In the SAME response call it a second time with the string " + code + "7.";
                }
            }
            case "json" -> {
                builder.options(Map.of("response_format", Map.of("type","json_object")));
                prompt = "Return only a JSON object with one field code whose string value is " + code;
            }
            case "schema" -> {
                var schema = Map.of("type","object", "required",List.of("code"), "additionalProperties",false,
                        "properties", Map.of("code",Map.of("type","string","enum",List.of(code))));
                builder.options(Map.of("response_format", Map.of("type","json_schema",
                        "json_schema", Map.of("name","result","strict",true,"schema",schema))));
                // The random value appears only in the schema, so ignoring the option cannot pass.
                prompt = "Reply with the JSON object required by the supplied schema.";
            }
            case "reasoning" -> prompt = "Think carefully about how to divide " + code + " by 17 and report the remainder.";
            case "chat", "stream" -> { }
            default -> throw new BizException(400, "未知的验证项目");
        }
        var message = ChatRequest.ChatMessage.builder().role("user").content(prompt).build();
        return new CapabilityChallenge(feature, code, builder.messages(List.of(message)).build());
    }

    ChatResponse readStream(Flux<ModelStreamEvent> events) {
        var result = new StringBuilder();
        var response = new ChatResponse();
        boolean[] completed = {false};
        events.doOnNext(event -> {
            switch (event.getType()) {
                case ModelStreamEvent.CONTENT_DELTA -> {
                    if (event.getText() != null) result.append(event.getText());
                    if (result.length() > 1024) throw mismatch();
                }
                case ModelStreamEvent.USAGE -> response.setUsage(event.getUsage());
                case ModelStreamEvent.COMPLETED -> completed[0] = true;
                case ModelStreamEvent.ERROR -> throw mismatch();
                default -> { }
            }
        }).then().block(Duration.ofSeconds(45));
        if (!completed[0]) throw mismatch();
        response.setContent(result.toString());
        return response;
    }

    ChatResponse validate(ChatResponse response, ObjectMapper json) {
        boolean ok;
        try {
            String text = Objects.toString(response.getContent(),"").trim();
            ok = switch (feature) {
                case "tools", "parallel" -> validCalls(response.getToolCalls(), json);
                case "schema", "json" -> validObject(parse(json,text),code);
                case "reasoning" -> (response.getReasoningContent() != null && !response.getReasoningContent().isBlank())
                        || (response.getUsage() != null && response.getUsage().getReasoningTokens() != null
                        && response.getUsage().getReasoningTokens() > 0);
                default -> code.equals(text);
            };
        } catch (java.io.IOException ignored) { ok = false; }
        if (!ok) throw mismatch();
        return ChatResponse.builder().usage(response.getUsage()).content("验证通过").build();
    }

    private static JsonNode parse(ObjectMapper json, String value) throws java.io.IOException {
        return json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(value);
    }

    private boolean validCalls(JsonNode calls, ObjectMapper json) throws java.io.IOException {
        var codes = new HashSet<>(List.of(code));
        if ("parallel".equals(feature)) codes.add(code + "7");
        if (calls == null || !calls.isArray() || calls.size() != codes.size()) return false;
        var ids = new HashSet<String>();
        for (var call : calls) {
            var fn = call.path("function");
            if (!"function".equals(call.path("type").asText()) || !"report_code".equals(fn.path("name").asText())
                    || call.path("id").asText("").isBlank() || !ids.add(call.path("id").asText())
                    || !fn.path("arguments").isTextual()) return false;
            var args = parse(json,fn.path("arguments").textValue());
            if (args == null || !validObject(args,args.path("code").asText()) || !codes.remove(args.path("code").asText()))
                return false;
        }
        return codes.isEmpty();
    }

    private static boolean validObject(JsonNode node, String code) {
        return node != null && node.isObject() && node.size() == 1 && code.equals(node.path("code").textValue());
    }

    private BizException mismatch() {
        return new BizException(422, "响应未满足验证条件，请检查接口、参数和模型输出");
    }
}
