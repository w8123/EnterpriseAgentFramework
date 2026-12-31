package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitRecordContract;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

import static com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.*;
import static com.enterprise.ai.control.mcp.application.port.McpPlatformOnboardingCheckpointPort.MAX_OPERATIONS_PER_PROJECT;

/** Only the user-approved module bindings and decisions in the prior snapshot are authoritative. */
record OnboardingReport(ObjectMapper objectMapper) {
    void merge(ObjectNode root, Map<String, Object> command) {
        // Compact repo context (tech stack, directories, test command - strictly checked for secrets)
        if (command.get("repoContext") instanceof Map<?, ?> repoMap) {
            ObjectNode repoNode = root.withObject("/repoContext");
            copyCleanField(repoMap, repoNode, "techStack", 120);
            copyCleanField(repoMap, repoNode, "backendDir", 260);
            copyCleanField(repoMap, repoNode, "frontendDir", 260);
            copyCleanField(repoMap, repoNode, "verifyCommand", 300);
            copyCleanField(repoMap, repoNode, "breakpointNote", 400);
        }

        // Merge reported modules while preserving existing human selection and already OPENED modules
        if (command.get("modules") instanceof List<?> rawModules) {
            if (rawModules.size() > MAX_MODULES) {
                throw new IllegalArgumentException("单项目业务模块数量上限为 " + MAX_MODULES);
            }
            Map<String, JsonNode> previousByKey = new LinkedHashMap<>();
            for (JsonNode prev : root.path("modules")) {
                String k = text(prev.get("moduleKey"));
                if (!k.isEmpty()) previousByKey.put(k, prev);
            }
            boolean selectionAlreadyConfirmed = root.path("selectionConfirmed").asBoolean(false);
            ArrayNode nextModules = objectMapper.createArrayNode();
            Set<String> seenKeys = new LinkedHashSet<>();
            boolean anyExplicitTrue = false;
            boolean anyExplicitFalse = false;
            int operationCount = 0;
            for (Object item : rawModules) {
                if (!(item instanceof Map<?, ?> modMap)) {
                    throw new IllegalArgumentException("modules[] 必须是对象");
                }
                if (modMap.get("selected") instanceof Boolean explicitSel) {
                    if (explicitSel) anyExplicitTrue = true;
                    else anyExplicitFalse = true;
                }
                ObjectNode normalized = normalizeModuleNode(modMap, previousByKey, selectionAlreadyConfirmed);
                if (!seenKeys.add(text(normalized.get("moduleKey")))) {
                    throw new IllegalArgumentException("模块编码重复");
                }
                operationCount = countOperations(operationCount, normalized);
                nextModules.add(normalized);
            }
            // An incremental report is a patch. Omitting a module cannot erase a gap.
            for (var entry : previousByKey.entrySet()) {
                if (seenKeys.contains(entry.getKey())) continue;
                operationCount = countOperations(operationCount, entry.getValue());
                nextModules.add(entry.getValue().deepCopy());
            }
            if (nextModules.size() > MAX_MODULES) throw new IllegalArgumentException("合并后的模块数量超限");
            OnboardingProjectScope.applyScaleRecommendations(nextModules, selectionAlreadyConfirmed, anyExplicitTrue && anyExplicitFalse);
            root.set("modules", nextModules);
        }

        // Merge excluded system/high-risk items
        if (command.get("excludedItems") instanceof List<?> rawExcluded) {
            ArrayNode exArr = objectMapper.createArrayNode();
            int limit = Math.min(rawExcluded.size(), 60);
            for (int i = 0; i < limit; i++) {
                if (rawExcluded.get(i) instanceof Map<?, ?> exMap) {
                    ObjectNode ex = objectMapper.createObjectNode();
                    ex.put("target", ProjectRetrofitRecordContract.requireCleanText("excludedItems.target", stringOrNull(exMap.get("target")), 200));
                    String title = ProjectRetrofitRecordContract.optionalCleanText("excludedItems.title", stringOrNull(exMap.get("title")), 160);
                    if (title != null) ex.put("title", title);
                    String category = ProjectRetrofitRecordContract.optionalCleanText("excludedItems.category", stringOrNull(exMap.get("category")), 64);
                    if (category != null) ex.put("category", category);
                    ex.put("reason", ProjectRetrofitRecordContract.requireCleanText("excludedItems.reason", stringOrNull(exMap.get("reason")), 400));
                    exArr.add(ex);
                }
            }
            root.set("excludedItems", exArr);
        }

        if (command.containsKey("pendingRiskItems")) mergePendingRisks(root, command.get("pendingRiskItems"));

        // Optional explicit work queue items
        if (command.get("queueItems") instanceof List<?> rawQueue) {
            ArrayNode qArr = objectMapper.createArrayNode();
            int limit = Math.min(rawQueue.size(), 30);
            for (int i = 0; i < limit; i++) {
                if (rawQueue.get(i) instanceof Map<?, ?> qMap) {
                    ObjectNode qNode = objectMapper.createObjectNode();
                    qNode.put("title", ProjectRetrofitRecordContract.requireCleanText("queueItems.title", stringOrNull(qMap.get("title")), 160));
                    String st = stringOrNull(qMap.get("status"));
                    qNode.put("status", st == null ? "TODO" : st.toUpperCase(Locale.ROOT));
                    String meta = ProjectRetrofitRecordContract.optionalCleanText("queueItems.meta", stringOrNull(qMap.get("meta")), 80);
                    if (meta != null) qNode.put("meta", meta);
                    qArr.add(qNode);
                }
            }
            root.set("queueItems", qArr);
        }
    }

    private static int countOperations(int previous, JsonNode module) {
        int total = previous + module.path("operations").size();
        if (total > MAX_OPERATIONS_PER_PROJECT)
            throw new IllegalArgumentException("合并后全项目业务操作总数超过 " + MAX_OPERATIONS_PER_PROJECT);
        return total;
    }

    /** Reports may ask questions, never decide them or attach an answer to a different operation. */
    private void mergePendingRisks(ObjectNode root, Object raw) {
        if (!(raw instanceof List<?> reports)) throw new IllegalArgumentException("pendingRiskItems 必须是数组");
        Map<String, JsonNode> merged = new LinkedHashMap<>();
        for (JsonNode prev : root.path("pendingRiskItems")) merged.put(text(prev.get("itemKey")), prev);
        Set<String> seen = new LinkedHashSet<>();
        for (Object row : reports) {
            if (!(row instanceof Map<?, ?> report)) throw new IllegalArgumentException("pendingRiskItems[] 必须是对象");
            String key = ProjectRetrofitRecordContract.requireCleanText("pendingRiskItems.itemKey",
                    stringOrNull(report.get("itemKey")), 160);
            if (!seen.add(key)) throw new IllegalArgumentException("敏感项标识重复");
            if ((report.containsKey("resolution") && !"PENDING".equals(report.get("resolution")))
                    || report.containsKey("resolvedBy") || report.containsKey("resolvedAt")) {
                throw new IllegalArgumentException("AI 只能上报待处理的敏感项，处理结论由有权限的用户在工作台确认");
            }
            JsonNode prev = merged.get(key);
            ObjectNode item = objectMapper.createObjectNode().put("itemKey", key);
            item.put("moduleKey", prev != null && !report.containsKey("moduleKey") ? prev.path("moduleKey").asText(null)
                    : ProjectRetrofitRecordContract.optionalCleanText("moduleKey", stringOrNull(report.get("moduleKey")), 96));
            item.put("title", ProjectRetrofitRecordContract.requireCleanText("pendingRiskItems.title", stringOrNull(report.get("title")), 160));
            item.put("reason", ProjectRetrofitRecordContract.requireCleanText("pendingRiskItems.reason", stringOrNull(report.get("reason")), 500));
            if (prev != null && !"PENDING".equals(prev.path("resolution").asText("PENDING"))) {
                for (String field : List.of("moduleKey", "title", "reason")) {
                    if (!text(prev.get(field)).equals(text(item.get(field)))) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "已处理的敏感操作发生变化，请用新标识重新提交审核");
                    }
                }
                continue;
            }
            merged.put(key, item.put("resolution", "PENDING"));
        }
        if (merged.size() > 20) throw new IllegalArgumentException("合并后的待确认操作超限");
        root.set("pendingRiskItems", objectMapper.createArrayNode().addAll(merged.values()));
    }

    private ObjectNode normalizeModuleNode(Map<?, ?> modMap,
                                           Map<String, JsonNode> previousByKey,
                                           boolean selectionAlreadyConfirmed) {
        String moduleKey = ProjectRetrofitRecordContract.requireCleanText("modules.moduleKey", stringOrNull(modMap.get("moduleKey")), 96);
        String moduleName = ProjectRetrofitRecordContract.requireCleanText("modules.moduleName", stringOrNull(modMap.get("moduleName")), 120);
        String description = ProjectRetrofitRecordContract.optionalCleanText("modules.description", stringOrNull(modMap.get("description")), 300);

        JsonNode prev = previousByKey.get(moduleKey);
        boolean wasOpened = prev != null && "OPENED".equals(text(prev.get("status")));
        boolean selected;
        if (wasOpened) {
            selected = true;
        } else if (selectionAlreadyConfirmed) {
            selected = prev != null && prev.path("selected").asBoolean(false);
        } else if (modMap.get("selected") instanceof Boolean explicitSel) {
            selected = explicitSel;
        } else if (prev != null && prev.has("selected")) {
            selected = prev.get("selected").asBoolean(true);
        } else {
            selected = true;
        }

        String status = stringOrNull(modMap.get("status"));
        if ("OPENED".equalsIgnoreCase(status) && !wasOpened)
            throw new IllegalArgumentException("模块须由工作台确认开放");
        String normalizedStatus = wasOpened
                ? "OPENED"
                : (status == null
                        ? (prev != null ? textOrDefault(prev.get("status"), "DISCOVERED") : "DISCOVERED")
                        : status.toUpperCase(Locale.ROOT));

        ObjectNode modNode = objectMapper.createObjectNode();
        modNode.put("moduleKey", moduleKey);
        modNode.put("moduleName", moduleName);
        // Never accept a binding supplied by an AI report, including incremental edits.
        if (prev != null && prev.has("formalModuleKey")) modNode.set("formalModuleKey", prev.get("formalModuleKey"));
        if (description != null) modNode.put("description", description);
        else if (prev != null && !modMap.containsKey("description") && prev.has("description"))
            modNode.set("description", prev.path("description").deepCopy());
        modNode.put("selected", selected);
        modNode.put("status", normalizedStatus);
        if (modMap.get("recommended") instanceof Boolean explicitRec) {
            modNode.put("recommended", explicitRec);
        } else if (prev != null && prev.has("recommended")) {
            modNode.put("recommended", prev.get("recommended").asBoolean(false));
        }

        // Pages inside module
        ArrayNode pagesArr = objectMapper.createArrayNode();
        if (modMap.get("pages") instanceof List<?> rawPages) {
            for (Object pObj : rawPages) {
                if (pObj instanceof Map<?, ?> pMap) {
                    ObjectNode pNode = objectMapper.createObjectNode();
                    String pageKey = ProjectRetrofitRecordContract.requireCleanText("pages.pageKey", stringOrNull(pMap.get("pageKey")), 160);
                    String title = ProjectRetrofitRecordContract.requireCleanText("pages.title", stringOrNull(pMap.get("title")), 160);
                    pNode.put("pageKey", pageKey);
                    pNode.put("title", title);
                    String route = ProjectRetrofitRecordContract.optionalCleanText("pages.routePattern", stringOrNull(pMap.get("routePattern")), 260);
                    if (route != null) pNode.put("routePattern", route);
                    String comp = ProjectRetrofitRecordContract.optionalCleanText("pages.componentPath", stringOrNull(pMap.get("componentPath")), 260);
                    if (comp != null) pNode.put("componentPath", comp);
                    String actionsSummary = ProjectRetrofitRecordContract.optionalCleanText("pages.actionsSummary", stringOrNull(pMap.get("actionsSummary")), 240);
                    if (actionsSummary != null) pNode.put("actionsSummary", actionsSummary);
                    pNode.put("writeOperation", Boolean.TRUE.equals(pMap.get("writeOperation")));
                    String pSt = stringOrNull(pMap.get("status"));
                    pNode.put("status", pSt == null ? "IDLE" : pSt.toUpperCase(Locale.ROOT));

                    if (pMap.get("actions") instanceof List<?> rawActions) {
                        ArrayNode actArr = objectMapper.createArrayNode();
                        for (Object aObj : rawActions) {
                            if (aObj instanceof Map<?, ?> aMap) {
                                ObjectNode aNode = objectMapper.createObjectNode();
                                aNode.put("actionKey", ProjectRetrofitRecordContract.requireCleanText("actions.actionKey", stringOrNull(aMap.get("actionKey")), 120));
                                aNode.put("title", ProjectRetrofitRecordContract.requireCleanText("actions.title", stringOrNull(aMap.get("title")), 160));
                                String alias = ProjectRetrofitRecordContract.optionalCleanText(
                                        "actions.targetAlias", stringOrNull(aMap.get("targetAlias")), 80);
                                if (alias != null) aNode.put("targetAlias", alias);
                                String aRisk = stringOrNull(aMap.get("riskLevel"));
                                aNode.put("riskLevel", aRisk == null ? "READ" : aRisk.toUpperCase(Locale.ROOT));
                                aNode.put("confirmRequired", Boolean.TRUE.equals(aMap.get("confirmRequired")) || writeRisk(aRisk));
                                String pol = stringOrNull(aMap.get("submitPolicy"));
                                if (pol != null && !"AUTO".equalsIgnoreCase(pol)
                                        && PAGE_SUBMIT_POLICIES.contains(pol.toUpperCase(Locale.ROOT))) {
                                    aNode.put("submitPolicy", pol.toUpperCase(Locale.ROOT));
                                }
                                actArr.add(aNode);
                            }
                        }
                        pNode.set("actions", actArr);
                    }
                    pagesArr.add(pNode);
                }
            }
        }
        modNode.set("pages", prev != null && !modMap.containsKey("pages") ? prev.path("pages").deepCopy() : pagesArr);

        // Backend capabilities inside module
        ArrayNode capsArr = objectMapper.createArrayNode();
        if (modMap.get("capabilities") instanceof List<?> rawCaps) {
            for (Object cObj : rawCaps) {
                if (cObj instanceof Map<?, ?> cMap) {
                    ObjectNode cNode = objectMapper.createObjectNode();
                    cNode.put("name", ProjectRetrofitRecordContract.requireCleanText("capabilities.name", stringOrNull(cMap.get("name")), 128));
                    cNode.put("title", ProjectRetrofitRecordContract.requireCleanText("capabilities.title", stringOrNull(cMap.get("title")), 160));
                    Object effect = cMap.get("sideEffect");
                    if (!(effect instanceof String se) || !java.util.Set.of("READ", "WRITE", "IRREVERSIBLE").contains(se)) {
                        throw new IllegalArgumentException("capabilities.sideEffect 必须为 READ、WRITE 或 IRREVERSIBLE");
                    }
                    cNode.put("sideEffect", se);
                    String cSt = stringOrNull(cMap.get("status"));
                    cNode.put("status", cSt == null ? "IDLE" : cSt.toUpperCase(Locale.ROOT));
                    capsArr.add(cNode);
                }
            }
        }
        modNode.set("capabilities", prev != null && !modMap.containsKey("capabilities")
                ? prev.path("capabilities").deepCopy() : capsArr);
        modNode.set("operations", ProjectOperationCoverage.merge(objectMapper,
                prev == null ? null : prev.get("operations"), modMap.get("operations")));
        return modNode;
    }

    private static void copyCleanField(Map<?, ?> src, ObjectNode target, String key, int maxLen) {
        String val = ProjectRetrofitRecordContract.optionalCleanText(key, stringOrNull(src.get(key)), maxLen);
        if (val != null) target.put(key, val);
    }

}
