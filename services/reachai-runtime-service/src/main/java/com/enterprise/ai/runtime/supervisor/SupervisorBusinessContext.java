package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorRequest;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Builds one immutable model-only supplement for a turn. Never put it in the user's message or tool input. */
@Component
final class SupervisorBusinessContext {
    private static final Logger log = LoggerFactory.getLogger(SupervisorBusinessContext.class);
    private final RuntimeCapabilityCatalogClient projects;
    private final ObjectMapper mapper;

    SupervisorBusinessContext(RuntimeCapabilityCatalogClient projects, ObjectMapper mapper) {
        this.projects = projects;
        this.mapper = mapper;
    }

    String forTurn(SupervisorRequest request) {
        if (request.agent() == null || request.evalContext().isEvaluation()) return "";
        WorkflowExecutionIdentity identity = SupervisorPromptSupport.resolveTrustedIdentity(request);
        Map<String, Object> facts = new LinkedHashMap<>();
        if (identity.projectTrusted()) addProject(facts, identity);
        if (identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION && identity.userTrusted()
                && !request.page().facts().isEmpty()) {
            facts.put("currentPage", request.page().facts());
        }
        if (facts.isEmpty()) return "";
        try {
            String json = mapper.writeValueAsString(facts)
                    .replace("<", "\\u003c").replace(">", "\\u003e").replace("&", "\\u0026");
            return "<business-context>\n" + json + "\n</business-context>";
        } catch (JsonProcessingException invalid) {
            return "";
        }
    }

    private void addProject(Map<String, Object> facts, WorkflowExecutionIdentity scope) {
        Long id = scope.projectId();
        String code = scope.projectCode();
        if (id == null && !StringUtils.hasText(code)) return;
        try {
            // Fresh on each turn. Never derive the project from a browser field, an LLM or a session cache.
            Map<String, Object> project = id != null ? projects.getProjectById(id) : projects.getProject(code);
            if (project == null || (id != null && !id.toString().equals(String.valueOf(project.get("projectId"))))
                    || (StringUtils.hasText(code) && !Objects.equals(code, project.get("projectCode")))) return;
            if (project.get("projectBackground") instanceof String background && StringUtils.hasText(background)
                    && background.length() <= 3000) {
                facts.put("projectBackground", background);
                if (project.get("name") instanceof String name && name.length() <= 128) facts.put("projectName", name);
            }
        } catch (RuntimeException unavailable) {
            log.debug("Optional Agent project background unavailable");
        }
    }
}
