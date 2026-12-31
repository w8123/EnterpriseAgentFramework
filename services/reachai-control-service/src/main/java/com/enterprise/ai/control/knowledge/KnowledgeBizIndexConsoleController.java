package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformAuthorizationService;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;

import static com.enterprise.ai.control.knowledge.KnowledgeConsoleRequest.actorId;
import static com.enterprise.ai.control.knowledge.KnowledgeConsoleRequest.encode;
import static com.enterprise.ai.control.knowledge.KnowledgeConsoleRequest.sha256;

/**
 * Platform-session and resource/project-scoped RBAC protected public BFF for Knowledge business indexes.
 * Structured record ingestion runs exclusively through project-credential signed {@link KnowledgeProjectIngressController}.
 */
@RestController
@RequestMapping("/api/knowledge/biz-index")
public class KnowledgeBizIndexConsoleController {

    static final String READ_PERMISSION = "knowledge:read";
    static final String WRITE_PERMISSION = "knowledge:write";

    private final KnowledgeBizIndexGateway gateway;
    private final PlatformAuthorizationService authorizationService;
    private final PlatformAuthAuditService auditService;
    private final ObjectMapper objectMapper;
    private final String consoleTenantId;
    private final CapabilityProjectOnboardingClient projects;
    private final KnowledgeModelAccess models;

    public KnowledgeBizIndexConsoleController(
            KnowledgeBizIndexGateway gateway,
            PlatformAuthorizationService authorizationService,
            PlatformAuthAuditService auditService,
            ObjectMapper objectMapper,
            @Value("${reachai.knowledge.console-ingress.tenant-id:default}") String consoleTenantId,
            CapabilityProjectOnboardingClient projects, KnowledgeModelAccess models) {
        this.models = models;
        this.projects = projects;
        this.gateway = gateway;
        this.authorizationService = authorizationService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.consoleTenantId = normalizeTenant(consoleTenantId);
    }

    @GetMapping("/list")
    public ResponseEntity<byte[]> list(HttpServletRequest request) {
        PlatformAuthenticatedSession actor = requireEntryPermission(request, READ_PERMISSION);
        audit(actor, "KNOWLEDGE_BIZ_INDEX_LIST_REQUESTED", "collection", Map.of());
        KnowledgeBizIndexGateway.GatewayResponse response = gateway.exchange(
                "GET", KnowledgeBizIndexGateway.INTERNAL_ROOT + "/list",
                consoleTenantId, actorId(actor), null, null);
        if (actor.hasGlobalPermission(READ_PERMISSION) || response.status() < 200 || response.status() >= 300) {
            return KnowledgeBizIndexGateway.respond(response);
        }
        return filterListByProjectScope(actor, response);
    }

    @GetMapping("/{indexCode}")
    public ResponseEntity<byte[]> detail(HttpServletRequest request, @PathVariable String indexCode) {
        PlatformAuthenticatedSession actor = requireEntryPermission(request, READ_PERMISSION);
        String code = normalizeIndexCode(indexCode);
        audit(actor, "KNOWLEDGE_BIZ_INDEX_READ_REQUESTED", code, Map.of("indexCode", code));
        KnowledgeBizIndexGateway.GatewayResponse response = gateway.exchange(
                "GET", path(code), consoleTenantId, actorId(actor), null, null);
        if (!actor.hasGlobalPermission(READ_PERMISSION) && response.status() >= 200 && response.status() < 300) {
            requireIndexProjectPermission(actor, READ_PERMISSION, extractProjectCode(response));
        }
        return KnowledgeBizIndexGateway.respond(response);
    }

    @GetMapping("/{indexCode}/stats")
    public ResponseEntity<byte[]> stats(HttpServletRequest request, @PathVariable String indexCode) {
        PlatformAuthenticatedSession actor = requireEntryPermission(request, READ_PERMISSION);
        String code = normalizeIndexCode(indexCode);
        requireExistingIndexAccess(actor, code, READ_PERMISSION);
        audit(actor, "KNOWLEDGE_BIZ_INDEX_STATS_REQUESTED", code, Map.of("indexCode", code));
        return KnowledgeBizIndexGateway.respond(gateway.exchange("GET", path(code) + "/stats",
                consoleTenantId, actorId(actor), null, null));
    }

    @PostMapping
    public ResponseEntity<byte[]> create(HttpServletRequest request, @RequestBody JsonNode body) {
        PlatformAuthenticatedSession actor = requireEntryPermission(request, WRITE_PERMISSION);
        String code = normalizeIndexCode(body == null ? null : body.path("indexCode").asText(null));
        String projectCode = optionalProjectCode(body == null ? null : body.get("projectCode"));
        requireIndexProjectPermission(actor, WRITE_PERMISSION, projectCode);
        ObjectNode definition = definition(actor, body, projectCode);
        // Manual creation has one source of truth. Activation retains the source declared by the SDK.
        definition.put("sourceSystem", projectCode);
        byte[] payload = jsonBody(definition);
        audit(actor, "KNOWLEDGE_BIZ_INDEX_CREATE_REQUESTED", code, Map.of("indexCode", code));
        return KnowledgeBizIndexGateway.respond(gateway.exchange("POST", KnowledgeBizIndexGateway.INTERNAL_ROOT,
                consoleTenantId, actorId(actor), payload, MediaType.APPLICATION_JSON_VALUE));
    }

    @PutMapping("/{indexCode}")
    public ResponseEntity<byte[]> update(HttpServletRequest request,
                                         @PathVariable String indexCode,
                                         @RequestBody JsonNode body) {
        PlatformAuthenticatedSession actor = requireEntryPermission(request, WRITE_PERMISSION);
        String code = normalizeIndexCode(indexCode);
        String projectCode = optionalProjectCode(body == null ? null : body.get("projectCode"));
        requireExistingIndexAccess(actor, code, WRITE_PERMISSION);
        requireIndexProjectPermission(actor, WRITE_PERMISSION, projectCode);
        if (!code.equals(body == null ? null : body.path("indexCode").asText(null)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Index code cannot change");
        byte[] payload = jsonBody(definition(actor, body, projectCode));
        audit(actor, "KNOWLEDGE_BIZ_INDEX_UPDATE_REQUESTED", code, Map.of("indexCode", code));
        return KnowledgeBizIndexGateway.respond(gateway.exchange("PUT", path(code), consoleTenantId, actorId(actor),
                payload, MediaType.APPLICATION_JSON_VALUE));
    }

    @DeleteMapping("/{indexCode}")
    public ResponseEntity<byte[]> delete(HttpServletRequest request, @PathVariable String indexCode) {
        PlatformAuthenticatedSession actor = requireEntryPermission(request, WRITE_PERMISSION);
        String code = normalizeIndexCode(indexCode);
        requireExistingIndexAccess(actor, code, WRITE_PERMISSION);
        audit(actor, "KNOWLEDGE_BIZ_INDEX_DELETE_REQUESTED", code, Map.of("indexCode", code));
        return KnowledgeBizIndexGateway.respond(gateway.exchange("DELETE", path(code), consoleTenantId, actorId(actor), null, null));
    }

    @PostMapping("/{indexCode}/rebuild")
    public ResponseEntity<byte[]> rebuild(HttpServletRequest request, @PathVariable String indexCode) {
        PlatformAuthenticatedSession actor = requireEntryPermission(request, WRITE_PERMISSION);
        String code = normalizeIndexCode(indexCode);
        requireExistingIndexAccess(actor, code, WRITE_PERMISSION);
        audit(actor, "KNOWLEDGE_BIZ_INDEX_REBUILD_REQUESTED", code, Map.of("indexCode", code));
        return KnowledgeBizIndexGateway.respond(gateway.exchange("POST", path(code) + "/rebuild",
                consoleTenantId, actorId(actor), null, null));
    }

    @GetMapping("/{indexCode}/failures")
    public ResponseEntity<byte[]> failures(HttpServletRequest request, @PathVariable String indexCode) {
        PlatformAuthenticatedSession actor = requireEntryPermission(request, READ_PERMISSION);
        String code = normalizeIndexCode(indexCode);
        requireExistingIndexAccess(actor, code, READ_PERMISSION);
        audit(actor, "KNOWLEDGE_BIZ_INDEX_FAILURES_REQUESTED", code, Map.of("indexCode", code));
        return KnowledgeBizIndexGateway.respond(gateway.exchange("GET", path(code) + "/failures",
                consoleTenantId, actorId(actor), null, null));
    }

    @PostMapping("/{indexCode}/retry")
    public ResponseEntity<byte[]> retry(HttpServletRequest request, @PathVariable String indexCode,
                                         @RequestBody JsonNode body) {
        PlatformAuthenticatedSession actor = requireEntryPermission(request, WRITE_PERMISSION);
        String code = normalizeIndexCode(indexCode);
        requireExistingIndexAccess(actor, code, WRITE_PERMISSION);
        JsonNode ids = body.path("bizIds");
        if (!ids.isArray() || ids.isEmpty() || ids.size() > 100)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select 1 to 100 failed records");
        audit(actor, "KNOWLEDGE_BIZ_INDEX_RETRY_REQUESTED", code, Map.of("indexCode", code, "count", ids.size()));
        return KnowledgeBizIndexGateway.respond(gateway.exchange("POST", path(code) + "/retry", consoleTenantId, actorId(actor),
                jsonBody(body), MediaType.APPLICATION_JSON_VALUE));
    }

    @PostMapping("/{indexCode}/search")
    public ResponseEntity<byte[]> search(HttpServletRequest request,
                                         @PathVariable String indexCode,
                                         @RequestBody JsonNode body) {
        PlatformAuthenticatedSession actor = requireEntryPermission(request, READ_PERMISSION);
        String code = normalizeIndexCode(indexCode);
        byte[] payload = jsonBody(body);
        requireExistingIndexAccess(actor, code, READ_PERMISSION);
        audit(actor, "KNOWLEDGE_BIZ_INDEX_SEARCH_REQUESTED", code, Map.of("indexCode", code));
        return KnowledgeBizIndexGateway.respond(gateway.exchange("POST", path(code) + "/search",
                consoleTenantId, actorId(actor), payload, MediaType.APPLICATION_JSON_VALUE));
    }

    private PlatformAuthenticatedSession requireEntryPermission(HttpServletRequest request, String permission) {
        Object candidate = request == null ? null
                : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        if (!(candidate instanceof PlatformAuthenticatedSession session)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "live ReachAI platform login is required");
        }
        authorizationService.requirePermission(session, permission);
        return session;
    }

    private void requireExistingIndexAccess(PlatformAuthenticatedSession actor, String code, String permission) {
        if (actor.hasGlobalPermission(permission)) {
            return;
        }
        KnowledgeBizIndexGateway.GatewayResponse detailResponse = gateway.exchange(
                "GET", path(code), consoleTenantId, actorId(actor), null, null);
        if (detailResponse.status() < 200 || detailResponse.status() >= 300) {
            HttpStatus status = HttpStatus.resolve(detailResponse.status());
            throw new ResponseStatusException(status == null ? HttpStatus.BAD_GATEWAY : status,
                    "business index could not be resolved");
        }
        requireIndexProjectPermission(actor, permission, extractProjectCode(detailResponse));
    }

    private void requireIndexProjectPermission(PlatformAuthenticatedSession actor,
                                               String permission,
                                               String projectCode) {
        if (StringUtils.hasText(projectCode)) {
            authorizationService.requireResourcePermission(actor, permission, "PROJECT", null, projectCode.trim());
        } else {
            authorizationService.requireGlobalPermission(actor, permission);
        }
    }

    private String extractProjectCode(KnowledgeBizIndexGateway.GatewayResponse response) {
        try {
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode data = root.path("data");
            if (!data.isObject()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "business index not found");
            }
            String project = optionalProjectCode(data.get("projectCode"));
            if (!StringUtils.hasText(project) || !ownsProject(data, project, new HashMap<>())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Project identity is no longer current");
            }
            return project;
        } catch (ResponseStatusException expected) {
            throw expected;
        } catch (Exception invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "invalid business index payload", invalid);
        }
    }

    // A deleted project code may be registered again. A grant on the new project must not expose old data.
    private boolean ownsProject(JsonNode item, String code, Map<String, Long> resolved) {
        JsonNode id = item.path("projectId");
        if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0) return false;
        long current = resolved.computeIfAbsent(code, key -> {
            try {
                Map<String, Object> project = projects.getProjectByCode(key);
                if (project != null && key.equals(project.get("projectCode"))
                        && project.get("projectId") instanceof Number value) return value.longValue();
                return -1L;
            } catch (feign.FeignException.NotFound missing) {
                return -1L;
            }
        });
        return id.longValue() == current;
    }

    private ResponseEntity<byte[]> filterListByProjectScope(PlatformAuthenticatedSession actor,
                                                            KnowledgeBizIndexGateway.GatewayResponse response) {
        try {
            JsonNode root = objectMapper.readTree(response.body());
            if (!(root instanceof ObjectNode objectRoot) || !objectRoot.path("data").isArray()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid business data index list");
            }
            Map<String, Long> resolved = new HashMap<>();
            ArrayNode visible = objectMapper.createArrayNode();
            for (JsonNode item : objectRoot.path("data")) {
                String projectCode = optionalProjectCode(item.get("projectCode"));
                if (StringUtils.hasText(projectCode)
                        && actor.hasResourcePermission(READ_PERMISSION, "PROJECT", null, projectCode)
                        && ownsProject(item, projectCode, resolved)) {
                    visible.add(item);
                }
            }
            objectRoot.set("data", visible);
            return ResponseEntity.status(response.status())
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(objectMapper.writeValueAsBytes(objectRoot));
        } catch (Exception invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "invalid business index list payload", invalid);
        }
    }

    private static String optionalProjectCode(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (!node.isTextual()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "projectCode must be a string");
        }
        String trimmed = node.asText().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private void audit(PlatformAuthenticatedSession actor,
                       String eventType,
                       String target,
                       Map<String, ?> details) {
        auditService.record(actor, eventType, "KNOWLEDGE_BUSINESS_INDEX", sha256(target), details);
    }

    private ObjectNode definition(PlatformAuthenticatedSession actor, JsonNode body, String projectCode) {
        if (!(body instanceof ObjectNode input) || projectCode == null
                || !projectCode.matches("[a-z0-9][a-z0-9_-]{0,95}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A registered project is required");
        Map<String, Object> project = projects.getProjectByCode(projectCode);
        if (project == null || !projectCode.equals(project.get("projectCode"))
                || !(project.get("projectId") instanceof Number id) || id.longValue() < 1)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Project identity is unavailable");
        models.requireIndexModel(actor, projectCode, input.path("embeddingModelInstanceId").asText(null), "EMBEDDING");
        String reranker = input.path("rerankModelInstanceId").asText(null);
        if (StringUtils.hasText(reranker)) models.requireIndexModel(actor, projectCode, reranker, "RERANKER");
        ObjectNode payload = input.deepCopy();
        payload.remove("consoleTenantId");
        payload.put("projectId", id.longValue());
        payload.put("projectCode", projectCode);
        return payload;
    }

    private byte[] jsonBody(JsonNode body) {
        if (body == null || body.isNull()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "JSON request body is required");
        }
        try {
            return objectMapper.writeValueAsBytes(body);
        } catch (Exception invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "JSON request body is invalid", invalid);
        }
    }

    private static String path(String indexCode) {
        return KnowledgeBizIndexGateway.INTERNAL_ROOT + "/" + encode(indexCode);
    }

    private static String normalizeIndexCode(String value) {
        String normalized = requiredSegment(value, "indexCode", 63);
        if (!normalized.matches("[A-Za-z][A-Za-z0-9_]{1,62}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "indexCode must contain 2-63 letters, digits, or underscores and start with a letter");
        }
        return normalized;
    }

    private static String normalizeTenant(String value) {
        String normalized = requiredSegment(value, "console tenant", 96);
        if (!normalized.matches("[A-Za-z0-9._:-]+")) {
            throw new IllegalArgumentException("console tenant contains unsupported characters");
        }
        return normalized;
    }

    private static String requiredSegment(String value, String field, int maxLength) {
        if (!StringUtils.hasText(value)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " is required");
        }
        String normalized = value.trim();
        if (normalized.length() > maxLength || normalized.chars().anyMatch(Character::isISOControl)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " is invalid");
        }
        return normalized;
    }
}
