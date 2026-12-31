package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigDraftRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigVersionView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftEditCommand;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftVersionCommand;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.WorkflowToolRequest;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

/** Uses the same revision and project checks as the editor, including for fixture setup. */
record AgentDraftFixture(RuntimeAgentConfigService service, String id, Long projectId, String projectCode) {

    static AgentDraftFixture orders(RuntimeAgentConfigService service, String id) {
        return new AgentDraftFixture(service, id, 7L, "orders");
    }

    static AgentDraftFixture unit(RuntimeAgentConfigService service, RuntimeAgentEntity agent) {
        service.setDraftRevision(revisions());
        return new AgentDraftFixture(service, agent.getId(), agent.getProjectId(), agent.getProjectCode());
    }

    static RuntimeAgentDraftRevision revisions() {
        return new RuntimeAgentDraftRevision(new ObjectMapper(), "fixture-agent-config-revision-key-at-least-32-bytes");
    }

    private String revision() {
        return service.readEditableDraft(new AgentDraftEditCommand(id, projectId, projectCode, null, null, null)).revision();
    }

    AgentConfigVersionView edit(AgentConfigDraftRequest changes) {
        return service.saveEditableDraft(new AgentDraftEditCommand(id, projectId, projectCode, revision(), changes, null)).base();
    }

    AgentConfigVersionView initialize(String prompt, String model, String config) {
        return edit(new AgentConfigDraftRequest(prompt, model, 6, 4, 2, 300_000, 180_000, 30_000,
                true, "STANDARD", "ALLOW_LIST", config, List.of(), null, null, null));
    }

    AgentConfigVersionView editTools(List<WorkflowToolRequest> tools) {
        return edit(new AgentConfigDraftRequest(null, null, null, null, null, null, null, null,
                null, null, null, null, tools, null, null, null));
    }

    AgentConfigVersionView copy(Long versionId) {
        return service.copyEditableDraft(new AgentDraftVersionCommand(id, projectId, projectCode,
                revision(), versionId, null)).base();
    }

    AgentConfigVersionView projectPublish(Long versionId, String actor) {
        return service.publishEditableDraft(new AgentDraftVersionCommand(id, projectId, projectCode,
                revision(), versionId, null), actor).active();
    }

    AgentConfigVersionView approve(Long versionId, String actor) {
        var preview = service.previewDraftPublication(new AgentDraftVersionCommand(id, projectId, projectCode,
                revision(), versionId, null));
        return service.publishApprovedDraft(new AgentDraftApprovedPublishCommand(id, projectId, projectCode,
                preview.revision(), versionId, preview.workflowVersions(), null, List.of()), actor).active();
    }
}
