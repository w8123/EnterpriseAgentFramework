package com.enterprise.ai.runtime.execution.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

public final class HttpApiBusinessError {
    private HttpApiBusinessError() {
    }

    /**
     * The failure a business system reports inside an HTTP 200 body, or null. Deliberately narrow: an
     * explicit {@code success=false}, or an error code in a response envelope with no data payload.
     */
    public static String detect(ObjectMapper mapper, Object parsedBody) {
        Map<?, ?> body;
        if (parsedBody instanceof Map<?, ?> map) {
            body = map;
        } else if (parsedBody instanceof JsonNode node && node.isObject()) {
            body = mapper.convertValue(node, Map.class);
        } else {
            return null;
        }
        boolean failed = Boolean.FALSE.equals(body.get("success"));
        if (!failed) {
            boolean payload = false;
            for (String key : List.of("data", "result", "rows", "list", "records", "items", "content")) {
                if (body.get(key) != null) payload = true;
            }
            if (!payload) {
                boolean looksLikeEntity = body.containsKey("id")
                        && !body.containsKey("code") && !body.containsKey("resultCode")
                        && !body.containsKey("errcode") && !body.containsKey("errorCode")
                        && !body.containsKey("errCode")
                        && !body.containsKey("msg") && !body.containsKey("message") && !body.containsKey("error");
                if (!looksLikeEntity) {
                    for (String key : List.of("code", "resultCode", "errcode", "errorCode", "errCode", "status")) {
                        Object value = body.get(key);
                        Long number = value instanceof Number n ? Long.valueOf(n.longValue())
                                : value instanceof String text && text.matches("-?\\d{1,12}") ? Long.valueOf(text) : null;
                        if (number == null) continue;
                        if (number >= 400 && number <= 599) {
                            failed = true;
                        } else if (!"status".equals(key) && number != 0L && number != 200L && number != 201L && number != 204L
                                && (body.containsKey("msg") || body.containsKey("message") || body.containsKey("errmsg")
                                || body.containsKey("errorMessage") || body.containsKey("resultMsg") || body.containsKey("error"))) {
                            failed = true;
                        }
                    }
                }
            }
        }
        if (!failed) return null;
        for (String key : List.of("message", "msg", "resultMsg", "errmsg", "errorMessage", "error")) {
            if (body.get(key) instanceof String text && !text.isBlank()) {
                return text.length() > 200 ? text.substring(0, 200) : text;
            }
        }
        return "业务系统返回了失败结果";
    }
}
