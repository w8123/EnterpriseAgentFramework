package com.enterprise.ai.control.document;

import com.enterprise.ai.common.document.DocumentWire;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

@Component
public class DocumentGateway {
    private final boolean enabled;
    private final URI endpoint;
    private final InternalServiceAuthSigner signer;
    private final ObjectMapper mapper;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public DocumentGateway(@Value("${reachai.document.enabled:${REACHAI_DOCUMENT_ENABLED:false}}") boolean enabled,
                           @Value("${services.document-service.url:${REACHAI_DOCUMENT_SERVICE_URL:http://localhost:18609}}") String url,
                           InternalServiceAuthSigner signer, ObjectMapper mapper) {
        this.enabled = enabled;
        this.endpoint = enabled ? URI.create(url).resolve(DocumentWire.PATH) : null;
        this.signer = signer;
        this.mapper = mapper;
    }

    public boolean enabled() { return enabled; }

    public ResponseEntity<JsonNode> execute(String source, String tenant, String user, String project, JsonNode command) {
        if (!enabled) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "未启用文档服务");
        if (!signer.secretConfigured()) throw unavailable();
        try {
            byte[] payload = mapper.writeValueAsBytes(Map.of("projectCode", project, "command", DocumentWire.command(command)));
            if (payload.length > DocumentWire.MAX_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
            HttpRequest.Builder request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(35))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(payload));
            signer.sign("POST", DocumentWire.PATH, source, tenant, user, payload).forEach(request::header);
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream input = response.body()) {
                int status = response.statusCode();
                if (status < 200 || status >= 300 && status < 400) throw unavailable();
                JsonNode body;
                try {
                    body = DocumentWire.parse(DocumentWire.bounded(input));
                } catch (ResponseStatusException invalid) {
                    if (status < 400) throw unavailable();
                    body = mapper.createObjectNode().put("message", "文档操作失败");
                }
                if (status >= 400) {
                    body = mapper.createObjectNode().put("message", status == 409
                            ? "草稿已被更新，请对照最新版本后重试"
                            : status == 503 && "PDF 内核不可用，请检查文档服务依赖".equals(body.path("message").asText())
                            ? "PDF 内核不可用，请检查文档服务依赖"
                            : status >= 500 ? "文档服务暂时不可用" : body.path("message").asText("文档操作失败"));
                }
                return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException ex) {
            throw unavailable();
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "文档服务暂时不可用，请保留本地草稿");
    }
}
