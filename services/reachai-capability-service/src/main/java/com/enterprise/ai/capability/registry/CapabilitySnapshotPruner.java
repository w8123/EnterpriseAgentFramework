package com.enterprise.ai.capability.registry;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Called under the project lock, after per-method diffs are gone. Shared snapshots may still
 * supply other methods' accepted declarations. Keep original request digests for retry identity.
 */
public final class CapabilitySnapshotPruner {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private final JdbcTemplate jdbc;

    public CapabilitySnapshotPruner(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void prune(Long id, String code, Set<String> names) {
        if (names.isEmpty()) return;
        if (names.stream().anyMatch(name -> !name.startsWith(code + ":")))
            throw new IllegalArgumentException("方法与项目不一致");
        var counts = new HashMap<Long, Map<String, Integer>>();
        jdbc.query("""
                SELECT snapshot_id,change_type,COUNT(*) FROM capability_diff_item
                WHERE project_id=? AND project_code=? GROUP BY snapshot_id,change_type
                """, rs -> {
            counts.computeIfAbsent(rs.getLong(1), k -> new HashMap<>()).put(rs.getString(2), rs.getInt(3));
        }, id, code);
        // Read one large document at a time. Do not remove an HTTP declaration, a similarly
        // named method, or an occurrence of the same text in another method's parameters.
        var snapshots = jdbc.queryForList("""
                SELECT id FROM capability_snapshot WHERE project_id=? AND project_code=?
                """, Long.class, id, code);
        for (long snapshot : snapshots) {
            Map<String, Integer> remaining = counts.getOrDefault(snapshot, Map.of());
            int added = remaining.getOrDefault("ADDED", 0);
            int changed = remaining.getOrDefault("CHANGED", 0);
            int same = remaining.getOrDefault("UNCHANGED", 0);
            int deleted = remaining.getOrDefault("DELETED", 0);
            var raw = jdbc.queryForObject("""
                    SELECT payload_json FROM capability_snapshot WHERE project_id=? AND id=?
                    """, String.class, id, snapshot);
            ObjectNode data = parse(raw);
            boolean edited = false;
            if (data != null && data.path("capabilities") instanceof ArrayNode methods) {
                for (int i = methods.size() - 1; i >= 0; i--) {
                    if (!names.contains(code + ":" + methods.get(i).path("name").asText())) continue;
                    methods.remove(i);
                    edited = true;
                }
            }
            if (edited) jdbc.update("""
                    UPDATE capability_snapshot SET payload_json=? WHERE project_id=? AND id=?
                    """, data.toString(), id, snapshot);
            jdbc.update("""
                    UPDATE capability_snapshot SET received=?, added=?, changed=?, unchanged=?, deleted=?
                    WHERE project_id=? AND id=? AND (received<>? OR added<>? OR changed<>? OR unchanged<>? OR deleted<>?)
                    """, added + changed + same, added, changed, same, deleted, id, snapshot,
                    added + changed + same, added, changed, same, deleted);
        }

        // Duplicate syncIds can share a snapshot but have distinct stored response bodies.
        for (long log : jdbc.queryForList("""
                SELECT id FROM capability_sync_log WHERE project_id=? AND project_code=? AND summary_json IS NOT NULL
                """, Long.class, id, code)) {
            var raw = jdbc.queryForObject("""
                    SELECT summary_json FROM capability_sync_log WHERE project_id=? AND id=?
                    """, String.class, id, log);
            ObjectNode body = parse(raw);
            if (body != null && pruneResponse(body, names)) {
                jdbc.update("UPDATE capability_sync_log SET summary_json=? WHERE project_id=? AND id=?",
                        body.toString(), id, log);
            }
        }
    }

    static boolean pruneResponse(ObjectNode response, Set<String> names) {
        if (!(response.path("items") instanceof ArrayNode items)) return false;
        int size = items.size();
        for (int i = size - 1; i >= 0; i--) {
            JsonNode item = items.get(i);
            if (!names.contains(item.path("qualifiedName").asText())) continue;
            String type = item.path("changeType").asText();
            if (Set.of("ADDED", "CHANGED", "UNCHANGED").contains(type))
                decrement(response, type.toLowerCase(java.util.Locale.ROOT));
            if (!"UNCHANGED".equals(type) && item.path("impact").path("automatic").asBoolean())
                decrement(response, "applied");
            items.remove(i);
        }
        // received acknowledges the original request size, validated by the SDK on replay.
        return items.size() != size;
    }

    private static void decrement(ObjectNode response, String key) {
        if (response.path(key).asInt() > 0) response.put(key, response.get(key).asInt() - 1);
    }

    private static ObjectNode parse(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return JSON.readValue(raw, ObjectNode.class);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("能力同步记录无法解析，未执行清理", invalid);
        }
    }
}
