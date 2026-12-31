package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.mcp.application.port.McpPlatformAgentAuthoringPort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import java.util.Map;

/** Preserves the verified actor and reuses the human console's project checks. */
@Component
@RequiredArgsConstructor
final class RuntimeMcpPlatformAgentAuthoringAdapter implements McpPlatformAgentAuthoringPort {
    private final AgentAuthoringService authoring;
    private final RuntimeMcpActorScope actorScope;

    @Override
    public ResponseEntity<?> create(PlatformAuthenticatedSession actor, Map<String, Object> body) {
        return actorScope.run(actor, () -> authoring.createAgent(body));
    }

    @Override
    public ResponseEntity<?> readDraft(PlatformAuthenticatedSession actor, String agentId) {
        return actorScope.run(actor, () -> authoring.platformAgentDraftContext(agentId));
    }

    @Override
    public ResponseEntity<?> saveDraft(PlatformAuthenticatedSession actor, String agentId, String baseRevision,
                                       Map<String, Object> changes) {
        return actorScope.run(actor, request -> authoring.platformAgentDraftSave(request, agentId, baseRevision, changes));
    }

    @Override
    public ResponseEntity<?> copyVersionToDraft(PlatformAuthenticatedSession actor, String agentId,
                                                Long configVersionId, String baseRevision) {
        return actorScope.run(actor, () -> authoring.platformAgentDraftCopy(agentId, configVersionId, baseRevision));
    }

    @Override
    public ResponseEntity<?> publicationContext(PlatformAuthenticatedSession actor, String agentId, Long versionId, String revision) {
        return actorScope.run(actor, () -> authoring.platformAgentPublicationContext(agentId, versionId, revision));
    }

    @Override
    public ResponseEntity<?> publishApproved(PlatformAuthenticatedSession actor, String agentId, Long versionId, String revision,
                                              Long projectId, String projectCode, Map<String, Long> workflowVersions) {
        return publishReviewed(actor, agentId, versionId, revision, projectId, projectCode, workflowVersions, null);
    }

    @Override
    public ResponseEntity<?> publishReviewed(PlatformAuthenticatedSession actor, String agentId, Long versionId, String revision,
                                              Long projectId, String projectCode, Map<String, Long> workflowVersions,
                                              String businessDigest) {
        return actorScope.run(actor, request -> authoring.platformAgentPublishApproved(request, agentId, versionId, revision,
                projectId, projectCode, workflowVersions, businessDigest));
    }
}
