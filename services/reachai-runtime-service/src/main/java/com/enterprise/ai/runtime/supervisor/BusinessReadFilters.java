package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.analytics.VerifiedReadPages;

import com.enterprise.ai.runtime.execution.interaction.ReadArguments;
import com.enterprise.ai.runtime.execution.interaction.ReadPaths;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryKey;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.State;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** One successful local read's explicit filters. Never cache result rows, access rights or server defaults. */
final class BusinessReadFilters {
    private static final String SLOT = "reachai_last_read";
    public record Snapshot(Long config, String name, String revision, String usageKey, Map<String,Object> arguments,
                           VerifiedReadPages.Continuation cursor)
            implements State {}
    private AgentStateStore store;
    private RuntimeSessionMemoryKey owner;
    private Long version;
    private Snapshot previous;
    private Snapshot latest;

    /** The supplied store is fenced by the verified session and current turn lease. Consume once. */
    void begin(AgentStateStore fenced, RuntimeSessionMemoryKey key, Long config) {
        if (fenced == null || !key.persistent() || config == null) return;
        owner = key;
        version = config;
        store = fenced;
        var saved = store.get(key.stateUserKey(), key.stateSessionKey(), SLOT, Snapshot.class);
        if (saved.isPresent()) {
            store.delete(key.stateUserKey(), key.stateSessionKey(), SLOT);
            previous = saved.filter(s -> config.equals(s.config())).orElse(null);
        }
    }

    void finish() {
        if (store != null && latest != null) store.save(owner.stateUserKey(), owner.stateSessionKey(), SLOT, latest);
    }

    void reset() { latest = null; }

    void remember(String name, String revision, String usage, Map<String,Object> args, Map<String,Object> schema,
                  Map<String,Object> coverage) {
        latest = null;
        if (store == null || args.isEmpty() || revision == null || args.toString().length() > 4000) return;
        try {
            var checked = ReadArguments.checked(args, schema);
            if (sensitive(checked, schema)) return;
            var cursor = coverage.get("nextPage") instanceof Number next && coverage.get("reportedTotal") instanceof Number total
                    ? new VerifiedReadPages.Continuation(next.intValue(), total.longValue()) : null;
            if (cursor == null) VerifiedReadPages.removePaging(checked, schema);
            if (!checked.isEmpty()) latest = new Snapshot(version, name, revision, usage, checked, cursor);
        } catch (IllegalArgumentException ignored) {
            // An unrecognized or sensitive input makes the whole scope non-reusable.
        }
    }

    Snapshot forNextPage(String name, String revision) {
        if (previous == null || previous.cursor() == null || !name.equals(previous.name())
                || !Objects.equals(revision, previous.revision())) throw new IllegalArgumentException(MISSING);
        return previous;
    }

    private static boolean sensitive(Map<?,?> values, Map<?,?> contract) {
        if (!(contract.get("properties") instanceof Map<?,?> properties)) return true;
        for (var entry : values.entrySet()) {
            if (!(properties.get(entry.getKey()) instanceof Map<?,?> field)
                    || Boolean.TRUE.equals(field.get("writeOnly")) || Boolean.TRUE.equals(field.get("x-sensitive"))
                    || "password".equals(field.get("format"))
                    || entry.getValue() instanceof Map<?,?> child && sensitive(child, field)) return true;
        }
        return false;
    }

    private static final String MISSING = "The requested conditions could not be verified. Ask for the missing business scope. Do not broaden the query.";
    record Bound(Map<String,Object> args, String usage, boolean inherited) {}

    Bound resolve(String name, String revision, Map<String,Object> args, Map<String,Object> schema,
                  List<?> usages, Object key, Object carry, Set<String> editable) {
        if (carry != null && !(carry instanceof Boolean) || key != null && (!(key instanceof String s) || s.isBlank()))
            throw new IllegalArgumentException(MISSING);
        String usage = (String)key;
        boolean inherited = Boolean.TRUE.equals(carry);
        var merged = new LinkedHashMap<String,Object>();
        if (inherited) {
            if (previous == null || !name.equals(previous.name()) || !Objects.equals(revision, previous.revision())
                    || usage != null && !usage.equals(previous.usageKey())) throw new IllegalArgumentException(MISSING);
            usage = previous.usageKey();
            merge(merged, previous.arguments(), 0);
            VerifiedReadPages.removePaging(merged, schema);
            if (merged.isEmpty()) throw new IllegalArgumentException(MISSING);
        }
        merge(merged, args, 0);
        if (usage != null) {
            Map<?,?> match = null;
            for (var item : usages) {
                if (item instanceof Map<?,?> row && usage.equals(row.get("key"))) {
                    if (match != null) throw new IllegalArgumentException(MISSING);
                    match = row;
                }
            }
            if (match == null) throw new IllegalArgumentException(MISSING);
            if (match.get("fixedArgs") instanceof Map<?,?> fixed) {
                for (var entry : fixed.entrySet()) put(merged, entry.getKey().toString(), entry.getValue());
            }
            if (match.get("requiredArgs") instanceof List<?> required) {
                for (var path : required) {
                    if (!(path instanceof String field)) throw new IllegalArgumentException(MISSING);
                    Object value = merged;
                    for (String part : field.split("\\.", -1))
                        value = value instanceof Map<?,?> map ? map.get(ReadPaths.checkKey(part)) : null;
                    if ((value == null || value instanceof String text && text.isBlank()) && !editable.contains(field))
                        throw new IllegalArgumentException("Missing usage input. Check requiredArgs and ask for the missing condition.");
                }
            }
        }
        if (editable.isEmpty()) merged = new LinkedHashMap<>(ReadArguments.checked(merged, schema));
        return new Bound(merged, usage, inherited);
    }

    @SuppressWarnings("unchecked")
    private static void merge(Map<String,Object> base, Map<?,?> patch, int depth) {
        if (depth > 3 || patch.size() > 24) throw new IllegalArgumentException(MISSING);
        for (var entry : patch.entrySet()) {
            String field = ReadPaths.checkKey(entry.getKey().toString());
            if (entry.getValue() instanceof Map<?,?> nested) {
                var child = base.computeIfAbsent(field, unused -> new LinkedHashMap<>());
                if (!(child instanceof Map)) throw new IllegalArgumentException(MISSING);
                merge((Map<String,Object>)child, nested, depth + 1);
            } else {
                if (base.get(field) instanceof Map || entry.getValue() == null) throw new IllegalArgumentException(MISSING);
                base.put(field, entry.getValue());
            }
        }
    }

    static Map<String,Object> inject(Map<String,Object> base, Map<String,Object> values) {
        var result = new LinkedHashMap<String,Object>();
        merge(result, base, 0);
        values.forEach((path, value) -> put(result, path, value, true));
        return result;
    }

    private static void put(Map<String,Object> args, String path, Object value) {
        put(args, path, value, false);
    }

    @SuppressWarnings("unchecked")
    private static void put(Map<String,Object> args, String path, Object value, boolean binding) {
        String[] parts = path.split("\\.", -1);
        if (parts.length > 4 || value == null) throw new IllegalArgumentException(MISSING);
        for (int i = 0; i < parts.length - 1; i++) {
            var child = args.computeIfAbsent(ReadPaths.checkKey(parts[i]), unused -> new LinkedHashMap<>());
            if (!(child instanceof Map)) throw new IllegalArgumentException(MISSING);
            args = (Map<String,Object>)child;
        }
        Object original = args.putIfAbsent(ReadPaths.checkKey(parts[parts.length - 1]), value);
        if (original == null) return;
        if (binding) throw new IllegalArgumentException("已绑定参数不能重复手填，也不能与用法固定参数冲突。");
        if (Objects.equals(original, value)) return;
        if (original instanceof Number && value instanceof Number
                && new BigDecimal(original.toString()).compareTo(new BigDecimal(value.toString())) == 0) return;
        throw new IllegalArgumentException("The provided arguments conflict with this usage's verified filters. Clarify the scope.");
    }
}
