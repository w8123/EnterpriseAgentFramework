package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.internalauth.ProjectRequestAuthHeaders;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Body-bound project-credential ingress for automated structured business-index sync. */
@RestController
@RequestMapping("/api/knowledge-ingress/projects/{projectCode}/biz-index/{indexCode}")
public class KnowledgeProjectIngressController {

    private final CapabilityProjectRequestVerificationGateway credentialGateway;
    private final KnowledgeBizIndexGateway knowledgeGateway;
    private final PlatformAuthAuditService auditService;
    private final ObjectMapper objectMapper;
    private final int maxBodyBytes;
    private final String consoleTenantId;
    private static final Map<String, Set<String>> REQUEST_FIELDS = Map.of(
            "declare", Set.of("indexName", "sourceSystem", "fieldSchema", "textTemplate"),
            "upsert", Set.of("bizId", "revision", "sourceVersion", "bizType", "fields", "ownerUserId", "ownerOrgId"),
            "batch", Set.of("items"), "delete", Set.of("bizId", "revision"), "status", Set.of("bizIds"),
            "search", Set.of("query", "similarBizId", "topK", "mode", "conditions", "scoreThreshold"));

    public KnowledgeProjectIngressController(
            CapabilityProjectRequestVerificationGateway credentialGateway,
            KnowledgeBizIndexGateway knowledgeGateway,
            PlatformAuthAuditService auditService,
            ObjectMapper objectMapper,
            @Value("${reachai.knowledge.project-ingress.max-body-bytes:10485760}") int maxBodyBytes,
            @Value("${reachai.knowledge.console-ingress.tenant-id:default}") String consoleTenantId) {
        this.consoleTenantId = consoleTenantId.trim();
        this.credentialGateway = credentialGateway;
        this.knowledgeGateway = knowledgeGateway;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.maxBodyBytes = Math.max(1, maxBodyBytes);
    }

    @PostMapping(value = {"/declare", "/upsert", "/batch", "/delete", "/status", "/search"},
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<byte[]> dispatch(
            HttpServletRequest servletRequest,
            @PathVariable String projectCode,
            @PathVariable String indexCode,
            @RequestHeader(ProjectRequestAuthHeaders.APP_KEY) String appKey,
            @RequestHeader(ProjectRequestAuthHeaders.TIMESTAMP) String timestamp,
            @RequestHeader(ProjectRequestAuthHeaders.NONCE) String nonce,
            @RequestHeader(ProjectRequestAuthHeaders.BODY_SHA256) String bodySha256,
            @RequestHeader(ProjectRequestAuthHeaders.SIGNATURE) String signature,
            @RequestBody byte[] body) {
        projectCode = normalizeProjectCode(projectCode);
        indexCode = normalizeIndexCode(indexCode);
        final String method = "POST";
        byte[] payload = body == null ? new byte[0] : body;
        if (payload.length > maxBodyBytes) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "project ingress request exceeds the configured limit");
        }
        if (servletRequest == null || StringUtils.hasText(servletRequest.getQueryString())) {
            throw unauthorized();
        }
        String requestPath = servletRequest.getRequestURI();
        String operation = requestPath.substring(requestPath.lastIndexOf('/') + 1);
        if (!REQUEST_FIELDS.containsKey(operation) || !requestPath.equals("/api/knowledge-ingress/projects/"
                + projectCode + "/biz-index/" + indexCode + "/" + operation)) throw unauthorized();
        String actualDigest = InternalServiceHmac.bodySha256Hex(payload);
        if (!InternalServiceHmac.digestEqualsConstantTime(actualDigest, bodySha256)) {
            throw unauthorized();
        }
        CapabilityProjectRequestVerificationGateway.VerifiedProject verified = credentialGateway.verify(
                new CapabilityProjectRequestVerificationGateway.ProjectRequest(
                        projectCode,
                        required(appKey, "appKey", 128),
                        method,
                        requestPath,
                        required(timestamp, "timestamp", 20),
                        required(nonce, "nonce", 128),
                        actualDigest,
                        required(signature, "signature", 128)));

        if (verified.projectId() == null || verified.projectId() < 1
                || !projectCode.equals(verified.projectCode())) throw unauthorized();
        // Verify the exact public bytes first. Only the verified numeric identity crosses the internal boundary.
        ObjectNode input = validatedInput(operation, payload);
        input.put("projectId", verified.projectId());
        if ("declare".equals(operation)) input.put("consoleTenantId", consoleTenantId);
        String internalPath = KnowledgeBizIndexGateway.PROJECT_INTERNAL_ROOT
                + "/" + encode(projectCode)
                + "/biz-index/" + encode(indexCode)
                + "/" + operation;
        String targetId = sha256(projectCode + "\n" + indexCode
                + "\n" + input.path("bizId").asText(""));
        auditService.record(null,
                "KNOWLEDGE_PROJECT_INGRESS_" + operation.toUpperCase(Locale.ROOT) + "_REQUESTED",
                "KNOWLEDGE_BUSINESS_INDEX",
                targetId,
                Map.of("projectCode", projectCode,
                        "indexCode", indexCode,
                        "credentialId", verified.credentialId()));
        KnowledgeBizIndexGateway.GatewayResponse response = knowledgeGateway.exchangeProject(
                method,
                internalPath,
                projectCode,
                verified.internalActorId(),
                encodeBody(input), MediaType.APPLICATION_JSON_VALUE);
        if ("search".equals(operation)) {
            if (response.status() != 200) return ResponseEntity.status(response.status())
                    .header(HttpHeaders.CACHE_CONTROL, "no-store").build();
            return candidatesOnly(response);
        }
        return KnowledgeBizIndexGateway.respond(response);
    }

    private ObjectNode validatedInput(String operation, byte[] body) {
        try {
            var tree = objectMapper.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .readTree(body);
            if (tree instanceof ObjectNode input && validFields(input, operation)) {
                if (!"batch".equals(operation)) return input;
                if (input.path("items").isArray() && input.path("items").size() <= 500) {
                    for (var item : input.path("items")) {
                        if (!(item instanceof ObjectNode obj) || !validFields(obj, "upsert")) throw invalid();
                    }
                    return input;
                }
            }
        } catch (java.io.IOException ignored) {
            // Never include the caller's record in validation messages or audit events.
        }
        throw invalid();
    }

    private static boolean validFields(ObjectNode input, String operation) {
        var allowed = REQUEST_FIELDS.get(operation);
        var names = input.fieldNames();
        while (names.hasNext()) if (!allowed.contains(names.next())) return false;
        return true;
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid business index request");
    }

    private byte[] encodeBody(ObjectNode body) {
        try {
            return objectMapper.writeValueAsBytes(body);
        } catch (java.io.IOException invalidBody) {
            throw invalid();
        }
    }

    /** Never forward the console search DTO (including matchContent and metadata) to a project. */
    private ResponseEntity<byte[]> candidatesOnly(KnowledgeBizIndexGateway.GatewayResponse response) {
        try {
            var envelope = objectMapper.readTree(response.body());
            if (envelope.path("code").isIntegralNumber() && envelope.path("code").asInt() != 200) {
                var failed = objectMapper.createObjectNode().put("code", envelope.path("code").asInt())
                        .put("message", "Business data index search failed");
                return KnowledgeBizIndexGateway.respond(new KnowledgeBizIndexGateway.GatewayResponse(200, MediaType.APPLICATION_JSON_VALUE,
                        objectMapper.writeValueAsBytes(failed)));
            }
            var data = envelope.path("data");
            var rows = data.path("results");
            if (!envelope.path("code").isIntegralNumber() || !rows.isArray() || rows.size() > 50
                    || !data.path("costMs").isIntegralNumber()) throw new IllegalArgumentException();
            var result = objectMapper.createObjectNode().put("code", 200);
            var items = result.putObject("data").put("costMs", data.path("costMs").longValue()).putArray("results");
            for (var hit : rows) {
                if (!hit.path("bizId").isTextual() || !hit.path("score").isNumber()
                        || !hit.path("sourceVersion").isTextual() || !Double.isFinite(hit.path("score").asDouble()))
                    throw new IllegalArgumentException();
                items.addObject().put("bizId", hit.path("bizId").asText())
                        .put("sourceVersion", hit.path("sourceVersion").asText()).set("score", hit.get("score"));
            }
            return KnowledgeBizIndexGateway.respond(new KnowledgeBizIndexGateway.GatewayResponse(200, MediaType.APPLICATION_JSON_VALUE,
                    objectMapper.writeValueAsBytes(result)));
        } catch (Exception invalidResponse) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid candidate response");
        }
    }

    private static String normalizeProjectCode(String value) {
        String normalized = required(value, "projectCode", 96).toLowerCase(Locale.ROOT);
        if (!normalized.matches("[a-z0-9][a-z0-9_-]{0,95}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "projectCode is invalid");
        }
        return normalized;
    }

    private static String normalizeIndexCode(String value) {
        String normalized = required(value, "indexCode", 63);
        if (!normalized.matches("[A-Za-z][A-Za-z0-9_]{1,62}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "indexCode is invalid");
        }
        return normalized;
    }

    private static String required(String value, String field, int maxLength) {
        if (!StringUtils.hasText(value)) {
            throw unauthorized();
        }
        String normalized = value.trim();
        if (normalized.length() > maxLength || normalized.chars().anyMatch(Character::isISOControl)) {
            throw unauthorized();
        }
        return normalized;
    }

    private static String encode(String value) {
        return UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                "project request authentication failed");
    }
}
