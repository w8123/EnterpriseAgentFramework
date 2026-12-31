package com.enterprise.ai.runtime.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Agent-owned memory policy published with each configuration version. Runtime enforces it for
 * session memory, context compaction, and personal-memory tools/reads; Control reads {@link #toMetadata()}
 * from the execute response to observe the active memory policy.
 */
public record RuntimeAgentMemoryPolicy(
        boolean sessionMemoryEnabled,
        int sessionMemoryWindow,
        boolean personalMemoryRead,
        String personalMemoryWrite,
        boolean sessionCompactionEnabled) {

    public static final String WRITE_OFF = "OFF";
    public static final String WRITE_EXPLICIT = "EXPLICIT";
    public static final int DEFAULT_SESSION_WINDOW = 40;
    public static final int MIN_SESSION_WINDOW = 4;
    public static final int MAX_SESSION_WINDOW = 100;
    private static final Set<String> WRITE_MODES = Set.of(WRITE_OFF, WRITE_EXPLICIT);
    private static final ObjectMapper JSON = new ObjectMapper();

    public static final RuntimeAgentMemoryPolicy DEFAULT =
            new RuntimeAgentMemoryPolicy(true, DEFAULT_SESSION_WINDOW, false, WRITE_OFF, false);

    public RuntimeAgentMemoryPolicy(boolean sessionMemoryEnabled,
                                    int sessionMemoryWindow,
                                    boolean personalMemoryRead,
                                    String personalMemoryWrite) {
        this(sessionMemoryEnabled, sessionMemoryWindow, personalMemoryRead, personalMemoryWrite, false);
    }

    public RuntimeAgentMemoryPolicy {
        sessionMemoryWindow = Math.max(MIN_SESSION_WINDOW, Math.min(sessionMemoryWindow, MAX_SESSION_WINDOW));
        personalMemoryWrite = normalizeWrite(personalMemoryWrite);
        sessionCompactionEnabled = sessionMemoryEnabled && sessionCompactionEnabled;
    }

    public static RuntimeAgentMemoryPolicy of(RuntimeAgentConfigSnapshot config) {
        if (config == null) {
            return DEFAULT;
        }
        boolean sessionEnabled = !Boolean.FALSE.equals(config.getSessionMemoryEnabled());
        boolean compaction = sessionEnabled && readSessionCompaction(config.getConfigJson());
        return new RuntimeAgentMemoryPolicy(
                sessionEnabled,
                config.getSessionMemoryWindow() == null ? DEFAULT_SESSION_WINDOW : config.getSessionMemoryWindow(),
                Boolean.TRUE.equals(config.getPersonalMemoryRead()),
                config.getPersonalMemoryWrite(),
                compaction);
    }

    public static boolean readSessionCompaction(String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return false;
        }
        try {
            JsonNode root = JSON.readTree(configJson);
            return root != null && root.path("memory").path("compactionEnabled").asBoolean(false);
        } catch (Exception ignored) {
            return false;
        }
    }

    public static String withSessionCompaction(String configJson, Boolean compactionEnabled) {
        if (compactionEnabled == null) {
            return configJson;
        }
        try {
            ObjectNode root;
            if (configJson == null || configJson.isBlank()) {
                root = JSON.createObjectNode();
            } else {
                JsonNode parsed = JSON.readTree(configJson);
                root = parsed instanceof ObjectNode obj ? obj : JSON.createObjectNode();
            }
            JsonNode existingMemory = root.get("memory");
            ObjectNode memoryNode = existingMemory instanceof ObjectNode obj ? obj : JSON.createObjectNode();
            if (Boolean.TRUE.equals(compactionEnabled)) {
                memoryNode.put("compactionEnabled", true);
                root.set("memory", memoryNode);
            } else {
                memoryNode.remove("compactionEnabled");
                if (memoryNode.isEmpty()) {
                    root.remove("memory");
                } else {
                    root.set("memory", memoryNode);
                }
            }
            return JSON.writeValueAsString(root);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid Agent configJson while updating memory settings", ex);
        }
    }

    /** Unknown or blank modes fail closed. */
    public static String normalizeWrite(String value) {
        if (value == null || value.isBlank()) {
            return WRITE_OFF;
        }
        String mode = value.trim().toUpperCase(Locale.ROOT);
        return WRITE_MODES.contains(mode) ? mode : WRITE_OFF;
    }

    /** Validates a console-submitted write mode instead of silently downgrading it. */
    public static String requireWrite(String value) {
        String mode = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!WRITE_MODES.contains(mode)) {
            throw new IllegalArgumentException("personalMemoryWrite must be one of " + WRITE_MODES);
        }
        return mode;
    }

    public static int requireWindow(int value) {
        if (value < MIN_SESSION_WINDOW || value > MAX_SESSION_WINDOW) {
            throw new IllegalArgumentException("sessionMemoryWindow must be between "
                    + MIN_SESSION_WINDOW + " and " + MAX_SESSION_WINDOW);
        }
        return value;
    }

    public Map<String, Object> toMetadata() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("sessionMemoryEnabled", sessionMemoryEnabled);
        value.put("sessionMemoryWindow", sessionMemoryWindow);
        value.put("sessionCompactionEnabled", sessionCompactionEnabled);
        value.put("personalMemoryRead", personalMemoryRead);
        value.put("personalMemoryWrite", personalMemoryWrite);
        return Map.copyOf(value);
    }
}
