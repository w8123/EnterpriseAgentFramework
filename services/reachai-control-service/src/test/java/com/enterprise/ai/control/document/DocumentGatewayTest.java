package com.enterprise.ai.control.document;

import com.enterprise.ai.common.document.DocumentWire;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.*;
import static org.junit.jupiter.api.Assertions.*;

class DocumentGatewayTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void signsTheExactTransmittedBytesAndPropagatesVersionConflicts() throws Exception {
        var verified = new AtomicBoolean();
        var key = UUID.randomUUID().toString();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(DocumentWire.PATH, exchange -> {
            try (exchange) {
                var raw = exchange.getRequestBody().readAllBytes();
                var headers = exchange.getRequestHeaders();
                var body = mapper.readTree(raw);
                String hash = InternalServiceHmac.bodySha256Hex(raw);
                String signed = InternalServiceHmac.canonical("POST", DocumentWire.PATH, CALLER_CONTROL,
                        DocumentWire.EMBED, "t", "u", headers.getFirst(TIMESTAMP), headers.getFirst(NONCE), hash);
                verified.set(InternalServiceHmac.sign(key, signed).equals(headers.getFirst(SIGNATURE))
                        && hash.equals(headers.getFirst(BODY_SHA256))
                        && "t".equals(headers.getFirst(IDENTITY_TENANT_ID))
                        && "u".equals(headers.getFirst(IDENTITY_USER_ID))
                        && "org".equals(body.path("projectCode").asText())
                        && "中文内容".equals(body.at("/command/title").asText()));
                byte[] response = mapper.writeValueAsBytes(java.util.Map.of("message", "private details"));
                exchange.sendResponseHeaders(409, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var gateway = new DocumentGateway(true, "http://127.0.0.1:" + server.getAddress().getPort(),
                    new InternalServiceAuthSigner(key), mapper);
            var response = gateway.execute(DocumentWire.EMBED, "t", "u", "org",
                    mapper.createObjectNode().put("action", "SAVE").put("title", "中文内容"));
            assertTrue(verified.get());
            assertEquals(409, response.getStatusCode().value());
            assertFalse(response.getBody().toString().contains("private details"));
            assertEquals("no-store", response.getHeaders().getCacheControl());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void disabledServiceFailsClosedBeforeAnyConnectionAttempt() {
        var gateway = new DocumentGateway(false, "", new InternalServiceAuthSigner(""), mapper);
        var ex = assertThrows(ResponseStatusException.class, () -> gateway.execute(
                DocumentWire.PLATFORM, "default", "u", "_personal", mapper.createObjectNode().put("action","LIST")));
        assertEquals(503, ex.getStatusCode().value());
    }
}
