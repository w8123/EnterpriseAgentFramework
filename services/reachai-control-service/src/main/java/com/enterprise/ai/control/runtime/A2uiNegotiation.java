package com.enterprise.ai.control.runtime;

import java.util.Map;

/** A local marker that cannot be constructed from a JSON value in an execution body. */
public enum A2uiNegotiation {
    V1;

    static final String KEY = "a2uiVersion";
    public static final String VERSION = "1.0";

    public static void declare(Map<String, Object> body, Object requested) {
        body.remove(KEY);
        if (VERSION.equals(requested)) body.put(KEY, V1);
    }

    static final String CAPABILITIES = "a2uiCapabilities";
    public static final String BASIC = "https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json";
    public static final String RESULTS = "urn:reachai:result-view:1";
    public static final String TYPED_INPUT = "urn:reachai:typed-input:1";

    public static void declare(Map<String,Object> body, Object requested, Object capabilities) {
        body.remove(CAPABILITIES);
        declare(body, requested);
        if (body.get(KEY) != V1 || capabilities == null) return;
        if (!(capabilities instanceof Map<?,?> caps) || !(caps.get("catalogs") instanceof java.util.List<?> catalogs)
                || catalogs.size() > 8 || !catalogs.contains(BASIC)) {
            body.remove(KEY);
            return;
        }
        boolean typed = catalogs.contains(TYPED_INPUT);
        java.util.List<String> safe = java.util.List.of();
        if (catalogs.contains(RESULTS) && caps.get("components") instanceof java.util.List<?> keys && keys.size() <= 32) {
            safe = keys.stream().filter(String.class::isInstance).map(String.class::cast)
                    .filter(k -> k.length() <= 80 && k.matches("[a-zA-Z][a-zA-Z0-9_-]*(?:[.][a-zA-Z][a-zA-Z0-9_-]*)+"))
                    .distinct().toList();
        }
        if (typed || !safe.isEmpty()) body.put(CAPABILITIES, new PresentationOnly(safe, typed));
    }

    record PresentationOnly(java.util.List<String> components, boolean typedInput) {}

    public static boolean isInputId(Object value) {
        return value instanceof String id && id.matches("aui_[0-9a-f]{32}");
    }

    /** Only route pending work. Runtime still requires the original session, owner and pinned version. */
    static boolean continuesInput(Map<String, Object> body, boolean activeInputLookup) {
        return isInputId(body.get("interactionId")) && (activeInputLookup
                || (body.get("uiSubmit") instanceof Map<?, ?> submission
                && ("submit".equals(submission.get("action")) || "cancel".equals(submission.get("action")))));
    }
}
