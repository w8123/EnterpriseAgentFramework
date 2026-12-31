package com.enterprise.ai.model.instance;

import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.model.runtime.UpstreamModel;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** Process-local live declarations. Isolate credentials, never retain plaintext or trust client flags. */
@Component
public class ProviderCapabilityCache {
    private record Snapshot(long expires, Map<String,Map<String,Object>> models) {}
    private final Map<String,Snapshot> entries = new LinkedHashMap<>();
    private final ModelInstanceRuntimeCache runtimes;

    public ProviderCapabilityCache(ModelInstanceRuntimeCache runtimes) { this.runtimes = runtimes; }

    private static String key(String provider, Map<String,Object> connection) {
        var canonical = new StringBuilder();
        var account = ConnectionConfigSupport.accountOnly(connection);
        for (String field : List.of("baseUrl","apiKey","authHeader","authPrefix")) {
            String value = Objects.toString(account.get(field), "");
            canonical.append(value.length()).append(':').append(value);
        }
        return provider + "/" + InternalServiceHmac.bodySha256Hex(
                canonical.toString().getBytes(StandardCharsets.UTF_8));
    }

    public void remember(String provider, Map<String,Object> connection, List<UpstreamModel> models) {
        Map<String,Map<String,Object>> data = new HashMap<>();
        for (var model : models) {
            if (!model.metadata().isEmpty() && model.id().length() <= 256)
                data.put(model.id(), model.metadata());
        }
        String key = key(provider, connection);
        synchronized (entries) {
            if (data.isEmpty() && !entries.containsKey(key)) return;
            entries.remove(key);
            if (entries.size() >= 128) entries.remove(entries.keySet().iterator().next());
            entries.put(key, new Snapshot(System.currentTimeMillis() + Duration.ofHours(26).toMillis(), data));
        }
        runtimes.invalidateAll();
    }

    public Map<String,Object> lookup(String provider, Map<String,Object> connection, String model) {
        String key = key(provider, connection);
        synchronized (entries) {
            Snapshot snapshot = entries.get(key);
            if (snapshot == null || snapshot.expires() <= System.currentTimeMillis()) return Map.of();
            return snapshot.models().getOrDefault(model, Map.of());
        }
    }
}
