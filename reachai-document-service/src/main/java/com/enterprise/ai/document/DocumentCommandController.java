package com.enterprise.ai.document;

import com.enterprise.ai.common.document.DocumentWire;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.internalauth.JdbcReplayNonceStore;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.*;

@RestController
public class DocumentCommandController {
    private final DocumentWorkspaceService documents;
    private final JdbcReplayNonceStore nonces;
    private final List<String> secrets;

    public DocumentCommandController(DocumentWorkspaceService documents, JdbcTemplate jdbc,
            @Value("${reachai.internal.service-secret:${REACHAI_INTERNAL_SERVICE_SECRET:}}") String primary,
            @Value("${reachai.internal.accepted-service-secrets:${REACHAI_INTERNAL_SERVICE_ACCEPTED_SECRETS:}}") String previous) {
        this.documents = documents;
        this.nonces = new JdbcReplayNonceStore(jdbc, "document_internal_auth_nonce");
        this.secrets = Arrays.stream((primary + "," + previous).split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
    }

    @PostMapping(path = "/internal/document/commands", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> command(HttpServletRequest request) throws IOException {
        String caller = header(request, CALLER);
        String source = header(request, IDENTITY_SOURCE);
        String tenant = header(request, IDENTITY_TENANT_ID);
        String user = header(request, IDENTITY_USER_ID);
        String timestamp = header(request, TIMESTAMP);
        String nonce = header(request, NONCE);
        String hash = header(request, BODY_SHA256);
        String signature = header(request, SIGNATURE);
        long now = System.currentTimeMillis();
        if (secrets.isEmpty() || !CALLER_CONTROL.equals(caller)
                || !(source.equals(DocumentWire.PLATFORM) || source.equals(DocumentWire.EMBED))
                || !DocumentWire.PATH.equals(request.getRequestURI()) || request.getQueryString() != null
                || !nonce.matches("[a-zA-Z0-9-]{16,128}") || !timestamp.matches("[0-9]{13}")
                || Math.abs(now - Long.parseLong(timestamp)) > 60_000) throw denied();
        byte[] bytes = DocumentWire.bounded(request.getInputStream());
        String canonical = InternalServiceHmac.canonical("POST", DocumentWire.PATH, caller, source,
                tenant, user, timestamp, nonce, hash);
        if (!InternalServiceHmac.digestEqualsConstantTime(hash, InternalServiceHmac.bodySha256Hex(bytes))
                || !InternalServiceHmac.verifyAnyConstantTime(secrets, canonical, signature)
                || !nonces.tryConsume(caller, nonce, now, 180L, 250_000)) throw denied();
        var body = DocumentWire.parse(bytes);
        String project = body.path("projectCode").textValue();
        if (project == null || project.isBlank() || project.length() > 128
                || (source.equals(DocumentWire.PLATFORM) && !DocumentWire.PERSONAL.equals(project))) throw denied();
        var result = documents.execute(source, tenant, user, project, DocumentWire.command(body.get("command")));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    private static String header(HttpServletRequest request, String key) {
        var values = request.getHeaders(key);
        if (values == null || !values.hasMoreElements()) throw denied();
        String value = values.nextElement();
        if (values.hasMoreElements() || value == null || value.isBlank() || value.length() > 256
                || !value.equals(value.trim()) || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) throw denied();
        return value;
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "无效的内部文档请求");
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> onRejected(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(Map.of("message", ex.getReason() == null ? "文档操作失败" : ex.getReason()));
    }
}
