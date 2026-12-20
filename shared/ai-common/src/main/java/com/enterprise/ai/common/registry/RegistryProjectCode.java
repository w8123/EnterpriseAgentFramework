package com.enterprise.ai.common.registry;

import java.util.Locale;

/** The project code used for both SDK enrollment permissions and registry persistence. */
public final class RegistryProjectCode {
    private RegistryProjectCode() {
    }

    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("projectCode is required");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]+", "-")
                .replaceAll("-+", "-")
                .replaceAll("^-|-$", "");
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("projectCode is invalid");
        }
        if (normalized.length() > 96) {
            throw new IllegalArgumentException("projectCode must not exceed 96 characters");
        }
        return normalized;
    }
}
