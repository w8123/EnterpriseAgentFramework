package com.enterprise.ai.runtime.interaction.a2ui;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Engine adapters supply catalog facts and an authorized invoker. Only the saved query
 * determines which read may run. The invoker still has to enforce current project ACLs. */
public final class InteractiveRead {
    private InteractiveRead() {}

    public record Candidate(String kind, String name, String revision, boolean visible, boolean readOnly,
                            boolean confirmation, int callsRemaining) {}

    public static AgentUiTurn.Target pin(Candidate entry) {
        if (entry == null || entry.kind == null || !Set.of("WORKFLOW","CAPABILITY").contains(entry.kind)
                || entry.name == null || entry.name.isBlank() || entry.name.length() > 128
                || entry.revision == null || entry.revision.isBlank() || !entry.visible || !entry.readOnly
                || entry.confirmation || entry.callsRemaining < 1) return null;
        return new AgentUiTurn.Target(entry.kind, entry.name, entry.revision);
    }

    public interface Port<T> {
        Candidate resolve(AgentUiTurn.Target original);
        T workflow(AgentUiTurn.Target target, Map<String,Object> parameters);
        T capability(AgentUiTurn.Target target, Map<String,Object> parameters);
    }

    public static <T> T dispatch(AgentUiTurn.Query query, boolean enabled, Port<T> port) {
        if (!enabled || query == null || query.target() == null || query.parameters().isEmpty()) return null;
        var target = pin(port.resolve(query.target()));
        if (!Objects.equals(target,query.target())) return null;
        return "WORKFLOW".equals(target.kind()) ? port.workflow(target,query.parameters())
                : port.capability(target,query.parameters());
    }
}
