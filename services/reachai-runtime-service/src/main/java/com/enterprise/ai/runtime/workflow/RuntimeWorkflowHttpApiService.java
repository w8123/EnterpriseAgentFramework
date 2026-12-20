package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.capability.HttpApiConsoleContracts;
import com.enterprise.ai.common.capability.HttpApiDraftTrialPolicy;
import com.enterprise.ai.common.capability.HttpApiFirstCallPolicy;
import com.enterprise.ai.common.capability.HttpApiRequestPolicy;
import com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy;
import com.enterprise.ai.common.capability.HttpApiResponseProtection;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialRuntime;
import com.enterprise.ai.runtime.execution.RuntimeHttpApiToolExecutionPort;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.runops.consolehttpapi.RuntimeHttpApiConnectionService;
import com.enterprise.ai.runtime.runops.consolehttpapi.RuntimeHttpApiVerificationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** Owner-backed, version-pinned HTTP API TOOL projection. Never creates a Console invocation. */
@Service
@RequiredArgsConstructor
public class RuntimeWorkflowHttpApiService implements RuntimeHttpApiToolExecutionPort {
    private final RuntimeCapabilityCatalogClient capability;
    private final RuntimeHttpApiConnectionService connections;
    private final RuntimeWorkflowHttpApiPinMapper pins;
    private final WorkflowHttpClient http;
    private final ObjectMapper json;
    private final ThreadLocal<DraftScope> draftScope = new ThreadLocal<>();

    @Override
    public Object captureThreadScope() {
        return draftScope.get();
    }

    @Override
    public void installThreadScope(Object captured) {
        if (captured instanceof DraftScope scope) draftScope.set(scope);
    }

    @Override
    public void clearThreadScope() {
        draftScope.remove();
    }

    public record ReleasePin(long id, String acceptedContractHash) { }
    /** Request-only immutable facts; neither origin nor credential value is included. */
    public record DraftPin(String workflowId, String revision, String nodeId, long apiId,
                           String qualifiedName, Long projectId, String projectCode, String environment,
                           String acceptedContractHash, String sourceSetRevision,
                           Long connectionRevision, String credentialRevision) { }

    /**
     * Request-local set of pinned API nodes for one whole-draft trial. Only these nodes may dispatch, each with a
     * bounded number of read-only calls (loops/retries), and every call rechecks the draft and owner facts.
     */
    private record DraftScope(Map<String, DraftPin> pins, Supplier<Boolean> revisionCurrent,
                              Map<String, AtomicInteger> dispatches, AtomicInteger total) { }

    public DraftPin prepareDraft(GraphSpec.Node node, RuntimeWorkflowDefinitionEntity workflow,
                                 String revision, WorkflowReadOnlyTrialPolicy.Target allowed) {
        if (workflow == null || allowed == null || node == null || node.getRef() == null
                || !StringUtils.hasText(revision) || !Objects.equals(node.getId(), allowed.nodeId())
                || !Objects.equals(node.getRef().getQualifiedName(), allowed.qualifiedName())
                || apiId(node) != allowed.apiId()) throw invalid("HTTP_API_TRIAL_TARGET_CHANGED");
        Current current = current(allowed.apiId(), allowed.qualifiedName(),
                workflow.getProjectId(), workflow.getProjectCode());
        if (!HttpApiDraftTrialPolicy.readOnlyOwner(current.owner().httpMethod(),
                current.owner().acceptedContract())
                || HttpApiFirstCallPolicy.unsupportedReason(current.owner().acceptedContract()) != null) {
            throw invalid("HTTP_API_TRIAL_READ_ONLY_REQUIRED");
        }
        return new DraftPin(workflow.getId(), revision, node.getId(), allowed.apiId(),
                allowed.qualifiedName(), current.owner().projectId(), current.owner().projectCode(),
                current.owner().environment(), current.owner().acceptedContractHash(),
                current.owner().sourceSetRevision(), current.connection().revision(),
                current.credential() == null ? null : current.credential().revision());
    }

    public <T> T withDraftScope(Collection<DraftPin> pins, Supplier<Boolean> revisionCurrent, Supplier<T> action) {
        if (pins == null || revisionCurrent == null || action == null || draftScope.get() != null) {
            throw invalid("HTTP_API_TRIAL_SCOPE_INVALID");
        }
        Map<String, DraftPin> byNode = new LinkedHashMap<>();
        Map<String, AtomicInteger> counters = new LinkedHashMap<>();
        for (DraftPin pin : pins) {
            if (pin == null || !StringUtils.hasText(pin.nodeId()) || byNode.put(pin.nodeId(), pin) != null) {
                throw invalid("HTTP_API_TRIAL_SCOPE_INVALID");
            }
            counters.put(pin.nodeId(), new AtomicInteger());
        }
        draftScope.set(new DraftScope(Map.copyOf(byNode), revisionCurrent, Map.copyOf(counters), new AtomicInteger()));
        try { return action.get(); }
        finally { draftScope.remove(); }
    }

    public ReleasePin pin(GraphSpec.Node node, RuntimeWorkflowDefinitionEntity workflow, String reference) {
        if (workflow == null || !StringUtils.hasText(workflow.getId())
                || workflow.getProjectId() == null || workflow.getProjectId() <= 0
                || !StringUtils.hasText(workflow.getProjectCode()) || !StringUtils.hasText(node.getId())) {
            throw invalid("HTTP_API_WORKFLOW_SCOPE_REQUIRED");
        }
        long apiId = apiId(node);
        Current current = current(apiId, reference, workflow.getProjectId(), workflow.getProjectCode());
        RuntimeWorkflowHttpApiPinEntity row = new RuntimeWorkflowHttpApiPinEntity();
        row.setWorkflowId(workflow.getId());
        row.setNodeId(node.getId());
        row.setApiId(apiId);
        row.setQualifiedName(reference);
        row.setProjectId(current.owner().projectId());
        row.setProjectCode(current.owner().projectCode());
        row.setEnvironment(current.owner().environment());
        row.setAcceptedContractHash(current.owner().acceptedContractHash());
        row.setSourceSetRevision(current.owner().sourceSetRevision());
        row.setConnectionRevision(current.connection().revision());
        row.setCredentialRevision(current.credential() == null ? null : current.credential().revision());
        row.setCreatedAt(LocalDateTime.now());
        if (pins.insert(row) != 1 || row.getId() == null) throw invalid("HTTP_API_PIN_PERSISTENCE_FAILED");
        return new ReleasePin(row.getId(), row.getAcceptedContractHash());
    }

    public void bindVersion(GraphSpec.Node node, long versionId) {
        Long pinId = node == null || node.getRef() == null ? null : node.getRef().getDefinitionId();
        RuntimeWorkflowHttpApiPinEntity row = pinId == null || pinId <= 0 ? null : pins.selectById(pinId);
        if (row == null || versionId <= 0 || row.getWorkflowVersionId() != null
                || !Objects.equals(row.getNodeId(), node.getId())
                || !Objects.equals(row.getQualifiedName(), node.getRef().getQualifiedName())
                || !Objects.equals(row.getAcceptedContractHash(), node.getRef().getContractHash())
                || !Objects.equals(row.getApiId(), apiId(node))) throw invalid("HTTP_API_PIN_VERSION_INVALID");
        row.setWorkflowVersionId(versionId);
        if (pins.updateById(row) != 1) throw invalid("HTTP_API_PIN_VERSION_INVALID");
    }

    public void validatePinned(GraphSpec.Node node) {
        checkedCurrent(requirePin(node));
    }

    public HttpApiResponseProtection prepareInputProtection(GraphSpec.Node node, Map<String, Object> input) {
        Current current = checkedCurrent(requirePin(node));
        Map<String, Object> path = new LinkedHashMap<>(), query = new LinkedHashMap<>(), body = new LinkedHashMap<>();
        if (input != null) input.forEach((key, value) -> {
            if (key.startsWith("pathParams.")) path.put(key.substring(11), value);
            if (key.startsWith("queryParams.")) query.put(key.substring(12), value);
            if (key.startsWith("body.")) body.put(key.substring(5), value);
        });
        Object completeBody = input != null && input.containsKey("body") ? input.get("body") : body;
        return HttpApiResponseProtection.prepare(current.owner().acceptedContract(), path, query, completeBody,
                current.credential() == null ? null : current.credential().secret());
    }

    /** Read server-created release pins even before their final version binding; no author-provided risk is trusted. */
    public String publishedRiskFloor(GraphSpec.Node node) {
        Long id = node == null || node.getRef() == null ? null : node.getRef().getDefinitionId();
        var row = id == null ? null : pins.selectById(id);
        if (row == null || !Objects.equals(row.getNodeId(), node.getId())
                || !Objects.equals(row.getApiId(), apiId(node))
                || !Objects.equals(row.getQualifiedName(), node.getRef().getQualifiedName())
                || !Objects.equals(row.getAcceptedContractHash(), node.getRef().getContractHash())) {
            throw invalid("HTTP_API_PUBLISHED_PIN_INVALID");
        }
        Current current = checkedCurrent(row);
        return HttpApiRequestPolicy.requiresWriteConfirmation(current.owner().acceptedContract().path("sideEffect").asText()) ? "WRITE" : null;
    }

    /**
     * After a project credential was replaced, lets the published read-only flows of that system use it
     * without a new flow version (so nothing that points at the flow version has to be republished).
     * Only the credential may have changed: a changed contract, source or connection still needs a
     * republish, and so does every flow that writes.
     */
    public CredentialRefresh refreshReadOnlyCredentialPins(Long projectId, String projectCode) {
        if (projectId == null || projectId <= 0 || !StringUtils.hasText(projectCode)) {
            throw new IllegalArgumentException("projectId 和 projectCode 必填");
        }
        int refreshed = 0;
        int current = 0;
        int writes = 0;
        int other = 0;
        Map<String, Current> currentCache = new LinkedHashMap<>();
        List<RuntimeWorkflowHttpApiPinEntity> activePins = pins.selectActiveProjectPins(projectId, projectCode.trim());
        if (activePins == null) {
            activePins = List.of();
        }
        for (RuntimeWorkflowHttpApiPinEntity row : activePins) {
            String cacheKey = row.getApiId() + "|" + row.getQualifiedName();
            Current now;
            if (currentCache.containsKey(cacheKey)) {
                now = currentCache.get(cacheKey);
                if (now == null) {
                    other++;
                    continue;
                }
            } else {
                try {
                    now = current(row.getApiId(), row.getQualifiedName(), row.getProjectId(), row.getProjectCode());
                    currentCache.put(cacheKey, now);
                } catch (RuntimeException changed) {
                    currentCache.put(cacheKey, null);
                    other++;
                    continue;
                }
            }
            String credentialRevision = now.credential() == null ? null : now.credential().revision();
            if (!Objects.equals(row.getEnvironment(), now.owner().environment())
                    || !Objects.equals(row.getAcceptedContractHash(), now.owner().acceptedContractHash())
                    || !Objects.equals(row.getSourceSetRevision(), now.owner().sourceSetRevision())
                    || !Objects.equals(row.getConnectionRevision(), now.connection().revision())) {
                other++;
            } else if (Objects.equals(row.getCredentialRevision(), credentialRevision)) {
                current++;
            } else if (HttpApiRequestPolicy.requiresWriteConfirmation(
                    now.owner().acceptedContract().path("sideEffect").asText())) {
                writes++;
            } else {
                row.setCredentialRevision(credentialRevision);
                if (pins.updateById(row) == 1) refreshed++;
            }
        }
        return new CredentialRefresh(refreshed, current, writes, other);
    }

    /** refreshed: now on the new credential; writesNeedRepublish / otherNeedRepublish: left as they were. */
    public record CredentialRefresh(int refreshed, int alreadyCurrent, int writesNeedRepublish, int otherNeedRepublish) {
    }

    private Current checkedCurrent(RuntimeWorkflowHttpApiPinEntity row) {
        Current current = current(row.getApiId(), row.getQualifiedName(), row.getProjectId(), row.getProjectCode());
        if (!Objects.equals(row.getEnvironment(), current.owner().environment())
                || !Objects.equals(row.getAcceptedContractHash(), current.owner().acceptedContractHash())
                || !Objects.equals(row.getSourceSetRevision(), current.owner().sourceSetRevision())
                || !Objects.equals(row.getConnectionRevision(), current.connection().revision())
                || !Objects.equals(row.getCredentialRevision(),
                        current.credential() == null ? null : current.credential().revision())) {
            throw invalid("HTTP_API_PUBLISHED_PIN_STALE");
        }
        return current;
    }

    @Override
    public Invocation invoke(GraphSpec.Node node, Map<String, Object> input, WorkflowExecutionIdentity identity) {
        if (identity != null && identity.source() == WorkflowExecutionIdentity.Source.STUDIO_PROJECT_TEST) {
            return invokeDraft(node, input, identity);
        }
        try {
            RuntimeWorkflowHttpApiPinEntity row = requirePin(node);
            if (identity == null || !identity.canResolveProjectCredential()
                    || identity.source() == WorkflowExecutionIdentity.Source.DEBUG_UNTRUSTED

                    || !identity.authorizeProjectCredential(row.getProjectId(), row.getProjectCode())) {
                return failure("HTTP_API_WORKFLOW_IDENTITY_DENIED");
            }
            Current current = checkedCurrent(row);
            return dispatch(input, identity, current, row.getCredentialRevision());
        } catch (Rejected rejected) {
            return failure(rejected.getMessage());
        } catch (RuntimeException unavailable) {
            return failure("HTTP_API_WORKFLOW_PRE_DISPATCH_UNAVAILABLE");
        }
    }

    private Invocation invokeDraft(GraphSpec.Node node, Map<String, Object> input,
                                   WorkflowExecutionIdentity identity) {
        try {
            DraftScope scope = draftScope.get();
            DraftPin pin = scope == null || node == null ? null : scope.pins().get(node.getId());
            if (pin == null || !identity.canResolveProjectCredential()
                    || !identity.authorizeProjectCredential(pin.projectId(), pin.projectCode())
                    || node == null || node.getRef() == null
                    || !Objects.equals(pin.nodeId(), node.getId())
                    || !Objects.equals(pin.qualifiedName(), node.getRef().getQualifiedName())
                    || pin.apiId() != apiId(node)) return failure("HTTP_API_TRIAL_SCOPE_DENIED");
            if (!scope.revisionCurrent().get()) return failure("HTTP_API_TRIAL_DRAFT_STALE");
            Current current = current(pin.apiId(), pin.qualifiedName(), pin.projectId(), pin.projectCode());
            if (!HttpApiDraftTrialPolicy.readOnlyOwner(current.owner().httpMethod(),
                    current.owner().acceptedContract())
                    || HttpApiFirstCallPolicy.unsupportedReason(current.owner().acceptedContract()) != null) {
                return failure("HTTP_API_TRIAL_READ_ONLY_REQUIRED");
            }
            if (!Objects.equals(pin.environment(), current.owner().environment())
                    || !Objects.equals(pin.acceptedContractHash(), current.owner().acceptedContractHash())
                    || !Objects.equals(pin.sourceSetRevision(), current.owner().sourceSetRevision())
                    || !Objects.equals(pin.connectionRevision(), current.connection().revision())
                    || !Objects.equals(pin.credentialRevision(),
                            current.credential() == null ? null : current.credential().revision())) {
                return failure("HTTP_API_TRIAL_FACTS_STALE");
            }
            if (!scope.revisionCurrent().get()) return failure("HTTP_API_TRIAL_DRAFT_STALE");
            if (scope.dispatches().get(pin.nodeId()).incrementAndGet() > WorkflowReadOnlyTrialPolicy.MAX_DISPATCHES_PER_NODE
                    || scope.total().incrementAndGet() > WorkflowReadOnlyTrialPolicy.MAX_DISPATCHES) {
                return failure("HTTP_API_TRIAL_DISPATCH_LIMIT_EXCEEDED");
            }
            return dispatch(input, identity, current, pin.credentialRevision());
        } catch (Rejected rejected) {
            return failure(rejected.getMessage());
        } catch (RuntimeException unavailable) {
            return failure("HTTP_API_TRIAL_PRE_DISPATCH_UNAVAILABLE");
        }
    }

    private Invocation dispatch(Map<String, Object> input, WorkflowExecutionIdentity identity,
                                Current current, String credentialRevision) {
        String sideEffect = current.owner().acceptedContract().path("sideEffect").asText();
        boolean write = HttpApiRequestPolicy.requiresWriteConfirmation(sideEffect);
        boolean attempted = false;
        try {
            Map<String, Object> path = new LinkedHashMap<>();
            Map<String, Object> query = new LinkedHashMap<>();
            Map<String, Object> body = new LinkedHashMap<>();
            boolean wholeBody = input != null && input.containsKey("body");
            if (input != null) for (Map.Entry<String, Object> entry : input.entrySet()) {
                String key = entry.getKey();
                if (key != null && key.startsWith("pathParams.") && key.length() > "pathParams.".length()) {
                    path.put(key.substring("pathParams.".length()), entry.getValue());
                } else if (key != null && key.startsWith("queryParams.") && key.length() > "queryParams.".length()) {
                    query.put(key.substring("queryParams.".length()), entry.getValue());
                } else if ("body".equals(key)) {
                    // Complete JSON values preserve root arrays, scalars and nested DTOs.
                } else if (key != null && key.startsWith("body.") && key.length() > "body.".length() && !wholeBody) {
                    body.put(key.substring("body.".length()), entry.getValue());
                } else return new Invocation(false, "HTTP_API_WORKFLOW_INPUT_INVALID", null, null, key,
                        sideEffect, "NOT_DISPATCHED");
            }
            HttpApiRequestPolicy.BoundRequest bound;
            try {
                var contract = current.owner().acceptedContract();
                if (!write) fillPagingDefaults(contract, query);
                // A required object with no present optional fields is {}, not an absent body.
                // Optional absence stays null; mapped nulls and required fields are still validated by bind.
                boolean requiredObjectBody = "object".equals(contract.path("requestBody").path("schema").path("type").asText())
                        && contract.path("requestBody").path("required").asBoolean(false);
                bound = HttpApiRequestPolicy.bind(contract, path, query,
                        wholeBody ? input.get("body") : body.isEmpty() && !requiredObjectBody ? null : body, json);
            } catch (RuntimeException invalidInput) {
                return new Invocation(false, "HTTP_API_WORKFLOW_INPUT_INVALID", null, null,
                        invalidInputField(current.owner().acceptedContract(), invalidInput.getMessage()),
                        sideEffect, "NOT_DISPATCHED");
            }
            // This immutable value set survives a source/schema change while the response is in flight.
            var protection = HttpApiResponseProtection.prepare(current.owner().acceptedContract(), path, query,
                    bound.jsonBody(), current.credential() == null ? null : current.credential().secret());
            String requestBody = encodeBody(bound.jsonBody(), bound.bodyContentType());
            attempted = true;
            WorkflowHttpClient.HttpExecutionResult response = http.execute(new WorkflowHttpClient.HttpExecutionRequest(
                    bound.method(), current.connection().origin() + bound.encodedRoute(), bound.queryParams(),
                    bound.jsonBody() == null ? Map.of("Accept", "application/json")
                            : Map.of("Accept", "application/json", "Content-Type", "text/plain".equals(bound.bodyContentType())
                                    ? "text/plain;charset=UTF-8" : bound.bodyContentType()),
                    bound.jsonBody() == null ? "NONE" : "text/plain".equals(bound.bodyContentType()) ? "TEXT" : "JSON", requestBody,
                    WorkflowHttpClient.DEFAULT_TIMEOUT_MS, current.connection().credentialRef(), identity,
                    credentialRevision, !write));
            Integer status = response.statusCode() > 0 ? response.statusCode() : null;
            if (!response.success()) {
                boolean preDispatch = preDispatchCode(response.code());
                if (write && status == null && !preDispatch) {
                    return new Invocation(false, "HTTP_API_WORKFLOW_RESULT_UNCONFIRMED", null, null, null,
                            sideEffect, "UNCONFIRMED");
                }
                // Carry plain operator/user guidance for login and employee-token failures.
                boolean carryMessage = "RUNTIME_HTTP_LOGIN_FAILED".equals(response.code())
                        || isEmployeeTokenCode(response.code());
                return new Invocation(false, response.code(),
                        carryMessage ? response.body() : null, status, null,
                        sideEffect, preDispatch ? "NOT_DISPATCHED" : "CONFIRMED");
            }
            if (write && !HttpApiRequestPolicy.confirmsResponse(current.owner().acceptedContract(), response.parsedBody())) {
                return new Invocation(false, "HTTP_API_WORKFLOW_RESULT_UNCONFIRMED", null, status, null,
                        sideEffect, "UNCONFIRMED");
            }
            Object result = response.parsedBody() == null ? response.body() : response.parsedBody();
            if (!write) {
                String businessError = businessError(response.parsedBody());
                if (businessError != null) {
                    // HTTP 200 carrying the system's own failure (not signed in, bad paging, ...): not a result.
                    return new Invocation(false, "HTTP_API_BUSINESS_ERROR", businessError, status, null,
                            sideEffect, "CONFIRMED");
                }
            }
            return new Invocation(true, "RUNTIME_HTTP_API_EXECUTED", protection.protect(result),
                    response.statusCode(), null, sideEffect, "CONFIRMED");
        } catch (RuntimeException unavailable) {
            return new Invocation(false, attempted ? "HTTP_API_WORKFLOW_RESULT_UNCONFIRMED"
                    : "HTTP_API_WORKFLOW_PRE_DISPATCH_UNAVAILABLE", null, null, null, sideEffect,
                    attempted ? "UNCONFIRMED" : "NOT_DISPATCHED");
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper BUSINESS_ERROR_MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * The failure a business system reports inside an HTTP 200 body, or null. Deliberately narrow: an
     * explicit {@code success=false}, or an error code in a response envelope with no data payload.
     */
    static String businessError(Object parsedBody) {
        java.util.Map<?, ?> body;
        if (parsedBody instanceof java.util.Map<?, ?> map) {
            body = map;
        } else if (parsedBody instanceof com.fasterxml.jackson.databind.JsonNode node && node.isObject()) {
            body = BUSINESS_ERROR_MAPPER.convertValue(node, java.util.Map.class);
        } else {
            return null;
        }
        boolean failed = Boolean.FALSE.equals(body.get("success"));
        if (!failed) {
            boolean payload = false;
            for (String key : java.util.List.of("data", "result", "rows", "list", "records", "items", "content")) {
                if (body.get(key) != null) payload = true;
            }
            if (!payload) {
                boolean looksLikeEntity = body.containsKey("id")
                        && !body.containsKey("code") && !body.containsKey("resultCode")
                        && !body.containsKey("errcode") && !body.containsKey("errorCode")
                        && !body.containsKey("errCode")
                        && !body.containsKey("msg") && !body.containsKey("message") && !body.containsKey("error");
                if (!looksLikeEntity) {
                    for (String key : java.util.List.of("code", "resultCode", "errcode", "errorCode", "errCode", "status")) {
                        Object value = body.get(key);
                        Long number = value instanceof Number n ? Long.valueOf(n.longValue())
                                : value instanceof String text && text.matches("-?\\d{1,12}") ? Long.valueOf(text) : null;
                        if (number == null) continue;
                        if (number >= 400 && number <= 599) {
                            failed = true;
                        } else if (!"status".equals(key) && number != 0L && number != 200L && number != 201L && number != 204L
                                && (body.containsKey("msg") || body.containsKey("message") || body.containsKey("errmsg")
                                || body.containsKey("errorMessage") || body.containsKey("resultMsg") || body.containsKey("error"))) {
                            failed = true;
                        }
                    }
                }
            }
        }
        if (!failed) return null;
        for (String key : java.util.List.of("message", "msg", "resultMsg", "errmsg", "errorMessage", "error")) {
            if (body.get(key) instanceof String text && !text.isBlank()) {
                return text.length() > 200 ? text.substring(0, 200) : text;
            }
        }
        return "业务系统返回了失败结果";
    }

    /**
     * Injects first-page defaults ONLY when the API contract declares a paired pagination shape
     * (both a page-index parameter and a page-size parameter in query), avoiding hijacking standalone
     * domain filters such as {@code size}, {@code limit}, {@code current}, or {@code rows}.
     */
    static void fillPagingDefaults(com.fasterxml.jackson.databind.JsonNode contract, Map<String, Object> query) {
        String pageParam = null;
        String sizeParam = null;
        for (com.fasterxml.jackson.databind.JsonNode parameter : contract.path("parameters")) {
            String name = parameter.path("name").asText("");
            String type = parameter.path("schema").path("type").asText("");
            if ("PATH".equals(parameter.path("location").asText()) || name.isEmpty()
                    || !("integer".equals(type) || "number".equals(type))) continue;
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            if (pageParam == null && lower.matches("page|pageno|pagenum|pagenumber|pageindex|current|currentpage")) {
                pageParam = name;
            } else if (sizeParam == null && lower.matches("pagesize|size|limit|rows|perpage|per_page|page_size")) {
                sizeParam = name;
            }
        }
        if (pageParam == null || sizeParam == null) {
            return;
        }
        Object givenPage = query.get(pageParam);
        if (givenPage == null || !StringUtils.hasText(String.valueOf(givenPage))) {
            query.put(pageParam, 1);
        }
        Object givenSize = query.get(sizeParam);
        if (givenSize == null || !StringUtils.hasText(String.valueOf(givenSize))) {
            query.put(sizeParam, 10);
        }
    }

    private static boolean isEmployeeTokenCode(String code) {
        return code != null && Set.of(
                "RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED",
                "RUNTIME_HTTP_EMPLOYEE_TOKEN_UNAVAILABLE",
                "RUNTIME_HTTP_EMPLOYEE_TOKEN_UNSUPPORTED").contains(code);
    }

    private static boolean preDispatchCode(String code) {
        return code != null && (code.startsWith("RUNTIME_HTTP_EGRESS_") || isEmployeeTokenCode(code) || Set.of(
                "RUNTIME_HTTP_CREDENTIAL_REVISION_CHANGED", "RUNTIME_HTTP_CREDENTIAL_DENIED",
                "RUNTIME_HTTP_CREDENTIAL_UNAVAILABLE", "RUNTIME_HTTP_URL_REQUIRED", "RUNTIME_HTTP_LOGIN_FAILED",
                "RUNTIME_HTTP_CREDENTIAL_TYPE_UNSUPPORTED").contains(code));
    }

    private String encodeBody(Object body, String contentType) {
        if (body == null) return null;
        if ("text/plain".equals(contentType)) return (String) body;
        try { return json.writeValueAsString(body); }
        catch (Exception invalid) { throw new IllegalArgumentException("HTTP_API_WORKFLOW_INPUT_INVALID", invalid); }
    }

    private Current current(long apiId, String reference, Long projectId, String projectCode) {
        if (apiId <= 0 || !StringUtils.hasText(reference) || !reference.startsWith("http-api:")
                || projectId == null || projectId <= 0 || !StringUtils.hasText(projectCode)) {
            throw invalid("HTTP_API_OWNER_IDENTITY_INVALID");
        }
        HttpApiConsoleContracts.ExecutionContext owner = capability.getHttpApiExecutionContext(apiId, projectCode);
        if (owner == null || owner.contractVersion() != HttpApiConsoleContracts.VERSION
                || !Objects.equals(owner.apiId(), apiId) || !Objects.equals(owner.qualifiedName(), reference)
                || !Objects.equals(owner.projectId(), projectId)
                || !Objects.equals(owner.projectCode(), projectCode)
                || !StringUtils.hasText(owner.environment())) throw invalid("HTTP_API_OWNER_CHANGED");
        if (!owner.sourceConfirmed() || !"ACCEPTED".equals(owner.sourceStatus())
                || !Objects.equals(owner.acceptedContractHash(), owner.candidateContractHash())
                || !hash(owner.acceptedContractHash()) || !hash(owner.sourceSetRevision())) {
            throw invalid("HTTP_API_SOURCE_NOT_READY");
        }
        if (owner.acceptedContract() == null
                || !Objects.equals(owner.httpMethod(), owner.acceptedContract().path("identity").path("method").asText())
                || HttpApiRequestPolicy.unsupportedReason(owner.acceptedContract()) != null
                || RuntimeHttpApiVerificationService.isMarket(owner.qualifiedName()) && !"GET".equals(owner.httpMethod())) {
            throw invalid("HTTP_API_WORKFLOW_CONTRACT_UNSUPPORTED");
        }
        HttpApiConsoleContracts.ConnectionCommand command = new HttpApiConsoleContracts.ConnectionCommand(
                HttpApiConsoleContracts.VERSION, apiId, reference, projectId, projectCode, owner.environment(), null);
        HttpApiConsoleContracts.ConnectionView view = connections.read(command);
        RuntimeHttpApiConnectionService.ConnectionSnapshot connection = connections.snapshot(owner);
        if (view == null || !"CONFIGURED".equals(view.status()) || connection == null
                || !Objects.equals(view.revision(), connection.revision())
                || !Objects.equals(connection.projectId(), projectId)
                || !Objects.equals(connection.projectCode(), projectCode)
                || !Objects.equals(connection.environment(), owner.environment())) {
            throw invalid("HTTP_API_CONNECTION_NOT_READY");
        }
        RuntimeWorkflowCredentialRuntime credential = connections.selectedCredential(
                connection.authMode(), connection.credentialRef(), owner);
        if (credential != null && !StringUtils.hasText(credential.revision())) {
            throw invalid("HTTP_API_CREDENTIAL_REVISION_UNAVAILABLE");
        }
        if (RuntimeHttpApiVerificationService.isMarket(owner.qualifiedName())) {
            var proof = view.verification();
            if (proof == null || !"VERIFIED".equals(proof.status())
                    || !Objects.equals(owner.apiId(), proof.apiId())
                    || !Objects.equals(owner.acceptedContractHash(), proof.acceptedContractHash())
                    || !Objects.equals(owner.sourceSetRevision(), proof.sourceSetRevision())
                    || !Objects.equals(connection.revision(), proof.connectionRevision())
                    || !Objects.equals(credential == null ? null : credential.revision(), proof.credentialRevision())) {
                throw invalid("HTTP_API_MARKET_VERIFICATION_REQUIRED");
            }
        }
        return new Current(owner, connection, credential);
    }

    private RuntimeWorkflowHttpApiPinEntity requirePin(GraphSpec.Node node) {
        Long pinId = node == null || node.getRef() == null ? null : node.getRef().getDefinitionId();
        RuntimeWorkflowHttpApiPinEntity row = pinId == null || pinId <= 0 ? null : pins.selectById(pinId);
        if (row == null || row.getWorkflowVersionId() == null || row.getWorkflowVersionId() <= 0
                || !Objects.equals(row.getNodeId(), node.getId())
                || !Objects.equals(row.getQualifiedName(), node.getRef().getQualifiedName())
                || !Objects.equals(row.getAcceptedContractHash(), node.getRef().getContractHash())
                || row.getApiId() != apiId(node)) throw invalid("HTTP_API_PUBLISHED_PIN_INVALID");
        return row;
    }

    private long apiId(GraphSpec.Node node) {
        Object raw = node == null || node.getConfig() == null ? null : node.getConfig().get("httpApiAssetId");
        if (!(raw instanceof Number value) || value.longValue() <= 0
                || value.doubleValue() != value.longValue()) throw invalid("HTTP_API_OWNER_ID_REQUIRED");
        return value.longValue();
    }

    private String invalidInputField(com.fasterxml.jackson.databind.JsonNode contract, String reason) {
        if (contract == null || reason == null) return null;
        for (var parameter : contract.path("parameters")) {
            String name = parameter.path("name").asText();
            String location = parameter.path("location").asText();
            if (name.isBlank() || !Set.of("PATH", "QUERY").contains(location)) continue;
            if (reason.endsWith("：" + name)) return ("PATH".equals(location) ? "pathParams." : "queryParams.") + name;
        }
        var fields = contract.path("requestBody").path("schema").path("properties").fieldNames();
        while (fields.hasNext()) {
            String name = fields.next();
            if (reason.endsWith("：" + name)) return "body." + name;
        }
        return null;
    }

    private static boolean hash(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
    private static Rejected invalid(String code) { return new Rejected(code); }
    private static Invocation failure(String code) { return new Invocation(false, code, null, null, null); }
    private static final class Rejected extends IllegalArgumentException {
        private Rejected(String code) { super(code); }
    }
    private record Current(HttpApiConsoleContracts.ExecutionContext owner,
                           RuntimeHttpApiConnectionService.ConnectionSnapshot connection,
                           RuntimeWorkflowCredentialRuntime credential) { }
}
