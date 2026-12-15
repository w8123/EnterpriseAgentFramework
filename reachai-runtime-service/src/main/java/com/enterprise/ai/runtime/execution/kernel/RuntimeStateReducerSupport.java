package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.context.WorkflowVariableNamespaces;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Field-level state reducers for merging concurrent branch updates (explicit {@code PARALLEL},
 * {@code DYNAMIC_MAP} Send fan-out, and implicit DAG fan-out) into the parent execution context.
 *
 * <p>Reducers are declared in {@code GraphSpec.stateSchema} either under {@code reducers: { field: "append" }}
 * or JSON-Schema {@code properties.<field>.reducer}. Supported strategies: {@code last_value} (default),
 * {@code append} / {@code concat_list}, {@code add_messages}, {@code sum}, {@code min}, {@code max},
 * and {@code merge_dict} / {@code deep_merge}.</p>
 */
public final class RuntimeStateReducerSupport {

    public static final Set<String> SUPPORTED_REDUCERS = Set.of(
            "last_value",
            "overwrite",
            "append",
            "concat_list",
            "add_messages",
            "sum",
            "min",
            "max",
            "merge_dict",
            "deep_merge");

    private RuntimeStateReducerSupport() {
    }

    public static Map<String, String> extractReducers(GraphSpec graph) {
        if (graph == null || graph.getStateSchema() == null || graph.getStateSchema().isEmpty()) {
            return Map.of();
        }
        return extractReducersFromSchema(graph.getStateSchema());
    }

    public static Map<String, String> extractReducersFromSchema(Map<String, Object> stateSchema) {
        if (stateSchema == null || stateSchema.isEmpty()) {
            return Map.of();
        }
        Map<String, String> reducers = new LinkedHashMap<>();
        if (stateSchema.get("reducers") instanceof Map<?, ?> rawReducers) {
            rawReducers.forEach((k, v) -> {
                String key = normalizeFieldKey(k);
                String strategy = normalizeStrategy(v);
                if (key != null && strategy != null) {
                    reducers.put(key, strategy);
                }
            });
        }
        if (stateSchema.get("properties") instanceof Map<?, ?> props) {
            props.forEach((k, v) -> {
                String key = normalizeFieldKey(k);
                if (key != null && v instanceof Map<?, ?> propSpec) {
                    String strategy = normalizeStrategy(propSpec.get("reducer"));
                    if (strategy != null) {
                        reducers.putIfAbsent(key, strategy);
                    }
                }
            });
        }
        return reducers;
    }

    public static boolean isSupportedReducer(String raw) {
        if (!StringUtils.hasText(raw)) return false;
        return SUPPORTED_REDUCERS.contains(raw.trim().toLowerCase(Locale.ROOT));
    }

    @SuppressWarnings("unchecked")
    static void mergeBranch(GraphSpec graph,
                            Map<String, Object> target,
                            Map<String, Object> baseline,
                            Map<String, Object> branch,
                            Set<String> pathLocalKeys) {
        Map<String, String> reducers = extractReducers(graph);
        boolean hasVarMap = branch.get(WorkflowVariableNamespaces.VAR_ROOT) instanceof Map<?, ?>;
        boolean hasConvMap = branch.get(WorkflowVariableNamespaces.CONVERSATION_ROOT) instanceof Map<?, ?>;
        boolean hasNodeOutputMap = branch.get("nodeOutput") instanceof Map<?, ?>;
        for (Map.Entry<String, Object> entry : branch.entrySet()) {
            String key = entry.getKey();
            if (key == null || pathLocalKeys.contains(key) || key.startsWith("__")) {
                continue;
            }
            if ((hasVarMap && key.startsWith(WorkflowVariableNamespaces.VAR_ROOT + "."))
                    || (hasConvMap && key.startsWith(WorkflowVariableNamespaces.CONVERSATION_ROOT + "."))
                    || (hasNodeOutputMap && key.startsWith("nodeOutput."))) {
                continue;
            }
            Object value = entry.getValue();
            Object before = baseline.get(key);
            if (baseline.containsKey(key) && Objects.equals(before, value)) {
                continue;
            }
            if (value instanceof Map<?, ?> branchMap
                    && ("nodeOutput".equals(key) || "var".equals(key) || "params".equals(key)
                    || WorkflowVariableNamespaces.CONVERSATION_ROOT.equals(key))) {
                Map<?, ?> beforeMap = before instanceof Map<?, ?> map ? map : Map.of();
                if (before instanceof Map<?, ?> && !(target.get(key) instanceof Map<?, ?>)) {
                    target.put(key, value);
                    continue;
                }
                Map<String, Object> current = target.get(key) instanceof Map<?, ?> live
                        ? new LinkedHashMap<>((Map<String, Object>) live) : new LinkedHashMap<>();
                boolean applyFieldReducers = "var".equals(key)
                        || WorkflowVariableNamespaces.CONVERSATION_ROOT.equals(key);
                mergeNamespaceFields(current, beforeMap, branchMap, applyFieldReducers ? reducers : Map.of(), key);
                target.put(key, current);
                if ("var".equals(key) || WorkflowVariableNamespaces.CONVERSATION_ROOT.equals(key)
                        || "nodeOutput".equals(key)) {
                    syncFlattenedNamespace(target, key, current);
                }
                continue;
            }
            String topReducer = reducers.get(key);
            if (topReducer == null && key.startsWith(WorkflowVariableNamespaces.VAR_ROOT + ".")) {
                topReducer = reducers.get(key.substring(WorkflowVariableNamespaces.VAR_ROOT.length() + 1));
            }
            if (topReducer != null) {
                target.put(key, applyReducer(topReducer, target.get(key), before, value));
            } else {
                target.put(key, value);
            }
        }
    }

    private static void syncFlattenedNamespace(Map<String, Object> target,
                                               String namespace,
                                               Map<String, Object> namespaceMap) {
        String prefix = namespace + ".";
        target.keySet().removeIf(k -> k != null && k.startsWith(prefix));
        flattenInto(target, namespace, namespaceMap);
    }

    private static void flattenInto(Map<String, Object> target, String prefix, Map<?, ?> map) {
        map.forEach((rawKey, value) -> {
            if (rawKey == null) return;
            String path = prefix + "." + rawKey;
            target.put(path, value);
            if (value instanceof Map<?, ?> nested) {
                flattenInto(target, path, nested);
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void mergeNamespaceFields(Map<String, Object> target,
                                             Map<?, ?> baseline,
                                             Map<?, ?> branch,
                                             Map<String, String> reducers,
                                             String namespace) {
        branch.forEach((rawKey, branchVal) -> {
            if (rawKey == null) return;
            String name = String.valueOf(rawKey);
            Object before = baseline.get(name);
            if (baseline.containsKey(name) && Objects.equals(before, branchVal)) {
                return;
            }
            String fullPath = namespace + "." + name;
            String reducer = reducers.get(fullPath);
            if (reducer == null) {
                int dot = fullPath.indexOf('.');
                if (dot > 0 && dot + 1 < fullPath.length()) {
                    reducer = reducers.get(fullPath.substring(dot + 1));
                }
            }
            if (reducer == null && namespace.indexOf('.') < 0) {
                reducer = reducers.get(name);
            }
            if (reducer != null && !"last_value".equals(reducer) && !"overwrite".equals(reducer)) {
                target.put(name, applyReducer(reducer, target.get(name), before, branchVal));
                return;
            }
            if (branchVal instanceof Map<?, ?> nested
                    && (!(before instanceof Map<?, ?>) || target.get(name) instanceof Map<?, ?>)) {
                Map<?, ?> previous = before instanceof Map<?, ?> map ? map : Map.of();
                Map<String, Object> copy = target.get(name) instanceof Map<?, ?> current
                        ? new LinkedHashMap<>((Map<String, Object>) current) : new LinkedHashMap<>();
                mergeNamespaceFields(copy, previous, nested, reducers, fullPath);
                target.put(name, copy);
            } else {
                target.put(name, branchVal);
            }
        });
    }

    public static Object applyReducer(String strategy, Object currentTarget, Object baselineVal, Object branchVal) {
        return switch (strategy) {
            case "append", "concat_list" -> reduceAppendList(currentTarget, baselineVal, branchVal);
            case "add_messages" -> reduceAddMessages(currentTarget, baselineVal, branchVal);
            case "sum" -> reduceSum(currentTarget, baselineVal, branchVal);
            case "min" -> reduceMinMax(currentTarget, branchVal, true);
            case "max" -> reduceMinMax(currentTarget, branchVal, false);
            case "merge_dict", "deep_merge" -> reduceDeepMerge(currentTarget, baselineVal, branchVal);
            default -> branchVal;
        };
    }

    private static List<Object> reduceAppendList(Object currentTarget, Object baselineVal, Object branchVal) {
        List<Object> baseList = toList(baselineVal);
        List<Object> targetList = currentTarget instanceof Collection<?>
                ? new ArrayList<>((Collection<?>) currentTarget)
                : new ArrayList<>(baseList);
        List<Object> additions = extractBranchListDelta(baseList, branchVal);
        targetList.addAll(additions);
        return targetList;
    }

    private static List<Object> reduceAddMessages(Object currentTarget, Object baselineVal, Object branchVal) {
        List<Object> baseList = toList(baselineVal);
        List<Object> targetList = currentTarget instanceof Collection<?>
                ? new ArrayList<>((Collection<?>) currentTarget)
                : new ArrayList<>(baseList);
        List<Object> additions = extractBranchListDelta(baseList, branchVal);
        for (Object msg : additions) {
            String msgId = extractMessageId(msg);
            if (msgId != null) {
                int existingIdx = findMessageIndexById(targetList, msgId);
                if (existingIdx >= 0) {
                    targetList.set(existingIdx, msg);
                    continue;
                }
            }
            targetList.add(msg);
        }
        return targetList;
    }

    private static List<Object> extractBranchListDelta(List<Object> baseList, Object branchVal) {
        if (branchVal == null) {
            return List.of();
        }
        if (branchVal instanceof Collection<?> col) {
            List<Object> branchList = new ArrayList<>(col);
            if (!baseList.isEmpty() && branchList.size() >= baseList.size()) {
                boolean prefixMatches = true;
                for (int i = 0; i < baseList.size(); i++) {
                    if (!Objects.equals(baseList.get(i), branchList.get(i))) {
                        prefixMatches = false;
                        break;
                    }
                }
                if (prefixMatches) {
                    return branchList.subList(baseList.size(), branchList.size());
                }
            }
            return branchList;
        }
        return List.of(branchVal);
    }

    private static Number reduceSum(Object currentTarget, Object baselineVal, Object branchVal) {
        double baseNum = toDouble(baselineVal, 0.0);
        double curNum = currentTarget != null ? toDouble(currentTarget, baseNum) : baseNum;
        double branchNum = toDouble(branchVal, 0.0);
        // If baseline had a numeric value and branch incremented/modified it, accumulate the delta;
        // if baseline was null, accumulate branchNum directly.
        double delta = baselineVal instanceof Number ? (branchNum - baseNum) : branchNum;
        double next = curNum + delta;
        if (Double.isFinite(next) && next == Math.rint(next)
                && !(currentTarget instanceof Double || currentTarget instanceof Float
                || branchVal instanceof Double || branchVal instanceof Float)) {
            return Long.valueOf((long) next);
        }
        return Double.valueOf(next);
    }

    private static Object reduceMinMax(Object currentTarget, Object branchVal, boolean isMin) {
        if (branchVal == null) return currentTarget;
        if (currentTarget == null) return branchVal;
        double cur = toDouble(currentTarget, Double.NaN);
        double br = toDouble(branchVal, Double.NaN);
        if (Double.isNaN(cur) || Double.isNaN(br)) {
            return branchVal;
        }
        boolean takeBranch = isMin ? br < cur : br > cur;
        return takeBranch ? branchVal : currentTarget;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> reduceDeepMerge(Object currentTarget, Object baselineVal, Object branchVal) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (currentTarget instanceof Map<?, ?> curMap) {
            curMap.forEach((k, v) -> {
                if (k != null) result.put(String.valueOf(k), v);
            });
        } else if (baselineVal instanceof Map<?, ?> baseMap) {
            baseMap.forEach((k, v) -> {
                if (k != null) result.put(String.valueOf(k), v);
            });
        }
        if (branchVal instanceof Map<?, ?> brMap) {
            Map<?, ?> baseMap = baselineVal instanceof Map<?, ?> m ? m : Map.of();
            brMap.forEach((k, v) -> {
                if (k == null) return;
                String key = String.valueOf(k);
                if (baseMap.containsKey(key) && Objects.equals(baseMap.get(key), v)) {
                    return;
                }
                if (v instanceof Map<?, ?> && result.get(key) instanceof Map<?, ?>) {
                    result.put(key, reduceDeepMerge(result.get(key), baseMap.get(key), v));
                } else {
                    result.put(key, v);
                }
            });
        }
        return result;
    }

    private static List<Object> toList(Object raw) {
        if (raw instanceof Collection<?> col) {
            return new ArrayList<>(col);
        }
        return List.of();
    }

    private static String extractMessageId(Object msg) {
        if (msg instanceof Map<?, ?> map) {
            Object id = map.get("id");
            if (id != null && StringUtils.hasText(String.valueOf(id))) {
                return String.valueOf(id).trim();
            }
        }
        return null;
    }

    private static int findMessageIndexById(List<Object> list, String id) {
        for (int i = 0; i < list.size(); i++) {
            if (id.equals(extractMessageId(list.get(i)))) {
                return i;
            }
        }
        return -1;
    }

    private static double toDouble(Object val, double fallback) {
        if (val instanceof Number n) return n.doubleValue();
        if (val == null) return fallback;
        try {
            return Double.parseDouble(String.valueOf(val).trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String normalizeFieldKey(Object raw) {
        if (raw == null) return null;
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    private static String normalizeStrategy(Object raw) {
        if (raw == null) return null;
        String s = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        return SUPPORTED_REDUCERS.contains(s) ? s : null;
    }
}
