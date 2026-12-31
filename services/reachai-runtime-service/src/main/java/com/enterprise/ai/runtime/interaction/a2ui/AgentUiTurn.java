package com.enterprise.ai.runtime.interaction.a2ui;

import com.enterprise.ai.runtime.execution.interaction.ReadArguments;

import com.enterprise.ai.runtime.execution.AgentInputSessionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Per-turn UI context. Never deserialized from client input. Engines supply authorized reads only. */
public final class AgentUiTurn {
    public static final String KEY = "__negotiatedAgentUi";
    public static final String CATALOG_KEY = "__negotiatedResultComponents";
    public static final String TYPED_KEY = "__negotiatedTypedInput";
    private final boolean typedInput;
    private final List<String> components;
    private final String originalSurface;

    public enum Capability { BASIC_V1 }
    public record Target(String kind, String name, String revision) {}
    public record CollectionRead(Map<String,Object> options, Map<String,Object> schema, int calls) {}
    public record Query(Target target, Map<String, Object> parameters, int calls, CollectionRead collection) {
    }

    private final AgentInputSessionService sessions;
    private final AgentInputSessionService.Owner owner;
    private final Query query;
    private String plannerBinding;
    private Map<?,?> plannerUsage = Map.of();

    public Map<?,?> plannerUsage() { return plannerUsage; }

    private String modelInstanceId;

    /** Resolved Agent model, stored in the private continuation only. */
    public void saveModel(String id) { modelInstanceId = id; }

    /** Internal checkpoint only. Never populated from request fields or UI action values. */
    public AgentUiTurn savePlanner(String binding, Map<?,?> usage) {
        plannerBinding = binding;
        plannerUsage = Map.copyOf(usage);
        return this;
    }
    private final AtomicReference<JsonNode> read = new AtomicReference<>();


    public AgentUiTurn(AgentInputSessionService sessions, AgentInputSessionService.Owner owner, Query query,
                       Object registry, String originalSurface, boolean typedInput) {
        this.typedInput = typedInput;
        this.originalSurface = originalSurface;
        this.components = registry instanceof List<?> list && list.size() <= 32
                ? list.stream().filter(String.class::isInstance).map(String.class::cast)
                    .filter(k -> k.length() <= 80 && k.matches("[a-zA-Z][a-zA-Z0-9_-]*(?:[.][a-zA-Z][a-zA-Z0-9_-]*)+"))
                    .distinct().toList() : List.of();
        this.sessions = sessions;
        this.owner = owner;
        this.query = query;
    }

    /** Filter new turns by the resolved project. Existing inputs still require full ownership checks. */
    public static boolean projectEnabled(String configured, String projectCode) {
        if (configured == null || configured.isBlank()) return true;
        if (projectCode == null || projectCode.isBlank()) return false;
        return java.util.Arrays.stream(configured.split(",")).map(String::strip).anyMatch(projectCode::equalsIgnoreCase);
    }

    public List<String> components() { return components; }
    public boolean typedInput() { return typedInput; }

    public Query query() { return query; }

    public void received(ObjectMapper mapper, Object output) {
        read.set(AgentSurface.readData(mapper, output));
    }

    public java.util.List<Map<String, Object>> projections() {
        return AgentSurface.projections(read.get(), typedInput);
    }

    public PresentationLimit limitation(JsonNode spec, boolean chart, boolean total) {
        return PresentationLimit.inspect(read.get(), spec, chart, total);
    }

    public Map<String, Object> present(JsonNode spec) {
        var data = read.get();
        String id = "view_" + UUID.randomUUID().toString().replace("-", "");
        var display = AgentSurface.display(originalSurface == null ? id : originalSurface, spec, data);
        if (originalSurface != null) display = SurfaceLifecycle.transition(display, originalSurface, id);
        String view = spec.path("view").asText("");
        if ("document".equals(view)) return withView(display, Map.of("type","document"));
        String key = spec.path("componentKey").asText("");
        if ("component".equals(view) && components.contains(key)) {
            return withView(display, Map.of("type","component","key",key));
        }
        // The portable Basic Catalog rows remain complete. A view hint may only
        // refer to existing projected columns, never to an unselected source field.
        if (Boolean.TRUE.equals(((Map<?,?>) display.get("extension")).get("chartDisabled"))) return display;
        String chart = spec.path("chart").asText("");
        if (!"bar".equals(chart) && !"line".equals(chart)) return display;
        var columns = spec.path("columns");
        int label = columnIndex(columns, spec.get("labelPath"));
        int value = columnIndex(columns, spec.get("valuePath"));
        if (label < 0 || value < 0 || label == value) return display;
        var rows = data.at(spec.path("itemsPath").asText(""));
        if (!rows.isArray() || rows.size() < 2) return display;
        var labels = new java.util.HashSet<String>();
        for (var row : rows) {
            if (!row.at(spec.get("valuePath").textValue()).isNumber()) return display;
            if (!labels.add(row.at(spec.get("labelPath").textValue()).asText().strip())) return display;
        }
        return withView(display, Map.of("type", chart, "labelIndex", label, "valueIndex", value));
    }

    private static Map<String,Object> withView(Map<String,Object> display, Map<String,Object> hint) {
        var result = new LinkedHashMap<>(display);
        var extension = new LinkedHashMap<String,Object>();
        ((Map<?,?>) display.get("extension")).forEach((k,v) -> extension.put((String) k,v));
        extension.put("resultView", hint);
        if ("component".equals(hint.get("type"))) extension.put("resultCatalog", "urn:reachai:result-view:1");
        result.put("extension", extension);
        return result;
    }

    private static int columnIndex(JsonNode columns, JsonNode path) {
        if (path == null || !path.isTextual()) return -1;
        int found = -1;
        for (int i = 0; i < columns.size(); i++) {
            if (path.equals(columns.get(i).get("path"))) {
                if (found >= 0) return -1;
                found = i;
            }
        }
        return found;
    }

    public Map<String, Object> ask(String engine, String traceId, String question, Target target,
                                   JsonNode spec, int calls, Map<String,Object> inputSchema, CollectionRead collection) {
        if (query != null || target == null || question == null || question.isBlank() || question.length() > 8000)
            throw new IllegalArgumentException("A read target and the original question are required");
        var input = AgentSurface.ask(AgentInputSessionService.newId(), spec, read.get(), inputSchema, typedInput);
        if (input.binding().get("valueKey") instanceof String key && key.contains(".")
                && !"CAPABILITY".equals(target.kind())) throw invalid();
        ReadArguments.bind(input.binding(), spec, inputSchema, target.kind());
        var continuation = new LinkedHashMap<String,Object>(Map.of(
                "engine", engine, "question", question, "kind", target.kind, "name", target.name,
                "revision", target.revision, "binding", input.binding(), "workflowCalls", calls, "components", components));
        if (typedInput) continuation.put("typedInput", true);
        if (modelInstanceId != null) continuation.put("modelInstanceId", modelInstanceId);
        if (collection != null) {
            if (!"CAPABILITY".equals(target.kind()) || !input.binding().containsKey("inputSchema")
                    || !inputSchema.equals(collection.schema()) || collection.calls() < 0) throw invalid();
            continuation.put("readCollection", collection.options());
            continuation.put("capabilityCalls", collection.calls());
        }
        if (plannerBinding != null) {
            continuation.put("plannerBinding", plannerBinding);
            continuation.put("plannerUsage", plannerUsage);
        }
        sessions.create(owner, traceId, input.request(), continuation);
        return input.request();
    }

    /** Only the chosen value or declared scalar fields are passed to the pinned query. */
    @SuppressWarnings("unchecked")
    public static Query restore(Map<String, Object> saved, Map<String, Object> values) {
        if (!(saved.get("binding") instanceof Map<?, ?> binding)) throw invalid();
        var parameters = ReadArguments.resolve(binding, values, String.valueOf(saved.get("kind")));
        if (parameters.isEmpty() || !(saved.get("workflowCalls") instanceof Number n) || n.intValue() < 0) throw invalid();
        CollectionRead collection = null;
        if (saved.containsKey("readCollection")) {
            if (!"CAPABILITY".equals(saved.get("kind")) || !(saved.get("readCollection") instanceof Map<?,?> options)
                    || !(binding.get("inputSchema") instanceof Map<?,?> schema)
                    || !(saved.get("capabilityCalls") instanceof Number calls) || calls.intValue() < 0) throw invalid();
            collection = new CollectionRead((Map<String,Object>)options, (Map<String,Object>)schema, calls.intValue());
        }
        return new Query(new Target((String) saved.get("kind"), (String) saved.get("name"),
                (String) saved.get("revision")), Map.copyOf(parameters), n.intValue(), collection);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid agent input binding");
    }
}
