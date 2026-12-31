package com.enterprise.ai.model.catalog;

public class ModelCatalogSyncException extends RuntimeException {

    private final String code;
    private final boolean retriable;

    public ModelCatalogSyncException(String code, String message, boolean retriable) {
        super(message);
        this.code = code;
        this.retriable = retriable;
    }

    public ModelCatalogSyncException(String code, String message, boolean retriable, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.retriable = retriable;
    }

    static String safeMessage(Throwable error, int limit) {
        String value = error.getMessage();
        if (value == null || value.isBlank()) value = error.getClass().getSimpleName();
        String safe = value.replaceAll(
                "(?i)(api[_-]?key|authorization|bearer)\\s*[:=]?\\s*(?:bearer\\s+)?[^\\s,;]+", "$1=[REDACTED]");
        return safe.length() <= limit ? safe : safe.substring(0, limit);
    }

    public String code() {
        return code;
    }

    public boolean retriable() {
        return retriable;
    }
}
