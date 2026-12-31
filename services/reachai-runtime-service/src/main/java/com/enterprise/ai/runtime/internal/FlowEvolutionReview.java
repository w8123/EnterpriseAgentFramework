package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService.WorkflowToolAttachmentState;
import com.enterprise.ai.runtime.agent.RuntimeAgentService.EvolutionAgentSummary;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.internal.FlowEvolutionDiscovery.*;
import com.enterprise.ai.runtime.internal.FlowEvolutionMetrics.Samples;
import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.FlowNodePreview;
import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.HotspotView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionService.WorkflowSummary;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.enterprise.ai.runtime.internal.FlowEvolutionMetrics.text;

/** Join trace evidence with the current catalog and pinned bindings. No invocation or publication side effects. */
final class FlowEvolutionReview {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final FlowEvolutionDiscovery discovery;
    private final RuntimeLearnedFlowService generator;
    private final Map<Owner, EvolutionAgentSummary> agents = new HashMap<>();
    private final Map<Binding, WorkflowToolAttachmentState> bindings = new HashMap<>();
    private final Map<String, WorkflowSummary> bySlug = new HashMap<>();
    private final Map<String, WorkflowSummary> byId = new HashMap<>();
    private final Map<String, Map<String,Map<String,Object>>> definitions = new HashMap<>();
    private final Set<Workflow> paired = new HashSet<>();
    private final List<HotspotView> items = new ArrayList<>();
    private final Map<String, Map<String,String>> contracts = new HashMap<>();

    private record Binding(Owner owner, String workflowId) {}
    record Review(List<HotspotView> items, Map<String, Map<String,String>> contracts) {}

    FlowEvolutionReview(FlowEvolutionDiscovery discovery, RuntimeLearnedFlowService generator,
                        List<WorkflowToolAttachmentState> states, RuntimeCapabilityCatalogClient catalog,
                        List<EvolutionAgentSummary> summaries) {
        this.discovery = discovery;
        this.generator = generator;
        var owners = new HashMap<String,Owner>();
        for (var agent : summaries) {
            var owner = new Owner(agent.projectCode(), agent.id());
            agents.put(owner, agent);
            owners.put(agent.id(), owner);
        }
        var ids = new HashSet<String>();
        discovery.delivered.keySet().forEach(key -> ids.add(key.id()));
        for (var state : states) {
            var owner = owners.get(state.agentId());
            if (owner == null || !Objects.equals(agents.get(owner).activeConfigVersionId(), state.configVersionId())) continue;
            bindings.put(new Binding(owner, state.workflowId()), state);
            ids.add(state.workflowId());
        }
        if (!ids.isEmpty()) generator.findWorkflowSummariesByIds(ids).forEach(this::index);
        var slugs = new HashSet<String>();
        for (var path : discovery.chains.keySet()) {
            if (path.refs().size() <= RuntimeLearnedFlowService.MAX_STEPS && agents.containsKey(path.owner())) slugs.add(slug(path));
        }
        if (!slugs.isEmpty()) generator.findWorkflowSummariesByKeySlugs(slugs).forEach(this::index);

        // Retain learned bindings even in a period with no matching traffic.
        var observed = new HashMap<>(discovery.chains);
        for (var binding : bindings.keySet()) {
            var workflow = owned(binding.owner(), byId.get(binding.workflowId()));
            if (workflow == null || workflow.learnedRefs().isEmpty()) continue;
            var path = new Path(binding.owner(), workflow.learnedRefs());
            if (workflow.keySlug().equals(slug(path))) observed.putIfAbsent(path, null);
        }
        for (var path : observed.keySet()) {
            var agent = agents.get(path.owner());
            if (agent == null || agent.projectId() == null) continue;
            definitions.computeIfAbsent(agent.projectCode(), ignored -> projectMethods(catalog, agent));
        }
        observed.forEach(this::chain);
        discovery.approvals.keySet().forEach(this::approvalWorkflow);
        discovery.delivered.forEach(this::workflow);
        discovery.failures.forEach(this::failure);
    }

    Review result() {
        items.sort(Comparator.comparing(HotspotView::category)
                .thenComparing(Comparator.comparingInt((HotspotView item) -> item.runCount() + item.directRunCount()).reversed())
                .thenComparing(HotspotView::id));
        return new Review(List.copyOf(items), Map.copyOf(contracts));
    }

    private void index(WorkflowSummary workflow) {
        bySlug.put(workflow.keySlug(), workflow);
        byId.put(workflow.id(), workflow);
    }

    private WorkflowSummary owned(Owner owner, WorkflowSummary workflow) {
        var agent = agents.get(owner);
        return agent != null && agent.projectId() != null && workflow != null
                && agent.projectId().equals(workflow.projectId()) ? workflow : null;
    }

    /** The existing project tools projection returns invocation parameters under inputSchema. */
    private static Map<String, Map<String,Object>> projectMethods(RuntimeCapabilityCatalogClient catalog,
                                                                 EvolutionAgentSummary agent) {
        var result = new HashMap<String, Map<String,Object>>();
        try {
            for (var row : catalog.listProjectTools(agent.projectId())) {
                if (!agent.projectCode().equals(text(row, "projectCode"))
                        || !"BUSINESS_METHOD".equals(text(row, "assetType"))
                        || !"ACTIVE".equals(text(row, "status"))) continue;
                var method = new HashMap<>(row);
                method.put("parametersJson", row.get("inputSchema"));
                result.put(text(row, "qualifiedName"), method);
            }
        } catch (RuntimeException unavailable) {
            return Map.of();
        }
        return result;
    }

    private void chain(Path path, Chain baseline) {
        var owner = path.owner();
        var agent = agents.get(owner);
        var refs = path.refs();
        var defs = definitions.getOrDefault(owner.project(), Map.of());
        var pins = new LinkedHashMap<String,String>();
        var nodes = new ArrayList<FlowNodePreview>();
        var observed = baseline == null ? new Samples() : baseline.samples;
        String blocked = null;
        boolean onlyReads = baseline == null || baseline.readOnly();
        boolean unknownEffect = false;
        for (int i = 0; i < refs.size(); i++) {
            String ref = refs.get(i);
            var def = defs.getOrDefault(ref, Map.of());
            String hash = text(def, "contractHash");
            String effect = text(def, "sideEffect");
            boolean isRead = "READ_ONLY".equals(effect) || "READ".equals(effect) || "NONE".equals(effect);
            if (effect != null) onlyReads &= isRead;
            else if (baseline == null) unknownEffect = true;
            if (hash == null || effect == null) {
                blocked = "当前项目中找不到可核对的业务方法契约，请检查可用状态和来源";
            } else {
                pins.put(ref, hash);
                if (baseline != null && isRead != baseline.reads.get(i)) {
                    blocked = "业务方法的读写属性与历史记录不一致，请人工核对";
                }
            }
            String title = Objects.requireNonNullElse(text(def, "title"), Objects.requireNonNullElse(text(def, "name"), ref));
            boolean read = baseline == null ? isRead : baseline.reads.get(i) && (effect == null || isRead);
            nodes.add(new FlowNodePreview("第 " + (i + 1) + " 步", read ? "info" : "warning", title,
                    read ? "只读" : effect == null && baseline == null ? "读写属性待核对" : "写入或需审批", ref));
        }
        var existing = refs.size() <= RuntimeLearnedFlowService.MAX_STEPS ? bySlug.get(slug(path)) : null;
        var workflow = owned(owner, existing);
        if (existing != null && (workflow == null || !refs.equals(workflow.learnedRefs()))) {
            workflow = null;
            blocked = "同名流程的项目或原始能力顺序不匹配，请在 Studio 核对";
        }
        var state = workflow == null ? null : bindings.get(new Binding(owner, workflow.id()));
        var version = state == null ? null : state.workflowVersionId();
        var key = workflow == null ? null : new Workflow(owner, workflow.id(), version);
        var approval = version == null ? null : discovery.approvals.get(key);
        if (approval != null || unknownEffect && (version == null || !discovery.delivered.containsKey(key))) onlyReads = false;
        if (version != null && !onlyReads) discovery.delivered.remove(key);
        var actual = version == null ? new Samples() : discovery.delivered.getOrDefault(key, new Samples());
        if (version != null) paired.add(key);
        boolean disabled = agent != null && !agent.enabled();
        boolean attached = state != null && state.enabled() && !disabled;
        String status = disabled ? "DISABLED" : attached && !onlyReads ? "APPROVAL" : route(state, actual);
        if (disabled) {
            blocked = "智能体已停用，只展示已有记录";
        } else if (state != null) {
            blocked = switch (status) {
                case "DISABLED" -> "此流程已在智能体中停用";
                case "APPROVAL" -> approval == null ? "当前绑定版本尚无可核验的员工审批记录"
                        : "审批和流程结束记录不能证明业务写入成功，请核对业务回执";
                case "POLICY" -> "智能体使用流程执行策略，当前不走直达捷径";
                case "BOUND" -> "当前绑定版本在所选周期尚无直达交付回执";
                default -> null;
            };
        } else if (workflow != null) {
            blocked = "已有同源工作流，请在 Studio 核对已有版本";
        } else if (refs.size() > RuntimeLearnedFlowService.MAX_STEPS) {
            blocked = "完整链路超过 4 步，仅供分析，请在 Studio 手工编排";
        } else if (new HashSet<>(refs).size() != refs.size()) {
            blocked = "含重复步骤，请核对循环、分页或重试条件";
        } else if (baseline != null && baseline.inconsistent) {
            blocked = "历史样本的读写属性不一致，请人工核对";
        } else if (agent == null || agent.activeConfigVersionId() == null) {
            blocked = "当前智能体或发布版本不可用";
        } else if (blocked == null) {
            var assessment = generator.assessChain(refs, defs);
            if (!assessment.canDraft()) blocked = assessment.reason();
        }
        String id = digest("chain", owner, refs);
        Long config = agent == null ? null : agent.activeConfigVersionId();
        String evidence = digest(id, onlyReads, config, pins, version, disabled, state == null ? null : state.enabled());
        boolean draft = state == null && workflow == null && blocked == null;
        if (draft) contracts.put(evidence, Map.copyOf(pins));
        boolean compare = attached && onlyReads && baseline != null && !baseline.inconsistent && !state.usesPolicies();
        if (compare) discovery.metrics.pair(observed, actual);
        String title = nodes.get(0).title();
        if (nodes.size() > 1) title += " → " + nodes.get(1).title();
        if (nodes.size() > 2) title += " 等 " + nodes.size() + " 步";
        String category = state != null ? (onlyReads ? "DIRECT_COOL" : "WRITE_BOUND")
                : onlyReads ? "REASONING_HOT" : "WRITE_CHAIN";
        items.add(item(id, evidence, owner, category, status, title, refs.size() == 1 ? "CHAT_SINGLE" : "CHAT_MULTI",
                refs, workflow, version, attached, onlyReads, draft, observed, actual, nodes, blocked, null, compare));
    }

    private static String route(WorkflowToolAttachmentState state, Samples actual) {
        if (state == null) return "CANDIDATE";
        if (!state.enabled()) return "DISABLED";
        if (state.usesPolicies()) return "POLICY";
        return actual.size() == 0 ? "BOUND" : "DELIVERED";
    }

    private static String slug(Path path) {
        return RuntimeLearnedFlowService.chainKeySlug(path.owner().project(), path.refs());
    }

    private void approvalWorkflow(Workflow key) {
        if (paired.contains(key)) return;
        var workflow = owned(key.owner(), byId.get(key.id()));
        var binding = bindings.get(new Binding(key.owner(), key.id()));
        if (workflow == null || binding == null || !Objects.equals(binding.workflowVersionId(), key.version())) return;
        boolean active = binding.enabled() && agents.get(key.owner()).enabled();
        String id = digest("workflow", key);
        String status = active ? "APPROVAL" : "DISABLED";
        items.add(item(id, digest(id, status), key.owner(), "WRITE_BOUND", status, workflow.name(), "WORKFLOW_ACTIVE",
                List.of(), workflow, key.version(), active, false, false, new Samples(), new Samples(),
                List.of(new FlowNodePreview("工作流", "warning", workflow.name(), "已记录人工审批", null)),
                active ? "审批和流程结束记录不能证明业务写入成功，请核对业务回执" : "智能体或流程已停用，只展示已有记录",
                null, false));
    }

    private void workflow(Workflow key, Samples actual) {
        if (paired.contains(key)) return;
        var workflow = owned(key.owner(), byId.get(key.id()));
        var binding = bindings.get(new Binding(key.owner(), key.id()));
        if (binding != null && (key.version() == null || !key.version().equals(binding.workflowVersionId()))) binding = null;
        boolean disabled = binding != null && !agents.get(key.owner()).enabled();
        var status = binding == null ? "HISTORICAL" : disabled ? "DISABLED" : route(binding, actual);
        String id = digest("workflow", key);
        String title = workflow == null ? "历史工作流" : workflow.name();
        String reason = switch (status) {
            case "HISTORICAL" -> "未匹配到当前绑定版本，只展示历史直达记录";
            case "DISABLED" -> "此流程已在智能体中停用";
            case "POLICY" -> "智能体使用流程执行策略，当前不走直达捷径";
            default -> null;
        };
        items.add(item(id, digest(id, status), key.owner(), "DIRECT_COOL", status, title, "WORKFLOW_ACTIVE",
                List.of(), workflow, key.version(), binding != null && binding.enabled() && !disabled, true, false,
                new Samples(), actual, List.of(new FlowNodePreview("工作流", "info", title, "已记录直达交付", null)),
                reason, null, false));
    }

    private void failure(Failure key, Samples failed) {
        String id = digest("failure", key);
        String title = Objects.requireNonNullElse(key.tool(), name(key.owner())) + " · " + key.code();
        items.add(item(id, digest(id, config(key.owner())), key.owner(), "ERROR_HOT", "ERROR", title, "ERROR_CLUSTER",
                List.of(), null, null, false, false, false, failed, new Samples(),
                List.of(new FlowNodePreview("失败", "danger", title, "按运行记录排查失败步骤", null)),
                null, key.code(), false));
    }

    private Long config(Owner owner) {
        var agent = agents.get(owner);
        return agent == null ? null : agent.activeConfigVersionId();
    }

    private String name(Owner owner) {
        var agent = agents.get(owner);
        String title = agent == null ? null : agent.name();
        return StringUtils.hasText(title) ? title : discovery.names.getOrDefault(owner, "智能体");
    }

    private HotspotView item(String id, String evidence, Owner owner, String category, String status,
                             String title, String kind, List<String> refs, WorkflowSummary workflow, Long version,
                             boolean attached, boolean readOnly, boolean draft, Samples original, Samples actual,
                             List<FlowNodePreview> nodes, String blocked, String error, boolean compare) {
        var first = original.latency.average();
        var second = actual.latency.average();
        Long delta = compare && first != null && second != null && original.latency.count == original.size()
                && actual.latency.count == actual.size() ? first - second : null;
        return new HotspotView(id, owner.project(), owner.agent(), name(owner), title,
                category, kind, refs,
                workflow == null ? null : workflow.id(), workflow == null ? null : workflow.status(),
                attached, readOnly, draft, original.size(), original.actors(), first, original.tokens.average(),
                List.copyOf(nodes), error,
                original.examples(), evidence, blocked, status, actual.size(), second, actual.tokens.average(),
                delta, actual.examples(), version, "HISTORICAL".equals(status) ? null : config(owner),
                workflow == null ? null : workflow.revision(),
                version == null || workflow == null ? null : discovery.approvals.get(new Workflow(owner, workflow.id(), version)));
    }

    /** Stable across sampling and clock changes. Compare to fresh server facts before accepting a draft request. */
    static String digest(Object... parts) {
        try {
            byte[] encoded = JSON.writeValueAsBytes(parts);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encoded));
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("无法核对流程证据", ex);
        }
    }
}
