package com.enterprise.ai.control.aicoding.onboarding;

import java.util.*;

import static com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.*;

/** Derive display queues, progress and user prompts without contacting a service or mutating the checkpoint. */
final class OnboardingProgressView {
    private OnboardingProgressView() {}

    static List<Map<String, Object>> buildEffectiveQueue(String stage,
                                                          boolean disconnected,
                                                          List<Map<String, Object>> modules,
                                                          List<Map<String, Object>> risks,
                                                          List<Map<String, Object>> explicitQueue) {
        if (!explicitQueue.isEmpty() && STAGE_CONNECTING.equals(stage)) {
            return explicitQueue;
        }
        List<Map<String, Object>> queue = new ArrayList<>();
        if (STAGE_NOT_STARTED.equals(stage)) {
            queue.add(queueRow("TODO", "扫描系统业务模块", "待执行"));
            queue.add(queueRow("TODO", "按模块接入页面与接口", "待执行"));
            return queue;
        }
        if (STAGE_CONNECTING.equals(stage)) {
            queue.add(queueRow(disconnected ? "WARN" : "DOING", "核对现有资源与工程代码", disconnected ? "已暂停" : "进行中"));
            queue.add(queueRow("TODO", "盘点页面、接口与业务语义", "剩余"));
            queue.add(queueRow("TODO", "扫描并汇报业务模块", "剩余"));
            return queue;
        }
        queue.add(queueRow("DONE", "业务模块扫描", "已完成"));
        if (STAGE_SELECTING_MODULES.equals(stage)) {
            queue.add(queueRow(disconnected ? "WARN" : "WAIT", "确认要接入的业务模块", disconnected ? "离线可先选" : "双端可选"));
            queue.add(queueRow("TODO", "按所选模块接入页面与接口", "剩余"));
            return queue;
        }
        Set<String> pendingRiskModules = new LinkedHashSet<>();
        for (Map<String, Object> r : risks) {
            if ("PENDING".equals(String.valueOf(r.getOrDefault("resolution", "PENDING")))) {
                Object mk = r.get("moduleKey");
                if (mk != null) pendingRiskModules.add(String.valueOf(mk));
            }
        }
        for (Map<String, Object> mod : modules) {
            if (!Boolean.TRUE.equals(mod.get("selected"))) continue;
            String mk = String.valueOf(mod.getOrDefault("moduleKey", ""));
            String mn = String.valueOf(mod.getOrDefault("moduleName", mk));
            String mst = String.valueOf(mod.getOrDefault("status", "QUEUED"));
            int pCount = mod.get("pages") instanceof List<?> l ? l.size() : (int) mod.getOrDefault("pageCount", 0);
            int cCount = mod.get("capabilities") instanceof List<?> l ? l.size() : (int) mod.getOrDefault("capabilityCount", 0);
            if ("DONE".equals(mst) || "OPENED".equals(mst) || STAGE_READY_TO_OPEN.equals(stage) || STAGE_OPENED.equals(stage)) {
                queue.add(queueRow("DONE", mn, STAGE_OPENED.equals(stage) ? "已开放" : pCount + "页 · " + cCount + "接口"));
            } else if (pendingRiskModules.contains(mk)) {
                queue.add(queueRow("WARN", mn + "（含敏感接口待确认）", "待确认"));
            } else if ("IN_PROGRESS".equals(mst) || "RUNNING".equals(mst)) {
                queue.add(queueRow(disconnected ? "WARN" : "DOING", mn, disconnected ? "断点已保存" : "接入中"));
            } else {
                queue.add(queueRow("TODO", mn, "剩余"));
            }
        }
        return queue;
    }

    private static Map<String, Object> queueRow(String status, String title, String meta) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("status", status);
        row.put("title", title);
        row.put("meta", meta);
        return row;
    }

    static List<Map<String, Object>> buildWriteOperationsSummary(List<Map<String, Object>> modules,
                                                                  List<Map<String, Object>> savedPolicies) {
        Map<String, String> policyByTarget = new LinkedHashMap<>();
        for (Map<String, Object> p : savedPolicies) {
            Object k = p.get("targetKey");
            Object v = p.get("policy");
            if (k != null && v != null) policyByTarget.put(String.valueOf(k), String.valueOf(v));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        Set<String> capabilityTargets = new LinkedHashSet<>();
        for (Map<String, Object> mod : modules) {
            if (!Boolean.TRUE.equals(mod.get("selected"))) continue;
            String modKey = String.valueOf(mod.getOrDefault("moduleKey", ""));
            String modName = String.valueOf(mod.getOrDefault("moduleName", modKey));
            if (mod.get("pages") instanceof List<?> pages) {
                for (Object po : pages) {
                    if (!(po instanceof Map<?, ?> pm)) continue;
                    String pk = String.valueOf(pm.get("pageKey"));
                    String pt = String.valueOf(pm.get("title"));
                    if (pm.get("actions") instanceof List<?> actions && !actions.isEmpty()) {
                        for (Object ao : actions) {
                            if (!(ao instanceof Map<?, ?> am)) continue;
                            Object riskObj = am.get("riskLevel");
                            String risk = riskObj == null ? "READ" : String.valueOf(riskObj);
                            boolean writeLike = writeRisk(risk) || "submitForm".equals(am.get("actionKey"))
                                    || Boolean.TRUE.equals(am.get("confirmRequired"));
                            if (!writeLike) continue;
                            String ak = String.valueOf(am.get("actionKey"));
                            Object titleObj = am.get("title");
                            String at = titleObj == null ? ak : String.valueOf(titleObj);
                            String defaultPolicy = am.get("submitPolicy") != null
                                    ? String.valueOf(am.get("submitPolicy")) : "PAGE_CONFIRM";
                            String targetKey = pk + "#" + ak;
                            Map<String, Object> row = new LinkedHashMap<>();
                            row.put("targetKey", targetKey);
                            row.put("targetKind", "PAGE_ACTION");
                            row.put("moduleKey", modKey);
                            row.put("moduleName", modName);
                            row.put("pageKey", pk);
                            row.put("actionKey", ak);
                            row.put("title", pt + " · " + at);
                            row.put("policy", policyByTarget.getOrDefault(targetKey, defaultPolicy));
                            items.add(row);
                        }
                    }
                }
            }
            if (mod.get("capabilities") instanceof List<?> caps) {
                for (Object co : caps) {
                    if (!(co instanceof Map<?, ?> cm)) continue;
                    String se = String.valueOf(cm.get("sideEffect"));
                    if (OnboardingWorkbenchReport.isWrite(se)) {
                        String cn = String.valueOf(cm.get("name"));
                        String ct = String.valueOf(cm.get("title"));
                        String targetKey = "cap:" + cn;
                        // Shared methods use the first selected module, as in OnboardingModuleAlignment.
                        if (!capabilityTargets.add(targetKey)) continue;
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("targetKey", targetKey);
                        row.put("targetKind", "CAPABILITY");
                        row.put("moduleKey", modKey);
                        row.put("moduleName", modName);
                        row.put("sideEffect", se.toUpperCase(Locale.ROOT));
                        row.put("title", ct);
                        row.put("policy", policyByTarget.getOrDefault(targetKey, "WRITE_APPROVAL"));
                        items.add(row);
                    }
                }
            }
        }
        return items;
    }

    static int computeProgressPercent(String stage, List<Map<String, Object>> modules) {
        return switch (stage) {
            case STAGE_NOT_STARTED -> 0;
            case STAGE_CONNECTING -> 25;
            case STAGE_SELECTING_MODULES -> 40;
            case STAGE_RETROFITTING, STAGE_AWAITING_RISK_CONFIRM -> {
                long total = modules.stream().filter(m -> Boolean.TRUE.equals(m.get("selected"))).count();
                if (total == 0) yield 50;
                long done = modules.stream()
                        .filter(m -> Boolean.TRUE.equals(m.get("selected")))
                        .filter(m -> Set.of("DONE", "OPENED").contains(String.valueOf(m.get("status"))))
                        .count();
                yield (int) Math.min(92, 45 + Math.round((done * 45.0) / total));
            }
            case STAGE_READY_TO_OPEN, STAGE_OPENED -> 100;
            default -> 0;
        };
    }

    private static String onboardingInstructions(String projectCode) {
        return "。使用原 ReachAI 平台连接核对当前项目与仓库，读取 reachai_guide（topic=\"business-resources\"，projectCode=\""
                + projectCode + "\"），按指引通过对应网关操作。"
                + "接入已确认模块时按 business-semantics 指南分析前后端源码、可用的 PRD 和补充提示，能力接纳后增量上报业务用法并回读。";
    }

    static String buildStartPrompt(String projectCode) {
        return "帮我接入业务资源，目标 ReachAI 项目为 " + projectCode
                + onboardingInstructions(projectCode)
                + "先读 reachai_onboarding_checkpoint 和已有业务资源，仅盘点本次范围内的业务模块、页面与接口。范围一致时沿用我在本次任务中的明确选择，否则在对话里列出差异供我选择，也可在工作台确认。"
                + "只为已确认的模块接入业务方法和适用的页面动作，按原页面和接口建立 modules[].operations 清单并核对 coverage.items。";
    }

    static String buildResumePrompt(String projectCode, String stage, List<Map<String, Object>> modules) {
        if (STAGE_NOT_STARTED.equals(stage)) {
            return buildStartPrompt(projectCode);
        }
        String instructions = onboardingInstructions(projectCode)
                + "先读 reachai_onboarding_checkpoint 的当前阶段和已确认范围。"
                + "沿用平台已保存的决定，未确认的范围只问差异。正式审批回读原申请，不让我转述批准结果。";
        List<String> queuedNames = new ArrayList<>();
        int openedCount = 0;
        for (Map<String, Object> mod : modules) {
            if (!Boolean.TRUE.equals(mod.get("selected"))) continue;
            String st = String.valueOf(mod.getOrDefault("status", ""));
            if ("OPENED".equals(st)) {
                openedCount++;
            } else if ("QUEUED".equals(st) || "IN_PROGRESS".equals(st) || "RUNNING".equals(st)) {
                queuedNames.add(String.valueOf(mod.getOrDefault("moduleName", mod.getOrDefault("moduleKey", ""))));
            }
        }
        String scope = openedCount > 0 && !queuedNames.isEmpty()
                ? "本次待接入模块为 " + String.join("、", queuedNames) + "。保留既有发布，以回读结果为准。"
                : "保留既有发布，不重扫已完成模块。";
        return "继续接入业务资源，目标 ReachAI 项目为 " + projectCode + instructions + scope
                + "只在已确认的范围内接续，核对适用页面动作与 modules[].operations 的筛选、分页和排序参数。"
                + "检查 coverage.items，补齐缺口或说明排除原因。等待敏感项决定或确认开放时保留当前阶段。";
    }

}
