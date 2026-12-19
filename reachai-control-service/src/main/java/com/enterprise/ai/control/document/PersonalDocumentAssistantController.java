package com.enterprise.ai.control.document;

import com.enterprise.ai.common.document.DocumentWire;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver;
import com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Authenticated personal drafts only. The browser selects neither the model nor the tool set. */
@RestController
public class PersonalDocumentAssistantController {
    private final PlatformRequestAuthorization authorization;
    private final PersonalMemoryIdentityResolver identities;
    private final DocumentGateway documents;
    private final RuntimeTrustedAgentExecutionGateway runtime;

    public PersonalDocumentAssistantController(PlatformRequestAuthorization authorization,
            PersonalMemoryIdentityResolver identities, DocumentGateway documents,
            RuntimeTrustedAgentExecutionGateway runtime) {
        this.authorization = authorization;
        this.identities = identities;
        this.documents = documents;
        this.runtime = runtime;
    }

    @PostMapping(path = "/api/me/documents/execute", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> execute(HttpServletRequest request) throws IOException {
        var user = authorization.requireAuthenticated(request).user();
        if (user == null || user.getId() == null) return failure(403, "请先登录文档工作台");
        byte[] bytes = request.getInputStream().readNBytes(1024 * 1024 + 1);
        if (bytes.length > 1024 * 1024) return failure(413, "文档上下文过大，请分段处理");
        try {
            JsonNode input = DocumentWire.parse(bytes);
            JsonNode workspace = input.path("workspace");
            String id = workspace.path("documentId").textValue();
            if (!"document".equals(workspace.path("type").textValue()) || id == null || id.isBlank()
                    || id.length() > 128 || !workspace.path("revision").isIntegralNumber()
                    || !input.path("message").isTextual() || input.path("message").asText().isBlank()
                    || input.path("message").asText().length() > 65536) {
                return failure(400, "请打开文档并输入任务");
            }
            // Verify ownership and the base revision, but keep the current unsaved editor projection.
            var result = documents.execute(DocumentWire.PLATFORM, "default", user.getId().toString(),
                    DocumentWire.PERSONAL, JsonNodeFactory.instance.objectNode().put("action", "GET").put("id", id));
            if (!result.getStatusCode().is2xxSuccessful()) {
                return failure(result.getStatusCode().value(), "无法访问当前文档，请重新打开");
            }
            JsonNode saved = result.getBody();
            if (saved == null || !id.equals(saved.path("id").textValue())
                    || saved.path("revision").asLong(-1) != workspace.path("revision").longValue()) {
                return failure(409, "文档版本已变化，请重新打开后再试");
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("message", input.path("message").textValue());
            body.put("workspace", workspace);
            if (input.path("sessionId").isTextual()) body.put("sessionId", input.path("sessionId").textValue());
            String userId = identities.resolveAttestedPlatformPrincipal(user, null, "default").runtimeUserId();
            var response = runtime.executeDocument(body, userId);
            return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore())
                    .body(response.getBody());
        } catch (ResponseStatusException ex) {
            return failure(ex.getStatusCode().value(), ex.getReason() == null ? "文档请求失败" : ex.getReason());
        }
    }

    private static ResponseEntity<?> failure(int status, String reason) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(Map.of("success", false, "message", reason, "answer", reason));
    }
}
