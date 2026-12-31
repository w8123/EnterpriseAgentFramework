package com.enterprise.ai.common.capability;

import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Owner-authorized finite choices. Contains no employee values, user IDs or credentials. */
public record InputDefaultPolicy(String projectCode, String sourceKind, String sourceRef, String environment,
                                 String assetHash, String contractHash, long revision, List<Field> fields) {
    public record Field(String key, String label, List<Object> values, boolean enabled, boolean affectsScope) {}
    public record Selection(String key, String label, Boolean affectsScope) {}
    public record Change(Long revision, String contractHash, List<Selection> fields) {}
    public record Request(String projectCode, String sourceKind, String sourceRef, Change change) {}

    public InputDefaultPolicy enabledOnly() {
        var active = fields.stream().filter(Field::enabled).toList();
        return active.isEmpty() ? null : new InputDefaultPolicy(projectCode, sourceKind, sourceRef, environment,
                assetHash, contractHash, revision, active);
    }

    public static String fingerprint(String... components) {
        var input = new StringBuilder("input-default-v1");
        for (String part : components) input.append(':').append(part.length()).append(':').append(part);
        return InternalServiceHmac.bodySha256Hex(input.toString().getBytes(StandardCharsets.UTF_8));
    }
}
