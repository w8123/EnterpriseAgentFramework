package com.enterprise.ai.runtime.model;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** The published default remains model_instance_id. Only the selectable scope lives in config_json. */
public record AgentModelSelection(Mode mode, List<String> modelInstanceIds, boolean vision) {
    public enum Mode { FIXED, LIMITED, ALL }
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> FIELDS = Set.of("mode", "modelInstanceIds");

    /** Absence leaves routing to the model instance. An explicit FIXED policy pins its primary. */
    public static Optional<AgentModelSelection> read(String json) {
        if (json == null || json.isBlank()) return Optional.empty();
        try {
            JsonNode root = JSON.readTree(json);
            if (root == null || !root.isObject()) throw invalid();
            if (!root.has("modelSelection")) return Optional.empty();
            JsonNode selection = root.get("modelSelection");
            if (!selection.isObject() || !selection.path("mode").isTextual()) throw invalid();
            selection.fieldNames().forEachRemaining(key -> { if (!FIELDS.contains(key)) throw invalid(); });
            Mode mode;
            try {
                mode = Mode.valueOf(selection.get("mode").textValue());
            } catch (IllegalArgumentException unknown) {
                throw invalid();
            }
            if (mode != Mode.FIXED && (!root.path("engineProfile").asText("").isBlank() || root.has("sdkModelAlias")))
                throw new IllegalArgumentException("已绑定主引擎或 SDK 模型的智能体仅支持固定模型");
            var ids = new LinkedHashSet<String>();
            JsonNode entries = selection.path("modelInstanceIds");
            if (!entries.isMissingNode()) {
                if (!entries.isArray()) throw invalid();
                for (var item : entries) {
                    if (!validId(item.textValue()) || !ids.add(item.textValue())) throw invalid();
                }
            }
            if (mode == Mode.LIMITED && ids.size() < 2)
                throw new IllegalArgumentException("限定模型时，请至少选择两个不同的对话模型");
            if (mode != Mode.LIMITED && !ids.isEmpty()) throw invalid();
            JsonNode sandbox = root.path("sandbox");
            boolean vision = sandbox.path("enabled").asBoolean() && sandbox.path("readFiles").asBoolean()
                    && sandbox.path("visionEnabled").asBoolean();
            return Optional.of(new AgentModelSelection(mode, List.copyOf(ids), vision));
        } catch (java.io.IOException malformed) {
            throw invalid();
        }
    }

    public static Optional<AgentModelSelection> read(String json, String defaultId) {
        var selection = read(json);
        selection.ifPresent(policy -> policy.validateDefault(defaultId));
        return selection;
    }

    private void validateDefault(String id) {
        if (mode == Mode.LIMITED && (id == null || !modelInstanceIds.contains(id)))
            throw new IllegalArgumentException("默认模型必须包含在限定的模型列表中");
        if (id != null && !id.isBlank() && !validId(id)) throw invalid();
    }

    public boolean allows(String primary, String id) {
        return validId(id) && switch (mode) {
            case FIXED -> id.equals(primary);
            case LIMITED -> modelInstanceIds.contains(id);
            case ALL -> true;
        };
    }

    public static boolean validId(String id) {
        return id != null && !id.isBlank() && id.length() <= 64 && id.equals(id.strip())
                && id.chars().noneMatch(Character::isISOControl);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("智能体模型选择配置无效，请核对模式和模型列表");
    }
}
