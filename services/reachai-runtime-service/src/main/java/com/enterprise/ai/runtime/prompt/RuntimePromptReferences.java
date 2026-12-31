package com.enterprise.ai.runtime.prompt;

import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.PromptFragment;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.PromptReference;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.PromptRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Resolves only authored fields, before any user or model values are interpolated. */
public final class RuntimePromptReferences {
    private static final Pattern START = Pattern.compile("\\{\\{\\s*prompt\\s*:", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOKEN = Pattern.compile(
            "\\{\\{\\s*prompt:([a-z][a-z0-9_.-]{1,95})(?:#([1-9][0-9]{0,18}))?(?:@(production|v([1-9][0-9]{0,9})))?\\s*}}");
    private final RuntimeControlCatalogClient control;

    public RuntimePromptReferences(RuntimeControlCatalogClient control) {
        this.control = control;
    }

    public String agent(Long projectId, String agentId, String instructions) {
        if (instructions == null) return null;
        return expand(projectId, "AGENT", agentId, List.of(instructions)).getOrDefault(instructions, instructions);
    }

    public Map<String, Object> llm(Long projectId, String workflowId, Map<String, Object> config) {
        List<String> templates = new ArrayList<>();
        List<?> messages = config.get("messages") instanceof List<?> items ? items : List.of();
        for (Object item : messages) {
            if (item instanceof Map<?, ?> message && !Boolean.FALSE.equals(message.get("enabled"))
                    && message.get("content") instanceof String content) templates.add(content);
        }
        Map<String, String> expanded = expand(projectId, "WORKFLOW", workflowId, templates);
        if (expanded.isEmpty()) return config;

        // Published GraphSpec objects may be reused by concurrent runs. Never rewrite their fields.
        Map<String, Object> copy = new LinkedHashMap<>(config);
        if (!messages.isEmpty()) {
            List<Object> updated = new ArrayList<>();
            for (Object item : messages) {
                if (item instanceof Map<?, ?> message && !Boolean.FALSE.equals(message.get("enabled"))
                        && expanded.containsKey(message.get("content"))) {
                    Map<Object, Object> row = new LinkedHashMap<>(message);
                    row.put("content", expanded.get(message.get("content")));
                    updated.add(row);
                } else {
                    updated.add(item);
                }
            }
            copy.put("messages", updated);
        }
        return copy;
    }

    private Map<String, String> expand(Long projectId, String appKind, String appId, List<String> templates) {
        Map<PromptReference, String> fragments = new LinkedHashMap<>();
        Map<String, PromptReference> aliases = new LinkedHashMap<>();
        int count = 0;
        for (String text : templates) {
            Matcher start = START.matcher(text);
            Matcher token = TOKEN.matcher(text);
            while (start.find()) {
                if (!token.region(start.start(), text.length()).lookingAt()) {
                    throw new IllegalArgumentException("提示词引用格式错误，请使用 {{prompt:key@v1}} 或 {{prompt:key@production}}");
                }
                if (++count > 64) throw new IllegalArgumentException("单个 Agent 或 LLM 节点最多引用 64 次提示词");
                PromptReference ref = reference(token);
                if (ref.templateId() != null) {
                    if (projectId != null || appId == null || appId.isBlank()) {
                        throw new IllegalArgumentException("独立提示词引用需要已授权的独立应用身份");
                    }
                    PromptReference previous = aliases.putIfAbsent(ref.key(), ref);
                    if (previous != null && !previous.equals(ref)) {
                        throw new IllegalArgumentException("同一提示词别名不能指向不同资源或版本");
                    }
                } else if (projectId == null || projectId <= 0) {
                    throw new IllegalArgumentException("独立应用请使用 {{prompt:alias#123@v1}} 或 {{prompt:alias#123@production}}");
                }
                fragments.put(ref, null);
            }
        }
        if (fragments.isEmpty()) return Map.of();
        resolve(projectId, appKind, appId, fragments);
        Map<String, String> result = new LinkedHashMap<>();
        int total = 0;
        for (String text : templates) {
            Matcher token = TOKEN.matcher(text);
            StringBuilder out = new StringBuilder();
            while (token.find()) {
                String content = fragments.get(reference(token));
                total += content.length();
                if (total > 131072) throw new IllegalArgumentException("提示词引用展开后总长度超过限制");
                token.appendReplacement(out, Matcher.quoteReplacement(content));
            }
            if (!out.isEmpty()) result.put(text, token.appendTail(out).toString());
        }
        return result;
    }

    private static PromptReference reference(Matcher token) {
        try {
            Integer version = token.group(4) == null ? null : Integer.valueOf(token.group(4));
            if (token.group(2) == null) return new PromptReference(token.group(1), version);
            if (token.group(3) == null) {
                throw new IllegalArgumentException("独立提示词必须指定固定版本或 production 标签");
            }
            return new PromptReference(token.group(1), version, Long.valueOf(token.group(2)),
                    version == null ? "production" : null);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("提示词版本号超出范围");
        }
    }

    private void resolve(Long projectId, String appKind, String appId, Map<PromptReference, String> fragments) {
        List<PromptReference> refs = List.copyOf(fragments.keySet());
        List<PromptFragment> rows;
        try {
            rows = control.resolvePrompts(projectId == null
                    ? new PromptRequest(null, refs, appKind, appId) : new PromptRequest(projectId, refs));
        } catch (RuntimeException ex) {
            // Feign exceptions may contain internal response bodies. Do not forward them to the user.
            throw new IllegalArgumentException("无法解析提示词引用，请检查模板授权、版本、production 标签及静态片段内容");
        }
        if (rows == null || rows.size() != refs.size()) throw new IllegalArgumentException("提示词引用结果不完整");
        for (int i = 0; i < refs.size(); i++) {
            PromptReference ref = refs.get(i);
            PromptFragment row = rows.get(i);
            if (row == null || !ref.key().equals(row.key()) || row.version() <= 0
                    || (ref.version() != null && ref.version() != row.version())
                    || row.content() == null || row.content().isBlank() || row.content().length() > 32768
                    || row.content().contains("{{") || row.content().contains("{%")) {
                throw new IllegalArgumentException("提示词版本或静态片段无效：" + ref.key());
            }
            fragments.put(ref, row.content());
        }
    }
}
