package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.enterprise.ai.runtime.execution.WorkflowSopPolicy.Step;
import com.enterprise.ai.runtime.supervisor.SopExperienceStore.Hint;
import com.enterprise.ai.runtime.trace.SopEvidence;
import lombok.extern.slf4j.Slf4j;
import java.util.*;

import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.resolveTrustedIdentity;

/** Advice is scoped to one pinned workflow invocation. Never grants an action or provides its arguments. */
@Slf4j
final class SopExperienceContext {
    private final SupervisorRunState state;
    private final RuntimeResolvedWorkflowTarget target;
    private final SopExperienceStore store;
    private final Set<Hint> delivered = new LinkedHashSet<>();
    private List<Hint> active;

    SopExperienceContext(SupervisorRunState state, RuntimeResolvedWorkflowTarget target) {
        this.state = state;
        this.target = target;
        this.store = state.adapter.sopExperience;
    }

    private List<Hint> load() {
        var request = state.request;
        if (store == null || target == null || request.agent().projectCode() == null
                || request.evalContext().isEvaluation() || resolveTrustedIdentity(request).isPersonal()) return List.of();
        try {
            return store.active(request.agent().projectCode(), request.agent().id(), target.tool().getWorkflowId(),
                    target.version().getId(), target.tool().getToolName());
        } catch (org.springframework.dao.DataAccessException unavailable) {
            log.warn("SOP experience unavailable for trace {}", state.trace.traceId());
            return List.of();
        }
    }

    List<Hint> offer(Step step, List<String> allowed) {
        if (active == null) active = load();
        return active.stream().filter(h -> allowed.contains(h.action()))
                .filter(h -> switch (h.action()) {
                    case "ADVANCE" -> step.advanceable().contains(h.nodeId());
                    case "RETRY" -> step.retryable().contains(h.nodeId());
                    default -> step.current().id().equals(h.nodeId());
                }).limit(4).toList();
    }

    void delivered(List<Hint> offered) { delivered.addAll(offered); }

    void record(Map<String,Object> audit) {
        if (delivered.isEmpty()) return;
        var facts = (List<?>) SopEvidence.summary(audit).get("decisions");
        audit.put("experienceIds", delivered.stream().map(Hint::id).limit(24).toList());
        for (Hint hint : delivered) {
            boolean matched = facts.stream().anyMatch(f -> f instanceof Map<?,?> fact
                    && hint.nodeId().equals(fact.get("nodeId")) && hint.action().equals(fact.get("action")));
            try {
                store.count(hint, matched);
            } catch (org.springframework.dao.DataAccessException unavailable) {
                log.warn("SOP experience counter unavailable for trace {}", state.trace.traceId());
            }
        }
        delivered.clear();
    }
}
