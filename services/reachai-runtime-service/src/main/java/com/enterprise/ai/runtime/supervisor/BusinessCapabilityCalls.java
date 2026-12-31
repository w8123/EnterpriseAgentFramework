package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.analytics.VerifiedReadPages;

import com.enterprise.ai.common.analytics.MetricEvidence;
import com.enterprise.ai.common.analytics.MetricConditions;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.CallRequest;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.CallResult;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.InputDefaults;
import com.enterprise.ai.runtime.execution.interaction.ReadArguments;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ToolResultBlock;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static com.enterprise.ai.runtime.supervisor.SupervisorProjectCapabilityToolbox.*;

/** Call state for one Session. Dispatch, continuation and fan-out run under the Session's single guard. */
@RequiredArgsConstructor
final class BusinessCapabilityCalls {
    enum Invocation { TOOL, PINNED_READ, RESUMED_READ }
    private static final String INCOMPLETE_SOURCE = "上游只核实了部分数据或应用了默认筛选，不能声称覆盖全部对象。";
    private static final String DEFAULT_FILTER_NOTICE =
            "本次查询已使用默认筛选条件。仅按返回范围说明结果，不要声称未筛选或覆盖全部数据，也不要猜测具体条件。";

    private final RuntimeAssistantCapabilityClient client;
    private final ObjectMapper objectMapper;
    private final String tenantId;
    private final String projectCode;
    private final String userId;
    private final boolean interfacesReadOnly;
    private final Host host;
    private final BusinessDiscovery settings;
    private final SupervisorPersonalBusinessCatalog personal;
    private final BusinessObjectBindings objects;
    private final BusinessReadFilters filters;
    private final AtomicInteger callCount = new AtomicInteger();
    private final MetricEvidence evidence = new MetricEvidence();
    final BusinessMetricChecks metrics = new BusinessMetricChecks();
    private final BusinessIdentifierGuard identifiers = new BusinessIdentifierGuard();
    private final BusinessArgumentDependencies dependencies = new BusinessArgumentDependencies(identifiers);
    final BusinessRetryGuard retries = new BusinessRetryGuard();
    private int analyses;
    private final List<Map<String,Object>> calculations = new ArrayList<>();
    private String projection;
    private String analysisGap;

    List<Map<String,Object>> calculations() { return List.copyOf(calculations); }
    private final AtomicInteger approvalPendingCount = new AtomicInteger();
    private volatile boolean confirmedBusinessData;
    private volatile String verifiedPeriod;
    /** An answer built on a failed last call did not get its data. */
    private volatile boolean lastCallFailed;
    private final java.util.concurrent.atomic.AtomicBoolean emptyKeywordSearch = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean requiresExplicitInput;
    private final Set<String> awaitingUserScope = ConcurrentHashMap.newKeySet();
    private final Set<String> waitingForChoice = ConcurrentHashMap.newKeySet();

    void requireUserChoice(String name) {
        if (readRevision(name) != null) waitingForChoice.add(name);
    }
    private final Map<String, String> riskByName = new ConcurrentHashMap<>();
    private final Map<String, String[]> sourceByName = new ConcurrentHashMap<>();
    private final Set<String> nonRetryable = ConcurrentHashMap.newKeySet();
    private final List<String> calledNames = java.util.Collections.synchronizedList(new ArrayList<>());

    private final Map<String, Map<String,Object>> inputContracts = new ConcurrentHashMap<>();
    private final Map<String, String> revisions = new ConcurrentHashMap<>();
    private final Set<String> approvalRequired = ConcurrentHashMap.newKeySet();
    private volatile Map<String,Object> collectionStatus = Map.of();
    private volatile String collectionNotice;

    private boolean hasInterfaces() { return personal != null || settings.interfaces(); }
    private boolean linked(String name) { return personal != null && personal.linked(name); }
    private String systemScope(String name) {
        return personal == null ? "owner:" + projectCode : personal.bindingScope(name);
    }

    Map<String,Object> collectionStatus() { return collectionStatus; }
    String collectionNotice() {
        var notes = java.util.stream.Stream.of(collectionNotice, projection, analysisGap)
                .filter(java.util.Objects::nonNull).toList();
        return notes.isEmpty() ? null : String.join("\n", notes);
    }
    Map<String,Object> inputContract(String name) { return inputContracts.getOrDefault(name, Map.of()); }

    int callCount() { return callCount.get(); }
    int approvalPendingCount() { return approvalPendingCount.get(); }
    boolean confirmedBusinessData() { return confirmedBusinessData; }
    String verifiedPeriod() {
        return callCount.get() == 1 && !lastCallFailed && confirmedBusinessData ? verifiedPeriod : null;
    }
    boolean lastCallFailed() { return lastCallFailed; }
    boolean requiresExplicitInput() { return requiresExplicitInput; }
    List<String> calledNames() { synchronized (calledNames) { return List.copyOf(calledNames); } }

    int beginPage(String name) {
        calledNames.add(name);
        return callCount.incrementAndGet();
    }

    void finishPage(boolean success) { lastCallFailed = !success; }

    boolean reviewFirstEmptySearch() {
        return callCount.get() == 1 && !lastCallFailed && emptyKeywordSearch.getAndSet(false);
    }

    List<String> names() { return revisions.keySet().stream().sorted().toList(); }

    void restore(String name, String revision, Map<String,Object> schema, int used) {
        callCount.set(used);
        revisions.put(name, revision);
        riskByName.put(name, "READ");
        if (schema != null) inputContracts.put(name, schema);
    }

    void remember(String name, Map<String,Object> tool) {
        metrics.remember(name, systemScope(name), tool);
        inputContracts.put(name, SupervisorPromptSupport.schemaFromObject(tool.get("inputSchema")));
        objects.remember(name, tool.get("semanticCard"));
        if (Boolean.TRUE.equals(tool.get("requiresApproval"))) approvalRequired.add(name);
        else approvalRequired.remove(name);
        riskByName.put(name, firstText(text(tool.get("riskLevel")), "WRITE"));
        if (StringUtils.hasText(text(tool.get("revision")))) {
            revisions.put(name, text(tool.get("revision")));
            identifiers.remember(systemScope(name), inputContract(name));
        } else revisions.remove(name);
        if (StringUtils.hasText(text(tool.get("sourceRef"))))
            sourceByName.put(name, new String[]{text(tool.get("sourceKind")), text(tool.get("sourceRef"))});
        else sourceByName.remove(name);
    }

    String readRevision(String name) {
        if (!hasInterfaces() || callCount.get() >= MAX_CALLS || approvalRequired.contains(name)
                || !"READ".equalsIgnoreCase(riskByName.get(name))) return null;
        return revisions.get(name);
    }

    // After resume there is no live discovery history. Validate the model's hidden arguments
    // now, before storing them beside (but separate from) employee-entered values.
    boolean canPinArguments(String name, Map<String,Object> supplied) {
        if (readRevision(name) == null || awaitingUserScope.contains(name) || nonRetryable.contains(name)) return false;
        var scope = systemScope(name);
        var contract = inputContract(name);
        var period = metrics.checkPeriod(name,contract,supplied,host.question(),host.currentMonth(),objectMapper);
        return (period == null || period.error() == null || "MISSING_ARGUMENT".equals(period.error()))
                && !BusinessArgumentDependencies.misplacedDay(host.question(),contract,supplied)
                && !identifiers.conflicts(host.question(), scope, contract, supplied)
                && !dependencies.missing(host.question(), scope, contract, supplied);
    }

    BusinessReadFilters.Bound bindRead(String name, Map<String,Object> arguments, Object usage, Object carry,
                                       Set<String> editable) {
        if (readRevision(name) == null || Boolean.TRUE.equals(carry) && linked(name))
            throw new IllegalArgumentException("A verified read is required.");
        return filters.resolve(name, revisions.get(name), arguments, inputContract(name), objects.usages(name),
                usage, carry, editable);
    }

    @SuppressWarnings("unchecked")
    ToolResultBlock call(Map<String, Object> input, Invocation invocation, boolean full) {
        verifiedPeriod = null;
        String name = text(input.get("name"));
        if (!StringUtils.hasText(name)) {
            return ToolResultBlock.error("name is required");
        }
        name = name.trim();
        if (SEARCH_TOOL.equals(name) || CALL_TOOL.equals(name)) {
            return ToolResultBlock.error("name must be a capability returned by " + SEARCH_TOOL);
        }
        if (!revisions.containsKey(name))
            return ToolResultBlock.error("Use only a capability in this turn's authorized catalog"
                    + (full && !revisions.isEmpty() ? ". Use the exact published name, not the title, abbreviation or sourceRef. "
                    + "Choose only an exact subject and scope match from " + json(revisions.keySet().stream().sorted().toList())
                    + ". If none applies, answer directly without another lookup." : ""));
        // Model-generated parameters are not a user confirmation. Only a new user turn
        // can resolve an expired, changed or unavailable scope for this operation.
        if (invocation == Invocation.TOOL && waitingForChoice.contains(name)) {
            return ToolResultBlock.error("CHOICE_REQUIRED: 用户要求自己选择，不能替用户试查这个目标。修正补参卡或向用户追问。");
        }
        if (awaitingUserScope.contains(name)) {
            requiresExplicitInput = true;
            return ToolResultBlock.error("INPUT_DEFAULT_RECONFIRM: 请用户明确本次查询范围或重新设置默认值，不要自行补参重试。");
        }
        if (nonRetryable.contains(name)) {
            return ToolResultBlock.error("This operation already failed in this run and its outcome may be "
                    + "ambiguous; do not retry it. Explain the failure to the user.");
        }
        Map<String, Object> arguments = input.get("arguments") instanceof Map<?, ?> values
                ? new LinkedHashMap<>((Map<String, Object>) values) : new LinkedHashMap<>();
        // Only model-supplied fields require inference. Usage constants, confirmed paging filters
        // and typed bindings have separate sources and must not vouch for a model override.
        var supplied = arguments;
        boolean hasBindings = input.containsKey("bindings");
        boolean continuePages = input.containsKey("continuePages") && !Boolean.FALSE.equals(input.get("continuePages"));
        boolean requested = hasBindings || input.containsKey("collection") || input.containsKey("usageKey")
                || input.containsKey("continuePrevious") || continuePages;
        boolean boundWrite = hasBindings && "WRITE".equals(riskByName.get(name));
        if (hasBindings && (continuePages || !revisions.containsKey(name)))
            return ToolResultBlock.error("bindings 需要本轮已固定的能力，不能与 continuePages 同用。");
        if (boundWrite && (interfacesReadOnly || linked(name) || input.containsKey("collection")
                || input.containsKey("continuePrevious")))
            return ToolResultBlock.error("写入绑定仅允许本轮已授权的单值操作，不能续查或分页。");
        BusinessReadCollection.Request collection = null;
        VerifiedReadPages.Continuation cursor = null;
        BusinessReadFilters.Bound binding = null;
        BusinessObjectBindings.Plan plan = null;
        if (requested) {
            try {
                if (input.containsKey("collection") && (input.get("collection") == null || linked(name))
                        || input.containsKey("arguments") && !(input.get("arguments") instanceof Map)) {
                    return ToolResultBlock.error("Collection requires a local read with verified arguments.");
                }
                if (continuePages) {
                    if (!Boolean.TRUE.equals(input.get("continuePages")) || !arguments.isEmpty() || linked(name)
                            || input.containsKey("collection") || input.containsKey("usageKey") || input.containsKey("continuePrevious"))
                        return ToolResultBlock.error("Continue only the original query with no parameter changes.");
                    var prior = filters.forNextPage(name, readRevision(name));
                    cursor = prior.cursor();
                    collection = new BusinessReadCollection.Request("LIST", null, BusinessReadCollection.PAGE_LIMIT);
                    var next = VerifiedReadPages.resumeArguments(inputContract(name), prior.arguments(), cursor);
                    binding = bindRead(name, next, prior.usageKey(), false, Set.of());
                } else {
                    collection = BusinessReadCollection.request(input.get("collection"));
                    var requests = hasBindings ? BusinessObjectBindings.requests(input.get("bindings"))
                            : Map.<String,Map<?,?>>of();
                    binding = boundWrite
                            ? filters.resolve(name, revisions.get(name), arguments, inputContract(name),
                                    objects.usages(name), input.get("usageKey"), false, requests.keySet())
                            : bindRead(name, arguments, input.get("usageKey"), input.get("continuePrevious"), requests.keySet());
                    if (hasBindings) {
                        plan = objects.resolve(name, systemScope(name), binding, requests, inputContract(name),
                                readRevision(name) != null, !linked(name), collection != null, MAX_CALLS - callCount.get());
                    }
                }
                arguments = plan == null ? binding.args() : plan.calls().get(0).arguments();
                if (collection != null && !VerifiedReadPages.permitted(inputContract(name), arguments, cursor))
                    return ToolResultBlock.error("A verified page number starting at 1 and size of 1–100 are required. Do not guess paging parameters.");
            } catch (BusinessObjectBindings.Rejection rejected) {
                return ToolResultBlock.error(json(rejected.details));
            } catch (IllegalArgumentException invalid) {
                return ToolResultBlock.error("Check the read contract or ask for missing conditions. " + invalid.getMessage());
            }
        }
        BusinessMetricChecks.PeriodCheck period = null;
        if (invocation != Invocation.RESUMED_READ && readRevision(name) != null) {
            var batches = plan == null ? List.of(arguments) : plan.calls().stream().map(c -> c.arguments()).toList();
            for (var batch : batches) {
                period = metrics.checkPeriod(name,inputContract(name),batch,host.question(),host.currentMonth(),objectMapper);
                if (period == null || period.error() == null) continue;
                lastCallFailed = true;
                host.trace(name,Map.of("name",name),Map.of("dispatched",false,"outcomeCode",period.error()),
                        false,"PERIOD_MISMATCH",0);
                return ToolResultBlock.error(json(Map.of("success",false,"code","PERIOD_MISMATCH","dispatched",false,
                        "outcomeCode",period.error(),"expectedMonth",period.expected().toString(),
                        "message","未调用。请按原问题的自然月 "+period.expected()+" 核对年月参数并纠正。不可从页面月份或最新数据月份再回推。")));
            }
        }
        var selected = metrics.select(host.question(), name);
        var usageKey = binding == null ? null : binding.usage();
        var mismatch = metrics.precondition(name, selected, usageKey, arguments,host.question(),host.currentMonth(),
                input.get("bindings"),invocation == Invocation.RESUMED_READ);
        if (mismatch == null && !selected.isEmpty() && plan != null && plan.fanOut()) mismatch = "INCOMPLETE";
        if (mismatch != null) {
            lastCallFailed = true;
            requiresExplicitInput = !"SCOPE_MISMATCH".equals(mismatch);
            host.trace(name, Map.of("name",name), Map.of("dispatched",false,"outcomeCode",mismatch),
                    false,"METRIC_" + mismatch,0);
            return ToolResultBlock.error(json(Map.of("success",false,"code","METRIC_" + mismatch,
                    "dispatched",false,"outcomeCode",mismatch,"message",BusinessMetricChecks.notice(mismatch))));
        }
        // Verify only the caller's filters. Explicit bindings have already resolved typed values from
        // a same-system handle, and resumed input has its own employee-confirmed continuation.
        if (invocation != Invocation.RESUMED_READ && identifiers.conflicts(host.question(), systemScope(name),
                inputContract(name), binding == null ? arguments : binding.args())) {
            requiresExplicitInput = true;
            lastCallFailed = true;
            host.trace(name, Map.of("name", name), Map.of("dispatched", false),
                    false, BusinessIdentifierGuard.CODE, 0);
            return ToolResultBlock.error(json(Map.of("success", false, "code", BusinessIdentifierGuard.CODE,
                    "dispatched", false, "message", "参数中的对象标识与用户明确给出的编号不一致，尚未调用。"
                            + "请按原编号核对，若需要另一种标识请使用已核实的前序结果绑定，或向用户追问。不要猜测或改查其他对象。")));
        }
        if (invocation != Invocation.RESUMED_READ
                && BusinessArgumentDependencies.misplacedDay(host.question(), inputContract(name), supplied)) {
            lastCallFailed = true;
            host.trace(name, Map.of("name", name), Map.of("dispatched", false),
                    false, "PERIOD_DAY_CONFLICT", 0);
            return ToolResultBlock.error(json(Map.of("success", false, "code", "PERIOD_DAY_CONFLICT",
                    "dispatched", false, "message", "用户明确指定事件发生的具体日期，但对应时间参数只填了年月，完整日期出现在另一个参数。尚未调用。"
                            + "核对字段说明，将事件发生日与归属月份分别填写。如依据不足，请先追问。")));
        }
        if (invocation != Invocation.RESUMED_READ && (dependencies.missing(host.question(), systemScope(name),
                inputContract(name), supplied) || readRevision(name) != null
                && BusinessArgumentDependencies.implicitPeriod(host.question(), inputContract(name), arguments))) {
            requiresExplicitInput = true;
            lastCallFailed = true;
            host.trace(name, Map.of("name", name), Map.of("dispatched", false),
                    false, BusinessArgumentDependencies.CODE, 0);
            return ToolResultBlock.error(json(Map.of("success", false, "code", BusinessArgumentDependencies.CODE,
                    "dispatched", false, "retryable", false, "message", "缺少能核对该对象与请求条件的依据，尚未调用。不可用默认期间代替指定期间。"
                            + "只可用同一系统的前置查询核实映射，不能用其他对象或无关记录的时间、编号代替。"
                            + "如果已经查不到映射，请立即追问缺少的基准时间或对象标识，不要试填、扩大范围或重复查询。")));
        }
        var attempt = invocation == Invocation.TOOL && readRevision(name) != null && plan == null && collection == null
                ? retries.read(name, revisions.get(name), arguments, binding == null ? null : binding.usage()) : null;
        if (retries.blocked(attempt) || retries.repeatedMonth(attempt, inputContract(name), arguments)) {
            host.trace(name, Map.of("name", name), Map.of("dispatched", false), false, BusinessRetryGuard.READ_LIMIT, 0);
            return ToolResultBlock.error(json(retries.refusal()));
        }
        filters.reset();
        if (plan != null && plan.fanOut()) return fanOut(name, binding, plan);
        Set<String> arrays = plan == null ? Set.of() : plan.arrays();
        int callNo = callCount.incrementAndGet();
        if (callNo > MAX_CALLS) {
            callCount.decrementAndGet();
            return ToolResultBlock.error("Capability call limit reached; answer with the results already obtained");
        }
        String knownRisk = riskByName.get(name);
        boolean readOnly = "READ".equalsIgnoreCase(knownRisk);
        if (interfacesReadOnly && knownRisk != null && !readOnly) {
            callCount.decrementAndGet();
            return ToolResultBlock.error("This run may only call read-only capabilities found by "
                    + SEARCH_TOOL + "; answer with what is already known");
        }
        calledNames.add(name);
        String stepId = "capability-" + callNo;
        long started = System.nanoTime();
        host.phase(stepId, "capability", "started", "调用业务能力", "正在调用业务能力");
        Map<String, Object> traceInput = new LinkedHashMap<>();
        traceInput.put("name", name);
        traceInput.put("argumentKeys", new ArrayList<>(arguments.keySet()));
        try {
            boolean viaLink = linked(name);
            if (!viaLink && !settings.interfaces()) return ToolResultBlock.error("所属项目未开放接口调用");
            InputDefaults defaults = !viaLink && readOnly && invocation != Invocation.RESUMED_READ
                    && StringUtils.hasText(revisions.get(name)) ? host.inputDefaults() : null;
            CallResult result = viaLink ? personal.call(name, revisions.get(name), arguments)
                    : client.call(new CallRequest(tenantId, projectCode,
                    userId, personal == null ? name : personal.ownerName(name), arguments,
                    interfacesReadOnly || invocation != Invocation.TOOL || defaults != null || requested && !boundWrite ? Boolean.TRUE : null,
                    settings.scope(), revisions.get(name), defaults));
            requiresExplicitInput = defaults != null && result != null && !result.success()
                    && "INPUT_DEFAULT_RECONFIRM".equals(result.errorCode());
            if (requiresExplicitInput) awaitingUserScope.add(name);
            boolean applied = defaults != null && defaults.memoryRead() && result != null && !result.approvalPending()
                    && result.appliedDefaults() != null && result.appliedDefaults().stream().anyMatch(StringUtils::hasText);
            if (applied) {
                host.appliedDefaults(result.appliedDefaults(), result.success());
            }
            host.throwIfCancelled();
            var expectedSource = sourceByName.get(name);
            boolean sameSource = result != null && (expectedSource == null
                    || java.util.Objects.equals(expectedSource[0], result.sourceKind())
                    && java.util.Objects.equals(expectedSource[1], result.sourceRef()));
            if (result != null && StringUtils.hasText(result.riskLevel())
                    && (knownRisk == null || readOnly || !"READ".equalsIgnoreCase(result.riskLevel().trim()))) {
                riskByName.put(name, result.riskLevel().trim());
                readOnly = "READ".equalsIgnoreCase(result.riskLevel().trim());
            }
            if (sameSource && StringUtils.hasText(result.sourceKind()) && StringUtils.hasText(result.sourceRef())) {
                sourceByName.put(name, new String[]{result.sourceKind().trim(), result.sourceRef().trim()});
            }
            boolean success = result != null && result.success();
            boolean pending = success && result.approvalPending();
            lastCallFailed = !success;
            if (pending) {
                approvalPendingCount.incrementAndGet();
            }
            if (!success && !readOnly) {
                nonRetryable.add(name);
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("success", success);
            payload.put("approvalPending", pending);
            if (plan != null && !plan.sourceComplete()) payload.put("_incompleteSourceNotice", INCOMPLETE_SOURCE);
            // Keep the scope visible before even a truncated preview. Labels belong only to the user's receipt.
            if (applied && success && readOnly && !interfacesReadOnly && invocation == Invocation.TOOL) {
                payload.put("_defaultFiltersApplied", true);
                payload.put("_queryScopeNotice", DEFAULT_FILTER_NOTICE);
            }
            var verifiedHints = result == null ? null
                    : BusinessMetricChecks.applicableHints(result.semanticContext(),selected,usageKey);
            if (result != null) {
                payload.put("output", result.output());
                if (verifiedHints != null && !verifiedHints.isEmpty())
                    payload.put("_semanticContext", modelHints(verifiedHints));
                if (StringUtils.hasText(result.errorCode())) payload.put("code", result.errorCode());
                if (StringUtils.hasText(result.message())) payload.put("message", result.message());
            }
            Map<String, Object> outcome = new LinkedHashMap<>();
            if (personal != null) {
                payload.put("system", personal.source(name));
                outcome.put("system", personal.source(name));
            }
            outcome.put("approvalPending", pending);
            outcome.put("readOnly", readOnly);
            String[] source = sourceByName.get(name);
            if (source != null) {
                outcome.put("sourceKind", source[0]);
                outcome.put("sourceRef", source[1]);
            }
            if (result != null) {
                if (StringUtils.hasText(result.runId())) outcome.put("linkedRunId", result.runId());
                if (StringUtils.hasText(result.traceId())) outcome.put("linkedTraceId", result.traceId());
            }
            String code = success ? (pending ? "CAPABILITY_APPROVAL_PENDING" : "CAPABILITY_CALL_COMPLETED")
                    : firstText(result == null ? null : result.errorCode(), "CAPABILITY_CALL_FAILED");
            String outcomeCode = BusinessMetricChecks.outcome(success,pending,code,result == null ? null : result.output());
            if (personal == null && revisions.containsKey(name)) outcome.put("sourceRevision",revisions.get(name));
            if (personal == null && result != null && result.semanticContext() != null
                    && result.semanticContext().get("semanticRevision") instanceof Number revision)
                outcome.put("semanticRevision",revision);
            if (success && !pending && !selected.isEmpty() && (!readOnly || !sameSource || !"READ".equals(result.riskLevel()))) {
                lastCallFailed = true;
                outcome.put("outcomeCode","SOURCE_CHANGED");
                host.trace(name, traceInput, outcome, false,"METRIC_SOURCE_CHANGED",elapsed(started));
                host.phase(stepId,"capability","failed","核对业务结果","来源或执行契约已变化");
                retries.failed(attempt);
                return ToolResultBlock.error(json(Map.of("success",false,"code","METRIC_SOURCE_CHANGED",
                        "outcomeCode","SOURCE_CHANGED","message",BusinessMetricChecks.notice("SOURCE_CHANGED"))));
            }
            boolean upstream = false;
            if (success && readOnly && !pending) {
                if (binding != null && binding.inherited()) payload.put("_continuedFilters", true);
                if (binding != null && binding.usage() != null) payload.put("_usageKey", binding.usage());
                Map<String,Object> visibleOutput = result.output();
                if (invocation == Invocation.TOOL && !interfacesReadOnly) {
                    if (collection == null) BusinessReadScope.describeReadScope(payload, result.output(), inputContract(name), arguments);
                    if (callNo == 1 && !applied && payload.containsKey("_emptyReadNotice")
                            && arguments.get("keyword") instanceof String term && !term.isBlank()) {
                        emptyKeywordSearch.set(true);
                    }
                }
                if (collection != null) {
                    String target = name;
                    collection = new BusinessReadCollection.Request(collection.operation(), collection.field(),
                            Math.min(collection.maxPages(), MAX_CALLS - callNo + 1));
                    var set = BusinessReadCollection.collect(objectMapper, collection, inputContract(name), arguments,
                            cursor != null && applied ? null : result.output(), cursor,
                            next -> applied ? null : nextPage(target, next, defaults, result, arrays));
                    collectionStatus = set.coverage();
                    if (!set.complete()) {
                        if (collectionStatus.containsKey("firstPage")) {
                            collectionNotice = "以下仅为本次读取的第 " + collectionStatus.get("firstPage") + " 至 "
                                    + collectionStatus.get("lastPage") + " 页，共 " + collectionStatus.get("received")
                                    + " 条。业务系统报告总数为 " + collectionStatus.get("reportedTotal") + " 条。";
                        } else {
                            collectionNotice = "有查询未能核实全部记录或统计口径，无法提供该项的完整汇总。请缩小查询范围或核对业务条件。";
                        }
                    }
                    payload.put("_collection", collectionStatus);
                    visibleOutput = set.output();
                    payload.put("output", visibleOutput);
                } else {
                    var coverage = VerifiedReadPages.describe(result.output(), arguments);
                    if (!coverage.isEmpty()) payload.put("_collection", coverage);
                }
                boolean complete = !applied && (result.appliedDefaults() == null || result.appliedDefaults().isEmpty())
                        && (plan == null || plan.sourceComplete()) && visibleOutput != null
                        && completeOutput(visibleOutput, payload.get("_collection"));
                String listPath = collection != null && "LIST".equals(collection.operation())
                        ? VerifiedReadPages.listPath(result.output()) : null;
                boolean attested = sameSource && "READ".equals(knownRisk) && revisions.containsKey(name)
                        && !approvalRequired.contains(name) && expectedSource != null && "READ".equals(result.riskLevel())
                        && (collection == null || listPath != null && cursor == null);
                if (period != null && complete && attested && "SUCCESS".equals(outcomeCode)
                        && BusinessMetricChecks.hasValues(visibleOutput)) {
                    payload.put("verifiedPeriod",period.expected().toString());
                    payload.put("_periodNotice","已核对本次请求月份，不能再往前推算。核对返回数据，不可换月代答。");
                }
                if (!selected.isEmpty()) {
                    // Validate in isolation before this turn gains a reusable result handle or UI projection.
                    var hints = verifiedHints;
                    var probe = new LinkedHashMap<String,Object>();
                    if (attested && complete && json(payload).length() <= RESULT_LIMIT)
                        new MetricEvidence().capture(systemScope(name),name,hints,arguments,visibleOutput,listPath,true,probe);
                    else if (complete) complete = false;
                    outcomeCode = !attested ? "SOURCE_CHANGED" : metrics.verify(name,selected,usageKey,hints,
                            visibleOutput,complete,listPath,probe.get("_metricFields") instanceof Set<?> fields ? fields : Set.of());
                    if (!"SUCCESS".equals(outcomeCode) && !"EMPTY".equals(outcomeCode)) {
                        lastCallFailed = true;
                        outcome.put("outcomeCode",outcomeCode);
                        host.trace(name,traceInput,outcome,false,"METRIC_" + outcomeCode,elapsed(started));
                        host.phase(stepId,"capability","failed","核对业务结果","未能核实指标口径或返回字段");
                        retries.failed(attempt);
                        return ToolResultBlock.error(json(Map.of("success",false,"code","METRIC_" + outcomeCode,
                                "outcomeCode",outcomeCode,"message",BusinessMetricChecks.notice(outcomeCode))));
                    }
                }
                if (!hasBindings && !viaLink && !applied && !interfacesReadOnly && !approvalRequired.contains(name)
                        && (result.appliedDefaults() == null || result.appliedDefaults().isEmpty()))
                    filters.remember(name, revisions.get(name), binding == null ? null : binding.usage(), arguments, inputContract(name),
                            collection == null ? Map.of() : collectionStatus);
                var paths = host.readOutput(collection != null && Boolean.FALSE.equals(collectionStatus.get("complete"))
                        ? Map.of() : visibleOutput);
                if (paths != null && !paths.isEmpty()) payload.put("_uiPaths", paths);
                if (sameSource && "READ".equals(knownRisk) && revisions.containsKey(name)
                        && !approvalRequired.contains(name) && visibleOutput != null) {
                    complete = complete && !"FAILED".equals(outcomeCode) && !"INCOMPLETE".equals(outcomeCode);
                    objects.register(name, binding == null ? null : binding.usage(), systemScope(name),
                            visibleOutput, complete, listPath, payload);
                    if (attested) {
                        var hints = verifiedHints;
                        evidence.capture(systemScope(name),name,hints,arguments,visibleOutput,listPath,complete,payload);
                        if (payload.containsKey("_metricFields")) payload.put("_factType","OBSERVED");
                        upstream = complete;
                    }
                }
            }
            if (success && !pending && result.output() != null && !"FAILED".equals(outcomeCode)) confirmedBusinessData = true;
            if (readOnly && !pending) {
                payload.put("outcomeCode",outcomeCode);
                String notice = BusinessMetricChecks.notice(outcomeCode);
                if (!notice.isEmpty()) payload.put("_evidenceNotice",notice);
            }
            retries.completed(attempt, success, readOnly && !pending, payload);
            String body = json(payload);
            if (upstream && body.length() <= RESULT_LIMIT && !"{}".equals(body)
                    && payload.get("output") instanceof Map<?,?> output) {
                dependencies.observe(host.question(), systemScope(name), inputContract(name), arguments, output);
            }
            if (body.length() > RESULT_LIMIT) {
                payload.remove("verifiedPeriod");
                payload.remove("_periodNotice");
                body = boundedBusinessResult(payload, body);
                if (success && readOnly && !pending) outcomeCode = "INCOMPLETE";
            }
            outcome.put("outcomeCode",outcomeCode);
            if (personal == null && "SUCCESS".equals(outcomeCode) && payload.containsKey("_metricFields"))
                outcome.put("verifiedFields",BusinessMetricChecks.verified(verifiedHints,payload.get("_metricFields"),selected));
            host.trace(name, traceInput, outcome, success, code, elapsed(started));
            host.phase(stepId, "capability", success ? "completed" : "failed", "调用业务能力",
                    pending ? "已提交审批" : success ? "业务能力调用完成" : "业务能力调用未完成");
            if (upstream && "SUCCESS".equals(outcomeCode) && !"{}".equals(body)
                    && payload.get("verifiedPeriod") instanceof String actual) verifiedPeriod = actual;
            return success ? ToolResultBlock.text(body) : ToolResultBlock.error(body);
        } catch (RuntimeException failure) {
            host.throwIfCancelled();
            retries.failed(attempt);
            lastCallFailed = true;
            if (!readOnly) {
                nonRetryable.add(name);
            }
            host.trace(name, traceInput, Map.of("readOnly", readOnly, "outcomeCode", "FAILED"), false, "CAPABILITY_CALL_UNCONFIRMED",
                    elapsed(started));
            host.phase(stepId, "capability", "failed", "调用业务能力", "业务能力调用未完成");
            return ToolResultBlock.error(json(Map.of("success", false, "code", "CAPABILITY_CALL_UNCONFIRMED",
                    "retryable", readOnly,
                    "message", readOnly ? "The call did not complete; it is safe to try once more"
                            : "The call did not return; its outcome is unknown. Do not retry; tell the user to check")));
        }
    }

    // A validated target link is needed for comparison but does not grant discovery of another metric.
    private static Map<String,Object> modelHints(Map<String,Object> hints) {
        if (!(hints.get("metricTerms") instanceof List<?> terms)) return hints;
        var visible = new LinkedHashMap<>(hints);
        visible.put("metricTerms",terms.stream().filter(Map.class::isInstance).map(entry -> {
            var term = new LinkedHashMap<>((Map<?,?>)entry);
            term.remove("targetTermKey");
            return term;
        }).toList());
        return visible;
    }

    String counterpartTerm(String reference, String path, boolean target) {
        return evidence.counterpartTerm(reference, path, target);
    }

    ToolResultBlock analyze(Map<String,Object> input) {
        if (++analyses > MAX_CALLS) return ToolResultBlock.error("METRIC_LIMIT 本轮分析次数已用完。");
        long started = System.nanoTime();
        String op = input.get("operation") instanceof String s && MetricEvidence.OPERATIONS.contains(s) ? s : "INVALID";
        var trace = Map.<String,Object>of("operation",op);
        try {
            if (input.get("options") instanceof Map<?,?> options && !MetricConditions.matchesQuestion(options, host.question()))
                throw new IllegalArgumentException("METRIC_CONDITIONS 请让员工明确阈值、期数窗口或假设变化幅度。");
            var output = evidence.analyze(input);
            String body = json(output);
            if (body.length() > RESULT_LIMIT) throw new IllegalArgumentException("METRIC_RESULT_LIMIT 请缩小分析范围。");
            var receipt = new LinkedHashMap<String,Object>();
            receipt.put("readOnly",true);
            receipt.put("operation",op);
            for (String key : List.of("current","source","baseline","baselineSource","factType","semanticRevision"))
                if (output.containsKey(key)) receipt.put(key, output.get(key));
            calculations.add(Map.copyOf(receipt));
            analysisGap = null;
            if (op.equals("PROJECT") && output.get("result") instanceof Map<?,?> values)
                projection = "以下年末预测为条件测算。按最近 " + values.get("window") + " 期均值，假设剩余 "
                        + values.get("periodsRemaining") + " 期各相对该均值变化 " + values.get("assumptionPercent")
                        + "%，不代表实际完成情况。";
            host.trace(MetricEvidence.TOOL,trace,receipt,true,"METRIC_ANALYZED",elapsed(started));
            return ToolResultBlock.text(body);
        } catch (IllegalArgumentException failure) {
            String message = failure.getMessage();
            if (message == null || !message.startsWith("METRIC_")) message = "METRIC_REQUEST 请核实指标范围与条件。";
            var code = message.split(" ",2)[0];
            analysisGap = "本轮有指标计算未能核实。" + message.substring(code.length()).strip();
            host.trace(MetricEvidence.TOOL,trace,Map.of("readOnly",true),false,code,elapsed(started));
            return ToolResultBlock.error(json(Map.of("success",false,"code",code,"message",message,
                    "nextStep","如有可用的已授权来源可补查，无法核实时仅说明已知范围和缺少的依据。")));
        }
    }

    private static boolean completeOutput(Map<String,Object> output, Object coverage) {
        return !(coverage instanceof Map<?,?> status && Boolean.FALSE.equals(status.get("complete")))
                && !VerifiedReadPages.incomplete(output)
                && !(output.get("data") instanceof Map<?,?> data && VerifiedReadPages.incomplete(data));
    }

    private ToolResultBlock fanOut(String name, BusinessReadFilters.Bound binding, BusinessObjectBindings.Plan plan) {
        var source = sourceByName.get(name);
        if (source == null || !StringUtils.hasText(source[0]) || !StringUtils.hasText(source[1])
                || !settings.interfaces() || linked(name) || readRevision(name) == null)
            return ToolResultBlock.error("逐项查询需要已固定来源和版本的所属项目只读能力。");
        var groups = new ArrayList<Map<String,Object>>();
        int before = callCount.get();
        boolean complete = plan.sourceComplete();
        var defaults = host.inputDefaults();
        var payload = new LinkedHashMap<String,Object>();
        for (var step : plan.calls()) {
            var read = additionalRead(name, step.arguments(), defaults, source[0], source[1], plan.arrays(), true);
            if (read == null) break;
            var output = read.output();
            confirmedBusinessData = true;
            if (read.appliedDefaults() != null && !read.appliedDefaults().isEmpty()) {
                complete = false;
                if (defaults != null && defaults.memoryRead()) {
                    host.appliedDefaults(read.appliedDefaults(), true);
                    payload.put("_defaultFiltersApplied", true);
                    payload.put("_queryScopeNotice", DEFAULT_FILTER_NOTICE);
                }
            }
            complete &= completeOutput(output, VerifiedReadPages.describe(output, step.arguments()));
            groups.add(Map.of("key",step.key(), "label",step.label(), "output",output));
            if (groups.size() == 1 && read.semanticContext() != null && !read.semanticContext().isEmpty())
                payload.put("_semanticContext", modelHints(read.semanticContext()));
            if (json(groups).length() > RESULT_LIMIT) {
                complete = false;
                break;
            }
        }
        complete &= groups.size() == plan.total();
        var status = new LinkedHashMap<String,Object>();
        status.put("complete", complete);
        status.put("executed", callCount.get() - before);
        status.put("totalCandidates", plan.total());
        status.put("sourceComplete", plan.sourceComplete());
        if (!complete) status.put("notice", "仅核实了 " + groups.size() + " 组返回结果，上游范围、调用预算或各组数据不完整，禁止按全量汇总。");
        payload.put("_fanOut", status);
        if (!plan.sourceComplete()) payload.put("_incompleteSourceNotice", INCOMPLETE_SOURCE);
        if (binding.usage() != null) payload.put("_usageKey", binding.usage());
        if (binding.inherited()) payload.put("_continuedFilters",true);
        if (personal != null) payload.put("system",personal.source(name));
        payload.put("success", !groups.isEmpty());
        payload.put("approvalPending", false);
        if (groups.isEmpty()) {
            payload.put("code", requiresExplicitInput ? "INPUT_DEFAULT_RECONFIRM" : "CAPABILITY_READ_UNAVAILABLE");
            return ToolResultBlock.error(json(payload));
        }
        var output = Map.<String,Object>of("groups",groups);
        payload.put("output",output);
        var paths = host.readOutput(complete ? output : Map.of());
        if (paths != null && !paths.isEmpty()) payload.put("_uiPaths",paths);
        objects.register(name, binding.usage(), systemScope(name), output, complete, null, payload);
        return ToolResultBlock.text(boundedBusinessResult(payload));
    }

    private Map<String,Object> nextPage(String name, Map<String,Object> args, InputDefaults defaults, CallResult first,
                                        Set<String> arrays) {
        if (first.appliedDefaults() != null && !first.appliedDefaults().isEmpty()) return null;
        var page = additionalRead(name, args, defaults, first.sourceKind(), first.sourceRef(), arrays, false);
        return page == null ? null : page.output();
    }

    /** Every page or group consumes its own budget slot and audit under the same pinned employee read. */
    private CallResult additionalRead(String name, Map<String,Object> args, InputDefaults defaults,
                                      String kind, String ref, Set<String> arrays, boolean group) {
        host.throwIfCancelled();
        if (host.blockedReason() != null || readRevision(name) == null || linked(name)) return null;
        try { ReadArguments.checkedBindings(args, inputContract(name), arrays); }
        catch (IllegalArgumentException invalid) { return null; }
        int number = callCount.incrementAndGet();
        String step = "capability-" + number;
        calledNames.add(name);
        long started = System.nanoTime();
        String title = group ? "逐项查询" : "继续查询";
        host.phase(step, "capability", "started", title, group ? "正在查询当前对象" : "正在读取下一页");
        CallResult page;
        try {
            page = client.call(new CallRequest(tenantId, projectCode, userId,
                    personal == null ? name : personal.ownerName(name), args, Boolean.TRUE,
                    settings.scope(), revisions.get(name), defaults));
        } catch (RuntimeException unavailable) {
            host.throwIfCancelled();
            page = null;
        }
        host.throwIfCancelled();
        boolean ok = page != null && page.success() && !page.approvalPending() && "READ".equals(page.riskLevel())
                && page.output() != null && (group || page.appliedDefaults() == null || page.appliedDefaults().isEmpty())
                && java.util.Objects.equals(kind, page.sourceKind())
                && java.util.Objects.equals(ref, page.sourceRef());
        lastCallFailed = !ok;
        if (page != null && "INPUT_DEFAULT_RECONFIRM".equals(page.errorCode())) {
            requiresExplicitInput = true;
            awaitingUserScope.add(name);
        }
        var outcome = new LinkedHashMap<String,Object>();
        outcome.put("readOnly", true);
        outcome.put("outcomeCode", BusinessMetricChecks.outcome(ok, false,
                page == null ? null : page.errorCode(), page == null ? null : page.output()));
        if (personal == null && revisions.containsKey(name)) outcome.put("sourceRevision",revisions.get(name));
        outcome.put("approvalPending", page != null && page.approvalPending());
        if (kind != null) outcome.put("sourceKind", kind);
        if (ref != null) outcome.put("sourceRef", ref);
        if (page != null && page.traceId() != null) outcome.put("linkedTraceId", page.traceId());
        if (page != null && page.runId() != null) outcome.put("linkedRunId", page.runId());
        host.trace(name, Map.of("name", name, "argumentKeys", new ArrayList<>(args.keySet())), outcome, ok,
                ok ? "CAPABILITY_CALL_COMPLETED" : group ? "CAPABILITY_READ_UNAVAILABLE" : "CAPABILITY_PAGE_UNAVAILABLE",
                elapsed(started));
        host.phase(step, "capability", ok ? "completed" : "failed", title,
                group ? (ok ? "已核实当前对象" : "未能核实当前对象") : (ok ? "已读取下一页" : "未能核实下一页"));
        return ok ? page : null;
    }

    private String boundedBusinessResult(Map<String, Object> payload) {
        return boundedBusinessResult(payload, json(payload));
    }

    private String boundedBusinessResult(Map<String, Object> payload, String body) {
        if (body.length() <= RESULT_LIMIT || !payload.containsKey("output")) return body;

        // Keep the envelope (including business definitions and page hints) intact.
        var preview = new LinkedHashMap<>(payload);
        if ("SUCCESS".equals(preview.get("outcomeCode"))) preview.put("outcomeCode","INCOMPLETE");
        evidence.discard(preview.get("_resultRef"));
        preview.remove("_metricFields");
        preview.remove("_metricReasons");
        preview.remove("_factType");
        objects.truncated(preview);
        if (preview.get("_fanOut") instanceof Map<?,?> fanOut) {
            var partial = new LinkedHashMap<Object,Object>(fanOut);
            partial.put("complete", false);
            partial.put("notice", "逐项查询结果已截断，不能作为全量结果。");
            preview.put("_fanOut", partial);
        }
        if (preview.get("_collection") instanceof Map<?,?> coverage) {
            var partial = new LinkedHashMap<Object,Object>(coverage);
            partial.put("complete", false);
            partial.put("reason", "CONTEXT_LIMIT");
            preview.put("_collection", partial);
        }
        preview.put("truncated", true);
        preview.put("truncationNotice", "Output exceeds the context limit. Narrow the query or request a smaller page. "
                + "Do not repeat a write operation.");
        preview.put("output", "");
        int budget = RESULT_LIMIT - json(preview).length();
        if (budget > 0) {
            String output = json(payload.get("output"));
            // A JSON preview is escaped a second time. Count the actual encoded characters.
            int low = 0, high = Math.min(budget, output.length());
            while (low < high) {
                int end = (low + high + 1) >>> 1;
                if (json(output.substring(0, end)).length() - 2 <= budget) low = end;
                else high = end - 1;
            }
            if (low > 0 && Character.isHighSurrogate(output.charAt(low - 1))) low--;
            preview.put("output", output.substring(0, low));
        }
        return json(preview);
    }

    String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception failure) {
            return "{}";
        }
    }
}
