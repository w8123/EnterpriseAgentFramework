package com.enterprise.ai.runtime.workflow.proposal;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest.ChatMessage;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationResult;
import com.enterprise.ai.runtime.workflow.mutation.RuntimeWorkflowGraphMutationService;
import com.enterprise.ai.runtime.workflow.mutation.RuntimeWorkflowGraphMutationService.MutationOperation;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bounded proposal-only repair loop used by the proposal-generation entry.
 *
 * <p>This is not an independent "repair model". It reuses the same selected
 * {@code modelInstanceId} for direct repair rounds after deterministic validation.
 * Workflow Studio proposal editing does not use this loop; that path is owned by
 * AgentScope Workflow Authoring tools and limited re-planning.</p>
 *
 * <p>It never persists a workflow and never executes runtime side effects.</p>
 */
@Service
@RequiredArgsConstructor
public class RuntimeWorkflowProposalRepairService {

    private volatile com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder usageRecorder;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setModelUsageRecorder(com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder usageRecorder) {
        this.usageRecorder = usageRecorder;
    }

    private void recordAuthoringUsage(String modelInstanceId, ModelChatResult result) {
        var recorder = usageRecorder;
        if (recorder != null && result != null && result.getData() != null && result.getData().getUsage() != null) {
            recorder.record(null, com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder.SOURCE_WORKFLOW_AUTHORING, modelInstanceId,
                    result.getData().getUsage().getPromptTokens(), result.getData().getUsage().getCompletionTokens());
        }
    }

    public static final int DEFAULT_MAX_REPAIR_ROUNDS = 2;
    private static final Set<String> REPAIR_RESPONSE_FIELDS = Set.of("summary", "operations");
    private static final Set<String> REPAIR_OPERATION_FIELDS = Set.of(
            "op", "node", "nodeId", "patch", "edge", "edgeId", "entryNodeId", "exitNodeIds", "conversationVariables");

    private final ObjectMapper objectMapper;
    private final RuntimeModelServiceClient modelServiceClient;
    private final RuntimeWorkflowGraphMutationService graphMutationService;
    private final RuntimeWorkflowProposalValidationService candidateValidationService;

    public RepairResult repair(RepairRequest request,
                               GraphSpec initialGraph,
                               RuntimeWorkflowReleaseValidationResult initialValidation) {
        GraphSpec candidate = initialGraph;
        RuntimeWorkflowReleaseValidationResult validation = initialValidation;
        List<String> warnings = new ArrayList<>();
        int maxRounds = request == null || request.maxRounds() == null
                ? DEFAULT_MAX_REPAIR_ROUNDS
                : Math.max(0, Math.min(request.maxRounds(), DEFAULT_MAX_REPAIR_ROUNDS));
        if (validation == null || validation.valid() || maxRounds == 0
                || request == null || !StringUtils.hasText(request.modelInstanceId())) {
            return new RepairResult(candidate, validation, 0, warnings);
        }

        int completedRounds = 0;
        for (int round = 1; round <= maxRounds && !validation.valid(); round++) {
            try {
                List<MutationOperation> operations = requestRepairOperations(request, candidate, validation, round);
                if (operations.isEmpty()) {
                    warnings.add("AI repair round " + round + " returned no operations");
                    break;
                }
                candidate = graphMutationService.mutate(candidate, operations).graphSpec();
                validation = candidateValidationService.validate(
                        request.workflowId(),
                        request.projectCode(),
                        request.workflowKind(),
                        request.modelInstanceId(),
                        candidate);
                completedRounds = round;
            } catch (Exception ex) {
                warnings.add("AI repair round " + round + " stopped: " + ex.getMessage());
                break;
            }
        }
        if (completedRounds > 0) {
            warnings.add(validation.valid()
                    ? "AI repaired and revalidated the Workflow proposal in " + completedRounds + " round(s)"
                    : "AI repair reached the bounded limit; unresolved validation errors remain");
        }
        return new RepairResult(candidate, validation, completedRounds, warnings);
    }

    private List<MutationOperation> requestRepairOperations(
            RepairRequest request,
            GraphSpec candidate,
            RuntimeWorkflowReleaseValidationResult validation,
            int round) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("originalInstruction", request.instruction());
        payload.put("repairRound", round);
        payload.put("maxRepairRounds", request.maxRounds());
        payload.put("selectedNodeIds", request.selectedNodeIds() == null ? List.of() : request.selectedNodeIds());
        payload.put("selectedEdgeIds", request.selectedEdgeIds() == null ? List.of() : request.selectedEdgeIds());
        payload.put("graphSpec", candidate);
        payload.put("validationErrors", validation.errors());
        payload.put("availableResources", request.availableResources() == null ? Map.of() : request.availableResources());
        ModelChatRequest modelRequest = ModelChatRequest.builder()
                .modelInstanceId(request.modelInstanceId().trim())
                .messages(List.of(
                        ChatMessage.builder().role("system").content(repairSystemPrompt()).build(),
                        ChatMessage.builder().role("user")
                                .content(objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(payload))
                                .build()))
                .build();
        ModelChatResult result = modelServiceClient.chat(modelRequest);
        recordAuthoringUsage(modelRequest.getModelInstanceId(), result);
        String raw = result == null || result.getData() == null ? null : result.getData().getContent();
        JsonNode root = objectMapper.readTree(extractJsonObject(raw));
        validateRepairResponse(root);
        JsonNode operations = root.get("operations");
        List<MutationOperation> parsed = new ArrayList<>();
        for (JsonNode operation : operations) {
            parsed.add(objectMapper.treeToValue(operation, MutationOperation.class));
        }
        return parsed;
    }

    private void validateRepairResponse(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("repair response must be a JSON object");
        }
        assertAllowedFields(root, REPAIR_RESPONSE_FIELDS, "repair response");
        JsonNode operations = root.get("operations");
        if (operations == null || !operations.isArray()) {
            throw new IllegalArgumentException("repair response.operations must be an array");
        }
        for (int index = 0; index < operations.size(); index++) {
            JsonNode operation = operations.get(index);
            String context = "repair response.operations[" + index + "]";
            if (operation == null || !operation.isObject()) {
                throw new IllegalArgumentException(context + " must be an object");
            }
            assertAllowedFields(operation, REPAIR_OPERATION_FIELDS, context);
            JsonNode op = operation.get("op");
            if (op == null || !op.isTextual() || !StringUtils.hasText(op.asText())) {
                throw new IllegalArgumentException(context + ".op is required");
            }
            try {
                MutationOperation.Op.valueOf(op.asText());
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(context + ".op is not canonical: " + op.asText());
            }
        }
    }

    private void assertAllowedFields(JsonNode object, Set<String> allowedFields, String context) {
        object.fieldNames().forEachRemaining(field -> {
            if (!allowedFields.contains(field)) {
                throw new IllegalArgumentException(context + " contains unsupported field: " + field);
            }
        });
    }

    private String repairSystemPrompt() {
        return """
                You repair a ReachAI Workflow GraphSpec after deterministic validation. Return only strict JSON.
                Schema:
                {"summary":"short summary","operations":[{"op":"ADD_NODE|UPDATE_NODE|DELETE_NODE|ADD_EDGE|UPDATE_EDGE|DELETE_EDGE|SET_ENTRY_NODE|SET_EXIT_NODES|SET_INPUT_SCHEMA|SET_ENV|SET_CONVERSATION_VARIABLES","node":{},"nodeId":"optional","patch":{},"edge":{},"edgeId":"optional","entryNodeId":"optional","exitNodeIds":[],"conversationVariables":[]}]}
                Make the smallest safe change that resolves the supplied validation errors.
                GraphSpec is semantic truth. It never contains START/END nodes or boundary edges; use SET_ENTRY_NODE and SET_EXIT_NODES for boundaries.
                Use SET_INPUT_SCHEMA (operation.patch = JSON Schema object), SET_ENV (operation.patch = env map), and SET_CONVERSATION_VARIABLES (operation.conversationVariables = [{"name":"...","type":"string|number|integer|boolean|object|array","defaultValue":null}]) for graph-level declarations.
                Never change an existing node or edge id. Put runtime node settings under config.
                Do not remove unrelated user work and do not invent unavailable model, tool, capability, knowledge, or page-action ids.
                Canonical node contracts:
                - INTERACTION: enabled variants PRESENT_OUTPUT (display-only, blocking=false, dataExpression, presentation.mode="card_only"), COLLECT_INPUT (fields array with non-reserved keys), USER_CHOICE (options with route:<opt> edges, or component="multi_select" with always edge), CONFIRM_ACTION (route:confirm and route:reject edges).
                - HUMAN_APPROVAL: config uses title, prompt, approverMode ("RUNNER"|"ASSIGNED"), approverUsers, approverRoles, timeoutSeconds (60..2592000), onTimeout ("fail"|"route_timeout" requiring route:timeout edge), plus route:approved and route:rejected edges.
                - CODE: language="javascript" (function main(inputs)), "python" (def main(inputs):), or "expression" (non-empty outputs map), timeoutMs 100..10000.
                - LOOP: mode="FOREACH" (collection, bodyEntry, bodyExit, bodyNodeIds) or mode="WHILE" (breakConditions, breakLogic="AND"|"OR", loopVariables, errorMode="TERMINATE", parallelism=1).
                - PARALLEL: 2+ outgoing always edges joining on VARIABLE_AGGREGATOR; branches cannot contain HUMAN_APPROVAL/INTERACTION/PAGE_ACTION.
                - LIST_OPERATOR: source expression + operations (filter, sort, unique, limit, offset, pluck).
                - DOCUMENT_EXTRACT: sourceExpression + format ("text"|"markdown"|"json") + optional fields regex/path extractors.
                - HTTP_REQUEST: method, https/http url, headers, queryParams, bodyType ("none"|"json"|"text"|"form-urlencoded"|"form-data"), timeoutMs.
                - MCP_CALL: serverUrl or serverRef, toolName, inputMapping, headers, credentialRef, timeoutMs (no top-level CapabilityRef).
                - KNOWLEDGE_RETRIEVAL: non-empty knowledgeBaseCodes, query, evidencePolicy="REQUIRED" (requires route:evidence and route:no_evidence -> ANSWER) or "OPTIONAL".
                - KNOWLEDGE_WRITE: knowledgeBaseCode, titleExpression, contentExpression.
                - SUB_WORKFLOW: workflowId and positive versionId (or placeholder needsConfiguration=true).
                - PAGE_ACTION: bound projectCode, pageKey, actionKey from availableResources.pageActions.
                """;
    }

    private String extractJsonObject(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new IllegalArgumentException("empty model response");
        }
        String text = raw.trim();
        if (text.startsWith("```")) {
            text = text.replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "");
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("missing JSON object");
        }
        return text.substring(start, end + 1);
    }

    public record RepairRequest(String workflowId,
                                String projectCode,
                                String workflowKind,
                                String modelInstanceId,
                                String instruction,
                                List<String> selectedNodeIds,
                                List<String> selectedEdgeIds,
                                Map<String, Object> availableResources,
                                Integer maxRounds) {
    }

    public record RepairResult(GraphSpec graphSpec,
                               RuntimeWorkflowReleaseValidationResult validation,
                               int completedRounds,
                               List<String> warnings) {
        public RepairResult {
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }
}
