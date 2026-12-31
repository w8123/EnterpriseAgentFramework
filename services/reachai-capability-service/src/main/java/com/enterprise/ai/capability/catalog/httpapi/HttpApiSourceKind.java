package com.enterprise.ai.capability.catalog.httpapi;

/** Project HTTP inventory producers. */
public enum HttpApiSourceKind {
    STARTER_MVC,
    OPENAPI_SCAN,
    /** Entered by a person (form / pasted curl) or uploaded by their AI tool over MCP. */
    MANUAL;

    static boolean supported(String kind) {
        return STARTER_MVC.name().equals(kind) || OPENAPI_SCAN.name().equals(kind) || MANUAL.name().equals(kind);
    }

    static boolean validKey(String key) {
        return key != null && !key.isBlank() && !key.trim().regionMatches(true, 0, "market:", 0, 7);
    }
}
