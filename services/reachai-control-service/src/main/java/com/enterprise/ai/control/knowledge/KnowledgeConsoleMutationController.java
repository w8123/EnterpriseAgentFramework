package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.McpPlatformKnowledgeBasePort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformKnowledgeCatalogPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformKnowledgeChunkPort;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.control.knowledge.KnowledgeConsoleRequest.actorId;
import static com.enterprise.ai.control.knowledge.KnowledgeConsoleRequest.encode;
import static com.enterprise.ai.control.knowledge.KnowledgeConsoleRequest.sha256;

/**
 * Signed, resource-scoped Control BFF and Platform MCP port for Knowledge base lifecycle,
 * external connections, file deletion, chunk editing, and retrieval testing.
 */
@RestController
@RequestMapping("/api/knowledge")
public class KnowledgeConsoleMutationController
        implements McpPlatformKnowledgeBasePort, McpPlatformKnowledgeChunkPort {
    private final com.enterprise.ai.control.identity.ResourceAccessService resources;
    private final KnowledgeModelAccess modelAccess;


    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() { };
    private static final Set<String> RETRIEVAL_FIELDS = Set.of(
            "query", "knowledgeBaseCodes", "topK", "scoreThreshold",
            "searchMode", "rerankEnabled", "vectorWeight", "keywordWeight", "recordHit",
            "metadataFilters", "metadataFilterLogic");

    private final KnowledgeBizIndexGateway gateway;
    private final McpPlatformKnowledgeCatalogPort catalog;
    private final PlatformAuthAuditService auditService;
    private final ObjectMapper objectMapper;
    private final String consoleTenantId;
    private final KnowledgeReferenceGuard references;

    @Autowired
    public KnowledgeConsoleMutationController(
            com.enterprise.ai.control.identity.ResourceAccessService resources,
            KnowledgeModelAccess modelAccess,
            KnowledgeBizIndexGateway gateway,
            McpPlatformKnowledgeCatalogPort catalog,
            PlatformAuthAuditService auditService,
            ObjectMapper objectMapper,
            KnowledgeReferenceGuard references,
            @Value("${reachai.knowledge.console-ingress.tenant-id:default}") String consoleTenantId) {
        this.resources = resources;
        this.modelAccess = modelAccess;
        this.gateway = gateway;
        this.references = references;
        this.catalog = catalog;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.consoleTenantId = StringUtils.hasText(consoleTenantId) ? consoleTenantId.trim() : "default";
    }

    @PostMapping("/bases")
    public ResponseEntity<byte[]> createBase(HttpServletRequest request, @RequestBody byte[] body) {
        PlatformAuthenticatedSession session = requireSession(request);
        HttpStatus denied = checkCreatePermission(session, body);
        if (denied != null) return ResponseEntity.status(denied).build();
        Map<String, Object> parsed = readObject(body);
        String code = parsed == null ? "unknown" : textOr(parsed.get("code"), "unknown");
        audit(session, "KNOWLEDGE_BASE_CREATE_REQUESTED", code, Map.of("code", code));
        var result = gateway.exchange("POST", KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/bases",
                consoleTenantId, actorId(session), body, MediaType.APPLICATION_JSON_VALUE);
        registerCreated(session, parsed, result);
        return KnowledgeBizIndexGateway.respond(result);
    }

    @DeleteMapping("/bases/{kbCode}")
    public ResponseEntity<byte[]> deleteBase(HttpServletRequest request, @PathVariable String kbCode) {
        PlatformAuthenticatedSession session = requireSession(request);
        String code = identifier(kbCode, "kbCode");
        var scoped = catalog.baseForWrite(session, code);
        HttpStatus denied = scopeDenied(scoped);
        if (denied != null) return ResponseEntity.status(denied).build();
        String resourceId = requireDeletable(session, scoped);
        references.beforeDelete(code);
        audit(session, "KNOWLEDGE_BASE_DELETE_REQUESTED", code, Map.of("kbCode", code));
        var result = gateway.exchange("DELETE",
                KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/bases/" + encode(code),
                consoleTenantId, actorId(session), null, null);
        retireDeleted(resourceId, result);
        return KnowledgeBizIndexGateway.respond(result);
    }

    @PostMapping("/external/test")
    public ResponseEntity<byte[]> testExternal(HttpServletRequest request, @RequestBody byte[] body) {
        PlatformAuthenticatedSession session = requireSession(request);
        HttpStatus denied = checkExternalTestPermission(session, body);
        if (denied != null) return ResponseEntity.status(denied).build();
        return KnowledgeBizIndexGateway.respond(gateway.exchange("POST",
                KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/external/test",
                consoleTenantId, actorId(session), body, MediaType.APPLICATION_JSON_VALUE));
    }

    @PutMapping("/bases/{kbCode}/external")
    public ResponseEntity<byte[]> updateExternal(HttpServletRequest request,
                                                 @PathVariable String kbCode,
                                                 @RequestBody byte[] body) {
        PlatformAuthenticatedSession session = requireSession(request);
        String code = identifier(kbCode, "kbCode");
        HttpStatus denied = scopeDenied(catalog.baseForWrite(session, code));
        if (denied != null) return ResponseEntity.status(denied).build();
        audit(session, "KNOWLEDGE_BASE_EXTERNAL_UPDATE_REQUESTED", code, Map.of("kbCode", code));
        return KnowledgeBizIndexGateway.respond(gateway.exchange("PUT",
                KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/bases/" + encode(code) + "/external",
                consoleTenantId, actorId(session), body, MediaType.APPLICATION_JSON_VALUE));
    }

    @DeleteMapping("/files/{fileId}")
    public ResponseEntity<byte[]> deleteFile(HttpServletRequest request, @PathVariable String fileId) {
        PlatformAuthenticatedSession session = requireSession(request);
        String id = fileIdentifier(fileId);
        HttpStatus denied = scopeDenied(catalog.fileChunksForWrite(session, id));
        if (denied != null) return ResponseEntity.status(denied).build();
        audit(session, "KNOWLEDGE_FILE_DELETE_REQUESTED", id, Map.of("fileId", id));
        return KnowledgeBizIndexGateway.respond(gateway.exchange("DELETE",
                KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/files/" + encode(id),
                consoleTenantId, actorId(session), null, null));
    }

    @PutMapping("/chunks/{chunkId}")
    public ResponseEntity<byte[]> updateChunk(HttpServletRequest request,
                                              @PathVariable long chunkId,
                                              @RequestParam(value = "fileId", required = false) String fileId,
                                              @RequestBody byte[] body) {
        PlatformAuthenticatedSession session = requireSession(request);
        HttpStatus denied = checkChunkWritePermission(session, fileId, chunkId);
        if (denied != null) return ResponseEntity.status(denied).build();
        audit(session, "KNOWLEDGE_CHUNK_UPDATE_REQUESTED", String.valueOf(chunkId),
                Map.of("chunkId", chunkId, "fileId", fileId.trim()));
        return KnowledgeBizIndexGateway.respond(gateway.exchange("PUT",
                KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/chunks/" + chunkId,
                consoleTenantId, actorId(session), body, MediaType.APPLICATION_JSON_VALUE));
    }

    @PostMapping("/chunks/{chunkId}/reembed")
    public ResponseEntity<byte[]> reembedChunk(HttpServletRequest request,
                                               @PathVariable long chunkId,
                                               @RequestParam(value = "fileId", required = false) String fileId) {
        PlatformAuthenticatedSession session = requireSession(request);
        HttpStatus denied = checkChunkWritePermission(session, fileId, chunkId);
        if (denied != null) return ResponseEntity.status(denied).build();
        audit(session, "KNOWLEDGE_CHUNK_REEMBED_REQUESTED", String.valueOf(chunkId),
                Map.of("chunkId", chunkId, "fileId", fileId.trim()));
        return KnowledgeBizIndexGateway.respond(gateway.exchange("POST",
                KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/chunks/" + chunkId + "/reembed",
                consoleTenantId, actorId(session), null, null));
    }

    @PostMapping("/retrieval/test")
    public ResponseEntity<byte[]> retrievalTest(HttpServletRequest request, @RequestBody byte[] body) {
        PlatformAuthenticatedSession session = requireSession(request);
        HttpStatus denied = checkRetrievalPermission(session, body);
        if (denied != null) return ResponseEntity.status(denied).build();
        return KnowledgeBizIndexGateway.respond(gateway.exchange("POST",
                KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/retrieval/test",
                consoleTenantId, actorId(session), body, MediaType.APPLICATION_JSON_VALUE));
    }

    // ==================== MCP Platform Ports ====================

    @Override
    public ResponseEntity<?> call(PlatformAuthenticatedSession actor,
                                  McpPlatformKnowledgeBasePort.Operation operation,
                                  String target,
                                  Map<String, Object> body) {
        if (actor == null || actor.user() == null || actor.user().getId() == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        byte[] payload;
        try {
            payload = body == null ? null : objectMapper.writeValueAsBytes(body);
        } catch (Exception invalid) {
            return ResponseEntity.badRequest().build();
        }
        String method = (operation == McpPlatformKnowledgeBasePort.Operation.DELETE_BASE
                || operation == McpPlatformKnowledgeBasePort.Operation.DELETE_FILE) ? "DELETE" : "POST";
        String internalPath;
        String resourceId = null;
        HttpStatus denied;
        try {
            switch (operation) {
                case CREATE_BASE -> {
                    denied = checkCreatePermission(actor, payload);
                    internalPath = KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/bases";
                }
                case DELETE_BASE -> {
                    String code = identifier(target, "kbCode");
                    var scoped = catalog.baseForWrite(actor, code);
                    denied = scopeDenied(scoped);
                    if (denied == null) {
                        resourceId = requireDeletable(actor, scoped);
                        references.beforeDelete(code);
                    }
                    internalPath = KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/bases/" + encode(code);
                }
                case DELETE_FILE -> {
                    String id = fileIdentifier(target);
                    denied = scopeDenied(catalog.fileChunksForWrite(actor, id));
                    internalPath = KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/files/" + encode(id);
                }
                case RETRIEVAL_TEST -> {
                    denied = checkRetrievalPermission(actor, payload);
                    internalPath = KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/retrieval/test";
                }
                default -> {
                    return ResponseEntity.badRequest().build();
                }
            }
        } catch (IllegalArgumentException | ResponseStatusException bad) {
            if (bad instanceof ResponseStatusException rse) {
                return ResponseEntity.status(rse.getStatusCode()).build();
            }
            return ResponseEntity.badRequest().build();
        }
        if (denied != null) {
            return ResponseEntity.status(denied == HttpStatus.SERVICE_UNAVAILABLE ? HttpStatus.BAD_GATEWAY : denied).build();
        }
        try {
            KnowledgeBizIndexGateway.GatewayResponse response = gateway.exchange(
                    method,
                    internalPath,
                    consoleTenantId,
                    actorId(actor),
                    payload,
                    payload == null ? null : MediaType.APPLICATION_JSON_VALUE);
            if (operation == McpPlatformKnowledgeBasePort.Operation.CREATE_BASE) {
                registerCreated(actor, readObject(payload), response);
            }
            retireDeleted(resourceId, response);
            return unwrapMcpResponse(response);
        } catch (Exception lost) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

    @Override
    public ResponseEntity<?> change(McpPlatformKnowledgeChunkPort.Operation operation,
                                    long chunkId,
                                    Map<String, Object> body) {
        String basePath = KnowledgeBizIndexGateway.CONSOLE_INTERNAL_ROOT + "/chunks/" + chunkId;
        try {
            KnowledgeBizIndexGateway.GatewayResponse response = switch (operation) {
                case UPDATE, TOGGLE -> gateway.exchange("PUT", basePath, consoleTenantId, "mcp-approved-chunk",
                        objectMapper.writeValueAsBytes(body), MediaType.APPLICATION_JSON_VALUE);
                case REEMBED -> gateway.exchange("POST", basePath + "/reembed", consoleTenantId, "mcp-approved-chunk",
                        null, null);
            };
            return unwrapMcpResponse(response);
        } catch (Exception lost) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

    // ==================== Permission & Envelope Helpers ====================

    private String requireDeletable(PlatformAuthenticatedSession actor, ResponseEntity<?> scoped) {
        if (!(scoped.getBody() instanceof Map<?, ?> scope) || !"RESOURCE".equals(scope.get("scope"))) return null;
        String id = String.valueOf(scope.get("id"));
        if (!resources.allows(actor, "KNOWLEDGE", id, "DELETE")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "缺少知识库删除权限");
        }
        return id;
    }

    private void retireDeleted(String id, KnowledgeBizIndexGateway.GatewayResponse response) {
        if (id == null || response == null || response.status() / 100 != 2) return;
        var envelope = readObject(response.body());
        if (envelope != null && envelope.get("code") instanceof Number code && code.intValue() == 200) {
            resources.unregister("KNOWLEDGE", id);
        }
    }

    private void registerCreated(PlatformAuthenticatedSession actor, Map<String, Object> request,
                                 KnowledgeBizIndexGateway.GatewayResponse response) {
        if (request == null || !"RESOURCE".equals(request.get("scope")) || response == null || response.status() / 100 != 2) return;
        var result = readObject(response.body());
        if (result != null && result.get("code") instanceof Number code && code.intValue() != 200) return;
        if (result == null || !Integer.valueOf(200).equals(result.get("code"))
                || !(result.get("data") instanceof Number id) || id.longValue() <= 0
                || !Long.toString(id.longValue()).equals(id.toString())) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "知识库未返回稳定 ID");
        }
        resources.register(actor, "KNOWLEDGE", id.toString());
    }

    private HttpStatus checkCreatePermission(PlatformAuthenticatedSession session, byte[] body) {
        Map<String, Object> request = readObject(body);
        if (request == null) return HttpStatus.BAD_REQUEST;
        try {
            String scope = textOr(request.get("scope"), "WORKSPACE");
            String workspace = textOr(request.get("workspaceId"), "default");
            String project = textOr(request.get("projectCode"), null);
            if ("RESOURCE".equals(scope)) {
                if (project != null || !"default".equals(workspace) || !scope.equals(request.get("scope"))) return HttpStatus.BAD_REQUEST;
                if (!resources.canCreate(session, "KNOWLEDGE")) return HttpStatus.FORBIDDEN;
                String source = textOr(request.get("sourceType"), "LOCAL");
                String embedding = textOr(request.get("embeddingModelInstanceId"), null);
                String reranker = textOr(request.get("rerankModelInstanceId"), null);
                if ("EXTERNAL".equals(source)) {
                    // The owner classifies EXTERNAL exactly, without whitespace normalization.
                    return source.equals(request.get("sourceType")) && embedding == null && reranker == null
                            ? null : HttpStatus.BAD_REQUEST;
                }
                if (!"LOCAL".equals(source)) return HttpStatus.BAD_REQUEST;
                modelAccess.require(session, embedding, "EMBEDDING");
                if (reranker != null) modelAccess.require(session, reranker, "RERANKER");
                return null;
            }
            if (!List.of("SHARED", "WORKSPACE", "PROJECT").contains(scope)
                    || ("PROJECT".equals(scope) && project == null)) {
                return HttpStatus.BAD_REQUEST;
            }
            return session.hasResourcePermission(PlatformPermissions.KNOWLEDGE_WRITE, scope, workspace,
                    "PROJECT".equals(scope) ? project : null) ? null : HttpStatus.FORBIDDEN;
        } catch (IllegalArgumentException invalid) {
            return HttpStatus.BAD_REQUEST;
        }
    }

    private HttpStatus checkExternalTestPermission(PlatformAuthenticatedSession session, byte[] body) {
        Map<String, Object> request = readObject(body);
        if (request == null) return HttpStatus.BAD_REQUEST;
        try {
            String kbCode = textOr(request.get("kbCode"), null);
            if (kbCode != null) {
                return scopeDenied(catalog.baseForWrite(session, identifier(kbCode, "kbCode")));
            }
            if ("RESOURCE".equals(request.get("scope"))) {
                if (textOr(request.get("projectCode"), null) != null
                        || !"default".equals(textOr(request.get("workspaceId"), "default"))) return HttpStatus.BAD_REQUEST;
                return resources.canCreate(session, "KNOWLEDGE") ? null : HttpStatus.FORBIDDEN;
            }
            return checkCreatePermission(session, body);
        } catch (ResponseStatusException refused) {
            return refused.getStatusCode().is4xxClientError() ? HttpStatus.FORBIDDEN : HttpStatus.SERVICE_UNAVAILABLE;
        } catch (IllegalArgumentException invalid) {
            return HttpStatus.BAD_REQUEST;
        }
    }

    private HttpStatus checkChunkWritePermission(PlatformAuthenticatedSession session, String fileId, long chunkId) {
        if (!StringUtils.hasText(fileId) || chunkId < 1) {
            return HttpStatus.BAD_REQUEST;
        }
        ResponseEntity<?> scoped;
        try {
            scoped = catalog.fileChunksForWrite(session, fileIdentifier(fileId.trim()));
        } catch (ResponseStatusException refused) {
            return refused.getStatusCode().is4xxClientError() ? HttpStatus.FORBIDDEN : HttpStatus.SERVICE_UNAVAILABLE;
        }
        if (scoped == null || !scoped.getStatusCode().is2xxSuccessful() || !(scoped.getBody() instanceof Map<?, ?> body)) {
            return scoped != null && scoped.getStatusCode().is4xxClientError()
                    ? HttpStatus.FORBIDDEN : HttpStatus.SERVICE_UNAVAILABLE;
        }
        if (body.get("chunks") instanceof JsonNode chunks) {
            for (JsonNode chunk : chunks) {
                if (chunk.path("id").asLong() == chunkId) return null;
            }
        }
        return HttpStatus.FORBIDDEN;
    }

    private HttpStatus checkRetrievalPermission(PlatformAuthenticatedSession session, byte[] body) {
        Map<String, Object> request = readObject(body);
        if (request == null || !RETRIEVAL_FIELDS.containsAll(request.keySet())
                || !(request.get("knowledgeBaseCodes") instanceof List<?> codes)
                || codes.isEmpty() || codes.size() > 20) {
            return HttpStatus.BAD_REQUEST;
        }
        for (Object rawCode : codes) {
            if (!(rawCode instanceof String kbCode) || kbCode.isBlank()) {
                return HttpStatus.BAD_REQUEST;
            }
            try {
                HttpStatus denied = scopeDenied(catalog.read(
                        session,
                        McpPlatformKnowledgeCatalogPort.Operation.STATS,
                        Map.of("kbCode", identifier(kbCode.trim(), "kbCode"))));
                if (denied != null) return denied;
            } catch (ResponseStatusException refused) {
                return refused.getStatusCode().is4xxClientError() ? HttpStatus.FORBIDDEN : HttpStatus.SERVICE_UNAVAILABLE;
            }
        }
        return null;
    }

    private static HttpStatus scopeDenied(ResponseEntity<?> scoped) {
        if (scoped != null && scoped.getStatusCode().is2xxSuccessful()) return null;
        return scoped != null && scoped.getStatusCode().is4xxClientError()
                ? HttpStatus.FORBIDDEN : HttpStatus.SERVICE_UNAVAILABLE;
    }

    private ResponseEntity<?> unwrapMcpResponse(KnowledgeBizIndexGateway.GatewayResponse response) {
        if (response == null || response.status() >= 500) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        if (response.status() >= 400) {
            return ResponseEntity.status(response.status()).build();
        }
        try {
            JsonNode envelope = objectMapper.readTree(response.body());
            if (envelope == null || !envelope.path("code").isInt()) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            }
            int code = envelope.path("code").intValue();
            if (code == 200) {
                return ResponseEntity.ok(envelope.path("data").isMissingNode()
                        ? objectMapper.nullNode() : envelope.path("data"));
            }
            return code >= 400 && code < 500
                    ? ResponseEntity.status(code).build()
                    : ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        } catch (Exception invalid) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

    private static PlatformAuthenticatedSession requireSession(HttpServletRequest request) {
        Object candidate = request == null ? null
                : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        if (!(candidate instanceof PlatformAuthenticatedSession session)
                || session.user() == null || session.user().getId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "live ReachAI platform login is required");
        }
        return session;
    }

    private void audit(PlatformAuthenticatedSession actor,
                       String eventType,
                       String target,
                       Map<String, ?> details) {
        auditService.record(actor, eventType, "KNOWLEDGE_CONSOLE", sha256(target), details);
    }

    private Map<String, Object> readObject(byte[] body) {
        if (body == null || body.length == 0) return null;
        try {
            return objectMapper.readValue(body, MAP_TYPE);
        } catch (Exception invalid) {
            return null;
        }
    }

    private static String identifier(String value, String field) {
        if (value == null || !value.trim().matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid " + field);
        }
        return value.trim();
    }

    private static String fileIdentifier(String value) {
        if (value == null || !value.trim().matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid fileId");
        }
        return value.trim();
    }

    private static String textOr(Object value, String fallback) {
        if (value == null) return fallback;
        if (!(value instanceof String text)) throw new IllegalArgumentException("text expected");
        return text.isBlank() ? fallback : text.trim();
    }
}
