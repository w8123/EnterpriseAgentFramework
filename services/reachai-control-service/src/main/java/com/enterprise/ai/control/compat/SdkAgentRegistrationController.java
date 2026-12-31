package com.enterprise.ai.control.compat;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.ProjectRequestAuthHeaders;
import com.enterprise.ai.control.agentskill.AgentSkillBindingSnapshotAssembler;
import com.enterprise.ai.control.agentskill.AgentSkillCatalogService;
import com.enterprise.ai.control.agentskill.AgentSkillException;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.resources.ProjectResourceGrants;
import com.enterprise.ai.control.resources.GrantedProjectModelCatalog;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@RestController
@RequiredArgsConstructor
@Slf4j
public class SdkAgentRegistrationController {
    private static final String REGISTRY_ERROR_HEADER = "X-ReachAI-Registry-Error";
    private final CapabilityProjectRequestVerificationGateway verifier;
    private final RuntimeProxyClient runtime;
    private final InternalServiceAuthSigner signer;
    private final AgentSkillCatalogService skills;
    private final AgentSkillBindingSnapshotAssembler snapshots;
    private final ObjectMapper json;
    private final ProjectResourceGrants grants;
    private final GrantedProjectModelCatalog modelCatalog;
    private final SdkAgentRegistrationAttempts attempts;

    @PostMapping(value = "/api/registry/projects/{projectCode}/agents/sync", consumes = "application/json")
    public ResponseEntity<Object> sync(HttpServletRequest request, @PathVariable String projectCode, @RequestBody byte[] body) {
        var project = RegistryOperationsCompatibilityController.verifyProjectRequest(verifier, request, projectCode,
                request.getHeader(ProjectRequestAuthHeaders.APP_KEY), request.getHeader(ProjectRequestAuthHeaders.TIMESTAMP),
                request.getHeader(ProjectRequestAuthHeaders.NONCE), request.getHeader(ProjectRequestAuthHeaders.BODY_SHA256),
                request.getHeader(ProjectRequestAuthHeaders.SIGNATURE), body);
        try {
            Input batch = json.readValue(body, Input.class);
            if (batch == null || batch.agents() == null || batch.agents().isEmpty() || batch.agents().size() > 128) {
                throw invalid("Expected 1–128 Agent definitions");
            }
            if (Boolean.FALSE.equals(batch.apply())) throw invalid("Agent registration does not support preview");
            Set<String> codes = new HashSet<>();
            for (Definition definition : batch.agents()) {
                if (definition == null || definition.code() == null || !definition.code().matches("[a-z0-9][a-z0-9_-]{0,95}")
                        || definition.revision() == null || definition.revision() < 1 || !codes.add(definition.code())) {
                    throw invalid("A unique Agent code and positive revision are required");
                }
            }
            List<Object> receipts = new ArrayList<>();
            ResponseEntity<Object> firstError = null;
            for (Definition definition : batch.agents()) {
                var attempt = attempts.begin(project.projectId(), project.projectCode(), definition.code(),
                        definition.revision(), definition.model());
                if (attempt.revision() > definition.revision()) {
                    receipts.add(Map.of("code", definition.code(), "revision", attempt.revision(), "status", "SUPERSEDED"));
                    continue;
                }
                long ownerRevision = definition.revision();
                String diagnostic = "SDK_AGENT_SERVICE_UNAVAILABLE";
                ResponseEntity<Object> response = null;
                try {
                    response = syncOne(project, definition);
                    diagnostic = response.getHeaders().getFirst(REGISTRY_ERROR_HEADER);
                    if (response.getStatusCode().is2xxSuccessful()) {
                        if (!(response.getBody() instanceof Map<?, ?> result) || !(result.get("items") instanceof List<?> items)
                                || items.size() != 1 || !(items.get(0) instanceof Map<?, ?> item)
                                || !definition.code().equals(item.get("code")) || !(item.get("revision") instanceof Number rev)
                                || rev.longValue() < definition.revision()
                                || !Set.of("CREATED", "UPDATED", "UNCHANGED", "STALE").contains(Objects.toString(item.get("status"), ""))) {
                            response = error(HttpStatus.BAD_GATEWAY, "SDK_AGENT_SERVICE_UNAVAILABLE", "Invalid Runtime registration receipt.");
                            diagnostic = "SDK_AGENT_SERVICE_UNAVAILABLE";
                        } else {
                            ownerRevision = rev.longValue();
                            diagnostic = "REGISTERED";
                            receipts.add(item);
                        }
                    } else if (diagnostic == null || diagnostic.isBlank()) {
                        diagnostic = "SDK_AGENT_SERVICE_UNAVAILABLE";
                    }
                } finally {
                    attempts.finish(project.projectId(), definition.code(), attempt, ownerRevision, diagnostic);
                }
                if (response != null && !response.getStatusCode().is2xxSuccessful() && firstError == null) firstError = response;
            }
            return firstError != null ? firstError : ResponseEntity.ok(Map.of("items", receipts));
        } catch (java.io.IOException invalid) {
            throw invalid("Invalid SDK Agent definitions");
        }
    }

    private ResponseEntity<Object> syncOne(CapabilityProjectRequestVerificationGateway.VerifiedProject project, Definition definition) {
        try {
            List<Map<String, Object>> selections = new ArrayList<>();
            if (definition.skills() != null) {
                if (definition.skills().size() > 64) return rejected();
                for (var ref : definition.skills().entrySet()) {
                    var refIds = skills.projectVersionByName(project.projectCode(), ref.getKey(), ref.getValue());
                    selections.add(Map.of("skillId", refIds.skillId(), "skillVersionId", refIds.skillVersionId(),
                            "required", true));
                }
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", definition.code());
            item.put("revision", definition.revision());
            item.put("name", definition.name());
            item.put("description", definition.description());
            item.put("instructions", definition.instructions());
            String granted;
            try {
                granted = grants.requireDefinitionModel(project, definition.model());
            } catch (ResponseStatusException denied) {
                if (denied.getStatusCode() != HttpStatus.FORBIDDEN) throw denied;
                return error(HttpStatus.FORBIDDEN, "SDK_AGENT_MODEL_GRANT_REQUIRED",
                        "Grant the registered project permission to use this model alias in SDK definitions.");
            }
            try {
                item.put("model", modelCatalog.resolveGrantedProjectModel(project.projectCode(), granted));
            } catch (IllegalArgumentException unavailable) {
                return unavailableModel();
            } catch (FeignException catalogError) {
                if (catalogError.status() == 404 || catalogError.status() == 410) return unavailableModel();
                return error(HttpStatus.SERVICE_UNAVAILABLE, "SDK_AGENT_MODEL_CATALOG_UNAVAILABLE",
                        "Check the availability and service authentication of the model catalog.");
            }
            item.put("modelAlias", definition.model());
            if (definition.managedExecutor() != null) {
                try {
                    grants.requireReadOnlyExecutor(project, definition.managedExecutor());
                } catch (ResponseStatusException denied) {
                    if (denied.getStatusCode() != HttpStatus.FORBIDDEN) throw denied;
                    return error(HttpStatus.FORBIDDEN, "SDK_AGENT_EXECUTOR_GRANT_REQUIRED",
                            "Check the read-only executor grant for this project.");
                }
                item.put("managedExecutor", definition.managedExecutor());
            }
            item.put("workflows", definition.workflows());
            item.put("skills", snapshots.assembleForAiCodingProject(Map.of("skills", selections), project.projectCode()).get("skills"));
            if (definition.handoffAgents() != null && !definition.handoffAgents().isEmpty()) {
                item.put("handoffAgents", definition.handoffAgents());
            }
            if (definition.middleware() != null && !definition.middleware().isEmpty()) {
                item.put("middleware", definition.middleware());
            }
            // Only forward the requested dependencies. The authenticated project remains the owner.
            if (definition.businessDiscovery() != null && !definition.businessDiscovery().isEmpty()) {
                item.put("businessDiscovery", definition.businessDiscovery());
            }
            if (definition.marketTools() != null && !definition.marketTools().isEmpty()) {
                item.put("marketTools", definition.marketTools());
            }
            byte[] verified = json.writeValueAsBytes(Map.of("projectId", project.projectId(), "agents", List.of(item)));
            String path = "/internal/runtime/registry/projects/" + project.projectCode() + "/agents/sync";
            var response = runtime.syncAgentDefinitions(project.projectCode(), signer.sign("POST", path,
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL, project.projectCode(),
                    project.internalActorId(), verified), verified);
            return response != null && response.getStatusCode().is2xxSuccessful() ? response
                    : runtimeError(response == null ? 502 : response.getStatusCode().value());
        } catch (AgentSkillException failure) {
            return error(failure.status(), "SDK_AGENT_SKILL_REJECTED", "Check the pinned Skill and its project visibility.");
        } catch (ResponseStatusException failure) {
            return error(HttpStatus.valueOf(failure.getStatusCode().value()), "SDK_AGENT_RESOURCE_REJECTED",
                    "Check the declared resource and project grant.");
        } catch (FeignException failure) {
            return runtimeError(failure.status());
        } catch (java.io.IOException invalid) {
            return rejected();
        } catch (IllegalArgumentException invalid) {
            return rejected();
        } catch (RuntimeException unavailable) {
            log.warn("SDK Agent registration could not finish project={} code={} error={}",
                    project.projectCode(), definition.code(), unavailable.getClass().getSimpleName());
            return runtimeError(503);
        }
    }

    private static ResponseEntity<Object> runtimeError(int status) {
        if (status == 409) return error(HttpStatus.CONFLICT, "SDK_AGENT_REVISION_CONFLICT", "Check the Agent code and revision.");
        if (status == 400 || status == 422) return rejected();
        return error(HttpStatus.SERVICE_UNAVAILABLE, "SDK_AGENT_SERVICE_UNAVAILABLE", "Agent registration service is unavailable.");
    }

    private static ResponseEntity<Object> rejected() {
        return error(HttpStatus.BAD_REQUEST, "SDK_AGENT_DECLARATION_REJECTED", "Check the Agent declaration.");
    }

    private static ResponseEntity<Object> unavailableModel() {
        return error(HttpStatus.CONFLICT, "SDK_AGENT_MODEL_UNAVAILABLE",
                "Bind the model alias to an active LLM owned by the project or shared globally.");
    }

    private static ResponseEntity<Object> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .header(REGISTRY_ERROR_HEADER, code).body(Map.of("code", code, "message", message));
    }

    private static ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    public record Input(String syncId, String source, Boolean apply, List<Definition> agents) {}
    public record Definition(String code, Long revision, String name, String description, String instructions,
                             String model, String managedExecutor, List<String> workflows, Map<String, String> skills,
                             List<String> handoffAgents, Map<String, Object> middleware,
                             Map<String, Object> businessDiscovery, List<Map<String, Object>> marketTools) {
    }
}
