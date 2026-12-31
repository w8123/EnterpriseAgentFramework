package com.enterprise.ai.control.aicoding.onboarding;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Checkpoint evidence only. The caller must still match exact identities against the current project catalog. */
@Service
@RequiredArgsConstructor
public class OnboardingModuleEvidence {
    private static final Set<String> SKIPPED = Set.of("EXCLUDED", "SKIPPED", "SKIP");
    private final ProjectOnboardingCheckpointMapper checkpoints;
    private final ObjectMapper json;

    public record Hint(String moduleKey, String moduleName, String formalModuleKey,
                       String subjectType, String qualifiedName) {}

    public List<Hint> read(long projectId, String projectCode) {
        if (projectId <= 0 || projectCode == null || projectCode.isBlank()) return List.of();
        var row = checkpoints.selectOne(Wrappers.<ProjectOnboardingCheckpointEntity>lambdaQuery()
                .eq(ProjectOnboardingCheckpointEntity::getProjectId, projectId)
                .eq(ProjectOnboardingCheckpointEntity::getProjectCode, projectCode));
        if (row == null || !Long.valueOf(projectId).equals(row.getProjectId())
                || !projectCode.equals(row.getProjectCode()) || row.getCheckpointJson() == null) return List.of();
        JsonNode root;
        try {
            root = json.readTree(row.getCheckpointJson());
        } catch (JsonProcessingException malformed) {
            return List.of();
        }
        if (root == null || !root.path("modules").isArray()
                || root.has("excludedItems") && !root.path("excludedItems").isArray()
                || root.has("pendingRiskItems") && !root.path("pendingRiskItems").isArray()) return List.of();

        var excluded = new HashSet<String>();
        for (var item : root.path("excludedItems")) excluded.add(text(item, "target"));
        for (var risk : root.path("pendingRiskItems")) {
            if (!"KEEP_WITH_APPROVAL".equals(text(risk, "resolution"))) excluded.add(text(risk, "itemKey"));
        }
        excluded.remove("");

        var seen = new HashSet<String>();
        var duplicate = new HashSet<String>();
        var hints = new LinkedHashSet<Hint>();
        String prefix = projectCode + ":";
        for (var module : root.path("modules")) {
            String key = text(module, "moduleKey");
            String name = text(module, "moduleName");
            if (!seen.add(key)) duplicate.add(key);
            // Discovery defaults selected to true. Only a confirmed selection or an already opened module counts.
            if (key.isEmpty() || name.isEmpty() || !module.path("selected").booleanValue() || skipped(module)
                    || !root.path("selectionConfirmed").booleanValue() && !"OPENED".equals(text(module, "status"))) continue;
            String formal = null;
            if (module.hasNonNull("formalModuleKey")) {
                formal = text(module, "formalModuleKey");
                if (!formal.matches("m_[0-9a-f]{32}")) continue;
            }
            if (module.path("pages").isArray()) {
                for (var page : module.path("pages")) {
                    String pageKey = text(page, "pageKey");
                    if (pageKey.isEmpty() || skipped(page) || excluded.contains(pageKey)
                            || excluded.contains(text(page, "routePattern"))) continue;
                    hints.add(new Hint(key, name, formal, "PAGE", pageKey));
                }
            }
            if (module.path("capabilities").isArray()) {
                for (var method : module.path("capabilities")) {
                    String ref = text(method, "name");
                    String code = ref.startsWith(prefix) ? ref.substring(prefix.length()) : ref;
                    // Never infer a method from the tail of a foreign or multi-part identifier.
                    if (code.isBlank() || code.contains(":") || skipped(method)
                            || excluded.contains(code) || excluded.contains(prefix + code)) continue;
                    hints.add(new Hint(key, name, formal, "BUSINESS_METHOD", prefix + code));
                }
            }
        }
        // Keep distinct module claims for the same resource so the caller can signal the conflict.
        hints.removeIf(hint -> duplicate.contains(hint.moduleKey()));
        return List.copyOf(hints);
    }

    private static boolean skipped(JsonNode item) {
        return SKIPPED.contains(text(item, "status"));
    }

    private static String text(JsonNode node, String field) {
        var value = node.path(field);
        return value.isTextual() ? value.textValue().strip() : "";
    }
}
