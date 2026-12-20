package com.enterprise.ai.runtime.sandbox;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;

/** Read the contract carried by the reviewed, pinned manifest, never by a tool argument. */
public record SandboxSkillContract(List<String> required, List<Entry> entrypoints) {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public SandboxSkillContract {
        required = required == null ? List.of() : List.copyOf(required);
        entrypoints = entrypoints == null ? List.of() : List.copyOf(entrypoints);
    }

    public static SandboxSkillContract parse(String packageManifestJson) {
        if (packageManifestJson == null || packageManifestJson.isBlank()) return new SandboxSkillContract(null, null);
        try {
            var manifest = JSON.readTree(packageManifestJson);
            if (!manifest.isObject()) throw new IllegalArgumentException();
            if (!manifest.has("sandbox")) return new SandboxSkillContract(null, null);
            if (!manifest.get("sandbox").isObject()) throw new IllegalArgumentException();
            return JSON.treeToValue(manifest.get("sandbox"), SandboxSkillContract.class);
        } catch (Exception malformed) {
            throw SandboxAdminException.badRequest("Skill 版本的运行契约无效，请重新审核发布");
        }
    }

    public record Entry(String path, List<String> steps, Map<String, String> inputs, Map<String, String> outputs) {
        public Entry {
            if (path == null || path.isBlank()) throw new IllegalArgumentException("path");
            steps = steps == null || steps.isEmpty() ? List.of(path) : List.copyOf(steps);
            inputs = inputs == null ? Map.of() : Map.copyOf(inputs);
            outputs = outputs == null ? Map.of() : Map.copyOf(outputs);
        }
    }
}
