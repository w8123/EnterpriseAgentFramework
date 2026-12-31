package com.enterprise.ai.reach.sdk.bizindex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

/** A project-bound business index. Signed search returns candidates, never authorized rows. */
public final class ReachBusinessIndex {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final String code;
    private final BiFunction<String, JsonNode, JsonNode> post;

    public ReachBusinessIndex(String code, BiFunction<String, JsonNode, JsonNode> post) {
        if (code == null || !code.matches("[A-Za-z][A-Za-z0-9_]{1,62}")) {
            throw new IllegalArgumentException("Invalid business index code");
        }
        this.code = code;
        this.post = Objects.requireNonNull(post, "post");
    }

    public JsonNode declare(Class<?> dtoType) {
        return declare(IndexProjection.of(dtoType).definition());
    }

    public JsonNode declare(Map<String, ?> definition) {
        ObjectNode body = JSON.valueToTree(definition);
        if (body.path("fieldSchema").isObject()) body.put("fieldSchema", body.get("fieldSchema").toString());
        JsonNode result = post.apply("declare", body);
        if (!code.equals(result.path("indexCode").textValue())
                || !Arrays.asList("ACTIVE", "PENDING", "CONFLICT").contains(result.path("status").textValue())) {
            throw new IllegalStateException("Invalid index declaration response");
        }
        return result;
    }

    public static Map<String, Object> record(String bizId, long revision, Map<String, ?> fields) {
        Map<String, Object> record = new java.util.LinkedHashMap<>();
        record.put("bizId", bizId);
        record.put("revision", revision);
        record.put("fields", fields);
        return record;
    }

    /** Accept a wire record or a DTO annotated with @ReachIndex. */
    public JsonNode upsert(Object record) { return write("upsert", Collections.singletonList(record)); }
    public JsonNode batchUpsert(List<?> records) { return write("batch", records); }
    public JsonNode delete(String bizId, long revision) {
        return write("delete", Collections.singletonList(JSON.createObjectNode().put("bizId", bizId).put("revision", revision)));
    }

    /** Send a committed outbox event, preserving the original revision for safe replay. */
    public JsonNode deliver(Map<String, ?> event) {
        Object record = event.get("record");
        if ("UPSERT".equals(event.get("operation"))) return upsert(record);
        if ("DELETE".equals(event.get("operation")) && record instanceof Map) {
            JsonNode row = JSON.valueToTree(record);
            if (positive(row.path("revision"))) return delete(row.path("bizId").textValue(), row.path("revision").longValue());
        }
        throw new IllegalArgumentException("Expected UPSERT or DELETE event with a versioned record");
    }

    public static final class WriteException extends IllegalStateException {
        private final JsonNode receipt;
        WriteException(JsonNode receipt) {
            super("Business index write rejected or incomplete");
            this.receipt = receipt;
        }
        public JsonNode getReceipt() { return receipt; }
    }

    private static boolean positive(JsonNode n) {
        return n.isIntegralNumber() && n.canConvertToLong() && n.longValue() > 0;
    }

    private static boolean text(JsonNode n) { return n.isTextual() && !n.textValue().trim().isEmpty(); }

    private JsonNode write(String operation, List<?> records) {
        if (records.isEmpty() || records.size() > 500) throw new IllegalArgumentException("Expected 1..500 records");
        List<JsonNode> expected = new ArrayList<>();
        for (Object record : records) {
            JsonNode row = JSON.valueToTree(record instanceof Map || record instanceof JsonNode
                    ? record : IndexProjection.of(record.getClass()).record(record));
            if (!text(row.path("bizId")) || !positive(row.path("revision"))
                    || (!"delete".equals(operation) && !row.path("fields").isObject())) {
                throw new IllegalArgumentException("Expected bizId, positive integer revision and upsert fields");
            }
            expected.add(row);
        }
        JsonNode request = "batch".equals(operation)
                ? JSON.valueToTree(Collections.singletonMap("items", expected)) : expected.get(0);
        JsonNode receipt = post.apply(operation, request);
        JsonNode items = receipt.path("items");
        if (!items.isArray() || items.size() != expected.size()) throw new WriteException(receipt);
        int accepted = 0;
        for (int i = 0; i < items.size(); i++) {
            JsonNode item = items.get(i);
            if (!expected.get(i).get("bizId").equals(item.get("bizId")) || !positive(item.path("revision"))
                    || expected.get(i).get("revision").longValue() != item.path("revision").longValue()) {
                throw new WriteException(receipt);
            }
            if ("ACCEPTED".equals(item.path("status").textValue())) accepted++;
            else if (!"UNCHANGED".equals(item.path("status").textValue())) throw new WriteException(receipt);
        }
        if (!count(receipt, "received", items.size()) || !count(receipt, "accepted", accepted)
                || !count(receipt, "unchanged", items.size() - accepted) || !count(receipt, "failed", 0)) {
            throw new WriteException(receipt);
        }
        return receipt;
    }

    private static boolean count(JsonNode data, String name, int value) {
        JsonNode n = data.path(name);
        return n.isIntegralNumber() && n.canConvertToInt() && n.intValue() == value;
    }

    public static final class Page {
        private final List<?> items;
        private final String nextCursor;

        public Page(List<?> items, String nextCursor) {
            this.items = Objects.requireNonNull(items, "items");
            this.nextCursor = nextCursor;
        }
    }

    /** Read keyset pages until an empty page. A failed checkpoint permits replay of the same page. */
    public long initialize(String cursor, Function<String, Page> loadPage, Consumer<String> checkpoint) {
        Set<String> seen = new HashSet<>();
        seen.add(cursor);
        long count = 0;
        while (true) {
            Page page = loadPage.apply(cursor);
            if (page.items.isEmpty()) return count;
            if (page.nextCursor == null || page.nextCursor.trim().isEmpty() || !seen.add(page.nextCursor)) {
                throw new IllegalArgumentException("Page cursor did not advance");
            }
            batchUpsert(page.items);
            checkpoint.accept(page.nextCursor);
            cursor = page.nextCursor;
            count += page.items.size();
        }
    }

    public List<JsonNode> status(String... bizIds) {
        if (bizIds.length == 0 || bizIds.length > 100
                || Arrays.stream(bizIds).anyMatch(id -> id == null || id.trim().isEmpty())) {
            throw new IllegalArgumentException("Expected 1..100 IDs");
        }
        JsonNode rows = post.apply("status", JSON.valueToTree(Collections.singletonMap("bizIds", bizIds))).path("items");
        if (!rows.isArray() || rows.size() != bizIds.length) throw new IllegalStateException("Incomplete index status");
        List<JsonNode> result = new ArrayList<>();
        for (JsonNode row : rows) {
            String status = row.path("status").textValue();
            if (!bizIds[result.size()].equals(row.path("bizId").textValue())
                    || !Arrays.asList("PENDING", "READY", "FAILED", "DELETED", "MISSING").contains(status)
                    || (!"MISSING".equals(status) && !positive(row.path("revision")))) {
                throw new IllegalStateException("Invalid index status");
            }
            result.add(row);
        }
        return result;
    }

    public static final class Candidate {
        private final String bizId;
        private final String sourceVersion;
        private final double score;

        private Candidate(JsonNode row) {
            if (!text(row.path("bizId")) || !text(row.path("sourceVersion")) || !row.path("score").isNumber()
                    || !Double.isFinite(row.get("score").doubleValue())) {
                throw new IllegalStateException("Invalid index candidate");
            }
            bizId = row.get("bizId").textValue();
            sourceVersion = row.get("sourceVersion").textValue();
            score = row.get("score").doubleValue();
        }
        public String getBizId() { return bizId; }
        public double getScore() { return score; }
        public String getSourceVersion() { return sourceVersion; }
    }

    public List<Candidate> search(String query, int topK) {
        return search(JSON.createObjectNode().put("query", query).put("topK", topK));
    }

    public List<Candidate> similar(String bizId, int topK) {
        return search(JSON.createObjectNode().put("similarBizId", bizId).put("topK", topK));
    }

    public List<Candidate> search(Map<String, ?> query) {
        return search(JSON.<ObjectNode>valueToTree(query));
    }

    private List<Candidate> search(ObjectNode query) {
        if (!query.has("topK")) query.put("topK", 10);
        if (!positive(query.path("topK")) || query.path("topK").longValue() > 50
                || text(query.path("query")) == text(query.path("similarBizId"))) {
            throw new IllegalArgumentException("Expected query or similarBizId and topK in 1..50");
        }
        JsonNode data = post.apply("search", query);
        JsonNode hits = data.path("results");
        if (!hits.isArray() || hits.size() > query.get("topK").intValue()
                || !(positive(data.path("costMs")) || count(data, "costMs", 0))) {
            throw new IllegalStateException("Invalid index search response");
        }
        List<Candidate> result = new ArrayList<>();
        for (JsonNode hit : hits) result.add(new Candidate(hit));
        return result;
    }

    public <T> List<T> searchVisible(String query, int topK, Function<List<String>, Map<String, T>> loadVisible) {
        return searchVisible(JSON.createObjectNode().put("query", query).put("topK", topK), loadVisible);
    }

    public <T> List<T> searchVisible(Map<String, ?> query, Function<List<String>, Map<String, T>> loadVisible) {
        return searchVisible(JSON.<ObjectNode>valueToTree(query), loadVisible);
    }

    private <T> List<T> searchVisible(ObjectNode query, Function<List<String>, Map<String, T>> loadVisible) {
        Set<String> seen = new HashSet<>();
        List<T> result = new ArrayList<>();
        for (int round = 0, target = query.path("topK").asInt(10); round < 3; round++) {
            List<Candidate> hits = search(query);
            int limit = query.get("topK").intValue();
            List<String> ids = new ArrayList<>();
            for (Candidate hit : hits) if (seen.add(hit.bizId)) ids.add(hit.bizId);
            if (!ids.isEmpty()) {
                Map<String, T> rows = Objects.requireNonNull(loadVisible.apply(Collections.unmodifiableList(ids)));
                for (String id : ids) {
                    T row = rows.get(id);
                    if (row != null) result.add(row);
                    if (result.size() == target) return result;
                }
            }
            if (hits.size() < limit || limit == 50) break;
            query.put("topK", Math.min(50, 2 * limit));
        }
        return result;
    }
}
