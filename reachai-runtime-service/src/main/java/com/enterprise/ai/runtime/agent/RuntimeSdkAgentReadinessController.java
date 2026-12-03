package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.common.resources.SdkAgentDependencies;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftEditCommand;
import com.enterprise.ai.runtime.workflow.RuntimeCapabilityContractPins;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowStudioService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogReader;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@RestController
@RequiredArgsConstructor
public class RuntimeSdkAgentReadinessController {
    private final RuntimeAgentMapper agents;
    private final RuntimeAgentConfigService configs;
    private final RuntimeWorkflowToolCatalogReader catalog;
    private final RuntimeWorkflowStudioService studio;
    private final RuntimeCapabilityContractPins contracts;
    private final ObjectMapper json;

    @PostMapping("/internal/runtime/agent-config-drafts/sdk-dependencies")
    public SdkAgentDependencies dependencies(HttpServletRequest request, @RequestBody AgentDraftEditCommand command) throws IOException {
        if (command == null || command.projectCode() == null || command.projectId() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expected SDK Agent project");
        RuntimeAgentDraftEditController.requireAttestedActor(request, command.projectCode());
        var view = configs.readEditableDraft(command);
        var agent = agents.selectById(view.agentId());
        var base = view.base();
        if (agent == null || !"SDK".equals(agent.getDefinitionAuthority()) || base == null
                || !Objects.equals(view.projectId(), agent.getProjectId()) || !Objects.equals(view.projectCode(), agent.getProjectCode()))
            throw new IllegalArgumentException("Expected a registered SDK Agent");
        var source = json.readTree(base.configJson());
        var codes = source.path("sdkWorkflowCodes");
        long revision = source.path("sdkSourceRevision").asLong();
        if (!codes.isArray() || revision <= 0 || !Objects.equals(revision, agent.getSourceRevision())
                || !Objects.equals(agent.getSourceDigest(), source.path("sdkSourceDigest").textValue()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "SDK Agent revision changed");
        var workflows = new ArrayList<SdkAgentDependencies.Workflow>();
        for (var entry : codes) {
            String code = entry.textValue();
            var found = catalog.findSdkWorkflow(view.projectId(), view.projectCode(), code);
            if (found.isEmpty()) {
                workflows.add(new SdkAgentDependencies.Workflow(code, null, null, null, "NOT_REGISTERED", null, false, List.of(), List.of()));
                continue;
            }
            var definition = found.get();
            var state = studio.getWorkingCopy(definition.getId());
            if (!Objects.equals(definition.getUpdatedAt(), state.updatedAt()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "SDK Workflow revision changed");
            var active = state.activeVersion();
            var declared = json.readTree(definition.getExtraJson()).path("sdkGraph").path("sourceRevision");
            String status = "ARCHIVED".equals(state.status()) ? "ARCHIVED" : active == null ? "DRAFT"
                    : state.hasUnpublishedChanges() ? "CHANGED" : "PUBLISHED";
            var bindings = view.active() == null ? List.<RuntimeAgentConfigViews.WorkflowToolView>of()
                    : view.active().tools().stream().filter(tool -> Boolean.TRUE.equals(tool.enabled())
                            && definition.getId().equals(tool.workflowId())).toList();
            boolean pinned = active != null && bindings.stream().anyMatch(tool -> Objects.equals(active.id(), tool.workflowVersionId()));
            var pinnedVersions = bindings.stream().map(RuntimeAgentConfigViews.WorkflowToolView::workflowVersion)
                    .filter(Objects::nonNull).distinct().toList();
            workflows.add(new SdkAgentDependencies.Workflow(code, definition.getId(), definition.getName(),
                    declared.isIntegralNumber() ? declared.longValue() : null, status, active == null ? null : active.version(),
                    pinned, pinnedVersions, contracts.methodReadiness(definition)));
        }
        return new SdkAgentDependencies(view.agentId(), view.projectId(), view.projectCode(), revision, base.status(),
                Boolean.TRUE.equals(agent.getEnabled()), source.path("sdkModelAlias").textValue(), base.modelInstanceId(), workflows);
    }
}
