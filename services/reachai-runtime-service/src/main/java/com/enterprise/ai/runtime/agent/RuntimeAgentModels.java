package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.model.AgentModelSelection;
import com.enterprise.ai.runtime.client.ResourceUseClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelCatalogClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Resolves the published selection against current model availability, scope and application grants. */
@Component
@RequiredArgsConstructor
public class RuntimeAgentModels {
    private final RuntimeModelCatalogClient catalog;
    private final ResourceUseClient grants;

    public record Option(String id, String name) {}
    public record ChatOptions(boolean personalMemoryEnabled, String modelSelectionMode,
                              String defaultModelInstanceId, List<Option> models) {}

    void validate(RuntimeAgentEntity owner, RuntimeAgentConfigVersionEntity draft, boolean hasBindings,
                  AgentModelSelection policy) {
        if (draft.getModelInstanceId() == null || draft.getModelInstanceId().isBlank()) return;
        var scope = new Scope(RuntimeAgentExecutionView.fromEntity(owner), RuntimeAgentConfigSnapshot.fromEntity(draft),
                policy, hasBindings);
        var required = policy.mode() == AgentModelSelection.Mode.LIMITED
                ? Set.copyOf(policy.modelInstanceIds()) : Set.of(draft.getModelInstanceId());
        if (!options(scope, required).keySet().containsAll(required))
            throw new IllegalArgumentException("所选模型未启用、未授权或不支持当前智能体的对话能力");
    }

    public ChatOptions chatOptions(RuntimeAgentExecutionContext context, boolean hosted) {
        var memory = RuntimeAgentMemoryPolicy.of(context.config());
        boolean enabled = !hosted && (memory.personalMemoryRead()
                || RuntimeAgentMemoryPolicy.WRITE_EXPLICIT.equals(memory.personalMemoryWrite()));
        String primary = context.config().getModelInstanceId();
        var selection = AgentModelSelection.read(context.config().getConfigJson(), primary);
        var mode = selection.map(AgentModelSelection::mode).orElse(AgentModelSelection.Mode.FIXED);
        if (mode == AgentModelSelection.Mode.FIXED)
            return new ChatOptions(enabled, mode.name(), primary, List.of());
        Map<String, Option> options = options(scope(context, selection.orElseThrow()), Set.of());
        return new ChatOptions(enabled, mode.name(), options.containsKey(primary) ? primary : null,
                List.copyOf(options.values()));
    }

    /** Replace only the request snapshot. Never edit the Agent version, tool nodes or other conversations. */
    public RuntimeAgentExecutionContext select(RuntimeAgentExecutionContext context, Object requested) {
        return select(context, requested, AgentModelSelection.read(
                context.config().getConfigJson(), context.config().getModelInstanceId()));
    }

    public RuntimeAgentExecutionContext select(RuntimeAgentExecutionContext context, Object requested,
                                               Optional<AgentModelSelection> selection) {
        String primary = context.config().getModelInstanceId();
        String chosen = requested == null ? primary : requested instanceof String id ? id : null;
        if (selection.isEmpty()) {
            if (!AgentModelSelection.validId(chosen) || !chosen.equals(primary)) throw unavailable();
            return context;
        }
        var policy = selection.get();
        if (!policy.allows(primary, chosen) || !options(scope(context, policy), Set.of(chosen)).containsKey(chosen))
            throw unavailable();
        if (chosen.equals(primary)) return context;
        return new RuntimeAgentExecutionContext(context.agent(), context.config().toBuilder().modelInstanceId(chosen).build(),
                context.tools(), context.skills(), context.remoteAgents(), context.resolvedTargets(), context.timings());
    }

    private static Scope scope(RuntimeAgentExecutionContext context, AgentModelSelection policy) {
        return new Scope(context.agent(), context.config(), policy, !context.tools().isEmpty()
                || !context.skills().isEmpty() || !context.remoteAgents().isEmpty());
    }

    private record Scope(RuntimeAgentExecutionView agent, RuntimeAgentConfigSnapshot config,
                         AgentModelSelection policy, boolean hasBindings) {
        Scope {
            if ("SDK".equals(agent.definitionAuthority()) && policy.mode() != AgentModelSelection.Mode.FIXED)
                throw unavailable();
        }

        boolean accepts(Map<String, Object> row) {
            if (!"LLM".equals(row.get("modelType")) || !"ACTIVE".equals(row.get("status"))
                    || "DECISION".equals(row.get("capabilityMode"))) return false;
            Object project = row.get("projectCode");
            if (project != null && !"".equals(project) && !project.equals(agent.projectCode())) return false;
            boolean tools = hasBindings || RuntimeAgentToolCatalogMode.projectCapabilities(config.getToolCatalogMode());
            return usable(row, "chat") && (!tools || usable(row, "tools")) && (!policy.vision() || usable(row, "vision"));
        }

        private boolean usable(Map<String, Object> row, String feature) {
            if (row.get("capabilitySources") instanceof Map<?, ?> sources
                    && ("DISABLED".equals(sources.get(feature)) || "UNSUPPORTED".equals(sources.get(feature)))) return false;
            // A fixed, manually approved instance may have incomplete declarations. Automatic lists must not.
            return policy.mode() == AgentModelSelection.Mode.FIXED
                    || row.get("capabilities") instanceof java.util.Collection<?> features && features.contains(feature);
        }
    }

    private Map<String, Option> options(Scope scope, Set<String> requested) {
        var agent = scope.agent();
        boolean independent = RuntimeAgentDependencyGuard.independent(agent.id(), agent.projectId(), agent.projectCode());
        if (!independent && (agent.projectCode() == null || agent.projectCode().isBlank())) throw unavailable();
        var result = new LinkedHashMap<String, Option>();
        try {
            var rows = catalog.listInternal("LLM", "ACTIVE");
            if (rows == null || !rows.getStatusCode().is2xxSuccessful() || rows.getBody() == null) throw unavailable();
            for (var row : rows.getBody()) {
                if (row == null || !(row.get("id") instanceof String id) || !requested.isEmpty() && !requested.contains(id)
                        || !scope.policy().allows(scope.config().getModelInstanceId(), id) || !scope.accepts(row)) continue;
                if (independent) {
                    var access = grants.check(new ResourceUseClient.Request("AGENT", agent.id(), "MODEL", id));
                    if (access == null || !access.allowed()) continue;
                }
                var name = row.get("name");
                result.put(id, new Option(id, name instanceof String label && !label.isBlank() ? label : id));
            }
        } catch (RuntimeException blocked) {
            throw unavailable();
        }
        return result;
    }

    private static IllegalArgumentException unavailable() {
        return new IllegalArgumentException("当前模型不可用，请刷新后重新选择");
    }
}
