package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitRecordContract;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.*;
import java.util.function.Function;

import static com.enterprise.ai.control.mcp.application.port.McpPlatformOnboardingCheckpointPort.MAX_OPERATIONS_PER_MODULE;

/** Source operations are the denominator. A reported DONE, page action or publication draft is never proof. */
final class ProjectOperationCoverage {
    private ProjectOperationCoverage() {}

    static ArrayNode merge(ObjectMapper mapper, JsonNode previous, Object input) {
        Map<String, JsonNode> inventory = new LinkedHashMap<>();
        if (previous != null) previous.forEach(row -> inventory.put(row.path("key").asText(), row));
        if (input != null) {
            if (!(input instanceof List<?> items) || items.size() > MAX_OPERATIONS_PER_MODULE)
                throw new IllegalArgumentException("每个模块最多盘点 " + MAX_OPERATIONS_PER_MODULE + " 项业务操作");
            Set<String> seen = new HashSet<>();
            for (Object item : items) {
                if (!(item instanceof Map<?, ?> values)) throw new IllegalArgumentException("operations[] 必须是对象");
                ObjectNode op = mapper.createObjectNode();
                for (String name : List.of("key", "title", "source", "pageKey", "actionKey", "capability", "excludeReason")) {
                    Object raw = values.get(name);
                    if (raw != null && !(raw instanceof String)) throw new IllegalArgumentException(name + " 必须是文本");
                    boolean required = Set.of("key", "title", "source").contains(name);
                    int max = name.equals("source") || name.equals("excludeReason") ? 300 : 160;
                    String value = required
                            ? ProjectRetrofitRecordContract.requireCleanText("operations." + name, (String) raw, max)
                            : ProjectRetrofitRecordContract.optionalCleanText("operations." + name, (String) raw, max);
                    if (value != null) op.put(name, value);
                }
                String key = op.path("key").asText();
                if (!seen.add(key)) throw new IllegalArgumentException("重复的业务操作标识 " + key);
                if (op.has("actionKey") && !op.has("pageKey")) throw new IllegalArgumentException("页面动作需关联 pageKey");
                if (op.has("capability") && op.has("excludeReason"))
                    throw new IllegalArgumentException("排除项不能同时映射业务方法");
                Set<String> parameters = new LinkedHashSet<>();
                if (values.containsKey("parameters")) {
                    if (!(values.get("parameters") instanceof List<?> list) || list.size() > 64)
                        throw new IllegalArgumentException("parameters 必须是最多 64 个参数名");
                    for (Object value : list) {
                        if (!(value instanceof String field)) throw new IllegalArgumentException("参数名必须为文本");
                        parameters.add(ProjectRetrofitRecordContract.requireCleanText("operations.parameters", field, 128));
                    }
                }
                JsonNode prior = inventory.get(key);
                if (prior != null && !values.containsKey("parameters") && prior.has("parameters"))
                    op.set("parameters", prior.get("parameters").deepCopy());
                else op.set("parameters", mapper.valueToTree(parameters));
                inventory.put(key, op);
            }
        }
        if (inventory.size() > MAX_OPERATIONS_PER_MODULE)
            throw new IllegalArgumentException("模块业务操作总数超过 " + MAX_OPERATIONS_PER_MODULE);
        ArrayNode array = mapper.createArrayNode();
        inventory.values().forEach(array::add);
        return array;
    }

    private static final class PageIndex {
        final Map<String,String> pages = new LinkedHashMap<>();
        final Map<String,String> actions = new LinkedHashMap<>();

        PageIndex(JsonNode module) {
            for (JsonNode page : module.path("pages")) {
                String key = page.path("pageKey").asText();
                pages.put(key, page.path("title").asText());
                for (JsonNode action : page.path("actions"))
                    actions.put(key + "#" + action.path("actionKey").asText(), action.path("title").asText());
            }
        }

        String issue(JsonNode op) {
            String key = op.path("pageKey").asText();
            if (!key.isEmpty() && !pages.containsKey(key)) return "页面不在本模块";
            if (op.has("actionKey") && !actions.containsKey(key + "#" + op.path("actionKey").asText())) return "页面动作未登记";
            return null;
        }
    }

    static Map<String,Object> inspect(ObjectMapper mapper, JsonNode modules, List<Map<String,Object>> states,
                                      Function<String,McpToolProjection> resolve, List<McpToolProjection> published) {
        Map<String,Map<String,Object>> methods = new HashMap<>();
        for (var row : states) methods.put(String.valueOf(row.get("name")), row);
        Map<String,Optional<McpToolProjection>> contracts = new HashMap<>();
        List<Map<String,Object>> rows = new ArrayList<>();
        int selected = 0;
        for (JsonNode module : modules) {
            if (!module.path("selected").asBoolean()) continue;
            selected++;
            Map<String,String> declared = new LinkedHashMap<>();
            var index = new PageIndex(module);
            var pages = index.pages;
            var actions = index.actions;
            for (JsonNode cap : module.path("capabilities"))
                declared.put(cap.path("name").asText(), cap.path("sideEffect").asText());
            Set<String> mapped = new HashSet<>(), seenPages = new HashSet<>(), seenActions = new HashSet<>();
            if (module.path("operations").isEmpty()) {
                rows.add(row(module, "待盘点", "MISSING_INVENTORY", "尚未提交原业务操作清单"));
            }
            for (JsonNode op : module.path("operations")) {
                String page = op.path("pageKey").asText();
                String action = page + "#" + op.path("actionKey").asText();
                String name = op.path("capability").asText();
                String status = "GAP", reason;
                seenPages.add(page);
                seenActions.add(action);
                String pageIssue = index.issue(op);
                if (pageIssue != null) reason = pageIssue;
                else if (op.has("excludeReason")) {
                    status = "EXCLUDED";
                    reason = op.path("excludeReason").asText();
                } else if (!declared.containsKey(name)) reason = "缺少本模块业务方法";
                else {
                    mapped.add(name);
                    var method = methods.get(name);
                    String ref = method == null ? null : (String) method.get("qualifiedName");
                    if (method == null) reason = "未能核对项目契约";
                    else if (!"ACCEPTED".equals(method.get("state"))) reason = "业务方法未接纳或未启用";
                    else if (ref == null || ref.isBlank()) reason = "缺少来源标识";
                    else {
                        McpToolProjection tool = contracts.computeIfAbsent(ref, k -> {
                            try { return Optional.ofNullable(resolve.apply(k)); }
                            catch (RuntimeException unavailable) { return Optional.empty(); }
                        }).orElse(null);
                        if (tool == null || !tool.hasTrustedRiskContract() || !ref.equals(tool.sourceRef()) || tool.capabilityContractHash() == null)
                            reason = "来源契约不可用";
                        else if (!Set.of("READ", "WRITE").contains(declared.getOrDefault(name, ""))
                                || !declared.get(name).equals(tool.minimumRiskLevel())
                                || "IRREVERSIBLE".equals(tool.minimumRiskLevel())) reason = "风险不一致或需要单独审核";
                        else {
                            List<String> missing = missingParameters(mapper, tool, op);
                            if (!missing.isEmpty()) reason = "缺少参数 " + String.join("、", missing);
                            else {
                                boolean live = published.stream().anyMatch(t -> t.hasTrustedRiskContract() && t.sourceKind() == tool.sourceKind()
                                        && ref.equals(t.sourceRef()) && tool.capabilityContractHash().equals(t.capabilityContractHash())
                                        && Objects.equals(t.minimumRiskLevel(), tool.minimumRiskLevel()));
                                status = live ? "PUBLISHED" : "ACCEPTED";
                                reason = live ? "员工版本包含当前契约" : "已接纳，员工版本尚未核实或未更新";
                            }
                        }
                    }
                }
                var result = row(module, op.path("title").asText(), status, reason);
                for (String key : List.of("key", "source", "pageKey", "actionKey", "capability"))
                    if (op.has(key)) result.put(key, op.path(key).asText());
                rows.add(result);
            }
            if (!module.path("operations").isEmpty()) {
                pages.forEach((key,title) -> {
                    if (!seenPages.contains(key) && actions.keySet().stream().noneMatch(k -> k.startsWith(key + "#"))) rows.add(row(module, title, "GAP", "页面未盘点 " + key));
                });
                actions.forEach((key,title) -> {
                    if (!seenActions.contains(key)) rows.add(row(module, title, "GAP", "页面动作未映射 " + key));
                });
                declared.forEach((key,risk) -> {
                    if (!mapped.contains(key)) rows.add(row(module, key, "GAP", "业务方法缺少来源操作"));
                });
            }
        }
        long excluded = count(rows,"EXCLUDED"), unknown = count(rows,"MISSING_INVENTORY");
        long total = rows.size() - excluded - unknown;
        long live = count(rows,"PUBLISHED"), covered = live + count(rows,"ACCEPTED");
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("selectedModules", selected);
        out.put("unassessedModules", unknown);
        out.put("required", total);
        out.put("covered", covered);
        out.put("published", live);
        out.put("excluded", excluded);
        out.put("missing", total - covered);
        out.put("percent", unknown > 0 || total == 0 ? null : covered * 100 / total);
        out.put("ready", unknown == 0 && total > 0 && covered == total);
        out.put("items", rows);
        return out;
    }

    private static List<String> missingParameters(ObjectMapper mapper, McpToolProjection tool, JsonNode op) {
        try {
            JsonNode schema = mapper.readTree(tool.inputSchemaJson()).path("properties");
            List<String> missing = new ArrayList<>();
            for (JsonNode field : op.path("parameters")) if (!schema.has(field.asText())) missing.add(field.asText());
            return missing;
        } catch (Exception invalidSchema) {
            return List.of("无法解析输入契约");
        }
    }

    private static Map<String,Object> row(JsonNode module, String title, String status, String reason) {
        return new LinkedHashMap<>(Map.of("moduleKey", module.path("moduleKey").asText(),
                "moduleName", module.path("moduleName").asText(), "title", title, "status", status, "reason", reason));
    }

    private static long count(List<Map<String,Object>> rows, String status) {
        return rows.stream().filter(row -> status.equals(row.get("status"))).count();
    }
}
