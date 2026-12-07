package com.enterprise.ai.runtime.workflow.authoring;

import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelStreamHttpClient;
import com.enterprise.ai.runtime.agentscope.ReachAiAgentScopeChatModel;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationResult;
import com.enterprise.ai.runtime.workflow.proposal.RuntimeWorkflowProposalValidationService;
import com.enterprise.ai.runtime.workflow.mutation.RuntimeWorkflowGraphMutationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * AgentScope-backed design-time Workflow authoring adapter.
 *
 * <p>The model may only mutate an in-memory candidate through constrained tools.
 * GraphSpec mutation and validation remain deterministic.</p>
 */
@Component
@RequiredArgsConstructor
public class AgentScopeWorkflowAuthoringAgentAdapter implements WorkflowAuthoringAgentAdapter {

    private volatile com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder usageRecorder;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setModelUsageRecorder(com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder usageRecorder) {
        this.usageRecorder = usageRecorder;
    }

    private static final Logger log = LoggerFactory.getLogger(AgentScopeWorkflowAuthoringAgentAdapter.class);

    public static final int DEFAULT_MAX_ITERS = 8;
    public static final long DEFAULT_TIMEOUT_MS = 240_000L;
    private static final String USER_EXECUTION_FAILED_SUMMARY =
            "AI 编排执行异常，请重新生成。如问题持续出现，请联系管理员并提供错误编号：%s。";
    private static final String USER_TIMEOUT_SUMMARY =
            "AI 编排在 %d 秒内未完成，已取消本次生成。请缩小修改范围后重试；"
                    + "如问题持续出现，请联系管理员并提供错误编号：%s。";
    private static final String USER_MODEL_BALANCE_SUMMARY =
            "所选 AI 编排模型额度不足，供应商拒绝了本次调用。请在模型中心补充额度，"
                    + "或切换到其他可用模型后重试。错误编号：%s。";

    private final ObjectMapper objectMapper;
    private final RuntimeModelServiceClient modelClient;
    private final RuntimeModelStreamHttpClient modelStreamClient;
    private final RuntimeWorkflowGraphMutationService mutationService;
    private final RuntimeWorkflowProposalValidationService validationService;

    @Value("${reachai.runtime.workflow-authoring.timeout-ms:240000}")
    long timeoutMs = DEFAULT_TIMEOUT_MS;

    @Override
    public WorkflowAuthoringResult author(WorkflowAuthoringRequest request) {
        if (request == null || !StringUtils.hasText(request.instruction())) {
            String authoringId = UUID.randomUUID().toString();
            log.warn("Workflow authoring rejected: authoringId={}, failureCode=INSTRUCTION_REQUIRED", authoringId);
            return failed(null, authoringId, "instruction is required", "INSTRUCTION_REQUIRED", 0,
                    List.of("instruction is required"));
        }
        if (!StringUtils.hasText(request.modelInstanceId())) {
            String authoringId = UUID.randomUUID().toString();
            log.warn("Workflow authoring rejected: authoringId={}, failureCode=MODEL_INSTANCE_REQUIRED", authoringId);
            return failed(null, authoringId, "还没有选择模型，请先到模型中心添加并测试一个对话模型", "MODEL_INSTANCE_REQUIRED", 0,
                    List.of("还没有选择模型，请先到模型中心添加并测试一个对话模型"));
        }

        WorkflowAuthoringSession session = new WorkflowAuthoringSession(request, objectMapper, mutationService);
        String authoringId = session.sessionId();
        AtomicReference<WorkflowAuthoringSession> active = new AtomicReference<>(session);
        long startedAt = System.currentTimeMillis();
        log.info("Workflow authoring started: authoringId={}, workflowId={}, projectCode={}, modelInstanceId={}",
                authoringId,
                blankToDash(request.workflowId()),
                blankToDash(request.projectCode()),
                request.modelInstanceId().trim());
        try {
            WorkflowAuthoringToolkit toolkitFactory = new WorkflowAuthoringToolkit(objectMapper, validationService);
            Toolkit toolkit = toolkitFactory.create(session);
            ReachAiAgentScopeChatModel model = new ReachAiAgentScopeChatModel(
                    request.modelInstanceId().trim(),
                    modelClient,
                    modelStreamClient,
                    objectMapper,
                    null);
            var recorder = usageRecorder;
            if (recorder != null) {
                model.onUsage((modelId, inTokens, outTokens) -> recorder.record(
                        null, com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder.SOURCE_WORKFLOW_AUTHORING, modelId, inTokens, outTokens));
            }
            GenerateOptions options = GenerateOptions.builder()
                    .temperature(0.1D)
                    .parallelToolCalls(false)
                    .build();
            try (ReActAgent reactAgent = ReActAgent.builder()
                    .name("workflow-authoring")
                    .description("ReachAI Workflow Studio design-time authoring agent")
                    .sysPrompt(systemPrompt())
                    .model(model)
                    .toolkit(toolkit)
                    .maxIters(DEFAULT_MAX_ITERS)
                    .generateOptions(options)
                    .build()) {
                RuntimeContext context = buildRuntimeContext(session, request);
                 Msg response = reactAgent.call(List.of(Msg.builder()
                                .name("user")
                                .role(MsgRole.USER)
                                 .textContent(userPrompt(request))
                                 .build()), context)
                        .block(Duration.ofMillis(effectiveTimeoutMs()));
                if (response != null && StringUtils.hasText(response.getTextContent())
                        && !StringUtils.hasText(session.summary())) {
                    session.setSummary(response.getTextContent().trim());
                }
            }
            completeValidatedPreview(session, request);
            WorkflowAuthoringResult result = toResult(session, authoringId);
            long elapsedMs = System.currentTimeMillis() - startedAt;
            if (result.succeeded()) {
                log.info("Workflow authoring succeeded: authoringId={}, workflowId={}, mutationRounds={}, elapsedMs={}",
                        authoringId,
                        blankToDash(request.workflowId()),
                        session.mutationRounds(),
                        elapsedMs);
            } else {
                log.warn("Workflow authoring finished without applyable candidate: authoringId={}, workflowId={}, "
                                + "failureCode={}, attempts={}, validationErrorCodes={}, elapsedMs={}",
                        authoringId,
                        blankToDash(request.workflowId()),
                        result.failureCode(),
                        result.attempts(),
                        validationErrorCodes(session),
                        elapsedMs);
            }
            return result;
        } catch (Exception ex) {
            boolean timeout = isTimeout(ex);
            boolean insufficientBalance = isInsufficientBalance(ex);
            if (timeout) {
                log.warn("Workflow authoring timed out: authoringId={}, workflowId={}, projectCode={}, "
                                + "modelInstanceId={}, mutationRounds={}, timeoutMs={}",
                        authoringId,
                        blankToDash(request.workflowId()),
                        blankToDash(request.projectCode()),
                        request.modelInstanceId().trim(),
                        session.mutationRounds(),
                        effectiveTimeoutMs());
            } else {
                log.error("Workflow authoring execution failed: authoringId={}, workflowId={}, projectCode={}, "
                                + "modelInstanceId={}, mutationRounds={}",
                        authoringId,
                        blankToDash(request.workflowId()),
                        blankToDash(request.projectCode()),
                        request.modelInstanceId().trim(),
                        session.mutationRounds(),
                        ex);
            }
            List<String> errors = new ArrayList<>(validationErrors(session));
            String failureCode = timeout
                    ? "AUTHORING_TIMEOUT"
                    : insufficientBalance
                    ? "AUTHORING_MODEL_BALANCE_INSUFFICIENT"
                    : "AUTHORING_EXECUTION_FAILED";
            errors.add(failureCode);
            return failed(
                    session,
                    authoringId,
                    timeout
                            ? USER_TIMEOUT_SUMMARY.formatted(effectiveTimeoutMs() / 1_000L, authoringId)
                            : insufficientBalance
                            ? USER_MODEL_BALANCE_SUMMARY.formatted(authoringId)
                            : USER_EXECUTION_FAILED_SUMMARY.formatted(authoringId),
                    failureCode,
                    session.mutationRounds(),
                    errors);
        } finally {
            WorkflowAuthoringSession current = active.getAndSet(null);
            if (current != null) {
                current.close();
            }
        }
    }

    /** A model may stop after editing instead of calling the final tools. Validation remains authoritative. */
    private void completeValidatedPreview(WorkflowAuthoringSession session, WorkflowAuthoringRequest request) {
        if (session.finalized() || session.mutationRounds() <= 0 || !session.originalUnmodified()) return;
        RuntimeWorkflowReleaseValidationResult validation = validationService.validate(
                request.workflowId(), request.projectCode(), request.workflowKind(), request.modelInstanceId(),
                session.candidateGraphSpec());
        session.recordValidation(validation);
        if (validation != null && validation.valid()) {
            session.finalizePreview("已生成通过校验的 Workflow 候选方案，请检查后决定是否应用。");
        }
    }

    static RuntimeContext buildRuntimeContext(WorkflowAuthoringSession session, WorkflowAuthoringRequest request) {
        RuntimeContext.Builder builder = RuntimeContext.builder()
                .sessionId(session.sessionId())
                .put("authoring", true)
                .put("authoringId", session.sessionId());
        putIfHasText(builder, "workflowId", request == null ? null : request.workflowId());
        putIfHasText(builder, "projectCode", request == null ? null : request.projectCode());
        return builder.build();
    }

    private static void putIfHasText(RuntimeContext.Builder builder, String key, String value) {
        if (StringUtils.hasText(value)) {
            builder.put(key, value.trim());
        }
    }

    private WorkflowAuthoringResult toResult(WorkflowAuthoringSession session, String authoringId) {
        List<String> validationErrors = validationErrors(session);
        if (session.finalized() && session.lastValidationValid() && validationErrors.isEmpty()) {
            return new WorkflowAuthoringResult(
                    WorkflowAuthoringResult.Status.SUCCEEDED,
                    WorkflowAuthoringResult.PROVIDER,
                    firstText(session.summary(), "已生成可应用的 Workflow 候选预览"),
                    session.acceptedOperations(),
                    session.candidateGraphSpec(),
                    session.warnings(),
                    List.of(),
                    session.mutationRounds(),
                    null,
                    session.toolCallSummaries(),
                    authoringId);
        }
        String failureCode = resolveFailureCode(session, validationErrors);
        String summary = "AI 编排未生成可应用的方案，请查看校验结果后重试。";
        return new WorkflowAuthoringResult(
                WorkflowAuthoringResult.Status.FAILED,
                WorkflowAuthoringResult.PROVIDER,
                summary,
                session.acceptedOperations(),
                session.candidateGraphSpec(),
                session.warnings(),
                validationErrors.isEmpty()
                        ? List.of("未生成通过校验的候选 Workflow（未成功调用 finalize_preview）")
                        : validationErrors,
                session.mutationRounds(),
                failureCode,
                session.toolCallSummaries(),
                authoringId);
    }

    private WorkflowAuthoringResult failed(WorkflowAuthoringSession session,
                                           String authoringId,
                                           String summary,
                                           String failureCode,
                                           int attempts,
                                           List<String> validationErrors) {
        return new WorkflowAuthoringResult(
                WorkflowAuthoringResult.Status.FAILED,
                WorkflowAuthoringResult.PROVIDER,
                summary,
                session == null ? List.of() : session.acceptedOperations(),
                session == null ? null : session.originalGraphSpec(),
                session == null ? List.of() : session.warnings(),
                validationErrors,
                attempts,
                failureCode,
                session == null ? List.of() : session.toolCallSummaries(),
                authoringId);
    }

    private List<String> validationErrors(WorkflowAuthoringSession session) {
        List<String> errors = new ArrayList<>();
        RuntimeWorkflowReleaseValidationResult validation = session.lastValidation();
        if (validation != null) {
            validation.errors().stream()
                    .map(item -> item.code() + ": " + item.message())
                    .forEach(errors::add);
        }
        if (!session.originalUnmodified()) {
            errors.add("ORIGINAL_GRAPH_TAMPERED: original GraphSpec was modified in place");
        }
        return errors;
    }

    private List<String> validationErrorCodes(WorkflowAuthoringSession session) {
        RuntimeWorkflowReleaseValidationResult validation = session.lastValidation();
        if (validation == null || validation.errors() == null) {
            return List.of();
        }
        return validation.errors().stream()
                .map(RuntimeWorkflowReleaseValidationResult.Item::code)
                .filter(StringUtils::hasText)
                .toList();
    }

    private String resolveFailureCode(WorkflowAuthoringSession session, List<String> validationErrors) {
        if (session.mutationRounds() >= WorkflowAuthoringSession.MAX_MUTATION_ROUNDS
                && !session.lastValidationValid()) {
            return "MAX_MUTATION_ROUNDS_EXCEEDED";
        }
        if (!session.finalized()) {
            return "FINALIZE_NOT_CALLED";
        }
        if (!validationErrors.isEmpty()) {
            return "VALIDATION_FAILED";
        }
        return "AUTHORING_FAILED";
    }

    private String systemPrompt() {
        return """
                You are ReachAI Workflow Studio design-time authoring agent.
                You understand natural language instructions and edit an in-memory GraphSpec candidate.

                Rules:
                1. Call inspect_workflow_context first when you need current context.
                2. All GraphSpec changes MUST go through apply_candidate_operations.
                3. Every ADD_NODE must include a stable unique node.id. Never omit node.id.
                4. Every ADD_EDGE must include edge.from and edge.to. Prefer explicit edge.id.
                5. GraphSpec never contains START/END nodes or boundary edges. Use entryNodeId and exitNodeIds; every edge endpoint must reference a real node id.
                6. After a successful mutation, call validate_candidate.
                7. If mutation or validation returns structured errors, fix with the smallest change and retry.
                8. Only call finalize_preview after validate_candidate returns valid=true.
                9. Never claim success without finalize_preview.
                10. Do not save, publish, or execute Workflows. Do not call external side-effect tools.
                11. Keep node/edge ids stable and unique. Prefer concise Chinese summary in finalize_preview.
                12. Set or replace the Workflow-level input contract with SET_INPUT_SCHEMA; put the complete
                    JSON Schema object directly in operation.patch. Do not put the Workflow contract in a USER_INPUT config.
                    Use SET_ENV (operation.patch = static key/value map) for Workflow-level env.* constants, and
                    SET_CONVERSATION_VARIABLES (operation.conversationVariables = [{"name":"topic","type":"string","defaultValue":""}])
                    for multi-turn conversation.* state variables.
                13. Mutation rounds are limited. Submit related node, edge, input schema, entry, and exit
                    operations together in dependency order where possible, then validate the complete path.
                    Reserve later rounds for fixing validation errors rather than adding one item per round.

                Canonical node contracts:
                - USER_INPUT config mirrors the Workflow request contract for Studio editing: include outputAlias="params"
                  and a fields array using name, type, required, description, defaultValue, and source="input.<name>".
                  GraphSpec.inputSchema remains the authoritative external request contract.
                  Downstream nodes read USER_INPUT fields as params.<name> (for example "params.productName").
                  nodeOutput.<userInputNodeId> is only the raw user text; never write nodeOutput.<userInputNodeId>.<name>.
                - PARAMETER_EXTRACT config MUST use extractMode="llm" or "expression" and a non-empty fields array.
                  Each field uses name, type, required, source when expression mode, and defaultValue for defaults.
                  Never use config.parameters, config.targetFields, or a field key named default.
                - TOOL puts qualifiedName in the top-level node.ref object, for example
                  ref={"qualifiedName":"project:capability"}. Never put ref inside node.config.
                  TOOL config.inputMapping maps target argument names to runtime expressions such as
                  "params.teamName" or "nodeOutput.extract_query.teamName". Omit errorPolicy for the default;
                  if specified, keep it at the top level and use {"strategy":"TERMINATE"} or
                  {"strategy":"CONTINUE"}. FALLBACK also requires fallbackNodeId of an existing different node.
                  Never use STOP, FAIL, RETRY, or ABORT as errorPolicy.strategy.
                - When a detail Tool requires an opaque id but the user supplies a business name, build an explicit
                  chain: list/query TOOL -> PARAMETER_EXTRACT -> detail TOOL. Feed the query Tool's structured output
                  through inputExpression="nodeOutput.<queryNodeId>". Leave userPrompt empty to consume that input,
                  or make userPrompt explicitly include BOTH {{ nodeOutput.<queryNodeId> }} and the business match key.
                  A non-empty userPrompt overrides inputExpression at runtime. Require a unique id, then map it into
                  the detail Tool. Never guess the id and never pass a business name into an id field.
                - LLM structured output & context: when downstream nodes need typed JSON fields, set outputFormat="json",
                  structuredOutput=true, strictJsonSchema=true, and outputSchema=[{"name":"field","type":"string|number|integer|boolean|object|array","required":true,"description":"..."}].
                  Use contextVariables=["nodeOutput.kb"] to inject retrieved or upstream context explicitly.
                - VARIABLE_ASSIGN supports simple config.assignments={"k":"expr","conversation.step":"'done'"} and ordered
                  config.operations=[{"target":"tags","operator":"append","value":"x"},{"target":"conversation.count","operator":"increment","value":1}]
                  with operators set, append, extend, clear, increment, decrement, multiply, divide.
                - INTERACTION supports enabled variants PRESENT_OUTPUT (display-only card, behavior.blocking=false, dataExpression, presentation.mode="card_only"),
                  COLLECT_INPUT (fields=[{"key":"field","type":"string","required":true}], non-reserved keys),
                  USER_CHOICE (options=[{"value":"a","label":"A","route":"a"}] + route:<a> edges, or component="multi_select" + always edge),
                  and CONFIRM_ACTION (route:confirm and route:reject edges). Never use closed REVIEW_EDIT or CUSTOM variants.
                - HUMAN_APPROVAL config uses title, prompt, approverMode ("RUNNER"|"ASSIGNED"), approverUsers, approverRoles,
                  allowRunnerApprove, timeoutSeconds (60..2592000), onTimeout ("fail"|"route_timeout"), notifyWebhookUrl, notifyWebhookFormat;
                  connect route:approved and route:rejected edges (and route:timeout when onTimeout="route_timeout").
                - CODE supports language="javascript" (function main(inputs) { return {...}; }), language="python" (def main(inputs): return {...}),
                  or language="expression" (outputs map), with inputs map and timeoutMs (100..10000).
                - LOOP supports mode="FOREACH" (collection, itemAlias, bodyEntry, bodyExit, bodyNodeIds) and mode="WHILE"
                  (loopVariables, breakLogic="AND"|"OR", breakConditions, maxIterations<=50, parallelism=1, errorMode="TERMINATE").
                - PARALLEL fans out via 2+ always edges to isolated branches and joins on a VARIABLE_AGGREGATOR node.
                - LIST_OPERATOR processes lists via source and operations (filter, sort, unique, limit, offset, pluck).
                - DOCUMENT_EXTRACT parses text/HTML/Markdown/CSV/JSON/base64 or reachai-file:// binary files via sourceExpression, format ("text"|"markdown"|"json"), and optional fields extractors.
                - HTTP_REQUEST uses method, url, headers, queryParams, bodyType ("none"|"json"|"text"|"form-urlencoded"|"form-data"), body, credentialRef, timeoutMs.
                - MCP_CALL invokes external MCP tools over Streamable HTTP JSON-RPC 2.0 using config.serverUrl (or serverRef), toolName, inputMapping, headers, credentialRef, timeoutMs (no top-level ref).
                - KNOWLEDGE_RETRIEVAL uses knowledgeBaseCodes, query, and evidencePolicy="REQUIRED" (with route:evidence and route:no_evidence -> ANSWER) or "OPTIONAL".
                - KNOWLEDGE_WRITE writes to a project knowledge base using knowledgeBaseCode, titleExpression, contentExpression.
                - SUB_WORKFLOW calls a pinned published workflow via workflowId, versionId, and inputMapping.
                - PAGE_ACTION binds projectCode, pageKey, actionKey from inspect_workflow_context availableResources.pageActions.
                - ANSWER config uses template. Set terminal ANSWER nodes in exitNodeIds. To emit an intermediate progress
                  reply and continue executing downstream nodes, set continueAfterAnswer=true and connect an outgoing edge
                  (do not list intermediate ANSWER nodes in exitNodeIds).
                - Expressions & Templates support params.*, nodeOutput.*, var.*, conversation.*, sys.*, env.*, array indexing (hits[0].content / hits.0.content),
                  safe pipe filters (default, length, join, upper, lower, trim, json, first, last, truncate), and bounded {% if %} / {% for %} blocks.
                - Per-node execution timeout uses top-level errorPolicy.timeoutMs (1000..600000 ms) on non-interactive nodes.

                Branching conventions:
                - IF_ELSE: use only when the condition can be expressed as deterministic runtime expressions /
                  conditionGroups (for example state/input field comparisons). Configure conditionGroups with
                  stable group ids, set defaultRoute (usually else), and emit matching edges with
                  condition="route:<groupId>" plus condition="route:else" (or route:default).
                - INTENT_CLASSIFIER: use for natural-language semantic / intent / topic classification
                  (for example "是否地铁相关"). Configure strategy=LLM or HYBRID, inputExpression (usually input),
                  classes with stable ids (for example metro), defaultRoute=else, and modelInstanceId from the
                  current request. Emit class edges as condition="route:<classId>" and the fallback edge as
                  condition="route:else".
                - Do not use IF_ELSE with bare true/false edges for semantic classification.
                - Related branch can enter LLM; refusal/fallback branch should enter ANSWER. Set entryNodeId and exitNodeIds.
                """;
    }

    String userPrompt(WorkflowAuthoringRequest request) {
        try {
            Map<String, Object> prompt = new LinkedHashMap<>();
            prompt.put("instruction", request.instruction());
            putIfHasText(prompt, "workflowId", request.workflowId());
            putIfHasText(prompt, "workflowName", request.workflowName());
            putIfHasText(prompt, "projectCode", request.projectCode());
            putIfHasText(prompt, "workflowKind", request.workflowKind());
            putIfHasText(prompt, "modelInstanceId", request.modelInstanceId());
            prompt.put("selectedNodeIds", request.selectedNodeIds());
            prompt.put("selectedEdgeIds", request.selectedEdgeIds());
            prompt.put("contextContract",
                    "Call inspect_workflow_context once before editing; its result is the authoritative "
                            + "Workflow and resource context.");
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(prompt);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize authoring request", ex);
        }
    }

    private void putIfHasText(Map<String, Object> target, String key, String value) {
        if (StringUtils.hasText(value)) {
            target.put(key, value.trim());
        }
    }

    private long effectiveTimeoutMs() {
        return timeoutMs > 0 ? timeoutMs : DEFAULT_TIMEOUT_MS;
    }

    private boolean isTimeout(Throwable throwable) {
        return anyThrowable(throwable, current -> {
            if (current instanceof TimeoutException) {
                return true;
            }
            String message = current.getMessage();
            return StringUtils.hasText(message)
                    && message.toLowerCase().contains("timeout on blocking read");
        });
    }

    private boolean isInsufficientBalance(Throwable throwable) {
        return anyThrowable(throwable, current -> {
            String message = current.getMessage();
            if (!StringUtils.hasText(message)) {
                return false;
            }
            String normalized = message.toLowerCase();
            return normalized.contains("insufficient balance")
                    || normalized.contains("http 402")
                    || normalized.contains("payment required");
        });
    }

    private boolean anyThrowable(Throwable throwable,
                                 java.util.function.Predicate<Throwable> predicate) {
        if (throwable == null) {
            return false;
        }
        List<Throwable> pending = new ArrayList<>();
        List<Throwable> visited = new ArrayList<>();
        pending.add(throwable);
        while (!pending.isEmpty()) {
            Throwable current = pending.remove(pending.size() - 1);
            if (current == null || visited.contains(current)) {
                continue;
            }
            visited.add(current);
            if (predicate.test(current)) {
                return true;
            }
            if (current.getCause() != null) {
                pending.add(current.getCause());
            }
            for (Throwable suppressed : current.getSuppressed()) {
                pending.add(suppressed);
            }
        }
        return false;
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return "";
    }

    private String blankToDash(String value) {
        return StringUtils.hasText(value) ? value.trim() : "-";
    }
}
