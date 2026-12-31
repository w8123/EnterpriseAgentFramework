package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.context.WorkflowVariableNamespaces;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionNodeHandler;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionPresentationPolicy;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionType;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionUiRequestFactory;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.firstText;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.hasRouteEdge;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.hasUnconditionalEdge;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.intValue;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.mapValue;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.text;

/** Validates interaction input, routing and rendering contracts. */
final class RuntimeWorkflowInteractionValidator {

    void validateInteractionNode(GraphSpec.Node node,
                                 List<GraphSpec.Edge> edges,
                                 List<String> exitNodeIds,
                                 RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> config = node.configOrEmpty();
        WorkflowInteractionType type = WorkflowInteractionType.resolve(config);
        if (!type.enabledForExecution()) {
            report.error("GRAPH_INTERACTION_TYPE_UNSUPPORTED", node.getId(),
                    "Unsupported INTERACTION interactionType: " + config.get("interactionType"));
            return;
        }
        validateInteractionPresentation(node, type, config, report);
        switch (type) {
            case COLLECT_INPUT, REVIEW_EDIT -> validateCollectInputInteraction(node, config, report);
            case USER_CHOICE -> validateUserChoiceInteraction(node, config, edges, exitNodeIds, report);
            case CONFIRM_ACTION -> validateConfirmActionInteraction(node, config, edges, report);
            case PRESENT_OUTPUT -> validatePresentOutputInteraction(node, config, report);
            default -> report.error("GRAPH_INTERACTION_TYPE_UNSUPPORTED", node.getId(),
                    "Unsupported INTERACTION interactionType: " + type);
        }
    }

    private void validateCollectInputInteraction(GraphSpec.Node node,
                                                 Map<String, Object> config,
                                                 RuntimeWorkflowReleaseValidationResult.Builder report) {
        Object rawFields = config.get("fields");
        if (!(rawFields instanceof List<?> fields) || fields.isEmpty()) {
            report.error("GRAPH_INTERACTION_FIELDS_REQUIRED", node.getId(),
                    "COLLECT_INPUT requires at least one field");
            return;
        }
        Set<String> keys = new LinkedHashSet<>();
        for (Object item : fields) {
            Map<String, Object> field = mapValue(item);
            String key = firstText(text(field.get("key")), text(field.get("name")));
            if (!StringUtils.hasText(key)) {
                report.error("GRAPH_INTERACTION_FIELD_KEY_EMPTY", node.getId(),
                        "COLLECT_INPUT field key is required");
                continue;
            }
            if (!keys.add(key.toLowerCase(Locale.ROOT))) {
                report.error("GRAPH_INTERACTION_FIELD_KEY_DUPLICATE", node.getId(),
                        "Duplicate COLLECT_INPUT field key: " + key);
            }
            try {
                WorkflowInteractionNodeHandler.normalizeInteractionWriteTarget(key);
            } catch (IllegalArgumentException ex) {
                report.error("GRAPH_INTERACTION_FIELD_KEY_RESERVED", node.getId(),
                        "COLLECT_INPUT field key is invalid or uses reserved root '" + key + "': " + ex.getMessage());
            }
            String targetPath = text(field.get("targetPath"));
            if (StringUtils.hasText(targetPath)) {
                try {
                    WorkflowInteractionNodeHandler.normalizeInteractionWriteTarget(targetPath);
                } catch (IllegalArgumentException ex) {
                    report.error("GRAPH_INTERACTION_TARGET_PATH_INVALID", node.getId(),
                            "COLLECT_INPUT field targetPath is invalid or uses reserved root '" + targetPath + "': " + ex.getMessage());
                }
            }
            String fieldType = firstText(text(field.get("type")), "string").toLowerCase(Locale.ROOT);
            if (!Set.of("string", "text", "number", "integer", "boolean", "bool", "enum", "select", "multi_select",
                    "object", "array", "date", "datetime").contains(fieldType)) {
                report.error("GRAPH_INTERACTION_FIELD_TYPE_INVALID", node.getId(),
                        "COLLECT_INPUT field type is invalid: " + fieldType);
            }
            if (Set.of("enum", "select", "multi_select").contains(fieldType)
                    && !(field.get("options") instanceof List<?> options && !options.isEmpty())) {
                report.error("GRAPH_INTERACTION_FIELD_OPTIONS_REQUIRED", node.getId(),
                        "COLLECT_INPUT enum/select/multi_select field requires options: " + key);
            }
        }
        String outputAlias = text(config.get("outputAlias"));
        if (StringUtils.hasText(outputAlias)
                && (!WorkflowVariableNamespaces.isValidAlias(outputAlias)
                || WorkflowVariableNamespaces.isReservedAlias(outputAlias))) {
            report.error("GRAPH_INTERACTION_OUTPUT_ALIAS_INVALID", node.getId(),
                    "COLLECT_INPUT outputAlias must be a valid non-reserved identifier: " + outputAlias);
        }
    }

    private void validateUserChoiceInteraction(GraphSpec.Node node,
                                               Map<String, Object> config,
                                               List<GraphSpec.Edge> edges,
                                               List<String> exitNodeIds,
                                               RuntimeWorkflowReleaseValidationResult.Builder report) {
        List<?> options = config.get("options") instanceof List<?> list ? list : List.of();
        if (options.isEmpty()) {
            report.error("GRAPH_INTERACTION_OPTIONS_REQUIRED", node.getId(),
                    "USER_CHOICE requires at least one option");
            return;
        }
        boolean multiple = "multi_select".equals(
                WorkflowInteractionUiRequestFactory.resolveComponent(WorkflowInteractionType.USER_CHOICE, config))
                || Boolean.TRUE.equals(config.get("multiple"))
                || "true".equalsIgnoreCase(text(config.get("multiple")));
        Set<String> values = new LinkedHashSet<>();
        for (Object item : options) {
            Map<String, Object> option = mapValue(item);
            String value = firstText(text(option.get("value")), text(option.get("id")), text(option.get("key")));
            if (!StringUtils.hasText(value)) {
                report.error("GRAPH_INTERACTION_OPTION_VALUE_EMPTY", node.getId(),
                        "USER_CHOICE option value is required");
                continue;
            }
            if (!values.add(value.toLowerCase(Locale.ROOT))) {
                report.error("GRAPH_INTERACTION_OPTION_VALUE_DUPLICATE", node.getId(),
                        "Duplicate USER_CHOICE option value: " + value);
            }
            if (!multiple) {
                String route = firstText(text(option.get("route")), value);
                if (!hasRouteEdge(edges, node.getId(), route)
                        && !hasUnconditionalEdge(edges, node.getId())) {
                    report.error("GRAPH_INTERACTION_OPTION_ROUTE_MISSING", node.getId(),
                            "USER_CHOICE option has no matching outgoing edge: " + route);
                }
            }
        }
        if (multiple && !isExitNode(node.getId(), exitNodeIds) && !hasUnconditionalEdge(edges, node.getId())) {
            report.error("GRAPH_INTERACTION_MULTI_CHOICE_EDGE_MISSING", node.getId(),
                    "USER_CHOICE multi_select requires an unconditional (always) outgoing edge");
        }
    }

    private static boolean isExitNode(String nodeId, List<String> exitNodeIds) {
        if (!StringUtils.hasText(nodeId) || exitNodeIds == null) {
            return false;
        }
        for (String exitId : exitNodeIds) {
            if (nodeId.equals(text(exitId))) {
                return true;
            }
        }
        return false;
    }

    private void validateConfirmActionInteraction(GraphSpec.Node node,
                                                  Map<String, Object> config,
                                                  List<GraphSpec.Edge> edges,
                                                  RuntimeWorkflowReleaseValidationResult.Builder report) {
        boolean hasConfirm = hasRouteEdge(edges, node.getId(), "confirm")
                || hasRouteEdge(edges, node.getId(), "approve");
        if (!hasConfirm) {
            report.error("GRAPH_INTERACTION_CONFIRM_ROUTE_MISSING", node.getId(),
                    "CONFIRM_ACTION requires an outgoing confirm/approve route edge");
        }
        boolean rejectOrCancelHasRoute = hasRouteEdge(edges, node.getId(), "reject")
                || hasRouteEdge(edges, node.getId(), "cancel")
                || hasRouteEdge(edges, node.getId(), "deny");
        boolean hasAlways = hasUnconditionalEdge(edges, node.getId());
        if (hasAlways && !rejectOrCancelHasRoute) {
            // reject/cancel must not fall through an always edge into a protected write.
            report.error("GRAPH_INTERACTION_REJECT_FALLBACK_UNSAFE", node.getId(),
                    "CONFIRM_ACTION reject/cancel must not fall through an always edge; declare explicit routes");
        }
        if (config.containsKey("protectedAction") && (!(config.get("protectedAction") instanceof String action)
                || !StringUtils.hasText(action))) {
            report.error("GRAPH_INTERACTION_PROTECTED_ACTION_EMPTY", node.getId(),
                    "CONFIRM_ACTION protectedAction cannot be blank when declared");
        }
    }

    private void validatePresentOutputInteraction(GraphSpec.Node node,
                                                  Map<String, Object> config,
                                                  RuntimeWorkflowReleaseValidationResult.Builder report) {
        String component = WorkflowInteractionUiRequestFactory.resolveComponent(WorkflowInteractionType.PRESENT_OUTPUT, config);
        if (!Set.of("detail", "card", "table", "list_card", "summary_card", "output_card", "markdown")
                .contains(component)) {
            report.error("GRAPH_INTERACTION_PRESENT_RENDERER_UNSUPPORTED", node.getId(),
                    "PRESENT_OUTPUT component is not supported: " + component);
        }
        Object blocking = mapValue(config.get("behavior")).get("blocking");
        if (Boolean.TRUE.equals(blocking)) {
            report.error("GRAPH_INTERACTION_PRESENT_MUST_NOT_BLOCK", node.getId(),
                    "PRESENT_OUTPUT must be display-only (blocking=false)");
        }
        var schema = mapValue(config.get("renderSchema"));
        if (schema.containsKey("resultView") && (!"table".equals(component)
                || "text_only".equals(WorkflowInteractionPresentationPolicy.normalizeMode(
                        mapValue(config.get("presentation")).get("mode")))
                || !validResultView(schema))) {
            report.error("GRAPH_INTERACTION_RESULT_VIEW_INVALID", node.getId(),
                    "Use a table with distinct category and value columns, or a namespaced local component key");
        }
        if ("list_card".equals(component)) {
            validateListCardRenderSchema(node, config, report);
        }
    }

    private static boolean validResultView(Map<String, Object> schema) {
        var view = mapValue(schema.get("resultView"));
        Object type = view.get("type");
        if ("document".equals(type)) return view.size() == 1;
        if ("component".equals(type)) {
            return view.size() == 2 && view.get("key") instanceof String key && key.length() <= 80
                    && key.matches("[a-zA-Z][a-zA-Z0-9_-]*(?:[.][a-zA-Z][a-zA-Z0-9_-]*)+");
        }
        if (view.size() != 3 || !("bar".equals(type) || "line".equals(type))) return false;
        Object columns = schema.get("columns");
        int width = columns instanceof List<?> list && !list.isEmpty() ? Math.min(list.size(), 6) : 6;
        return view.get("labelIndex") instanceof Integer label && label >= 0 && label < width
                && view.get("valueIndex") instanceof Integer value && value >= 0 && value < width
                && !label.equals(value);
    }

    private void validateInteractionPresentation(GraphSpec.Node node,
                                                 WorkflowInteractionType type,
                                                 Map<String, Object> config,
                                                 RuntimeWorkflowReleaseValidationResult.Builder report) {
        Object rawPresentation = config.get("presentation");
        if (rawPresentation == null) {
            return;
        }
        if (!(rawPresentation instanceof Map<?, ?>)) {
            report.error("GRAPH_INTERACTION_PRESENTATION_INVALID", node.getId(),
                    "INTERACTION presentation must be an object");
            return;
        }
        Map<String, Object> presentation = mapValue(rawPresentation);
        Object rawMode = presentation.get("mode");
        if (rawMode == null) {
            return;
        }
        String mode = WorkflowInteractionPresentationPolicy.normalizeMode(rawMode);
        if (!StringUtils.hasText(mode)) {
            report.error("GRAPH_INTERACTION_PRESENTATION_MODE_UNSUPPORTED", node.getId(),
                    "Unsupported INTERACTION presentation.mode: " + rawMode);
            return;
        }
        if (type.blocking() && WorkflowInteractionPresentationPolicy.TEXT_ONLY.equals(mode)) {
            report.error("GRAPH_INTERACTION_PRESENTATION_TEXT_ONLY_UNSAFE", node.getId(),
                    "Blocking INTERACTION nodes cannot hide their interactive card");
        }
    }

    private void validateListCardRenderSchema(GraphSpec.Node node,
                                              Map<String, Object> config,
                                              RuntimeWorkflowReleaseValidationResult.Builder report) {
        Map<String, Object> schema = mapValue(config.get("renderSchema"));
        Object initialVisibleCount = schema.get("initialVisibleCount");
        if (initialVisibleCount != null) {
            int count = intValue(initialVisibleCount, -1);
            if (count < 1 || count > 50) {
                report.error("GRAPH_INTERACTION_LIST_CARD_VISIBLE_COUNT_INVALID", node.getId(),
                        "LIST_CARD initialVisibleCount must be between 1 and 50");
            }
        }
        Object fields = schema.get("fields");
        if (fields != null && !(fields instanceof List<?>)) {
            report.error("GRAPH_INTERACTION_LIST_CARD_FIELDS_INVALID", node.getId(),
                    "LIST_CARD fields must be an array");
        }
    }
}
