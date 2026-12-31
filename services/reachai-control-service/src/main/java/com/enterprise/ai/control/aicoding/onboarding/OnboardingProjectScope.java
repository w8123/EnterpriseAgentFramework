package com.enterprise.ai.control.aicoding.onboarding;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

import static com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.*;

/** Stable, source-based pilot recommendations shared by incoming reports and the console. */
final class OnboardingProjectScope {
    private OnboardingProjectScope() {}

    static void applyScaleRecommendations(ArrayNode modules,
                                           boolean selectionAlreadyConfirmed,
                                           boolean callerExplicitSubset) {
        if (modules == null || modules.isEmpty()) {
            return;
        }
        int totalModules = modules.size();
        int totalPages = 0;
        int totalCaps = 0;
        for (JsonNode mod : modules) {
            totalPages += mod.path("pages").size();
            totalCaps += mod.path("capabilities").size();
        }
        boolean large = isLargeProject(totalModules, totalPages, totalCaps);
        Set<String> recommendedKeys = large
                ? computeRecommendedPilotKeys(modules, callerExplicitSubset)
                : collectAllModuleKeys(modules);

        for (JsonNode node : modules) {
            if (!(node instanceof ObjectNode mod)) continue;
            String key = text(mod.get("moduleKey"));
            boolean rec = recommendedKeys.contains(key);
            mod.put("recommended", rec);
            if (!selectionAlreadyConfirmed && large && !callerExplicitSubset && !"OPENED".equals(text(mod.get("status")))) {
                mod.put("selected", rec);
            }
        }
    }

    private static boolean isLargeProject(int totalModules, int totalPages, int totalCapabilities) {
        return totalModules > SMALL_PROJECT_MAX_MODULES
                || totalPages > SMALL_PROJECT_MAX_PAGES
                || totalCapabilities > SMALL_PROJECT_MAX_CAPABILITIES;
    }

    private static Set<String> collectAllModuleKeys(ArrayNode modules) {
        Set<String> keys = new LinkedHashSet<>();
        for (JsonNode mod : modules) {
            String k = text(mod.get("moduleKey"));
            if (!k.isEmpty()) keys.add(k);
        }
        return keys;
    }

    private static Set<String> computeRecommendedPilotKeys(ArrayNode modules, boolean honorExplicitSelection) {
        Set<String> picked = new LinkedHashSet<>();
        if (honorExplicitSelection) {
            for (JsonNode mod : modules) {
                if (mod.path("selected").asBoolean(false)) {
                    String k = text(mod.get("moduleKey"));
                    if (!k.isEmpty()) picked.add(k);
                }
            }
            if (!picked.isEmpty()) return picked;
        }
        for (JsonNode mod : modules) {
            if (mod.path("recommended").asBoolean(false)) {
                String k = text(mod.get("moduleKey"));
                if (!k.isEmpty()) picked.add(k);
            }
        }
        if (!picked.isEmpty()) return picked;

        // Deterministically pick 2–3 core modules prioritizing non-empty read-friendly modules within pilot budget
        List<ObjectNode> ranked = new ArrayList<>();
        for (JsonNode mod : modules) {
            if (mod instanceof ObjectNode obj) ranked.add(obj);
        }
        ranked.sort((a, b) -> {
            int scoreA = pilotScore(a);
            int scoreB = pilotScore(b);
            return Integer.compare(scoreB, scoreA);
        });
        int usedPages = 0;
        int usedCaps = 0;
        for (ObjectNode mod : ranked) {
            if (picked.size() >= LARGE_PROJECT_PILOT_TARGET_MODULES) break;
            int p = mod.path("pages").size();
            int c = mod.path("capabilities").size();
            if (!picked.isEmpty()
                    && (usedPages + p > LARGE_PROJECT_PILOT_MAX_PAGES || usedCaps + c > LARGE_PROJECT_PILOT_MAX_CAPABILITIES)) {
                continue;
            }
            String k = text(mod.get("moduleKey"));
            if (!k.isEmpty()) {
                picked.add(k);
                usedPages += p;
                usedCaps += c;
            }
        }
        if (picked.isEmpty() && !ranked.isEmpty()) {
            String firstKey = text(ranked.get(0).get("moduleKey"));
            if (!firstKey.isEmpty()) picked.add(firstKey);
        }
        return picked;
    }

    private static int pilotScore(ObjectNode mod) {
        int pages = mod.path("pages").size();
        int caps = mod.path("capabilities").size();
        int readCaps = 0;
        int writeCaps = 0;
        for (JsonNode cap : mod.path("capabilities")) {
            String se = text(cap.get("sideEffect"));
            if ("WRITE".equalsIgnoreCase(se) || "IRREVERSIBLE".equalsIgnoreCase(se)) {
                writeCaps++;
            } else {
                readCaps++;
            }
        }
        int score = 0;
        if (pages > 0 && caps > 0) score += 30;
        else if (pages > 0 || caps > 0) score += 10;
        score += Math.min(readCaps, 6) * 4;
        score -= Math.min(writeCaps, 6);
        if (pages > LARGE_PROJECT_PILOT_MAX_PAGES || caps > LARGE_PROJECT_PILOT_MAX_CAPABILITIES) score -= 25;
        return score;
    }

    static Map<String, Object> buildScopeGuidance(ObjectNode root, List<Map<String, Object>> modules) {
        int totalModules = modules.size();
        int totalPages = 0;
        int totalCaps = 0;
        int selectedModules = 0;
        int openedModules = 0;
        int queuedModules = 0;
        int remainingModules = 0;
        int remainingPages = 0;
        int remainingCaps = 0;
        List<String> recommendedKeys = new ArrayList<>();

        for (Map<String, Object> mod : modules) {
            int pCount = mod.get("pages") instanceof List<?> l ? l.size() : (int) mod.getOrDefault("pageCount", 0);
            int cCount = mod.get("capabilities") instanceof List<?> l ? l.size() : (int) mod.getOrDefault("capabilityCount", 0);
            totalPages += pCount;
            totalCaps += cCount;
            boolean sel = Boolean.TRUE.equals(mod.get("selected"));
            String st = String.valueOf(mod.getOrDefault("status", "DISCOVERED"));
            if (Boolean.TRUE.equals(mod.get("recommended"))) {
                Object mk = mod.get("moduleKey");
                if (mk != null) recommendedKeys.add(String.valueOf(mk));
            }
            if (sel) {
                selectedModules++;
                if ("OPENED".equals(st)) {
                    openedModules++;
                } else if (!"DONE".equals(st)) {
                    queuedModules++;
                }
            } else {
                remainingModules++;
                remainingPages += pCount;
                remainingCaps += cCount;
            }
        }
        boolean large = isLargeProject(totalModules, totalPages, totalCaps);
        if (recommendedKeys.isEmpty() && !modules.isEmpty()) {
            ArrayNode modArr = root.withArray("modules");
            recommendedKeys.addAll(large ? computeRecommendedPilotKeys(modArr, false) : collectAllModuleKeys(modArr));
        }

        String summary;
        if (totalModules == 0) {
            summary = "等待扫描识别系统业务模块。";
        } else if (root.path("selectionConfirmed").asBoolean()) {
            summary = String.format("接入范围已确认，共选中 %d 个模块，其中 %d 个已开放。其余 %d 个模块仅保留扫描结果。",
                    selectedModules, openedModules, remainingModules);
        } else if (!large) {
            summary = String.format("小项目（共 %d 个核心模块 · %d 张页面 · %d 个接口，在 %d 模块 / %d 页面 / %d 接口阈值内）：建议本次一次完成全量接入。",
                    totalModules, totalPages, totalCaps,
                    SMALL_PROJECT_MAX_MODULES, SMALL_PROJECT_MAX_PAGES, SMALL_PROJECT_MAX_CAPABILITIES);
        } else {
            summary = String.format("大项目（共 %d 个核心模块 · %d 张页面 · %d 个接口）：按源代码核对所选模块的完整操作清单，建议首批接入 %d 个核心模块跑通闭环，其余模块暂不生成代码（页面展示为「未接入」），后续可随时分批继续接入。",
                    totalModules, totalPages, totalCaps, recommendedKeys.size());
        }

        Map<String, Object> thresholds = new LinkedHashMap<>();
        thresholds.put("maxModules", SMALL_PROJECT_MAX_MODULES);
        thresholds.put("maxPages", SMALL_PROJECT_MAX_PAGES);
        thresholds.put("maxCapabilities", SMALL_PROJECT_MAX_CAPABILITIES);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("projectScale", large ? "LARGE" : "SMALL");
        out.put("recommendedMode", large ? "PILOT_INCREMENTAL" : "FULL");
        out.put("backendCapabilityMode", BACKEND_CAPABILITY_MODE_ANNOTATION);
        out.put("thresholds", thresholds);
        out.put("totalModules", totalModules);
        out.put("totalPages", totalPages);
        out.put("totalCapabilities", totalCaps);
        out.put("selectedModulesCount", selectedModules);
        out.put("openedModulesCount", openedModules);
        out.put("queuedModulesCount", queuedModules);
        out.put("remainingModulesCount", remainingModules);
        out.put("remainingPagesCount", remainingPages);
        out.put("remainingCapabilitiesCount", remainingCaps);
        out.put("recommendedModuleKeys", recommendedKeys);
        out.put("incrementalRound", root.path("incrementalRound").asInt(0));
        out.put("summary", summary);
        return out;
    }

}
