package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.internalauth.ProjectRequestAuthHeaders;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway;
import com.enterprise.ai.control.knowledge.KnowledgeBizIndexGateway;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Signed project access using server-owned resource bindings. No employee identity is inferred. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/project-resources/{projectCode}")
public class ProjectResourcesController {
    private final CapabilityProjectRequestVerificationGateway credentials;
    private final ProjectResourceGrants grants;
    private final ControlModelChatClient models;
    private final KnowledgeBizIndexGateway knowledge;
    private final PlatformAuthAuditService audit;
    private final ObjectMapper json;

    @PostMapping(value = "/model/generate", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> generate(HttpServletRequest request,
                                                       @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request);
        var identity = verify(request, projectCode, body);
        var input = parse(body, Set.of("alias", "prompt", "format"));
        String alias = alias(input);
        String instance = grants.requireModel(identity, alias);
        String prompt = text(input, "prompt", 16_000);
        String format = text(input, "format", 8);
        if (!Set.of("text", "json").contains(format)) throw invalid();
        record(identity, "MODEL", alias);
        var result = models.generateForProject(new ControlModelChatClient.ProjectGeneration(
                projectCode, instance, prompt, format));
        if (result != null && result.getCode() == 403) throw ProjectResourceGrants.denied();
        if (result == null || result.getCode() != 200 || result.getData() == null
                || result.getData().content() == null || result.getData().content().isBlank()) throw upstream();
        if (format.equals("text")) return success(json.getNodeFactory().textNode(result.getData().content()));
        try {
            JsonNode value = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(result.getData().content());
            if (value == null || !value.isObject()) throw upstream();
            return success(value);
        } catch (IOException invalidOutput) {
            throw upstream();
        }
    }

    @PostMapping(value = "/knowledge/search", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> search(HttpServletRequest request, @PathVariable String projectCode)
            throws IOException {
        byte[] body = readBody(request);
        var identity = verify(request, projectCode, body);
        var input = parse(body, Set.of("alias", "query", "topK"));
        String alias = alias(input);
        var project = grants.require(identity);
        Long baseId = project.getKnowledge().get(alias);
        if (baseId == null || baseId <= 0) throw ProjectResourceGrants.denied();
        String query = text(input, "query", 2_000);
        JsonNode topK = input.path("topK");
        if (!topK.isInt() || topK.intValue() < 1 || topK.intValue() > 20) throw invalid();
        record(identity, "KNOWLEDGE", alias);
        var ownerRequest = new LinkedHashMap<String, Object>();
        ownerRequest.put("baseId", baseId);
        ownerRequest.put("query", query);
        ownerRequest.put("topK", topK.intValue());
        if (project.getWorkspaceId() != null) ownerRequest.put("workspaceId", project.getWorkspaceId());
        var result = knowledge.searchProjectEvidence(identity, json.writeValueAsBytes(ownerRequest));
        if (result.status() == 403) throw ProjectResourceGrants.denied();
        if (result.status() != 200 || result.body() == null) throw upstream();
        // Global error advice may wrap an owner exception in a successful HTTP status.
        var data = json.readTree(result.body());
        if (data == null || !data.isArray()) throw upstream();
        return success(data);
    }

    private static ResponseEntity<ApiResult<JsonNode>> success(JsonNode data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(data));
    }

    private static byte[] readBody(HttpServletRequest request) throws IOException {
        int limit = 80_000;
        if (request.getContentLengthLong() > limit) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        byte[] body = request.getInputStream().readNBytes(limit + 1);
        if (body.length > limit) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        return body;
    }

    private CapabilityProjectRequestVerificationGateway.VerifiedProject verify(HttpServletRequest request,
                                                                               String project, byte[] body) {
        String digest = InternalServiceHmac.bodySha256Hex(body);
        if (request.getQueryString() != null || !project.matches("[a-z0-9][a-z0-9_-]{0,95}")
                || !InternalServiceHmac.digestEqualsConstantTime(digest,
                        request.getHeader(ProjectRequestAuthHeaders.BODY_SHA256))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "project signature is invalid");
        }
        return credentials.verify(new CapabilityProjectRequestVerificationGateway.ProjectRequest(
                project, request.getHeader(ProjectRequestAuthHeaders.APP_KEY), "POST", request.getRequestURI(),
                request.getHeader(ProjectRequestAuthHeaders.TIMESTAMP), request.getHeader(ProjectRequestAuthHeaders.NONCE),
                digest, request.getHeader(ProjectRequestAuthHeaders.SIGNATURE)));
    }

    private JsonNode parse(byte[] body, Set<String> allowed) {
        try {
            JsonNode node = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
            if (node == null || !node.isObject()) throw invalid();
            var names = node.fieldNames();
            while (names.hasNext()) if (!allowed.contains(names.next())) throw invalid();
            return node;
        } catch (IOException malformed) {
            throw invalid();
        }
    }

    private static String text(JsonNode input, String field, int limit) {
        var value = input.path(field);
        if (!value.isTextual() || value.textValue().isBlank() || value.textValue().length() > limit) throw invalid();
        return value.textValue();
    }

    private static String alias(JsonNode input) {
        String alias = text(input, "alias", 64);
        if (!alias.matches("[a-z][a-z0-9_-]{0,63}")) throw invalid();
        return alias;
    }

    private void record(CapabilityProjectRequestVerificationGateway.VerifiedProject identity, String kind, String alias) {
        audit.record(null, "PROJECT_RESOURCE_REQUESTED", kind, alias, Map.of("projectCode", identity.projectCode(),
                "projectId", identity.projectId(), "credentialId", identity.credentialId()));
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid resource request");
    }

    private static ResponseStatusException upstream() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "resource returned an invalid result");
    }
}
