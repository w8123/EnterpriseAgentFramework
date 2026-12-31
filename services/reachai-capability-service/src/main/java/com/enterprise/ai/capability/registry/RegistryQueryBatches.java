package com.enterprise.ai.capability.registry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;

/** Keep IN lists small on databases with bounded parameter counts, including DM. */
public final class RegistryQueryBatches {
    private static final int SIZE = 400;

    private RegistryQueryBatches() { }

    public static <K> List<List<K>> chunks(Collection<K> keys) {
        List<K> list = new ArrayList<>(keys);
        List<List<K>> chunks = new ArrayList<>();
        for (int start = 0; start < list.size(); start += SIZE) {
            chunks.add(list.subList(start, Math.min(start + SIZE, list.size())));
        }
        return chunks;
    }

    public static <K, T> List<T> load(Collection<K> keys, Function<List<K>, List<T>> query) {
        List<T> result = new ArrayList<>();
        for (var chunk : chunks(keys)) result.addAll(query.apply(chunk));
        return result;
    }
}
