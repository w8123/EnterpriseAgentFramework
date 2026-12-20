package com.enterprise.ai.control.compat;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.agentskill.AgentSkillController;
import com.enterprise.ai.control.agentskill.AgentSkillException;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.knowledge.KnowledgeConsoleCatalogController;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedModelSkillPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformModelCatalogPort;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Package-private adapter reusing the exact console BFF controllers (under {@link PlatformDelegatedRequestScope})
 * and signed Model proxy transport without crossing persistence boundaries or creating reciprocal module edges.
 */
@Component
@RequiredArgsConstructor
final class ExtendedModelSkillMcpPlatformAdapter implements McpPlatformExtendedModelSkillPort {

    private final KnowledgeConsoleCatalogController knowledgeCatalog;
    private final AgentSkillController skills;
    private final McpPlatformModelCatalogPort modelCatalog;
    private final KnowledgeModelConsoleProxyController modelProxy;
    private final PlatformDelegatedRequestScope scope;
    private final ObjectMapper json;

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

    @Override
    public ResponseEntity<?> getModelInstance(PlatformAuthenticatedSession actor, String modelId) {
        return modelCatalog.get(actor, modelId);
    }

    @Override
    public ResponseEntity<?> getModelTemplate(String templateId) {
        return unwrapModel(modelProxy.modelSend(HttpMethod.GET, "/model/templates/" + templateId, null));
    }

    @Override
    public ResponseEntity<?> getModelPrice(String modelId) {
        return unwrapModel(modelProxy.modelSend(HttpMethod.GET, "/model/instances/" + modelId + "/price", null));
    }

    @Override
    public ResponseEntity<?> updateModelPrice(String modelId, Map<String, Object> body) {
        return sendModelJson(HttpMethod.PUT, "/model/instances/" + modelId + "/price", body);
    }

    @Override
    public ResponseEntity<?> testConnectionModel(String modelId, Map<String, Object> body) {
        return sendModelJson(HttpMethod.POST, "/model/instances/" + modelId + "/test-connection-model", body);
    }

    @Override
    public ResponseEntity<?> createConnectionModel(String modelId, Map<String, Object> body) {
        return sendModelJson(HttpMethod.POST, "/model/instances/" + modelId + "/connection-models", body);
    }

    @Override
    public ResponseEntity<?> createModelFromTemplate(String templateId, Map<String, Object> body) {
        return sendModelJson(HttpMethod.POST, "/model/instances/from-template/" + templateId, body);
    }

    private ResponseEntity<?> sendModelJson(HttpMethod method, String path, Map<String, Object> body) {
        try {
            byte[] payload = body == null ? null : json.writeValueAsBytes(body);
            return unwrapModel(modelProxy.modelSend(method, path, payload));
        } catch (Exception lost) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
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
        return response;
    }

    private ResponseEntity<?> unwrapModel(ResponseEntity<byte[]> response) {
        if (response == null || response.getStatusCode().is5xxServerError()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        if (response.getStatusCode().is4xxClientError()) {
            return ResponseEntity.status(response.getStatusCode()).build();
        }
        try {
            JsonNode envelope = json.readTree(response.getBody());
            if (envelope == null || !envelope.path("code").isInt()) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            }
            int code = envelope.path("code").intValue();
            if (code == 200) {
                return ResponseEntity.ok(envelope.path("data"));
            }
            return code >= 400 && code < 500
                    ? ResponseEntity.status(code).build()
                    : ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        } catch (Exception invalid) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

    private static ResponseEntity<?> invokeSkill(Supplier<ResponseEntity<?>> action) {
        try {
            return action.get();
        } catch (AgentSkillException failure) {
            return ResponseEntity.status(failure.status()).build();
        }
    }
}
