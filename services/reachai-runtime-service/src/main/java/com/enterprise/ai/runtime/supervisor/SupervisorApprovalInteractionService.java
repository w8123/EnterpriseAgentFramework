package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.agent.HumanInteractionDefaults;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort;
import com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalService;
import com.enterprise.ai.runtime.execution.SupervisorApprovalPresentation;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowInputProtectionService;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.UUID;

/** Supervisor describes the proposed action; execution owns the durable approval lifecycle. */
@Service
public class SupervisorApprovalInteractionService {
    private final RuntimeSupervisorApprovalService approvals;
    private final ObjectMapper objectMapper;
    private final RuntimeWorkflowInputProtectionService workflowInputProtection;

    public SupervisorApprovalInteractionService(RuntimeSupervisorApprovalService approvals, ObjectMapper objectMapper,
                                                RuntimeWorkflowInputProtectionService workflowInputProtection) {
        this.approvals = approvals;
        this.objectMapper = objectMapper;
        this.workflowInputProtection = java.util.Objects.requireNonNull(workflowInputProtection);
    }

    public ApprovalRequest create(SupervisorExecutionTraceService.TraceHandle trace,
                                  RuntimeAgentView agent,
                                  RuntimeAgentConfigSnapshot config,
                                  RuntimeAgentWorkflowToolSnapshot tool,
                                  Map<String, Object> input,
                                  Map<String, Object> args,
                                  String reason,
                                  WorkflowExecutionIdentity trustedIdentity) {
        Map<String, Object> visible = workflowInputProtection.protect(tool.getWorkflowId(), tool.getWorkflowVersionId(), args);
        return createWithPresentation(trace, agent, config, "WORKFLOW",
                tool.getToolName(), tool.getPermissionKey(), tool.getRiskLevel(),
                input, args, visible, reason, trustedIdentity, null);
    }

    /** Only call with a fresh, server-verified declaration and published-graph pin. */
    public ApprovalRequest createTrustedPageDraft(SupervisorExecutionTraceService.TraceHandle trace,
                                  RuntimeAgentView agent, RuntimeAgentConfigSnapshot config,
                                  RuntimeAgentWorkflowToolSnapshot tool, Map<String, Object> input,
                                  Map<String, Object> args, String reason, WorkflowExecutionIdentity trustedIdentity,
                                  Map<String, Object> pagePin) {
        Map<String, Object> visible = workflowInputProtection.protect(tool.getWorkflowId(), tool.getWorkflowVersionId(), args);
        return createWithPresentation(trace, agent, config, "WORKFLOW", tool.getToolName(),
                tool.getPermissionKey(), tool.getRiskLevel(), input, args, visible, reason, trustedIdentity, pagePin);
    }

    public ApprovalRequest create(SupervisorExecutionTraceService.TraceHandle trace,
                                  RuntimeAgentView agent,
                                  RuntimeAgentConfigSnapshot config,
                                  String toolKind,
                                  String toolName,
                                  String permissionKey,
                                  String riskLevel,
                                  Map<String, Object> input,
                                  Map<String, Object> args,
                                  String reason,
                                  WorkflowExecutionIdentity trustedIdentity) {
        return createWithPresentation(trace, agent, config, toolKind, toolName, permissionKey, riskLevel,
                input, args, args, reason, trustedIdentity, null);
    }

    private ApprovalRequest createWithPresentation(SupervisorExecutionTraceService.TraceHandle trace,
                                  RuntimeAgentView agent, RuntimeAgentConfigSnapshot config, String toolKind,
                                  String toolName, String permissionKey, String riskLevel,
                                  Map<String, Object> input, Map<String, Object> args, Map<String, Object> visibleArgs,
                                  String reason, WorkflowExecutionIdentity trustedIdentity,
                                  Map<String, Object> pagePin) {
        LocalDateTime now = LocalDateTime.now();
        String interactionId = RuntimeSupervisorApprovalPort.INTERACTION_PREFIX + UUID.randomUUID().toString().replace("-", "");
        Map<String, Object> checkpoint = new LinkedHashMap<>();
        checkpoint.put("schema", "reachai.supervisor-policy-approval.v1");
        checkpoint.put("phase", "CONFIRM");
        checkpoint.put("projectId", agent.projectId());
        checkpoint.put("projectCode", agent.projectCode());
        checkpoint.put("agentId", agent.id());
        checkpoint.put("agentConfigVersionId", config.getId());
        checkpoint.put("toolKind", firstText(toolKind, "TOOL"));
        checkpoint.put("toolName", toolName);
        checkpoint.put("permissionKey", permissionKey);
        checkpoint.put("riskLevel", riskLevel);
        checkpoint.put("args", args == null ? Map.of() : args);
        var original = new LinkedHashMap<String, Object>(input == null ? Map.of() : input);
        original.remove("modelInstanceId");
        if (trustedIdentity != null && trustedIdentity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION
                && config.getModelInstanceId() != null)
            original.put("modelInstanceId", config.getModelInstanceId());
        checkpoint.put("input", original);
        if (pagePin != null) checkpoint.put("pageApprovalPin", pagePin);

        Map<String, Object> displayArgs = displayArgs(visibleArgs);

        Map<String, Object> uiRequest = new LinkedHashMap<>();
        uiRequest.put("type", RuntimeSupervisorApprovalService.INTERACTION_TYPE);
        uiRequest.put("component", "confirm");
        uiRequest.put("interactionId", interactionId);
        uiRequest.put("ttlSeconds", Math.toIntExact(HumanInteractionDefaults.RESPONSE_WINDOW.toSeconds()));
        uiRequest.put("title", "确认执行：" + firstText(toolName, "Tool"));
        uiRequest.put("message", confirmationMessage(reason, displayArgs));
        Map<String, Object> cardData = new LinkedHashMap<>();
        cardData.put("toolName", firstText(toolName, ""));
        cardData.put("toolKind", firstText(toolKind, "TOOL"));
        cardData.put("permissionKey", firstText(permissionKey, ""));
        cardData.put("riskLevel", firstText(riskLevel, "WRITE"));
        cardData.put("arguments", displayArgs);
        if (pagePin != null) {
            if (!(pagePin.get("declaration") instanceof Map<?, ?> declaration)) {
                throw new IllegalArgumentException("Page approval declaration is missing");
            }
            String target = text(declaration.get("targetAlias"));
            String title = text(declaration.get("actionTitle"));
            String description = declaration.get("actionDescription") == null ? "未提供" : text(declaration.get("actionDescription"));
            String effect = text(declaration.get("effect"));
            if (!StringUtils.hasText(target) || target.length() > 80 || !StringUtils.hasText(title)
                    || title.length() > 100 || description == null || description.length() > 500
                    || !"PAGE_LOCAL_DRAFT".equals(effect)) {
                throw new IllegalArgumentException("Page approval declaration cannot be displayed");
            }
            uiRequest.put("title", "确认页面动作：" + title);
            if (!(declaration.get("fieldLabels") instanceof Map<?, ?> labels)) {
                throw new IllegalArgumentException("Page field labels are missing");
            }
            String explanation = SupervisorApprovalPresentation.pageExplanation(target, title, description, labels, displayArgs);
            if (explanation == null) throw new IllegalArgumentException("Page field labels cannot be displayed");
            uiRequest.put("message", confirmationMessage(explanation, displayArgs));
            cardData.put("pageTarget", target);
            cardData.put("pageActionTitle", title);
            cardData.put("pageActionDescription", description);
            cardData.put("pageEffect", effect);
        }
        var proposal = args == null ? Map.<String, Object>of() : args;
        cardData.put("comparisonKeys", SupervisorApprovalPresentation.comparisonKeys(proposal));
        uiRequest.put("data", cardData);
        boolean approvalBlocked = !SupervisorApprovalPresentation.complete(proposal, uiRequest)
                || !SupervisorApprovalPresentation.pageDeclarationComplete(pagePin, uiRequest);
        if (approvalBlocked) {
            uiRequest.put("message", uiRequest.get("message") + "。操作内容未能完整展示，不能确认执行；请缩小操作范围或在业务页面核对并操作。");
            cardData.remove("comparisonKeys");
        }
        uiRequest.put("actions", List.of(
                Map.of("key", "reject", "label", "拒绝", "tone", "danger"),
                Map.of("key", "confirm", "label", "确认执行", "tone", "primary")));
        uiRequest.put("extension", Map.of(
                "kind", "SUPERVISOR_POLICY_APPROVAL",
                "resumeVia", "AGENT_EXECUTE",
                "permissionKey", permissionKey == null ? "" : permissionKey.trim(),
                "riskLevel", firstText(riskLevel, "WRITE"),
                "approvalBlocked", approvalBlocked));

        Map<String, Object> continuation = new LinkedHashMap<>();
        continuation.put("agentId", agent.id());
        continuation.put("agentConfigVersionId", config.getId());
        continuation.put("toolKind", firstText(toolKind, "TOOL"));
        continuation.put("toolName", firstText(toolName, ""));
        continuation.put("permissionKey", firstText(permissionKey, ""));
        continuation.put("riskLevel", firstText(riskLevel, "WRITE"));
        continuation.put("resumeVia", "AGENT_EXECUTE");

        approvals.create(new RuntimeSupervisorApprovalService.Create(
                interactionId, agent.id(), trace.traceId(),
                firstText(toolName, firstText(toolKind, "tool").toLowerCase(Locale.ROOT)),
                text(input, "sessionId"), trustedUserId(trustedIdentity),
                trustedIdentity != null && trustedIdentity.projectTrusted() ? firstText(trustedIdentity.getTenantId()) : null,
                writeJson(checkpoint), writeJson(uiRequest), writeJson(continuation), now,
                now.plus(HumanInteractionDefaults.RESPONSE_WINDOW)));
        return new ApprovalRequest(interactionId, uiRequest);
    }


    private String trustedUserId(WorkflowExecutionIdentity identity) {
        return identity != null && identity.userTrusted() ? firstText(identity.userId()) : null;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Supervisor approval JSON serialization failed", ex);
        }
    }

    private Map<String, Object> displayArgs(Map<String, Object> args) {
        Map<String, Object> display = new LinkedHashMap<>();
        if (args != null) appendDisplayArgs(display, "", args, 0);
        return display;
    }

    private void appendDisplayArgs(Map<String, Object> display, String path, Object value, int depth) {
        if (display.size() >= 30) { display.put("其他参数", "[已省略，请核对完整内容]"); return; }
        if (depth > 5) { display.put(path, "[嵌套过深，已省略]"); return; }
        if (value instanceof Map<?, ?> map) {
            if (map.isEmpty() && !path.isEmpty()) display.put(path, "{}");
            for (var entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey()).trim();
                if (!StringUtils.hasText(key)) continue;
                String child = path.isEmpty() ? key : path + "." + key;
                String lower = key.toLowerCase(Locale.ROOT);
                if (lower.contains("secret") || lower.contains("token") || lower.contains("password")
                        || lower.contains("authorization") || lower.contains("credential")
                        || lower.contains("apikey") || lower.contains("api_key") || lower.contains("cookie")) {
                    display.put(child, "[已隐藏]");
                } else appendDisplayArgs(display, child, entry.getValue(), depth + 1);
                if (display.size() >= 30) { display.put("其他参数", "[已省略，请核对完整内容]"); break; }
            }
        } else if (value instanceof List<?> list) {
            if (list.isEmpty()) display.put(path, "[]");
            for (int i = 0; i < list.size(); i++) {
                appendDisplayArgs(display, path + "[" + i + "]", list.get(i), depth + 1);
                if (display.size() >= 30) { display.put("其他参数", "[已省略，请核对完整内容]"); break; }
            }
        } else if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean) {
            String rendered = String.valueOf(value);
            display.put(path, rendered.length() <= 200 ? rendered : rendered.substring(0, 200) + "…[已截断]");
        } else {
            display.put(path, "[无法展示的参数]");
        }
    }

    private String confirmationMessage(String reason, Map<String, Object> displayArgs) {
        String base = firstText(reason, "该操作需要用户确认");
        if (displayArgs == null || displayArgs.isEmpty()) {
            return base;
        }
        StringJoiner joiner = new StringJoiner("，");
        displayArgs.forEach((key, value) -> joiner.add(key + "=" + value));
        return base + "。操作参数：" + joiner;
    }

    private String text(Map<String, Object> source, String key) {
        return source == null ? null : text(source.get(key));
    }

    private String text(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    private String firstText(String... values) {
        for (String value : values) if (StringUtils.hasText(value)) return value.trim();
        return null;
    }

    public record ApprovalRequest(String interactionId, Map<String, Object> uiRequest) {
    }

}
