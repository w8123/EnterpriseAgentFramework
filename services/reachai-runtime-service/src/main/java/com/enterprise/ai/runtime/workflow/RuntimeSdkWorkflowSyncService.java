package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.runops.RuntimeHostWorkflowSourcePort;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Workflow owns SDK source identity, draft replacement and its transactional reference index. */
@Service
@RequiredArgsConstructor
public class RuntimeSdkWorkflowSyncService implements RuntimeHostWorkflowSourcePort {
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() { };
    private final RuntimeWorkflowDefinitionService workflows;
    private final RuntimeWorkflowDocumentCanonicalizer documents;
    private final ObjectMapper json;

    /** Serialized documents keep mutable protocol GraphSpec and metadata objects outside this boundary. */
    public record SyncGraph(String code, String name, String description, String executionEngine,
                            String modelInstanceId, String graphSpecJson, String metadataJson, String outputSchemaJson,
                            Long sourceRevision) { }

    /** In preview mode newWorkflow describes the proposed creation, with no persisted ID. */
    public record GraphReceipt(String graphCode, String workflowId, String keySlug, boolean newWorkflow, boolean changed) {
        public GraphReceipt(String graphCode, String workflowId, String keySlug, boolean newWorkflow) {
            this(graphCode, workflowId, keySlug, newWorkflow, true);
        }
    }

    public static String keySlug(String projectCode, String graphCode) {
        return (projectCode + "_" + graphCode).replaceAll("[^A-Za-z0-9_-]", "_").replaceAll("_+", "_");
    }

    @Override
    public String workflowKeySlug(String projectCode, String code) {
        return keySlug(projectCode, code);
    }

    /** Serialize initial host observations against registration and resolve the authoritative SDK source. */
    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public HostSource lockHostSource(String projectCode, String code) {
        String slug = keySlug(projectCode, code);
        var found = workflows.findByKeySlug(slug).orElseThrow(() -> new IllegalArgumentException("Unknown SDK Workflow"));
        var workflow = workflows.lockForWrite(found.getId());
        var extra = readMap(workflow.getExtraJson(), "Workflow source");
        if (!slug.equals(workflow.getKeySlug()) || !projectCode.equals(workflow.getProjectCode())
                || !WorkflowSemanticValues.AUTHORITY_SDK.equals(workflow.getDefinitionAuthority())
                || !WorkflowSemanticValues.CHANNEL_SDK_SYNC.equals(workflow.getCreationChannel())
                || !(extra.get("sdkGraph") instanceof Map<?, ?> source) || !"SDK".equals(source.get("source"))
                || !projectCode.equals(source.get("projectCode")) || !code.equals(source.get("graphCode"))) {
            throw new IllegalArgumentException("Unknown SDK Workflow source");
        }
        try {
            GraphSpec spec = json.readValue(workflow.getGraphSpecJson(), GraphSpec.class);
            List<String> methods = spec.getNodes().stream().filter(node -> "TOOL".equals(node.getType())
                    && node.getRef() != null && StringUtils.hasText(node.getRef().getQualifiedName())
                    && node.getRef().getQualifiedName().startsWith(projectCode + ":")).map(GraphSpec.Node::getId).toList();
            return new HostSource(workflow.getProjectId(), workflow.getId(), slug, workflow.getName(),
                    revision(source.get("sourceRevision")), methods.size() == spec.getNodes().size() ? methods : List.of());
        } catch (java.io.IOException invalid) {
            throw new IllegalArgumentException("Invalid registered Workflow graph", invalid);
        }
    }

    @Transactional
    public List<GraphReceipt> sync(Long projectId, String projectCode, String syncId,
                                   boolean apply, List<SyncGraph> graphs) {
        if (projectId == null || projectId <= 0 || !StringUtils.hasText(projectCode) || !StringUtils.hasText(syncId)) {
            throw new IllegalArgumentException("SDK Workflow sync requires a resolved project and syncId");
        }
        String code = projectCode.trim();
        var prepared = new LinkedHashMap<String, Prepared>();
        for (SyncGraph graph : graphs == null ? List.<SyncGraph>of() : List.copyOf(graphs)) {
            Prepared item = prepare(code, graph);
            if (prepared.putIfAbsent(item.keySlug(), item) != null) {
                throw new IllegalArgumentException("SDK 图编码映射到重复的 Workflow keySlug: " + item.keySlug());
            }
        }
        // Stable lock order avoids taking existing Workflow locks in opposite batch orders.
        var results = new LinkedHashMap<String, GraphReceipt>();
        for (Prepared item : prepared.values().stream().sorted(Comparator.comparing(Prepared::keySlug)).toList()) {
            var existing = workflows.findByKeySlug(item.keySlug()).orElse(null);
            if (existing != null && apply) existing = workflows.lockForWrite(existing.getId());
            boolean changed = existing == null || requireSourceAndCompare(existing, projectId, code, item);
            if (!apply || !changed) {
                results.put(item.keySlug(), new GraphReceipt(item.graphCode(),
                        existing == null ? null : existing.getId(), item.keySlug(), existing == null, changed));
                continue;
            }
            var draft = draft(projectId, code, syncId.trim(), item, existing);
            RuntimeWorkflowDefinitionEntity saved;
            try {
                saved = existing == null ? workflows.create(draft)
                        : workflows.update(existing.getId(), draft, existing.getUpdatedAt() == null
                                ? null : existing.getUpdatedAt().toString());
            } catch (RuntimeWorkflowKeySlugConflictException conflict) {
                throw new IllegalArgumentException("SDK Workflow keySlug 已被并发同步或其他来源占用: " + item.keySlug(), conflict);
            }
            results.put(item.keySlug(), new GraphReceipt(item.graphCode(), saved.getId(), saved.getKeySlug(), existing == null));
        }
        return prepared.keySet().stream().map(results::get).toList();
    }

    private Prepared prepare(String projectCode, SyncGraph registration) {
        if (registration == null || !StringUtils.hasText(registration.graphSpecJson())) {
            throw new IllegalArgumentException("SDK Agent Graph 缺少 graphSpec");
        }
        String graphCode = text(registration.code());
        if (graphCode == null) throw new IllegalArgumentException("SDK Agent Graph 缺少 code");
        String keySlug = keySlug(projectCode, graphCode);
        workflows.requireValidKeySlug(keySlug);
        String canonical = documents.canonicalizeGraphSpecJson(registration.graphSpecJson());
        GraphSpec spec;
        try { spec = json.readValue(canonical, GraphSpec.class); }
        catch (Exception invalid) { throw new IllegalArgumentException("SDK Agent Graph 文档无效: " + graphCode, invalid); }
        if (spec.getNodes() == null || spec.getNodes().isEmpty()) {
            throw new IllegalArgumentException("SDK Workflow 至少需要一个节点");
        }
        if (spec.getNodes().stream().anyMatch(node -> !StringUtils.hasText(node.getId()))) {
            throw new IllegalArgumentException("SDK Agent Graph 节点缺少 id");
        }
        if (!StringUtils.hasText(spec.getEntryNodeId()) || spec.getExitNodeIds().isEmpty()) {
            throw new IllegalArgumentException("SDK Agent Graph 缺少 entryNodeId 或 exitNodeIds");
        }
        String model = firstText(registration.modelInstanceId(), modelInstanceId(spec));
        if (model == null && spec.getNodes().stream().anyMatch(node -> "LLM".equals(node.getType()))) {
            throw new IllegalArgumentException("SDK Workflow 的 LLM 节点缺少 modelInstanceId: " + graphCode);
        }
        // Method references only carry the annotated method code. Resolve them using the verified project.
        for (GraphSpec.Node node : spec.getNodes()) {
            var ref = node.getRef();
            if ("TOOL".equals(node.getType()) && ref != null && !StringUtils.hasText(ref.getQualifiedName())
                    && StringUtils.hasText(ref.getName())) {
                ref.setQualifiedName(projectCode + ":" + ref.getName().trim());
            }
        }
        String name = firstText(registration.name(), graphCode);
        String engine = WorkflowSemanticValues.normalizeExecutionEngine(firstText(registration.executionEngine(), WorkflowSemanticValues.ENGINE_GRAPH_SPEC));
        var metadata = readMap(registration.metadataJson(), "SDK metadata");
        var output = registration.outputSchemaJson() == null ? null : readMap(registration.outputSchemaJson(), "output schema");
        String digest = digest(java.util.Arrays.asList(name, registration.description(), engine, model,
                json.convertValue(spec, MAP), output, metadata, registration.sourceRevision()));
        return new Prepared(graphCode, keySlug, name, registration.description(), engine, model, write(spec), layout(spec),
                write(spec.getInputSchema()), write(output), metadata, revision(registration.sourceRevision()), digest);
    }

    private boolean requireSourceAndCompare(RuntimeWorkflowDefinitionEntity current, Long projectId, String projectCode, Prepared item) {
        Map<String, Object> extra = readMap(current.getExtraJson(), "Workflow 来源元数据");
        Map<?, ?> source = extra.get("sdkGraph") instanceof Map<?, ?> value ? value : Map.of();
        if (!Objects.equals(current.getProjectId(), projectId) || !Objects.equals(current.getProjectCode(), projectCode)
                || !item.keySlug().equals(current.getKeySlug())
                || !WorkflowSemanticValues.AUTHORITY_SDK.equals(current.getDefinitionAuthority())
                || !WorkflowSemanticValues.CHANNEL_SDK_SYNC.equals(current.getCreationChannel())
                || !"SDK".equals(source.get("source")) || !projectCode.equals(source.get("projectCode"))
                || !item.graphCode().equals(source.get("graphCode"))) {
            throw new IllegalArgumentException("SDK Workflow 来源与现有定义不一致: " + item.keySlug());
        }
        boolean changed = !item.digest().equals(source.get("sourceHash"));
        Long previous = revision(source.get("sourceRevision"));
        if (previous != null && (item.revision() == null || item.revision() < previous
                || changed && item.revision().equals(previous))) {
            throw new RuntimeWorkflowRevisionConflictException(current.getId(), Objects.toString(item.revision(), null), previous.toString());
        }
        return changed;
    }

    private Long revision(Object value) {
        if (value == null) return null;
        if (value instanceof Integer || value instanceof Long) {
            long revision = ((Number) value).longValue();
            if (revision > 0) return revision;
        }
        throw new IllegalArgumentException("SDK Workflow sourceRevision 必须是正整数");
    }

    private String digest(Object definition) {
        try {
            byte[] bytes = json.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsBytes(definition);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception failure) {
            throw new IllegalArgumentException("SDK Workflow 无法计算定义摘要", failure);
        }
    }

    private RuntimeWorkflowDefinitionEntity draft(Long projectId, String projectCode, String syncId,
                                                   Prepared item, RuntimeWorkflowDefinitionEntity existing) {
        var sdk = new LinkedHashMap<String, Object>();
        sdk.put("source", "SDK"); sdk.put("projectCode", projectCode); sdk.put("graphCode", item.graphCode());
        sdk.put("syncId", syncId); sdk.put("lastSyncedAt", LocalDateTime.now().toString());
        sdk.put("overwriteMode", "DRAFT_ONLY");
        sdk.put("sourceHash", item.digest());
        if (item.revision() != null) sdk.put("sourceRevision", item.revision());
        if (!item.metadata().isEmpty()) sdk.put("metadata", item.metadata());
        Map<String, Object> extra = existing == null ? new LinkedHashMap<>() : readMap(existing.getExtraJson(), "Workflow 元数据");
        // This former recursive copy is not release history; published snapshots remain in the version table.
        extra.remove("previousExtraJson");
        extra.put("overwriteMode", "DRAFT_ONLY"); extra.put("sdkGraph", sdk);
        Map<String, Map<String, Object>> existingOverrides = RuntimeSdkWorkflowHotTuneSupport.extractOverrides(extra);
        String effectiveGraphSpecJson = item.graphSpecJson();
        if (!existingOverrides.isEmpty()) {
            RuntimeSdkWorkflowHotTuneSupport.ReapplyResult reapplied =
                    RuntimeSdkWorkflowHotTuneSupport.reapplySurvivingOverrides(item.graphSpecJson(), existingOverrides, json);
            effectiveGraphSpecJson = reapplied.effectiveGraphSpecJson();
            if (reapplied.survivingOverrides().isEmpty()) {
                extra.remove(RuntimeSdkWorkflowHotTuneSupport.EXTRA_KEY);
                extra.remove(RuntimeSdkWorkflowHotTuneSupport.BASE_GRAPH_KEY);
            } else {
                extra.put(RuntimeSdkWorkflowHotTuneSupport.BASE_GRAPH_KEY, item.graphSpecJson());
                extra.put(RuntimeSdkWorkflowHotTuneSupport.EXTRA_KEY, reapplied.survivingOverrides());
            }
        } else {
            extra.remove(RuntimeSdkWorkflowHotTuneSupport.BASE_GRAPH_KEY);
        }
        var draft = new RuntimeWorkflowDefinitionEntity();
        draft.setKeySlug(item.keySlug()); draft.setName(item.name()); draft.setDescription(item.description());
        draft.setProjectId(projectId); draft.setProjectCode(projectCode);
        draft.setWorkflowKind(WorkflowSemanticValues.KIND_GENERAL); draft.setExecutionEngine(item.executionEngine());
        draft.setGraphSpecJson(effectiveGraphSpecJson); draft.setCanvasJson(item.canvasJson());
        draft.setInputSchemaJson(item.inputSchemaJson()); draft.setDefaultModelInstanceId(item.modelInstanceId());
        draft.setOutputSchemaJson(item.outputSchemaJson());
        if (existing == null) draft.setStatus("DRAFT");
        draft.setDefinitionAuthority(WorkflowSemanticValues.AUTHORITY_SDK);
        draft.setCreationChannel(WorkflowSemanticValues.CHANNEL_SDK_SYNC); draft.setExtraJson(write(extra));
        return draft;
    }

    private String layout(GraphSpec spec) {
        return write(RuntimeSdkWorkflowLayeredLayout.buildCanvas(spec));
    }

    private String modelInstanceId(GraphSpec spec) {
        for (var node : spec.getNodes()) {
            if (!"LLM".equals(node.getType()) || node.getConfig() == null) continue;
            Object model = node.getConfig().get("modelInstanceId");
            String value = model == null ? null : text(String.valueOf(model));
            if (value != null) return value;
        }
        return null;
    }

    private Map<String, Object> readMap(String value, String name) {
        if (!StringUtils.hasText(value)) return new LinkedHashMap<>();
        try {
            Map<String, Object> result = json.readValue(value, MAP);
            if (result == null) throw new IllegalArgumentException(name + " 必须为 JSON object");
            return new LinkedHashMap<>(result);
        } catch (Exception invalid) { throw new IllegalArgumentException(name + " 无法解析", invalid); }
    }

    private String write(Object value) {
        if (value == null) return null;
        try { return json.writeValueAsString(value); }
        catch (Exception invalid) { throw new IllegalArgumentException("SDK Workflow JSON 序列化失败", invalid); }
    }

    private String text(String value) { return StringUtils.hasText(value) ? value.trim() : null; }
    private String firstText(String a, String b) { return text(a) == null ? text(b) : text(a); }

    private record Prepared(String graphCode, String keySlug, String name, String description, String executionEngine,
                            String modelInstanceId, String graphSpecJson, String canvasJson, String inputSchemaJson,
                            String outputSchemaJson, Map<String, Object> metadata, Long revision, String digest) { }
}
