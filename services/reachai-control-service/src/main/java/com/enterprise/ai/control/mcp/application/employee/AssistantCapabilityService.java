package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.control.memory.PersonalInputDefaultApplier;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.common.agent.AgentCapabilityLoading;
import com.enterprise.ai.common.analytics.MetricSelection;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.Access;
import com.enterprise.ai.control.mcp.application.employee.AssistantSemanticContext.Identifier;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity.Target;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.EmployeeAuditRequest;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.EmployeeCallResult;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.EmployeeSession;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.SystemSession;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService.McpToolCallResult;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Embedded assistants discover the provider's internal operations within their own published scope.
 * Every call also requires the current employee's ACL. Internal writes always require approval.
 */
@Service
public class AssistantCapabilityService {

    static final int DEFAULT_LIMIT = 5;
    static final int MAX_LIMIT = 8;
    static final int CATALOG_LIMIT = 60;
    private static final int DESCRIPTION_LIMIT = 400;
    private static final int AUDIT_JSON_LIMIT = 16_000;
    static final String UNAVAILABLE_MESSAGE =
            "当前无法核实可用的业务查询入口，请稍后重试。";

    private final EmployeeOperationService employees;
    private final ObjectMapper objectMapper;
    private final BusinessHybridSearch ranking;
    private final AgentCapabilityModulePort modules;
    private final AssistantSemanticContext semantics;

    public AssistantCapabilityService(EmployeeOperationService employees, ObjectMapper mapper, BusinessHybridSearch ranking,
                                      AgentCapabilityModulePort modules, AssistantSemanticContext semantics) {
        this.employees = employees;
        this.objectMapper = mapper;
        this.ranking = ranking;
        this.modules = modules;
        this.semantics = semantics;
    }

    private AgentCapabilityModulePort.Index groups(Caller caller, EmployeeSession session) {
        if (caller.scope() == null || !caller.scope().usesModules()) return AgentCapabilityModulePort.Index.empty();
        return modules.index(session.systems().get(0).access().projectId(), caller.projectCode(), false, caller.scope().modules().keySet());
    }

    private static boolean isInterfaceKind(Object kind) {
        return "CAPABILITY".equals(kind) || "HTTP_API".equals(kind);
    }

    private boolean permitted(Caller caller, EmployeeSession session, AgentCapabilityModulePort.Index index, String name) {
        var target = session.exposed().get(name);
        if (target == null) return false;
        var tool = target.tool();
        if (caller.scope() == null) return true;
        String version = caller.scope().pins() == null ? null
                : version(target.system().access(), target.system().revision().id(), tool);
        return caller.scope().permits(caller.projectCode(), tool.sourceKind().name() + ":" + tool.sourceRef(),
                "READ".equalsIgnoreCase(tool.riskLevel()), isInterfaceKind(tool.sourceKind().name())
                        ? index.groupsFor(tool.sourceRef()).keySet() : Set.of(), version);
    }

    /** Only uninterrupted grants retain the original per-source pin. In-flight revisions remain directory-wide. */
    public String version(Access access, Long revision, McpToolProjection tool) {
        if (revision == null || !tool.hasTrustedRiskContract()
                || !("READ".equals(tool.riskLevel()) || "WRITE".equals(tool.riskLevel()))) return null;
        var pin = access.pinRevisions().get(tool.sourceKind().name() + ":" + tool.sourceRef());
        if (pin != null && (pin <= 0 || pin.longValue() > revision)) return null;
        if (pin != null) revision = pin.longValue();
        try {
            return InternalServiceHmac.bodySha256Hex(objectMapper.writeValueAsBytes(java.util.Arrays.asList(
                    "INTERNAL", access.projectCode(), access.projectId(), access.application(), revision, tool,
                    "WRITE".equals(tool.riskLevel()) && access.writeApprovalRequired())));
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException("无法核对员工能力来源", ex);
        }
    }

    /** A binding is valid only for this exact publication revision. */
    private Map<String, Object> describe(EmployeeSession session, Map<String, Object> tool) {
        var row = view(tool);
        var exposed = session.exposed().get(String.valueOf(tool.get("name")));
        row.put("sourceKind", exposed.tool().sourceKind().name());
        row.put("sourceRef", exposed.tool().sourceRef());
        row.put("revision", String.valueOf(exposed.system().revision().id()));
        if (exposed.system().access().application() != null) {
            row.put("version", version(exposed.system().access(), exposed.system().revision().id(), exposed.tool()));
        }
        return row;
    }

    public Map<String, Integer> previewBytes(EmployeeSession session) {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (var tool : employees.assistantTools(session)) {
            String name = String.valueOf(tool.get("name"));
            if (!EmployeeMemoryTools.handles(name)) result.put(name, AgentCapabilityLoading.bytes(objectMapper, describe(session, tool)));
        }
        return result;
    }

    public SearchResult search(Caller caller, String query, List<String> queries, Integer limit,
                               BusinessHybridSearch.Options options, boolean catalog) {
        var topics = topics(query, queries);
        Optional<EmployeeSession> session = session(caller);
        if (session.isEmpty()) {
            return new SearchResult(false, UNAVAILABLE_MESSAGE, 0, List.of());
        }
        var index = groups(caller, session.get());
        List<Map<String, Object>> visible = employees.assistantTools(session.get()).stream()
                .filter(tool -> permitted(caller, session.get(), index, String.valueOf(tool.get("name"))))
                .filter(tool -> !EmployeeMemoryTools.handles(String.valueOf(tool.get("name"))))
                .filter(tool -> !caller.readOnly() || readOnly(tool))
                .toList();
        boolean tooLarge = catalog && visible.size() > Math.min(AgentCapabilityLoading.MAX_ITEMS, limit == null ? 0 : limit);
        if (tooLarge && (caller.personal() != null || !ranking.canWarm(caller.projectCode(), options)))
            return new SearchResult(true, null, visible.size(), List.of());
        var snapshot = visible.isEmpty() ? null : semantics.forSearch(session.get(), visible);
        var metricIndex = semantics.index(snapshot);
        if (catalog && !tooLarge) {
            var rows = visible.stream().map(item -> describe(session.get(), item)).toList();
            long bytes = rows.stream().mapToLong(row -> AgentCapabilityLoading.bytes(objectMapper, row)).sum();
            if (bytes > AgentCapabilityLoading.MAX_BYTES) return new SearchResult(true, null, visible.size(), List.of());
            // Reserve room for every published tool before spending spare bytes on descriptions.
            for (var row : rows) {
                var target = session.get().exposed().get((String) row.get("name")).tool();
                if (!isInterfaceKind(target.sourceKind().name())) continue;
                var uses = AssistantSemanticContext.usages(snapshot, target.sourceRef(), target.capabilityContractHash());
                var card = AssistantSemanticContext.withUsages(AssistantSemanticContext.card(snapshot,
                        target.sourceKind().name(), target.sourceRef(), target.capabilityContractHash(), metricIndex,
                        "READ".equals(row.get("riskLevel")) && target.hasTrustedRiskContract() && "READ".equals(target.riskLevel())), uses, null);
                if (card.isEmpty()) continue;
                int original = AgentCapabilityLoading.bytes(objectMapper, row);
                row.put("semanticCard", card);
                int extra = AgentCapabilityLoading.bytes(objectMapper, row) - original;
                // Use search if the full catalog cannot retain a parameter contract (including legacy READ hints).
                if (bytes + extra > AgentCapabilityLoading.MAX_BYTES
                        && (!uses.isEmpty() || card.containsKey("semanticRevision") || card.containsKey("argHints")))
                    return new SearchResult(true, null, visible.size(), List.of());
                if (bytes + extra > AgentCapabilityLoading.MAX_BYTES) row.remove("semanticCard");
                else bytes += extra;
            }
            return new SearchResult(true, null, visible.size(), rows, AssistantSemanticContext.project(snapshot, topics, rows));
        }
        int maximum = topics.size() > 1 ? 12 : MAX_LIMIT;
        int size = Math.max(1, Math.min(maximum, limit == null ? DEFAULT_LIMIT : limit));
        var termLabels = AssistantSemanticContext.termLabels(snapshot);
        // Authorisation already happened above. Optional module labels never narrow or expand that decision.
        var labels = index;
        if (caller.scope() == null || !caller.scope().usesModules()) {
            labels = modules.index(session.get().systems().get(0).access().projectId(), caller.projectCode(), true, Set.of());
        }
        var documents = new java.util.ArrayList<BusinessHybridSearch.Document>();
        var byName = new LinkedHashMap<String, Map<String,Object>>();
        var cards = new LinkedHashMap<String, Map<String,Object>>();
        var usages = new LinkedHashMap<String, List<Map<String,Object>>>();
        for (var tool : visible) {
            String name = String.valueOf(tool.get("name"));
            var target = session.get().exposed().get(name).tool();
            String ref = target.sourceRef();
            var card = AssistantSemanticContext.card(snapshot, target.sourceKind().name(), ref, target.capabilityContractHash(),
                    metricIndex, readOnly(tool) && target.hasTrustedRiskContract() && "READ".equals(target.riskLevel()));
            cards.put(name, card);
            boolean eligible = tool.get("_meta") instanceof Map<?, ?> meta && isInterfaceKind(meta.get("reachai/sourceKind"));
            var module = String.join(" ", labels.groupsFor(ref).values());
            String title = labels.titles().getOrDefault(ref, "");
            byName.put(name, tool);
            documents.add(new BusinessHybridSearch.Document(name, String.valueOf(tool.getOrDefault("description", "")),
                    title + " " + bounded(AssistantSemanticContext.indexText(card, termLabels), 820) + " " + schemaTerms(tool.get("inputSchema")),
                    eligible, ref, module, ""));
            var uses = isInterfaceKind(target.sourceKind().name())
                    ? AssistantSemanticContext.usages(snapshot, ref, target.capabilityContractHash())
                    : List.<Map<String,Object>>of();
            usages.put(name, uses);
            for (var use : uses) {
                String summary = use.getOrDefault("aliases", "") + " " + use.getOrDefault("description", "") + " " + title
                        + " " + bounded(AssistantSemanticContext.indexText(use, termLabels), 820);
                documents.add(new BusinessHybridSearch.Document(name, (String) use.get("title"), summary, eligible,
                        ref, module, (String) use.get("key")));
            }
        }
        var context = caller.personal();
        String billing = context == null ? caller.projectCode() : context.app().kind() + ":" + context.app().id();
        String cacheOwner = context == null ? caller.tenantId() + "/" + session.get().systems().get(0).access().projectId()
                : InternalServiceHmac.bodySha256Hex(json(List.of(
                context.platformUserId(), context.version(), context.projectId(), context.target().businessUserId(),
                caller.tenantId(), caller.externalUserId(), caller.scope().pins(),
                context.target().account().roles())).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (tooLarge) {
            ranking.warm(cacheOwner, billing, documents, options);
            return new SearchResult(true, null, visible.size(), List.of());
        }
        var ranked = ranking.discover(cacheOwner, billing, topics, documents, size, options);
        var matches = new ArrayList<Map<String,Object>>();
        var selection = MetricPerspectives.select(snapshot, topics, cards, ranked.hits(), documents, size, name -> {
            var target = session.get().exposed().get(name).tool();
            return readOnly(byName.get(name)) && target.hasTrustedRiskContract() && "READ".equals(target.riskLevel());
        });
        // Resolve against the entire authorised directory, not just the top reranked documents.
        // An ambiguous candidate remains visible for clarification, never as a substitute fact.
        var exact = MetricSelection.select(topics, cards);
        var preferred = new LinkedHashMap<String,String>();
        var diagnostics = new LinkedHashMap<>(ranked.diagnostics());
        var candidates = new ArrayList<Map<String,Object>>();
        for (var match : exact) {
            if (match.eligible()) preferred.putIfAbsent(match.name(), match.usageKey());
        }
        for (var match : exact) if ("AMBIGUOUS".equals(match.reason()) && !preferred.containsKey(match.name()))
            preferred.put(match.name(), match.usageKey());
        var excluded = new LinkedHashSet<String>();
        for (var match : exact) if (!preferred.containsKey(match.name())) excluded.add(match.name());
        boolean onlyConflicts = topics.size() == 1 && !exact.isEmpty() && preferred.isEmpty();
        boolean clippedAmbiguity = exact.stream().filter(m -> "AMBIGUOUS".equals(m.reason()))
                .anyMatch(m -> preferred.keySet().stream().limit(size).noneMatch(m.name()::equals));
        for (var i : selection.hits()) {
            var hit = documents.get(i);
            if (topics.size() == 1 && !exact.isEmpty()) break;
            if (!excluded.contains(hit.key()) && !preferred.containsKey(hit.key())) preferred.put(hit.key(), hit.usage());
        }
        for (var entry : preferred.entrySet()) {
            if (matches.size() >= size) break;
            String name = entry.getKey();
            var row = describe(session.get(), byName.get(name));
            var card = AssistantSemanticContext.withUsages(cards.get(name), usages.get(name), entry.getValue());
            if (clippedAmbiguity && exact.stream().anyMatch(m -> m.name().equals(name) && "AMBIGUOUS".equals(m.reason())))
                row.put("unresolvedMetric", true);
            if (!card.isEmpty()) row.put("semanticCard", card);
            matches.add(row);
        }
        appendPrerequisites(session.get(), topics, matches, byName, cards, usages);
        for (var row : matches) {
            if (candidates.size() >= 12) break;
            var match = exact.stream().filter(m -> m.name().equals(row.get("name")))
                    .min(Comparator.comparing(m -> !m.eligible())).orElse(null);
            candidates.add(match == null ? Map.of("name", row.get("name"), "reason",
                    row.containsKey("prerequisiteFor") ? "PREREQUISITE" : "HYBRID") : match.diagnostic());
        }
        for (var match : exact) {
            if (candidates.size() >= 12) break;
            if (excluded.remove(match.name())) candidates.add(match.diagnostic());
        }
        if (onlyConflicts) diagnostics.put("outcomeCode","SCOPE_MISMATCH");
        String message = onlyConflicts
                ? "当前无法核实指定口径，请核对指标用途、期间和统计范围。不要用相似指标代替。"
                : matches.isEmpty()
                ? "暂未找到匹配的查询方式。可按同一业务目标换词复核一次。仍未命中时说明暂时无法核实，不推断权限或数据是否存在。"
                : null;
        if (snapshot != null) diagnostics.put("semanticRevision", snapshot.revision());
        diagnostics.put("candidates", candidates);
        if (selection.covered() > 0) diagnostics.put("perspectiveMetrics", selection.covered());
        diagnostics.put("modulesAvailable", labels.complete());
        diagnostics.put("semanticsAvailable", snapshot != null);
        diagnostics.put("usageCount", documents.size() - visible.size());
        return new SearchResult(true, message, visible.size(), matches, AssistantSemanticContext.project(snapshot, topics, matches),
                diagnostics);
    }

    private record Provider(String name, Map<String,Object> card, Set<Identifier> provides, int score) {}

    // One hop only. Both maps of semantic data are built exclusively from the already authorised directory.
    private void appendPrerequisites(EmployeeSession session, List<String> topics, List<Map<String,Object>> matches,
                                     Map<String,Map<String,Object>> visible, Map<String,Map<String,Object>> cards,
                                     Map<String,List<Map<String,Object>>> usages) {
        var missing = new LinkedHashSet<Identifier>();
        var present = new LinkedHashSet<Identifier>();
        var names = new LinkedHashSet<String>();
        for (var row : matches) {
            names.add((String) row.get("name"));
            if (row.get("semanticCard") instanceof Map<?,?> card) {
                missing.addAll(AssistantSemanticContext.bindings(card, "accepts"));
                var tool = session.exposed().get((String) row.get("name")).tool();
                if ("READ".equals(row.get("riskLevel")) && "READ".equals(tool.riskLevel()) && tool.hasTrustedRiskContract())
                    present.addAll(AssistantSemanticContext.bindings(card, "provides"));
            }
        }
        missing.removeAll(present);
        if (missing.isEmpty()) return;
        var query = terms(String.join(" ", topics));
        var providers = new ArrayList<Provider>();
        visible.forEach((name, tool) -> {
            if (names.contains(name) || !readOnly(tool)) return;
            var target = session.exposed().get(name).tool();
            if (!target.hasTrustedRiskContract() || !"READ".equals(target.riskLevel())
                    || !isInterfaceKind(target.sourceKind().name())) return;
            var card = AssistantSemanticContext.withUsages(cards.get(name), usages.get(name), null);
            var provides = AssistantSemanticContext.bindings(card, "provides");
            provides.retainAll(missing);
            if (provides.isEmpty()) return;
            var words = terms(tool.get("description") + " " + card.getOrDefault("summary", ""));
            for (var use : usages.get(name))
                words.addAll(terms(use.get("title") + " " + use.getOrDefault("description", "")));
            words.retainAll(query);
            providers.add(new Provider(name, card, provides, words.size()));
        });
        providers.sort(Comparator.comparingInt(Provider::score).reversed());
        var choices = new LinkedHashMap<Identifier,List<Provider>>();
        for (var provider : providers) {
            for (var id : provider.provides()) {
                var top = choices.computeIfAbsent(id, unused -> new ArrayList<>(2));
                if (top.size() < 2) top.add(provider);
            }
        }
        var selected = new LinkedHashMap<String,Map<String,Object>>();
        var reasons = new LinkedHashMap<String,List<Map<String,String>>>();
        // Give each missing identifier a first choice before spending remaining slots on alternatives.
        for (int rank = 0; rank < 2; rank++) {
            for (var id : missing) {
                var top = choices.get(id);
                if (top == null || rank >= top.size()) continue;
                var provider = top.get(rank);
                String name = provider.name();
                if (selected.size() >= 4 && !selected.containsKey(name)) continue;
                selected.put(name,provider.card());
                reasons.computeIfAbsent(name, unused -> new ArrayList<>()).add(id.view());
            }
        }
        selected.forEach((name, card) -> {
            var row = describe(session, visible.get(name));
            row.put("semanticCard", card);
            row.put("prerequisiteFor", reasons.get(name));
            matches.add(row);
        });
    }

    private static List<String> topics(String query, List<String> queries) {
        var values = new LinkedHashSet<String>();
        if (query != null && query.length() > 200) throw new IllegalArgumentException("单个查询主题最多 200 个字符");
        if (query != null && !query.isBlank()) values.add(query.strip());
        if (queries != null) {
            if (queries.size() > 5) throw new IllegalArgumentException("最多查询 5 个主题");
            for (var topic : queries) {
                if (topic == null || topic.isBlank() || topic.length() > 200)
                    throw new IllegalArgumentException("查询主题应为 1 至 200 个字符");
                values.add(topic.strip());
            }
        }
        if (values.size() > 5) throw new IllegalArgumentException("最多查询 5 个主题");
        return List.copyOf(values);
    }

    /**
     * Every read-only capability the account may call, with name, description and schema, for writing
     * evaluation questions. Nothing is called.
     */
    public SearchResult readCatalog(Caller caller, Integer limit) {
        Optional<EmployeeSession> session = session(caller);
        if (session.isEmpty()) {
            // An admin picked this account, so say exactly what is missing instead of the employee wording.
            String problem = caller == null ? null
                    : employees.assistantSessionProblem(caller.tenantId(), caller.projectCode(), caller.externalUserId());
            return new SearchResult(false, problem == null ? UNAVAILABLE_MESSAGE : problem, 0, List.of());
        }
        var index = groups(caller, session.get());
        List<Map<String, Object>> readable = employees.assistantTools(session.get()).stream()
                .filter(tool -> permitted(caller, session.get(), index, String.valueOf(tool.get("name"))))
                .filter(tool -> !EmployeeMemoryTools.handles(String.valueOf(tool.get("name"))))
                .filter(AssistantCapabilityService::readOnly)
                // ReachAI's own helpers (approval status and the like) are not the business system's.
                .filter(tool -> !String.valueOf(tool.get("name")).startsWith("reachai_"))
                .toList();
        int size = Math.max(1, Math.min(CATALOG_LIMIT, limit == null ? CATALOG_LIMIT : limit));
        return new SearchResult(true, null, readable.size(), readable.stream().limit(size)
                .map(AssistantCapabilityService::view).toList());
    }

    /** Calls one capability as the employee. A write that needs approval comes back as a pending approval, not a result. */
    public CallResult call(Caller caller, String toolName, Map<String, Object> arguments) {
        return call(caller,toolName,arguments,null);
    }

    public CallResult call(Caller caller, String toolName, Map<String, Object> arguments,
                           PersonalInputDefaultApplier.Context defaults) {
        return invoke(caller,toolName,arguments,defaults,session(caller,toolName == null ? "" : toolName.trim()));
    }

    /** Owner-project condition only. Keep redacted application audit, require the exact live employee and READ pin. */
    public CallResult callOwnerCondition(Caller caller, String name, Map<String,Object> arguments) {
        var context = caller.personal();
        if (!caller.readOnly() || context == null || caller.scope() == null || caller.revision() == null
                || caller.scope().pins() == null || caller.scope().pins().size() != 1)
            return CallResult.refused("CAPABILITY_READ_ONLY",UNAVAILABLE_MESSAGE);
        var session = employees.openAssistant(caller.tenantId(),caller.projectCode(),caller.externalUserId(),false,name)
                .filter(s -> {
                    var target = s.exposed().get(name);
                    if (target == null || !name.equals(name.trim()) || target.system().access().application() != null
                            || !s.connection().ownedBy(caller.tenantId(),context.target().businessUserId())
                            || !caller.externalUserId().equals(context.target().account().externalUserId())
                            || !caller.externalUserId().equals(target.system().account().externalUserId())
                            || !Set.copyOf(target.system().account().roles()).equals(Set.copyOf(context.target().account().roles()))
                            || !caller.projectCode().equals(target.system().access().projectCode())
                            || context.projectId() != target.system().access().projectId()) return false;
                    var tool = target.tool();
                    return tool.hasTrustedRiskContract() && isInterfaceKind(tool.sourceKind().name())
                            && "READ".equals(tool.riskLevel()) && "READ".equals(tool.minimumRiskLevel());
                });
        return invoke(caller,name,arguments,null,session);
    }

    private CallResult invoke(Caller caller, String toolName, Map<String,Object> arguments,
                              PersonalInputDefaultApplier.Context defaults, Optional<EmployeeSession> session) {
        if (session.isEmpty()) {
            return CallResult.refused("ASSISTANT_CAPABILITIES_UNAVAILABLE", UNAVAILABLE_MESSAGE);
        }
        String name = toolName == null ? "" : toolName.trim();
        if (name.isEmpty() || EmployeeMemoryTools.handles(name) || !session.get().exposed().containsKey(name)) {
            return CallResult.refused("MCP_TOOL_NOT_VISIBLE", "没有这个能力：" + name);
        }
        if (caller.revision() != null && !caller.revision().equals(String.valueOf(session.get().exposed().get(name).system().revision().id()))
                || !permitted(caller, session.get(), groups(caller, session.get()), name)) {
            return CallResult.refused("MCP_TOOL_NOT_VISIBLE", "能力已变更或不在当前 Agent 范围内");
        }
        if (caller.readOnly() && employees.assistantTools(session.get()).stream()
                .noneMatch(tool -> name.equals(String.valueOf(tool.get("name"))) && readOnly(tool))) {
            return CallResult.refused("CAPABILITY_READ_ONLY", "当前调用仅允许使用只读能力：" + name);
        }
        Map<String, Object> exactArguments = arguments == null ? Map.of() : arguments;
        long startedAt = System.nanoTime();
        var exposedTool = session.get().exposed().get(name);
        SystemSession system = exposedTool == null ? null : exposedTool.system();
        String rawRisk = exposedTool == null || exposedTool.tool() == null ? null : exposedTool.tool().riskLevel();
        String riskLevel = rawRisk == null || rawRisk.isBlank() ? "WRITE" : rawRisk.trim().toUpperCase(Locale.ROOT);
        String sourceKind = exposedTool == null || exposedTool.tool() == null || exposedTool.tool().sourceKind() == null
                ? null : exposedTool.tool().sourceKind().name();
        String sourceRef = exposedTool == null || exposedTool.tool() == null ? null : exposedTool.tool().sourceRef();
        try {
            boolean apply = defaults != null && defaults.trusted() && caller.personal() == null && caller.readOnly()
                    && caller.scope() != null && caller.scope().pins() != null && caller.revision() != null
                    && "READ".equals(riskLevel) && exposedTool.tool().inputDefaults() != null;
            EmployeeCallResult called = apply ? employees.callTool(session.get(), name, exactArguments, defaults)
                    : employees.callTool(session.get(), name, exactArguments);
            McpToolCallResult result = called.result();
            boolean approvalPending = result.success() && result.output() != null
                    && result.output().get("approvalId") != null
                    && "PENDING".equals(String.valueOf(result.output().get("approvalStatus")));
            boolean used = !called.appliedDefaults().isEmpty();
            audit(caller, session.get(), called.system() == null ? system : called.system(), name, used ? Map.of() : exactArguments,
                    result.success(), result.success() ? null : "RUNTIME", used ? Map.of() : result.output(), result.errorCode(),
                    result.traceId(), result.runId(), startedAt);
            return new CallResult(result.success(), approvalPending,
                    result.output(), result.errorCode(), null,
                    result.runId(), result.traceId(), riskLevel, sourceKind, sourceRef,
                    result.success() && !approvalPending ? semantics.callHints(session.get(), sourceKind, sourceRef,
                            "READ".equals(riskLevel) && exposedTool.tool().hasTrustedRiskContract()
                                    ? exposedTool.tool().capabilityContractHash() : null) : Map.of(),
                    called.appliedDefaults());
        } catch (McpDomainException refused) {
            audit(caller, session.get(), system, name, exactArguments, false, "POLICY", Map.of(), refused.code(),
                    null, null, startedAt);
            return CallResult.refused(refused.code(), refused.getMessage());
        }
    }

    private Optional<EmployeeSession> session(Caller caller) {
        return session(caller, null);
    }

    private Optional<EmployeeSession> session(Caller caller, String name) {
        if (caller == null) {
            return Optional.empty();
        }
        if (caller.personal() != null) {
            var context = caller.personal();
            if (!caller.readOnly() || caller.scope() == null || caller.scope().pins() == null
                    || !caller.projectCode().equals(caller.scope().projectCode())) return Optional.empty();
            return name == null
                    ? employees.applicationSession(context.app(), context.projectId(), caller.projectCode(), context.target(), false)
                    : employees.applicationSession(context.app(), context.projectId(), caller.projectCode(), context.target(), false, name);
        }
        return name == null ? employees.assistantSession(caller.tenantId(), caller.projectCode(), caller.externalUserId())
                : employees.openAssistant(caller.tenantId(), caller.projectCode(), caller.externalUserId(), false, name);
    }

    private void audit(Caller caller, EmployeeSession session, SystemSession system, String toolName, Map<String, Object> arguments,
                       boolean success, String errorCategory, Map<String, Object> output, String errorCode,
                       String traceId, String runId, long startedAt) {
        var context = caller.personal();
        var metadata = context == null ? Map.of("arguments", arguments)
                : Map.of("kind", context.app().kind(), "id", context.app().id(), "version", context.version(),
                "platformUserId", context.platformUserId(), "source", caller.projectCode(), "purpose", "PERSONAL_APP_READ");
        employees.audit(new EmployeeAuditRequest(session, system,
                context == null ? "assistant/tools/call" : "application/tools/read", toolName, success,
                (System.nanoTime() - startedAt) / 1_000_000L, errorCategory,
                bounded(json(metadata), AUDIT_JSON_LIMIT),
                context == null ? bounded(json(output == null ? Map.of() : output), AUDIT_JSON_LIMIT) : null,
                errorCode, traceId, runId, null));
    }

    /** A capability Control published as READ; anything unmarked counts as a write. */
    static boolean readOnly(Map<String, Object> tool) {
        return tool.get("_meta") instanceof Map<?, ?> meta
                && "READ".equalsIgnoreCase(String.valueOf(meta.get("reachai/riskLevel")));
    }

    private static Map<String, Object> view(Map<String, Object> tool) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("name", tool.get("name"));
        view.put("description", bounded(String.valueOf(tool.getOrDefault("description", "")), DESCRIPTION_LIMIT));
        Object meta = tool.get("_meta");
        if (meta instanceof Map<?, ?> values) {
            view.put("riskLevel", values.get("reachai/riskLevel"));
            view.put("requiresApproval", Boolean.TRUE.equals(values.get("reachai/requiresApproval")));
        }
        view.put("inputSchema", tool.get("inputSchema"));
        return view;
    }

    // Never embed sample values, credentials or arbitrary caller arguments.
    private String schemaTerms(Object schema) {
        if (schema == null) return "";
        var text = new StringBuilder();
        appendFields(objectMapper.valueToTree(schema), text, 0);
        return text.toString();
    }

    private static void appendFields(com.fasterxml.jackson.databind.JsonNode node, StringBuilder text, int depth) {
        if (depth > 4 || text.length() >= 800 || node.path("writeOnly").asBoolean()
                || "password".equalsIgnoreCase(node.path("format").asText())) return;
        var fields = node.path("properties").fields();
        while (fields.hasNext() && text.length() < 800) {
            var field = fields.next();
            var value = field.getValue();
            if (value.path("writeOnly").asBoolean() || "password".equalsIgnoreCase(value.path("format").asText())) continue;
            text.append(field.getKey()).append(' ').append(bounded(value.path("description").asText(""), 160)).append(' ');
            appendFields(value, text, depth + 1);
        }
        if (node.has("items")) appendFields(node.path("items"), text, depth + 1);
    }

    /** Latin words as they are; a run of CJK characters as itself plus its two-character pieces. */
    static Set<String> terms(String query) {
        Set<String> terms = new LinkedHashSet<>();
        if (query == null || query.isBlank()) {
            return terms;
        }
        StringBuilder latin = new StringBuilder();
        StringBuilder cjk = new StringBuilder();
        String text = query.toLowerCase(Locale.ROOT) + " ";
        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            boolean han = Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN;
            boolean word = !han && (Character.isLetterOrDigit(codePoint));
            if (!word && latin.length() > 0) {
                if (latin.length() > 1) terms.add(latin.toString());
                latin.setLength(0);
            }
            if (!han && cjk.length() > 0) {
                String run = cjk.toString();
                if (run.length() <= 6) terms.add(run);
                for (int index = 0; index + 2 <= run.length(); index++) {
                    terms.add(run.substring(index, index + 2));
                }
                if (run.length() == 1) terms.add(run);
                cjk.setLength(0);
            }
            if (han) cjk.appendCodePoint(codePoint);
            else if (word) latin.appendCodePoint(codePoint);
        }
        return terms;
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception failure) {
            return "";
        }
    }

    private static String bounded(String value, int limit) {
        return value == null || value.length() <= limit ? value : value.substring(0, limit);
    }

    /** Who the assistant acts for; every field comes from the verified chat session, never from the model. */
    public record PersonalContext(Application app, String version, long platformUserId, long projectId, Target target) {}

    public record Caller(String tenantId, String projectCode, String externalUserId, boolean readOnly,
                         AgentCapabilityScope scope, String revision, PersonalContext personal) {
        public Caller(String tenantId, String projectCode, String externalUserId, boolean readOnly,
                      AgentCapabilityScope scope, String revision) {
            this(tenantId, projectCode, externalUserId, readOnly, scope, revision, null);
        }
    }

    public record SearchResult(boolean available, String message, int total, List<Map<String, Object>> tools,
                               Map<String, Object> projectSemantics, Map<String,Object> discovery) {
        public SearchResult(boolean available, String message, int total, List<Map<String, Object>> tools,
                            Map<String, Object> projectSemantics) {
            this(available, message, total, tools, projectSemantics, Map.of());
        }
        public SearchResult(boolean available, String message, int total, List<Map<String, Object>> tools) {
            this(available, message, total, tools, Map.of());
        }
    }

    public record CallResult(boolean success, boolean approvalPending, Map<String, Object> output,
                             String errorCode, String message, String runId, String traceId,
                             String riskLevel, String sourceKind, String sourceRef,
                             @com.fasterxml.jackson.annotation.JsonProperty("_semanticContext") Map<String, Object> semanticContext,
                             @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                             List<String> appliedDefaults) {
        public CallResult(boolean success, boolean approvalPending, Map<String,Object> output, String errorCode,
                          String message, String runId, String traceId, String riskLevel, String sourceKind,
                          String sourceRef, Map<String,Object> semanticContext) {
            this(success,approvalPending,output,errorCode,message,runId,traceId,riskLevel,sourceKind,sourceRef,semanticContext,List.of());
        }
        public CallResult(boolean success, boolean approvalPending, Map<String, Object> output,
                          String errorCode, String message, String runId, String traceId,
                          String riskLevel, String sourceKind, String sourceRef) {
            this(success, approvalPending, output, errorCode, message, runId, traceId, riskLevel, sourceKind, sourceRef, Map.of());
        }
        public CallResult(boolean success, boolean approvalPending, Map<String, Object> output,
                          String errorCode, String message, String runId, String traceId) {
            this(success, approvalPending, output, errorCode, message, runId, traceId, null, null, null);
        }

        static CallResult refused(String code, String message) {
            return new CallResult(false, false, Map.of(), code, message, null, null, null, null, null);
        }
    }
}
