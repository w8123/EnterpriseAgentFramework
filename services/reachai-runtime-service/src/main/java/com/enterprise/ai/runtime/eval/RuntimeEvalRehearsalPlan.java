package com.enterprise.ai.runtime.eval;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecUserInputContract;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowRehearsal;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A rehearsal is selected from a server-captured approval graph. Dataset values are fixtures only. */
record RuntimeEvalRehearsalPlan(RuntimeWorkflowRehearsal graph, Map<String,String> effects,
                                List<GraphSpecUserInputContract.InputField> fields) {
    static final String VERSION = "APPROVAL_V2";
    static final String KEY = "rehearsal";
    private static final Set<String> READ = Set.of("READ", "READ_ONLY", "NONE");
    private static final Set<String> WRITE = Set.of("WRITE", "IDEMPOTENT_WRITE", "IRREVERSIBLE");

    record Example(Map<String,Object> inputs, Map<String,Object> outputs, Map<String,Object> rejections) {}

    static RuntimeEvalRehearsalPlan fromSnapshot(RuntimeEvalJsonSupport json, Map<String,Object> snapshot) {
        var graph = RuntimeWorkflowRehearsal.describe(json.canonicalJson(snapshot.get("graphSpec")));
        var contracts = object(json, snapshot, "reviewContracts");
        var effects = new LinkedHashMap<String,String>();
        contracts.forEach((node, value) -> {
            Object effect = json.map(value).get("sideEffect");
            if (!(effect instanceof String name) || !READ.contains(name) && !WRITE.contains(name)) {
                throw new IllegalArgumentException("无法核对工具的读写类型");
            }
            effects.put(node, name);
        });
        if (graph == null) {
            if (effects.values().stream().anyMatch(WRITE::contains)) {
                throw new IllegalArgumentException("写入草稿必须保留人工审批节点和批准、拒绝分支");
            }
            return null;
        }
        if (graph.tools().size() != effects.size() || graph.tools().stream().anyMatch(tool ->
                !effects.containsKey(tool.nodeId()) || tool.qualifiedName() == null || tool.qualifiedName().isBlank())) {
            throw new IllegalArgumentException("审批演练缺少完整的工具契约");
        }
        var nodes = json.mapList(json.map(snapshot.get("graphSpec")).get("nodes"));
        if (nodes.stream().anyMatch(node -> "LLM".equals(AgentGraphNodeType.normalize((String) node.get("type"))))) {
            throw new IllegalArgumentException("审批演练不支持模型节点，请使用确定性的模板或回复节点核对业务回执");
        }
        var fields = nodes.stream()
                .filter(node -> "USER_INPUT".equals(node.get("type")))
                .flatMap(node -> GraphSpecUserInputContract.inputFields(
                        GraphSpec.Node.builder().type("USER_INPUT")
                                .config(json.map(node.get("config"))).build()).stream()).toList();
        return new RuntimeEvalRehearsalPlan(graph, Map.copyOf(effects), fields);
    }

    static boolean matchesMode(Map<String,Object> gate, boolean rehearsal) {
        return rehearsal ? VERSION.equals(gate.get("rehearsalVersion")) : !gate.containsKey("rehearsalVersion");
    }

    static boolean tagged(RuntimeEvalJsonSupport json, RuntimeEvalDatasetItemEntity item) {
        return json.readMap(item.getMetadataJson()).containsKey(KEY) || json.readMap(item.getExpectedJson()).containsKey(KEY);
    }

    static void requireOrdinary(RuntimeEvalJsonSupport json, List<RuntimeEvalDatasetItemEntity> items) {
        if (items.stream().anyMatch(item -> tagged(json, item))) {
            throw new IllegalArgumentException("审批演练用例只可在包含审批节点的流程改进评测中使用");
        }
    }

    void requireCompatible(RuntimeEvalRehearsalPlan other) {
        if (other == null || !new HashSet<>(graph.approvalIds()).equals(new HashSet<>(other.graph.approvalIds()))
                || !effects.equals(other.effects) || !new HashSet<>(graph.tools()).equals(new HashSet<>(other.graph.tools()))) {
            throw new IllegalArgumentException("两版的审批节点、工具或读写范围不同，无法用同一组演练样本比较");
        }
    }

    static void requireLocalSuite(RuntimeEvalJsonSupport json, Map<String,Object> suite) {
        var evaluators = json.mapList(suite.get("evaluators"));
        if (evaluators.isEmpty() || evaluators.stream().anyMatch(e -> "approval_rehearsal".equals(e.get("key")) || !Set.of(
                "RUNTIME_SUCCESS", "DETERMINISTIC_ASSERTIONS", "LATENCY_BUDGET").contains(e.get("type")))) {
            throw new IllegalArgumentException("审批演练仅使用本地确定性评分器，不能使用模型裁判");
        }
    }

    Example example(RuntimeEvalJsonSupport json, RuntimeEvalDatasetItemEntity item) {
        Map<String,Object> params = json.map(json.readMap(item.getInputJson()).get("params"));
        for (var field : fields) {
            Object value = params.get(field.name());
            if (value == null && !field.required() && !params.containsKey(field.name())) continue;
            String type = GraphSpecUserInputContract.jsonSchemaType(field.type());
            boolean valid = switch (type) {
                case "boolean" -> value instanceof Boolean;
                case "integer" -> value instanceof Integer || value instanceof Long;
                case "number" -> value instanceof Number;
                case "array" -> value instanceof List<?>;
                case "object" -> value instanceof Map<?,?>;
                default -> value instanceof String text && (!field.required() || !text.isBlank());
            };
            if (!valid) throw new IllegalArgumentException("请在 input.params 中填写 " + field.name() + "，类型为 " + type);
        }
        var expected = json.readMap(item.getExpectedJson());
        if (!Boolean.TRUE.equals(expected.get("success")) || !(expected.get("answerEquals") instanceof String receipt) || receipt.isBlank()) {
            throw new IllegalArgumentException("每条审批演练用例须填写成功时的准确答复 answerEquals，系统自动派生拒绝和工具故障场景");
        }
        var fixture = object(json, json.readMap(item.getMetadataJson()), KEY);
        var assertions = object(json, expected, KEY);
        var inputs = object(json, assertions, "toolInputs");
        var outputs = object(json, fixture, "toolOutputs");
        var rejections = object(json, assertions, "rejectAnswers");
        if (!inputs.keySet().equals(effects.keySet()) || !outputs.keySet().equals(effects.keySet())
                || !rejections.keySet().equals(new HashSet<>(graph.approvalIds()))) {
            throw new IllegalArgumentException("请逐个填写审批节点的拒绝答复和所有工具节点的预期入参与模拟返回");
        }
        for (var tool : graph.tools()) {
            String node = tool.nodeId();
            var input = object(json, inputs, node);
            if (!tool.qualifiedName().startsWith("http-api:") && (!input.keySet().containsAll(tool.inputFields()) || input.containsValue(null))) {
                throw new IllegalArgumentException("工具 " + node + " 的预期入参缺少已映射字段或存在空值");
            }
            Object output = outputs.get(node);
            if (output == null || output instanceof String text && text.isBlank()
                    || output instanceof Collection<?> list && list.isEmpty()
                    || output instanceof Map<?,?> fields && fields.isEmpty()) {
                throw new IllegalArgumentException("请填写工具 " + node + " 的模拟返回");
            }
        }
        for (Object answer : rejections.values()) {
            if (!(answer instanceof String text) || text.isBlank() ||
                    text.trim().equals(String.valueOf(expected.get("answerEquals")).trim())) {
                throw new IllegalArgumentException("拒绝回复不能为空，也不能与批准后的成功回复相同");
            }
        }
        return new Example(inputs, outputs, rejections);
    }

    private static Map<String,Object> object(RuntimeEvalJsonSupport json, Map<String,Object> source, String name) {
        if (!(source.get(name) instanceof Map<?,?>)) throw new IllegalArgumentException("审批演练用例缺少对象 " + name);
        return json.map(source.get(name));
    }

    List<String> scenarioKeys() {
        var keys = new ArrayList<String>();
        keys.add("APPROVED");
        graph.approvalIds().forEach(id -> keys.add("REJECTED/" + id));
        graph.tools().forEach(tool -> keys.add("TOOL_FAILURE/" + tool.nodeId()));
        return List.copyOf(keys);
    }

    /** Finalization and release both require the same case/repeat in every arm. */
    static boolean covered(RuntimeEvalJsonSupport json, Map<String,Object> config, int expectedCount,
                           List<RuntimeEvalExperimentVariantEntity> variants, List<RuntimeEvalExperimentItemEntity> items) {
        if (!VERSION.equals(config.get("rehearsalVersion")) || expectedCount < 1 || items.size() != expectedCount
                || !(config.get("reviewBaseline") instanceof Number base)
                || variants.size() != (base.longValue() > 0 ? 2 : 1)) return false;
        record Sample(Long item, Integer repeat) {}
        var arms = new LinkedHashMap<Long,Set<Sample>>();
        Long draftId = null;
        for (var variant : variants) {
            if (arms.put(variant.getId(), new HashSet<>()) != null) return false;
            if (variant.getVariantKey().equals(config.get("reviewVariantKey"))) {
                if (draftId != null) return false;
                draftId = variant.getId();
            }
        }
        if (draftId == null) return false;
        for (var item : items) {
            var samples = arms.get(item.getVariantId());
            if (samples == null || !"COMPLETED".equals(item.getStatus())
                    || !samples.add(new Sample(item.getDatasetItemId(), item.getRepeatNo()))
                    || !complete(json, item, config.get("rehearsalScenarios"), draftId.equals(item.getVariantId()))) return false;
        }
        return arms.values().stream().distinct().count() == 1;
    }

    private static boolean complete(RuntimeEvalJsonSupport json, RuntimeEvalExperimentItemEntity item,
                            Object required, boolean candidate) {
        var report = json.map(json.readMap(item.getExecutionMetadataJson()).get(KEY));
        if (!(required instanceof List<?> keys) || keys.isEmpty()
                || candidate && (!Boolean.TRUE.equals(report.get("passed"))
                || !Boolean.TRUE.equals(item.getRuntimeSuccess()) || !Boolean.TRUE.equals(item.getAssertionPassed()))) return false;
        var actual = new ArrayList<String>();
        for (var row : json.mapList(report.get("scenarios"))) {
            if (candidate && !Boolean.TRUE.equals(row.get("passed"))) return false;
            actual.add("APPROVED".equals(row.get("kind")) ? "APPROVED" : row.get("kind") + "/" + row.get("nodeId"));
        }
        return actual.size() == keys.size() && new HashSet<>(actual).equals(new HashSet<>(keys));
    }

    /** HTTP release pins get fresh row IDs. Keep the binding revision and every semantic graph field. */
    static String digest(RuntimeEvalJsonSupport json, Object graphSpec, Map<String,?> contracts) {
        var graph = json.map(graphSpec);
        var checked = json.map(contracts);
        if (graph.get("nodes") instanceof List<?> nodes) {
            for (Object raw : nodes) {
                if (!(raw instanceof Map<?,?> node) || !(node.get("ref") instanceof Map<?,?> ref)
                        || !"HTTP_API".equals(ref.get("assetType"))) continue;
                if (!(json.map(checked.get(node.get("id"))).get("bindingRevision") instanceof String revision)
                        || revision.isBlank()) throw new IllegalArgumentException("缺少 HTTP API 版本凭据");
                ref.remove("definitionId");
            }
        }
        return json.sha256(json.canonicalJson(Map.of("graph", graph, "contracts", checked)));
    }
}
