package com.enterprise.ai.runtime.execution.kernel;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Isolated copies of execution variables for parallel branches, iterations, and decoded checkpoints. */
public final class RuntimeContextCopies {

    private static final int MAX_DEPTH = 32;

    private RuntimeContextCopies() {
    }

    /**
     * Copies maps, lists, sets, and arrays recursively so a branch writing {@code var.a.b} never mutates
     * another branch's view. Leaf values and server-owned objects (trusted identity, eval context) are
     * shared by reference.
     */
    public static Map<String, Object> copy(Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (source == null) return copy;
        IdentityHashMap<Object, Object> seen = new IdentityHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            copy.put(entry.getKey(), deepCopyValue(entry.getValue(), 0, seen));
        }
        return copy;
    }

    public static Object deepCopyValue(Object value) {
        if (value == null) return null;
        return deepCopyValue(value, 0, new IdentityHashMap<>());
    }

    private static Object deepCopyValue(Object value, int depth, IdentityHashMap<Object, Object> seen) {
        if (value == null) return null;
        if (depth > MAX_DEPTH && (value instanceof Map<?, ?> || value instanceof List<?>
                || value instanceof Set<?> || value instanceof Object[])) {
            Object prior = seen.get(value);
            if (prior != null) return prior;
            throw new IllegalArgumentException("Workflow context exceeds maximum copy depth");
        }
        if (value instanceof Map<?, ?> map) {
            Object existing = seen.get(value);
            if (existing != null) return existing;
            Map<String, Object> nested = new LinkedHashMap<>();
            seen.put(value, nested);
            map.forEach((key, item) -> nested.put(String.valueOf(key), deepCopyValue(item, depth + 1, seen)));
            return nested;
        }
        if (value instanceof List<?> list) {
            Object existing = seen.get(value);
            if (existing != null) return existing;
            List<Object> nested = new ArrayList<>(list.size());
            seen.put(value, nested);
            for (Object item : list) nested.add(deepCopyValue(item, depth + 1, seen));
            return nested;
        }
        if (value instanceof Set<?> set) {
            Object existing = seen.get(value);
            if (existing != null) return existing;
            Set<Object> nested = new LinkedHashSet<>(Math.max(16, (int) (set.size() / 0.75f) + 1));
            seen.put(value, nested);
            for (Object item : set) nested.add(deepCopyValue(item, depth + 1, seen));
            return nested;
        }
        if (value instanceof byte[] bytes) {
            return bytes.clone();
        }
        if (value instanceof int[] ints) {
            return ints.clone();
        }
        if (value instanceof long[] longs) {
            return longs.clone();
        }
        if (value instanceof double[] doubles) {
            return doubles.clone();
        }
        if (value instanceof boolean[] booleans) {
            return booleans.clone();
        }
        if (value instanceof char[] chars) {
            return chars.clone();
        }
        if (value instanceof float[] floats) {
            return floats.clone();
        }
        if (value instanceof short[] shorts) {
            return shorts.clone();
        }
        if (value instanceof Object[] array) {
            Object existing = seen.get(value);
            if (existing != null) return existing;
            Class<?> componentType = array.getClass().getComponentType();
            Object[] nested = componentType == Object.class
                    ? new Object[array.length]
                    : (Object[]) Array.newInstance(componentType, array.length);
            seen.put(value, nested);
            for (int i = 0; i < array.length; i++) {
                Object copiedItem = deepCopyValue(array[i], depth + 1, seen);
                if (copiedItem != null && !componentType.isInstance(copiedItem)) {
                    Object[] widened = new Object[array.length];
                    System.arraycopy(nested, 0, widened, 0, i);
                    nested = widened;
                    componentType = Object.class;
                    seen.put(value, nested);
                }
                nested[i] = copiedItem;
            }
            return nested;
        }
        return value;
    }
}
