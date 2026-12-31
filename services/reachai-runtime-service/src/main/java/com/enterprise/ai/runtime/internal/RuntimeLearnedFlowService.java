package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService;
import com.enterprise.ai.runtime.agent.RuntimeAgentService;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.trace.RuntimeCapabilityCallQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowManagementService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowImprovementReview;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDraftOrigin;
import com.enterprise.ai.runtime.eval.RuntimeProjectEvalSettingLookup;
import com.enterprise.ai.runtime.workflow.WorkflowSemanticValues;
import com.enterprise.ai.runtime.workflow.aicoding.RuntimeWorkflowAiCodingService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static com.enterprise.ai.runtime.internal.FlowEvolutionMetrics.value;

/** Review drafts only. Publishing, approval and Agent binding belong to Studio. */
@Service
@RequiredArgsConstructor
public class RuntimeLearnedFlowService {

    static final int MAX_STEPS = RuntimeWorkflowDraftOrigin.MAX_STEPS;
    private static final int SPAN_LIMIT = 2000;

    private final RuntimeAgentService agentService;
    private final RuntimeAgentConfigService agentConfigService;
    private final RuntimeCapabilityCallQuery capabilityCalls;
    private final RuntimeCapabilityCatalogClient catalog;
    private final RuntimeWorkflowManagementService workflows;
    private final RuntimeWorkflowAiCodingService workflowAiCodingService;
    private final RuntimeProjectEvalSettingLookup settings;
    private final ObjectMapper objectMapper;
    private final RuntimeWorkflowImprovementReview improvementReview;

    record AutoDraftCandidate(String projectCode, String agentId, Long expectedAgentConfigVersionId,
                              String sourceRef, String expectedContract, int runCount) {}

    List<AutoDraftCandidate> automaticCandidates(String projectCode) {
        String project = requireText(projectCode, "projectCode");
        List<AutoDraftCandidate> candidates = new ArrayList<>();
        var since = LocalDateTime.now().minusDays(30);
        for (RuntimeAgentView agent : agentService.list(null, project)) {
            if (!project.equals(agent.projectCode()) || !Boolean.TRUE.equals(agent.enabled())
                    || agent.projectId() == null || agent.activeConfigVersionId() == null) continue;
            var rows = capabilityCalls.findSuccessfulCapabilityCalls(agent.id(), since, SPAN_LIMIT);
            var counts = new LinkedHashMap<String,Integer>();
            var traces = new java.util.HashSet<String>();
            for (var row : rows) {
                String trace = FlowEvolutionMetrics.text(row, "traceId");
                if (trace == null || !traces.add(trace) || !project.equals(value(row, "projectCode"))
                        || !agent.activeConfigVersionId().equals(FlowEvolutionMetrics.measurement(row, "agentConfigVersionId"))) continue;
                // The Trace owner selects single-call runs. Apply the same outcome contract as the workbench.
                var call = FlowEvolutionDiscovery.capabilityCall(json(text(value(row, "outputSummary"))));
                if (call != null && call.readOnly()) counts.merge(call.ref(), 1, Integer::sum);
            }
            counts.forEach((ref, runs) -> {
                if (runs < RuntimeLearnedFlowAutoDrafter.MIN_RUNS
                        || findProjectLearnedFlowByRefs(agent, List.of(ref)) != null) return;
                var definition = catalog.getToolDefinition(ref);
                try {
                    requireSource(agent, ref, definition);
                    var step = step(ref, definition);
                    if (!step.readOnly()) return;
                    template().validate(List.of(step));
                } catch (IllegalArgumentException unavailable) {
                    return;
                }
                candidates.add(new AutoDraftCandidate(project, agent.id(), agent.activeConfigVersionId(), ref,
                        text(definition.get("contractHash")), runs));
            });
        }
        candidates.sort(Comparator.comparingInt(AutoDraftCandidate::runCount).reversed());
        return candidates;
    }

    /** Resolve the current policy and source under locks. Never publish, attach, or adopt an existing draft. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean draftAutomatically(AutoDraftCandidate pending) {
        if (pending.runCount() < RuntimeLearnedFlowAutoDrafter.MIN_RUNS
                || pending.expectedAgentConfigVersionId() == null || !StringUtils.hasText(pending.expectedContract())
                || !settings.lockAutoDraftEnabled(pending.projectCode())) return false;
        RuntimeAgentView agent = agentService.lockForFlowDraft(pending.agentId()).orElse(null);
        if (agent == null || agent.projectId() == null || !Boolean.TRUE.equals(agent.enabled())
                || !pending.projectCode().equals(agent.projectCode())
                || !pending.expectedAgentConfigVersionId().equals(agent.activeConfigVersionId())) return false;
        String source = requireText(pending.sourceRef(), "sourceRef");
        var request = new ChainFlowRequest(List.of(source), null, pending.expectedAgentConfigVersionId(),
                Map.of(source, pending.expectedContract()));
        return createReviewDraft(agent, request, true).created();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Draft draftChain(String agentId, ChainFlowRequest request) {
        if (request == null) throw new IllegalArgumentException("请选择完整的业务能力链路");
        return createReviewDraft(lockedAgent(agentId), request, false);
    }

    private Draft createReviewDraft(RuntimeAgentView agent, ChainFlowRequest request, boolean automatic) {
        List<String> refs = normalizeRefs(request.sourceRefs());
        if (!agent.activeConfigVersionId().equals(request.expectedAgentConfigVersionId())) {
            throw new IllegalArgumentException("智能体生效版本已变化，请刷新后重新核对");
        }
        var existing = findProjectLearnedFlowByRefs(agent, refs);
        if (automatic && existing != null) return new Draft(existing, false);
        Map<String, String> hashes = new LinkedHashMap<>();
        List<CapabilityStep> steps = new ArrayList<>();
        for (String ref : refs) {
            Map<String, Object> definition = catalog.getToolDefinition(ref);
            requireSource(agent, ref, definition);
            hashes.put(ref, text(definition.get("contractHash")));
            steps.add(step(ref, definition));
        }
        if (!hashes.equals(request.expectedContracts())) {
            throw new IllegalArgumentException("业务能力契约已变化，请刷新后重新核对");
        }
        boolean allReadOnly = steps.stream().allMatch(CapabilityStep::readOnly);
        if (automatic && !allReadOnly) {
            throw new IllegalArgumentException("含写操作的流程须在流程改进中核对完整链路与人工审批");
        }
        String model = allReadOnly ? activeAgentModel(agent.id()) : null;
        if (allReadOnly && !StringUtils.hasText(model)) throw new IllegalArgumentException("请先给智能体配置可用的回答模型");
        String title = firstText(request.title(), defaultChainTitle(steps));
        GraphSpec graph = template().build(steps, model);
        if (existing != null) {
            JsonNode provenance = json(existing.getExtraJson());
            if (!"DRAFT".equals(existing.getStatus()) || !refs.equals(RuntimeWorkflowDraftOrigin.refs(existing.getExtraJson()))
                    || !agent.id().equals(provenance.path("agentId").asText())
                    || !agent.activeConfigVersionId().equals(provenance.path("agentConfigVersionId").asLong(-1))
                    || !objectMapper.valueToTree(hashes).equals(provenance.path("contractHashes"))
                    || !template().matches(existing.getGraphSpecJson(), graph)
                    || !hasUneditedReview(existing)) {
                throw new IllegalArgumentException("已有同名流程或草稿已修改，请在 Studio 核对版本、步骤、参数和审批");
            }
            return new Draft(existing, false);
        }
        var provenance = new LinkedHashMap<>(RuntimeWorkflowDraftOrigin.encode(refs));
        provenance.put("agentId", agent.id());
        provenance.put("agentConfigVersionId", agent.activeConfigVersionId());
        provenance.put("contractHashes", hashes);
        provenance.put("readOnly", allReadOnly);
        provenance.put("automatic", automatic);
        var context = workflowAiCodingService.createWorkflow(new RuntimeWorkflowAiCodingService.CreateRequest(
                (allReadOnly ? "直达流程：" : "审批流程草稿：") + title,
                chainKeySlug(agent.projectCode(), refs), agent.projectId(), agent.projectCode(),
                allReadOnly ? toolDescription(title) : title + "（含写操作，请先在 Studio 核对参数与审批）。",
                WorkflowSemanticValues.KIND_GENERAL, WorkflowSemanticValues.ENGINE_GRAPH_SPEC, model,
                graph, null, provenance, List.of(), "根据业务能力调用记录生成待审流程草稿"));
        RuntimeWorkflowDefinitionView created = workflows.findById(context.workflow().id())
                .orElseThrow(() -> new IllegalStateException("流程草稿创建失败"));
        improvementReview.recordNew(created, agent.id());
        return new Draft(created, true);
    }

    private boolean hasUneditedReview(RuntimeWorkflowDefinitionView workflow) {
        var review = improvementReview.pending(workflow);
        return review != null && RuntimeWorkflowImprovementReview.NEW_FLOW.equals(review.kind()) && !review.edited();
    }

    public record ChainAssessment(boolean canDraft, String reason) {}

    public ChainAssessment assessChain(List<String> sourceRefs, Map<String, Map<String, Object>> definitions) {
        try {
            List<String> refs = normalizeRefs(sourceRefs);
            List<CapabilityStep> steps = new ArrayList<>();
            for (String ref : refs) steps.add(step(ref, definitions == null ? null : definitions.get(ref)));
            template().validate(steps);
            boolean allReadOnly = steps.stream().allMatch(CapabilityStep::readOnly);
            return new ChainAssessment(true, allReadOnly
                    ? "仅生成待审草稿，请在 Studio 核对并评测后发布"
                    : "每个写入步骤都需人工确认，请在 Studio 核对审批范围与参数");
        } catch (IllegalArgumentException rejected) {
            return new ChainAssessment(false, rejected.getMessage());
        }
    }

    static CapabilityStep step(String ref, Map<String, Object> definition) {
        if (definition == null || definition.isEmpty()
                || definition.containsKey("enabled") && !Boolean.TRUE.equals(definition.get("enabled"))
                || definition.containsKey("sourceAvailability") && !"READY".equals(definition.get("sourceAvailability"))
                || definition.containsKey("assetType") && !"BUSINESS_METHOD".equals(definition.get("assetType"))
                || definition.containsKey("qualifiedName") && !ref.equals(definition.get("qualifiedName"))) {
            throw new IllegalArgumentException("业务能力不存在、已停用或契约尚未就绪，请先核对能力目录");
        }
        String title = firstText(text(definition.get("title")), text(definition.get("name")), ref);
        return new CapabilityStep(ref, title, readOnly(definition), definition);
    }

    private static boolean readOnly(Map<String, Object> definition) {
        return switch (String.valueOf(definition.get("sideEffect")).trim().toUpperCase(Locale.ROOT)) {
            case "READ_ONLY", "READ", "NONE" -> true;
            case "WRITE", "IDEMPOTENT_WRITE", "IRREVERSIBLE" -> false;
            default -> throw new IllegalArgumentException("业务能力的读写类型未知，请先核对能力契约");
        };
    }

    private static void requireSource(RuntimeAgentView agent, String ref, Map<String, Object> definition) {
        if (definition == null || !agent.projectCode().equals(definition.get("projectCode"))
                || !(definition.get("projectId") instanceof Number project)
                || !agent.projectId().equals(project.longValue()) || !ref.equals(definition.get("qualifiedName"))
                || !Boolean.TRUE.equals(definition.get("enabled")) || !"READY".equals(definition.get("sourceAvailability"))
                || !"BUSINESS_METHOD".equals(definition.get("assetType"))
                || !(definition.get("contractHash") instanceof String hash) || hash.isBlank()
                || !(definition.get("name") instanceof String name) || name.isBlank()) {
            throw new IllegalArgumentException("无法确认业务能力的所属项目、可用状态或当前契约，请刷新能力目录");
        }
    }

    private LearnedFlowTemplate template() {
        return new LearnedFlowTemplate(objectMapper);
    }

    static List<String> normalizeRefs(List<String> sourceRefs) {
        if (sourceRefs == null || sourceRefs.isEmpty() || sourceRefs.size() > MAX_STEPS) {
            throw new IllegalArgumentException("只支持生成 1 至 4 步的完整链路，请在 Studio 编排其他流程");
        }
        return sourceRefs.stream().map(ref -> requireText(ref, "业务能力引用")).toList();
    }

    static String chainKeySlug(String projectCode, List<String> refs) {
        String project = requireText(projectCode, "projectCode");
        // The prefix is only a display hint. The digest commits to the full owner and ordered list.
        String label = project.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "-").replaceAll("-+", "-");
        if (label.length() > 50) label = label.substring(0, 50);
        return "flow-chain-" + label + "-" + FlowEvolutionReview.digest(project, normalizeRefs(refs));
    }

    private static String defaultChainTitle(List<CapabilityStep> steps) {
        if (steps.size() == 1) return steps.get(0).title();
        if (steps.size() == 2) return steps.get(0).title() + "并" + steps.get(1).title();
        return steps.get(0).title() + "等 " + steps.size() + " 步联动";
    }

    RuntimeWorkflowDefinitionView findProjectLearnedFlowByRefs(RuntimeAgentView agent, List<String> refs) {
        if (refs == null || refs.isEmpty()) return null;
        if (agent.projectId() == null || !StringUtils.hasText(agent.projectCode())) return null;
        RuntimeWorkflowDefinitionView scoped = workflows.findByKeySlug(chainKeySlug(agent.projectCode(), refs)).orElse(null);
        return (scoped != null && Objects.equals(agent.projectId(), scoped.getProjectId())) ? scoped : null;
    }

    List<com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionService.WorkflowSummary> findWorkflowSummariesByKeySlugs(
            java.util.Collection<String> keySlugs) {
        return workflows.findSummariesByKeySlugs(keySlugs);
    }

    List<com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionService.WorkflowSummary> findWorkflowSummariesByIds(
            java.util.Collection<String> workflowIds) {
        return workflows.findSummariesByIds(workflowIds);
    }

    record CapabilityStep(String sourceRef, String title, boolean readOnly, Map<String, Object> definition) {
    }

    record ChainFlowRequest(List<String> sourceRefs, String title, Long expectedAgentConfigVersionId,
                            Map<String, String> expectedContracts) {}

    record Draft(RuntimeWorkflowDefinitionView workflow, boolean created) {}

    private RuntimeAgentView lockedAgent(String agentId) {
        RuntimeAgentView agent = agentService.lockForFlowDraft(requireText(agentId, "agentId"))
                .orElseThrow(() -> new IllegalArgumentException("智能体不存在"));
        if (!Boolean.TRUE.equals(agent.enabled()) || agent.projectId() == null
                || !StringUtils.hasText(agent.projectCode()) || agent.activeConfigVersionId() == null) {
            throw new IllegalArgumentException("请先确认智能体已启用、归属当前项目且有生效版本");
        }
        return agent;
    }

    private String activeAgentModel(String agentId) {
        return agentConfigService.resolveActiveSnapshot(agentId).map(config -> config.getModelInstanceId()).orElse(null);
    }

    static String toolDescription(String title) {
        return title + "（只读直达流程）。用户的请求就是「" + title + "」时调用：question 传用户的完整问题，"
                + "其余参数只填用户明确提到的条件。流程的回复会原样作为最终回答。";
    }

    private JsonNode json(String value) {
        if (!StringUtils.hasText(value)) return objectMapper.createArrayNode();
        try {
            return objectMapper.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(value);
        } catch (Exception unreadable) {
            return objectMapper.createArrayNode();
        }
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String requireText(String value, String field) {
        if (!StringUtils.hasText(value)) throw new IllegalArgumentException(field + " is required");
        return value.trim();
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) return value.trim();
        }
        return null;
    }
}
