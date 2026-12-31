package com.enterprise.ai.runtime.supervisor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.enterprise.ai.common.analytics.VerifiedReadPages;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * One turn, under Session.guarded. Never serves a cached result, grants a tool or
 * changes any arguments. The caller has already resolved scope, revision and usage.
 */
final class BusinessRetryGuard {
    static final String READ_LIMIT = "READ_NO_PROGRESS";
    static final String SEARCH_LIMIT = "DISCOVERY_NO_PROGRESS";

    private static final ObjectWriter ORDERED_JSON = new ObjectMapper()
            .writer(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    record Read(String name, String revision, String arguments, String usage) {}
    private record Observation(boolean success, String output) {}
    private final Map<Read, Observation> observed = new HashMap<>();
    private final Set<Read> exhausted = new HashSet<>();
    private final Map<Set<String>,Integer> topicsSeen = new HashMap<>();
    private final Map<String,Map<String,Object>> catalog = new HashMap<>();
    private final Set<Map<String,Object>> semantics = new HashSet<>();
    private int stalled;
    private int searchesBeforeRead;

    private static Set<String> group(Set<String> topics) {
        var normalized = new HashSet<String>();
        for (var value : topics) normalized.add(value.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT));
        return normalized;
    }

    // The next question may need a completely different subject. Never suppress a
    // new topic, a wider search or an explicit request to restore a shown schema.
    boolean blocked(Set<String> topics, int limit, boolean restore) {
        return stalled >= 2 && !restore && topicsSeen.getOrDefault(group(topics), 0) >= limit;
    }

    Map<String,Object> searchRefusal() {
        return Map.of("success", false, "code", SEARCH_LIMIT, "dispatched", false, "retryable", false,
                "message", "重复检索没有新依据，已停止本次查找。使用已找到的匹配入口或按已核实的结果回答。"
                        + "缺少必要条件时直接追问，不能猜测条件或引用无关数据。");
    }

    int discovered(Set<String> topics, int limit, boolean restore, List<Map<String,Object>> tools,
                   Map<String,Object> delta) {
        if (!restore) searchesBeforeRead++;
        topicsSeen.merge(group(topics), limit, Math::max);
        boolean fresh = !delta.isEmpty() && semantics.add(delta);
        for (var tool : tools) {
            if (tool.get("name") instanceof String name && !name.isBlank()
                    && !tool.equals(catalog.put(name, tool))) fresh = true;
        }
        if (fresh) stalled = 0;
        else if (!restore) stalled++;
        return restore ? 0 : stalled;
    }

    boolean reviewCandidates() { return searchesBeforeRead >= 2; }

    Read read(String name, String revision, Map<String,Object> arguments, String usage) {
        String identity = fingerprint(arguments);
        return identity == null ? null : new Read(name, revision, identity, usage);
    }

    // Avoid retaining result rows or raw filter values. Match objects regardless of the
    // order of their keys but preserve array order, scalar types and nulls. This is an
    // optimization only. The normal tool budgets still apply if comparison is unavailable.
    private static String fingerprint(Object value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            ORDERED_JSON.writeValue(new DigestOutputStream(OutputStream.nullOutputStream(), digest), value);
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException | RuntimeException unavailable) {
            return null;
        }
    }

    boolean blocked(Read read) {
        return read != null && exhausted.contains(read);
    }

    // Do not let a format-only retry replace an already successful calendar-month read.
    // Match only the same source, usage, revision and other filters. Never rewrite inputs.
    boolean repeatedMonth(Read attempt, Map<String,Object> schema, Map<String,Object> args) {
        if (attempt == null || !(schema.get("properties") instanceof Map<?,?> fields)) return false;
        var alternate = new HashMap<>(args);
        boolean changed = false;
        for (var e : args.entrySet()) {
            if (!(e.getValue() instanceof String value) || !value.matches("(?:19|20|21)\\d{2}(?:0[1-9]|1[0-2])")
                    || !(fields.get(e.getKey()) instanceof Map<?,?> spec)
                    || !"string".equals(spec.get("type"))
                    || !e.getKey().matches("(?i).*(?:month|date|monthStr|dateStr)|ym")
                    || String.valueOf(spec.get("description")).matches("(?is).*yyyymm.*")) continue;
            alternate.put(e.getKey(), value.substring(0,4) + "-" + value.substring(4));
            changed = true;
        }
        if (!changed) return false;
        var prior = read(attempt.name, attempt.revision, alternate, attempt.usage);
        var result = observed.get(prior);
        return result != null && result.success();
    }

    Map<String,Object> refusal() {
        return Map.of("success", false, "code", READ_LIMIT, "dispatched", false, "retryable", false,
                "message", "相同条件的读取已重复且没有新依据。停止重试，不得改猜条件。"
                        + "只答复已核实的内容，缺少必要条件时直接向用户追问。");
    }

    void failed(Read read) {
        if (read != null) observe(read, new Observation(false, null));
    }

    void completed(Read read, boolean success, boolean readOnly, Map<String,Object> payload) {
        if (read == null || !readOnly) return;
        // Compare business output only, not fresh result handles, tracing or UI hints.
        // A valid zero is a real result. Different pages and user conditions remain independent.
        String output = success ? fingerprint(payload.get("output")) : null;
        if (success && output == null) return;
        if (observe(read, new Observation(success, output))) {
            payload.put("_retryNotice", "相同条件的读取没有新增依据，本轮将阻止再次重复。"
                    + "保留用户限定，依据已有结果回答，无法核实时请追问。");
        } else if (success) describeResult(payload);
    }

    // A hint only, never a stop condition. A comparison, the next page or a
    // dependent read may still be necessary. Never infer zero from missing data.
    private static void describeResult(Map<String,Object> payload) {
        if (!(payload.get("output") instanceof Map<?,?> output)) return;
        var body = BusinessArgumentDependencies.evidence(output);
        var values = body.get("data") instanceof Map<?,?> data ? data : body;
        if (VerifiedReadPages.incomplete(values)) return;
        for (String key : List.of("data", "items", "records", "rows", "list")) {
            if (values.get(key) instanceof List<?> rows && rows.isEmpty()) {
                payload.put("_valueNotice", "空集合不是工具失败，仅表示本次范围内未返回记录，不能推断总量为零。"
                        + "条件正确时勿换参复查或改用其他口径。");
                return;
            }
        }
        if (payload.containsKey("_collection")) return;
        for (var field : values.entrySet()) {
            if (!(field.getValue() instanceof Number number) || !(field.getKey() instanceof String key)
                    || key.matches("(?i)code|status|statusCode|errorCode|errcode")) continue;
            try {
                if (new BigDecimal(number.toString()).signum() != 0) continue;
            } catch (NumberFormatException invalid) { continue; }
            payload.put("_valueNotice", "条件与口径匹配时，明确返回的数值 0 是有效结果。"
                    + "勿为验证零值而改参数、改格式或用其他口径替代。");
            return;
        }
    }

    private boolean observe(Read read, Observation result) {
        if (result.equals(observed.put(read, result))) {
            observed.remove(read);
            exhausted.add(read);
            return true;
        }
        if (result.success()) {
            stalled = 0;
            searchesBeforeRead = 0;
        }
        return false;
    }
}
