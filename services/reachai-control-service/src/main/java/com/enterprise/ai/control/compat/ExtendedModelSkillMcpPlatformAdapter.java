package com.enterprise.ai.control.compat;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.agentskill.AgentSkillController;
import com.enterprise.ai.control.agentskill.AgentSkillException;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.knowledge.KnowledgeConsoleCatalogController;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedModelSkillPort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/** Use the same Knowledge and Skill controllers as the console under the delegated session. */
@Component
@RequiredArgsConstructor
final class ExtendedModelSkillMcpPlatformAdapter implements McpPlatformExtendedModelSkillPort {

    private final KnowledgeConsoleCatalogController knowledgeCatalog;
    private final AgentSkillController skills;
    private final PlatformDelegatedRequestScope scope;

    @Override
    public ResponseEntity<?> listExternalKnowledgeProviders(PlatformAuthenticatedSession actor) {
        return scope.run(actor, request -> unwrapApiResult(knowledgeCatalog.externalProviders(request)));
    }

    @Override
    public ResponseEntity<?> listSkills(PlatformAuthenticatedSession actor, String search) {
        return invokeSkill(() -> scope.run(actor, request -> ResponseEntity.ok(skills.list(request, search, null))));
    }

    @Override
    public ResponseEntity<?> getSkillDetail(PlatformAuthenticatedSession actor, long skillId) {
        return invokeSkill(() -> scope.run(actor, request -> ResponseEntity.ok(skills.detail(request, skillId))));
    }

    @Override
    public ResponseEntity<?> previewSkillFile(PlatformAuthenticatedSession actor, long skillId, long versionId, String path) {
        return invokeSkill(() -> scope.run(actor,
                request -> ResponseEntity.ok(skills.previewFile(request, skillId, versionId, path))));
    }

    @Override
    public ResponseEntity<?> listSkillAgentBindings(PlatformAuthenticatedSession actor, long skillId) {
        return invokeSkill(() -> scope.run(actor,
                request -> ResponseEntity.ok(skills.agentBindings(request, skillId))));
    }

    @Override
    public ResponseEntity<?> updateSkillMetadata(PlatformAuthenticatedSession actor,
                                                 long skillId,
                                                 String displayName,
                                                 String description) {
        return invokeSkill(() -> scope.run(actor, request -> ResponseEntity.ok(
                skills.updateMetadata(request, skillId,
                        new AgentSkillController.UpdateMetadataRequest(displayName, description)))));
    }

    @Override
    public ResponseEntity<?> authorSkill(PlatformAuthenticatedSession actor,
                                         String publisher,
                                         String name,
                                         String displayName,
                                         String description,
                                         String visibility,
                                         String projectCode,
                                         String version,
                                         String skillMd,
                                         boolean publishImmediately) {
        return invokeSkill(() -> scope.run(actor, request -> ResponseEntity.ok(
                skills.authorSkill(request, new AgentSkillController.AuthorSkillRequest(
                        publisher,
                        name,
                        displayName,
                        description,
                        visibility,
                        projectCode,
                        version,
                        skillMd,
                        publishImmediately)))));
    }

    @Override
    public ResponseEntity<?> editSkillVersionFile(PlatformAuthenticatedSession actor,
                                                  long skillId,
                                                  long versionId,
                                                  String path,
                                                  String content,
                                                  String version,
                                                  String releaseNote,
                                                  boolean publishImmediately) {
        return invokeSkill(() -> scope.run(actor, request -> ResponseEntity.ok(
                skills.editVersionFile(request, skillId, versionId, new AgentSkillController.EditVersionFileRequest(
                        path,
                        content,
                        version,
                        releaseNote,
                        publishImmediately)))));
    }

    private ResponseEntity<?> unwrapApiResult(ResponseEntity<?> response) {
        if (response == null) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }
        if (!response.getStatusCode().is2xxSuccessful()) {
            return ResponseEntity.status(response.getStatusCode()).build();
        }
        if (response.getBody() instanceof ApiResult<?> api) {
            if (api.getCode() == 200) {
                return ResponseEntity.ok(api.getData());
            }
            return api.getCode() >= 400 && api.getCode() < 500
                    ? ResponseEntity.status(api.getCode()).build()
                    : ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
    }

    private static ResponseEntity<?> invokeSkill(Supplier<ResponseEntity<?>> action) {
        try {
            return action.get();
        } catch (AgentSkillException failure) {
            return ResponseEntity.status(failure.status()).build();
        }
    }
}
