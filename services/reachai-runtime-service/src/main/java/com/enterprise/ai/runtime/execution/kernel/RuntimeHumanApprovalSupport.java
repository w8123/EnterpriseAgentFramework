package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.interaction.WorkflowApprovalAssignment;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionNodeHandler;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.enterprise.ai.runtime.execution.kernel.RuntimeNodeResults.evalSideEffectBlocked;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeNodeResults.failure;

/**
 * Helper for {@code HUMAN_APPROVAL} GraphSpec nodes.
 * Keeps {@link RuntimeActionNodeHandlers} within the handler-family size limit while preserving
 * identical pause/resume, timeout auto-routing, and webhook notification policy behavior.
 */
final class RuntimeHumanApprovalSupport {

    private RuntimeHumanApprovalSupport() {
    }

    static RuntimeGraphSpecExecutionResult execute(GraphSpec.Node node,
                                                   RuntimeNodeExecutionContext execution,
                                                   RuntimeNodeValueResolver valueResolver) {
        Map<String, Object> context = execution.variables();
        Map<String, Object> config = node.configOrEmpty();
        WorkflowExecutionIdentity identity = RuntimeTrustedExecutionContexts.identity(context);
        if (identity.source() == WorkflowExecutionIdentity.Source.AUTOMATION
                || identity.source() == WorkflowExecutionIdentity.Source.AUTOMATION_EMPLOYEE) {
            return failure("AUTOMATION_INTERACTION_REQUIRED",
                    "定时自动化不能等待人工确认：" + node.getId(), node.getId(), "HUMAN_APPROVAL");
        }
        if (identity.source() == WorkflowExecutionIdentity.Source.MCP_REMOTE_CLIENT
                || identity.source() == WorkflowExecutionIdentity.Source.MCP_EMPLOYEE) {
            return failure("MCP_WORKFLOW_INTERACTION_UNSUPPORTED",
                    "通过 MCP 调用时不能暂停等待人工确认：" + node.getId(), node.getId(), "HUMAN_APPROVAL");
        }
        if (identity.source() == WorkflowExecutionIdentity.Source.WORKFLOW_EXTERNAL_API) {
            return failure("WORKFLOW_EXTERNAL_API_INTERACTION_UNSUPPORTED",
                    "通过外部 API 调用时不能暂停等待人工确认：" + node.getId(), node.getId(), "HUMAN_APPROVAL");
        }
        RuntimeEvalExecutionContext evaluation = RuntimeTrustedExecutionContexts.evaluation(context);
        if (evaluation.isEvaluation()) {
            return evalSideEffectBlocked(node, "HUMAN_APPROVAL",
                    "Eval execution blocks HUMAN_APPROVAL because resumable sessions are not sandboxed", evaluation);
        }
        WorkflowApprovalAssignment assignment = WorkflowApprovalAssignment.fromNodeConfig(config);
        if (assignment != null && assignment.isEmpty()) {
            return failure("WORKFLOW_APPROVAL_ASSIGNEE_REQUIRED",
                    "人工确认节点选择了指定审批人，但没有配置人员或角色：" + node.getId(), node.getId(), "HUMAN_APPROVAL");
        }
        // A persisted decision must match the approvers on the pinned graph, including nested graphs.
        // Only the resume service can supply the typed assignment, never a user-provided JSON map.
        if (assignment != null && identity.source() != WorkflowExecutionIdentity.Source.DEBUG_UNTRUSTED
                && context.get(WorkflowInteractionCodes.RESUME_CONTEXT_KEY) instanceof Map<?, ?> resume
                && !assignment.equals(resume.get(WorkflowApprovalAssignment.METADATA_KEY))) {
            return failure("WORKFLOW_APPROVAL_STATE_INVALID",
                    "审批信息与当前节点不匹配，无法恢复", node.getId(), "HUMAN_APPROVAL");
        }
        GraphSpec.Node synthetic = buildSyntheticInteractionNode(node, config, assignment, context, valueResolver);
        RuntimeGraphSpecExecutionResult result = WorkflowInteractionNodeHandler.execute(synthetic, context);
        Map<String, Object> metadata = result.metadata() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(result.metadata());
        metadata.put("nodeType", "HUMAN_APPROVAL");
        // Only the Agent/Embed persistence path turns this into a named-approver wait; debug keeps the confirm card.
        if (assignment != null && !result.success()) {
            metadata.put(WorkflowApprovalAssignment.METADATA_KEY, assignment.toMap());
        }
        if (!result.success()) {
            Map<String, Object> approvalPolicy = buildApprovalPolicy(config);
            if (!approvalPolicy.isEmpty()) {
                metadata.put(WorkflowApprovalAssignment.POLICY_KEY, approvalPolicy);
            }
            return new RuntimeGraphSpecExecutionResult(false, result.code(), result.answer(),
                    node.getId(), "HUMAN_APPROVAL", result.steps(), metadata);
        }
        return projectResumedResult(node, config, context, result, metadata);
    }

    private static GraphSpec.Node buildSyntheticInteractionNode(GraphSpec.Node node,
                                                                Map<String, Object> config,
                                                                WorkflowApprovalAssignment assignment,
                                                                Map<String, Object> context,
                                                                RuntimeNodeValueResolver valueResolver) {
        Map<String, Object> interactionConfig = new LinkedHashMap<>();
        interactionConfig.put("interactionType", "CONFIRM_ACTION");
        interactionConfig.put("title", firstNonBlank(text(config.get("title")), node.getName(), "人工确认"));
        String prompt = text(config.get("prompt"));
        interactionConfig.put("message", valueResolver.renderTemplate(
                prompt == null || prompt.isBlank() ? "{{ lastOutput }}" : prompt, context));
        interactionConfig.put("outputAlias", firstNonBlank(text(config.get("outputAlias")), "approval_result"));
        Object timeout = config.get("timeoutSeconds");
        if (timeout != null) {
            interactionConfig.put("ttlSeconds", timeout);
        } else if (assignment != null) {
            interactionConfig.put("ttlSeconds", WorkflowApprovalAssignment.DEFAULT_TTL_SECONDS);
        }
        GraphSpec.Node synthetic = new GraphSpec.Node();
        synthetic.setId(node.getId());
        synthetic.setName(node.getName());
        synthetic.setType("INTERACTION");
        synthetic.setConfig(interactionConfig);
        return synthetic;
    }

    private static Map<String, Object> buildApprovalPolicy(Map<String, Object> config) {
        Map<String, Object> approvalPolicy = new LinkedHashMap<>();
        String onTimeout = firstNonBlank(text(config.get("onTimeout")), "fail");
        if (onTimeout != null) {
            approvalPolicy.put("onTimeout", onTimeout);
        }
        String notifyUrl = text(config.get("notifyWebhookUrl"));
        if (StringUtils.hasText(notifyUrl)) {
            approvalPolicy.put("notifyWebhookUrl", notifyUrl.trim());
            approvalPolicy.put("notifyWebhookFormat", firstNonBlank(text(config.get("notifyWebhookFormat")), "standard"));
            String notifySecret = text(config.get("notifyWebhookSecret"));
            if (StringUtils.hasText(notifySecret)) {
                approvalPolicy.put("notifyWebhookSecret", notifySecret.trim());
            }
        }
        return approvalPolicy;
    }

    /** Only projects a synthetic choice into graph variables. Never opens or resumes a real interaction. */
    static RuntimeGraphSpecExecutionResult simulateDecision(GraphSpec.Node node, Map<String, Object> context,
                                                             boolean approved) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("route", approved ? "confirm" : "reject");
        var decision = new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED", "",
                node.getId(), "HUMAN_APPROVAL", List.of(), metadata);
        return projectResumedResult(node, node.configOrEmpty(), context, decision, metadata);
    }

    private static RuntimeGraphSpecExecutionResult projectResumedResult(GraphSpec.Node node,
                                                                        Map<String, Object> config,
                                                                        Map<String, Object> context,
                                                                        RuntimeGraphSpecExecutionResult result,
                                                                        Map<String, Object> metadata) {
        String rawRoute = String.valueOf(metadata.get("route"));
        String route = "confirm".equalsIgnoreCase(rawRoute) ? "approved"
                : ("timeout".equalsIgnoreCase(rawRoute) ? "timeout" : "rejected");
        metadata.put("route", route);
        metadata.put("lastRoute", route);
        context.put("route", route);
        context.put("lastRoute", route);
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("approved", "approved".equals(route));
        structured.put("timedOut", "timeout".equals(route));
        structured.put("decision", route);
        WorkflowApprovalAssignment.copyDecisionFields(metadata.get("submittedPayload"), structured);
        WorkflowApprovalAssignment.mergeOutput(
                context, firstNonBlank(text(config.get("outputAlias")), "approval_result"), structured);
        metadata.put("structuredOutput", structured);
        String answer = "approved".equals(route) ? "已批准"
                : ("timeout".equals(route) ? "审批已超时，进入超时分支" : "已拒绝");
        return new RuntimeGraphSpecExecutionResult(true, result.code(), answer,
                node.getId(), "HUMAN_APPROVAL", result.steps(), metadata);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return StringUtils.hasText(text) ? text.trim() : null;
    }
}
