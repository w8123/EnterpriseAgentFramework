package com.enterprise.ai.runtime.trace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** SOP evidence contains platform identifiers, fixed observations and measured counters only. */
public final class SopEvidence {
    private SopEvidence() {}

    public static final String SUPPLEMENT_UNAVAILABLE = "补充查询未完成，流程结果未包含该次核对。";

    public static String suggestion(String action) {
        if (action == null) return null;
        return switch (action) {
            case "SKIP" -> "核对该步骤的适用条件，评估是否改为条件分支。";
            case "RETRY" -> "核对重试原因和接口幂等性，再决定重试次数与间隔。";
            case "ADVANCE" -> "检查节点依赖，评估提前执行该步骤能否缩短等待。";
            case "ADJUST" -> "复核节点入参来源、默认值和校验条件。";
            case "READ" -> "核对补充查询的用途，评估是否在流程中增加只读节点。";
            case "PARTIAL" -> "检查循环中未完成的项目，补充失败明细与结果完整性校验。";
            case "FALLBACK" -> "排查主路径异常，核对备用路径的数据来源和适用条件。";
            case "CONTINUE" -> "检查出错后继续执行的影响，确认下游能处理缺失数据。";
            case "FAILED" -> "查看失败节点的错误记录，补充异常处理和恢复步骤。";
            default -> null;
        };
    }

    private static final Set<String> REASONS = Set.of("OBSERVED", "READ_COMPLETED", "READ_UNAVAILABLE",
            "BUDGET_EXHAUSTED", "POLICY_UNAVAILABLE", "INVALID_ARGUMENTS", "DENIED", "APPLIED", "FOLLOW");
    private static final Set<String> ISSUES = Set.of(
            SUPPLEMENT_UNAVAILABLE,
            "工作流报告仅完成部分业务。", "有执行调整未通过流程约束检查，已保留标准路径。",
            "有节点经过重试，请留意上游服务的稳定性。", "有节点改走备用路径，请核对结果来源。",
            "有节点出错后继续执行，请核对数据完整性。", "存在未成功的步骤，请在运行记录中核对影响。",
            "智能调整服务不可用，剩余步骤按已发布流程执行。", "智能复核建议核实统计范围和缺失数据。",
            "智能复核建议核实数据来源及口径。", "智能复核未完成，已保留流程结果和规则检查。");

    public static boolean identifier(Object value) {
        return value instanceof String id && id.matches("[\\p{L}\\p{N}_.:-]{1,128}");
    }

    public static Map<String,Object> sanitize(Object source) {
        if (!(source instanceof Map<?,?> raw) || !identifier(raw.get("workflowId")) || !identifier(raw.get("toolName"))
                || !(raw.get("workflowVersionId") instanceof Number version) || !counter(version) || version.longValue() < 1
                || !(raw.get("mode") instanceof String mode) || !Set.of("STRICT", "SUPERVISED", "SMART").contains(mode)
                || !(raw.get("routing") instanceof String routing) || !Set.of("AUTO", "PREFER", "REQUIRED").contains(routing))
            return Map.of();
        var audit = new LinkedHashMap<String,Object>();
        for (String key : List.of("mode", "routing", "workflowId", "workflowVersionId", "toolName")) audit.put(key, raw.get(key));
        var issues = new LinkedHashSet<String>();
        if (raw.get("issues") instanceof List<?> rows) for (Object row : rows) {
            if (issues.size() == 12) break;
            if (row instanceof String issue && (ISSUES.contains(issue)
                    || issue.matches("循环中有 [1-9][0-9]{0,8} 项未完成，汇总可能不完整。"))) issues.add(issue);
        }
        audit.put("issues", List.copyOf(issues));
        var decisions = new ArrayList<Map<String,Object>>();
        var suggestions = new LinkedHashSet<String>();
        if (raw.get("decisions") instanceof List<?> rows) for (Object row : rows) {
            if (decisions.size() == 48) break;
            if (!(row instanceof Map<?,?> fact) || !identifier(fact.get("nodeId"))
                    || !(fact.get("action") instanceof String action) || !(fact.get("accepted") instanceof Boolean accepted))
                continue;
            String suggestion = suggestion(action);
            if (suggestion == null && !Set.of("FOLLOW", "SEARCH", "INVALID").contains(action)) continue;
            var safe = new LinkedHashMap<String,Object>();
            safe.put("nodeId", fact.get("nodeId"));
            safe.put("action", action);
            if (identifier(fact.get("targetNodeId"))) safe.put("targetNodeId", fact.get("targetNodeId"));
            safe.put("accepted", accepted);
            if (accepted && "ADJUST".equals(action) && fact.get("listLimit") instanceof Integer limit
                    && limit >= 1 && limit <= 200) safe.put("listLimit", limit);
            if (fact.get("reason") instanceof String reason && REASONS.contains(reason)) safe.put("reason", reason);
            decisions.add(safe);
            if (accepted && suggestion != null) suggestions.add(suggestion);
        }
        if (raw.get("experienceIds") instanceof List<?> ids) {
            var safeIds = ids.stream().filter(id -> id instanceof String s && s.matches("[0-9a-f]{32}"))
                    .distinct().limit(24).toList();
            if (!safeIds.isEmpty()) audit.put("experienceIds", safeIds);
        }
        audit.put("decisions", List.copyOf(decisions));
        audit.put("suggestions", List.copyOf(suggestions));
        if (counter(raw.get("extraCalls"))) audit.put("extraCalls", raw.get("extraCalls"));
        if (raw.get("usage") instanceof Map<?,?> usage) {
            var counts = new LinkedHashMap<String,Object>();
            for (String key : List.of("requests", "processStarts", "inputTokens", "outputTokens", "cachedInputTokens",
                    "latencyMs", "unreported", "reasoningTokens", "reasoningReceipts", "cacheReceipts"))
                if (counter(usage.get(key))) counts.put(key, usage.get(key));
            if (!counts.isEmpty()) audit.put("usage", counts);
        }
        return audit;
    }

    private static boolean counter(Object value) {
        return (value instanceof Integer || value instanceof Long) && ((Number) value).longValue() >= 0;
    }

    /** Only accepted, actionable observations enter the indexed evolution sample. */
    public static Map<String,Object> summary(Map<String,Object> audit) {
        var facts = new ArrayList<Map<String,Object>>();
        if (audit.get("decisions") instanceof List<?> rows) for (Object row : rows) {
            if (!(row instanceof Map<?,?> fact) || !Boolean.TRUE.equals(fact.get("accepted"))
                    || !(fact.get("action") instanceof String action) || suggestion(action) == null) continue;
            Object node = ("RETRY".equals(action) || "ADVANCE".equals(action)) && fact.get("targetNodeId") != null
                    ? fact.get("targetNodeId") : fact.get("nodeId");
            if ("ADJUST".equals(action) && fact.get("listLimit") instanceof Integer limit && limit >= 1 && limit <= 200) {
                facts.add(Map.of("nodeId", node, "action", action, "accepted", true, "listLimit", limit));
            } else {
                facts.add(Map.of("nodeId", node, "action", action, "accepted", true));
            }
        }
        return Map.of("workflowId", audit.get("workflowId"), "workflowVersionId", audit.get("workflowVersionId"),
                "toolName", audit.get("toolName"), "decisions", facts);
    }
}
