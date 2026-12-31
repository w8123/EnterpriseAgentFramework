package com.enterprise.ai.control.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Browser observations are hints for one model turn, never identity, action arguments or page bindings. */
public final class EmbedPageObservation {
    public static final String KEY = "__embedPageObservation";
    private static final int BUDGET = 8000;
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)密码|口令|验证码|身份证|银行卡|手机号|密钥|令牌|password|passcode|secret|api[ _-]?key|token|cookie|authorization|bearer\\s|https?://|[\\w.+-]+@[\\w.-]+\\.[a-z]{2,}|\\d{11,}");
    private static final Pattern CONTROLS = Pattern.compile("[\\p{Cc}\\p{Cf}]+");
    private final Map<String, Object> data = new LinkedHashMap<>();
    private int remaining = BUDGET;

    private EmbedPageObservation() { }

    public static EmbedPageObservation read(JsonNode input) {
        if (input == null || !input.isObject() || input.size() > 20 || !input.path("version").isInt()
                || input.path("version").intValue() != 1) return null;
        EmbedPageObservation result = new EmbedPageObservation();
        for (String key : List.of("title", "dialog", "pagination")) {
            result.text(key, input.path(key).textValue(), 100);
        }
        JsonNode count = input.path("selectedCount");
        if (count.isInt() && count.intValue() >= 0 && count.intValue() <= 1000000) {
            result.data.put("selectedCount", count.intValue());
        }
        for (String key : List.of("breadcrumbs", "tabs", "actions", "fields", "columns", "alerts", "recent")) {
            result.items(key, input.path(key), 100, 32);
        }
        if (input.path("includeDetails").booleanValue()) {
            for (String key : List.of("selectedRows", "visibleRows", "formValues")) {
                result.items(key, input.path(key), 240, 20);
            }
        }
        if (input.path("truncated").booleanValue()) result.data.put("truncated", true);
        return result;
    }

    /** These names are resolved by Control from the bound session and the active page directory. */
    public void describePage(String name, String module, String description) {
        text("pageName", name, 100);
        text("moduleName", module, 100);
        text("pageDescription", description, 500);
    }

    /** Only a current, active directory entry matched to the signed embed session may supply this key. */
    public void describeBoundPage(String key, String name, String module, String description) {
        text("boundPageKey", key, 192);
        describePage(name, module, description);
    }

    private void items(String key, JsonNode values, int max, int limit) {
        if (!values.isArray()) return;
        var items = new ArrayList<String>();
        if (values.size() > limit) data.put("truncated", true);
        for (int i = 0; i < Math.min(limit, values.size()); i++) {
            String safe = clean(values.get(i).textValue(), max);
            if (safe != null) items.add(safe);
        }
        if (!items.isEmpty()) data.put(key, List.copyOf(items));
    }

    private void text(String key, String value, int max) {
        String safe = clean(value, max);
        if (safe != null) data.put(key, safe);
    }

    private String clean(String value, int max) {
        if (value == null) return null;
        if (value.length() > max || value.length() > remaining || SENSITIVE.matcher(value).find()) {
            data.put("truncated", true);
            return null;
        }
        String text = CONTROLS.matcher(value).replaceAll(" ").trim();
        if (!StringUtils.hasText(text)) return null;
        remaining -= text.length();
        return text;
    }

    Map<String, Object> snapshot() { return Map.copyOf(data); }

    @Override public String toString() { return "[ephemeral page observation]"; }
}
