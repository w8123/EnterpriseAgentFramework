package com.enterprise.ai.reach.sdk.client;

import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner;
import com.enterprise.ai.reach.sdk.auth.ReachAiSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;

import static org.junit.jupiter.api.Assertions.*;

class ReachAiResourcesTest {
    @Test
    void signsExactWireBytesAndReadsTypedJsonUsingTheDefaultJavaTransport() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String path = "/api/project-resources/orders/model/generate";
        server.createContext(path, exchange -> {
            String body;
            try (Scanner input = new Scanner(exchange.getRequestBody(), "UTF-8").useDelimiter("\\A")) {
                body = input.next();
            }
            String digest = ReachAiProjectRequestSigner.bodySha256Hex(body.getBytes(StandardCharsets.UTF_8));
            String timestamp = exchange.getRequestHeaders().getFirst("X-ReachAI-Timestamp");
            String nonce = exchange.getRequestHeaders().getFirst("X-ReachAI-Nonce");
            String signature = ReachAiSigner.sign("secret", ReachAiProjectRequestSigner.canonical(
                    "POST", path, "orders", "key", timestamp, nonce, digest));
            boolean signed = signature.equals(exchange.getRequestHeaders().getFirst("X-ReachAI-Signature"))
                    && "订单".equals(new ObjectMapper().readTree(body).path("prompt").textValue());
            byte[] result = "{\"code\":200,\"data\":{\"text\":\"ok\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(signed ? 200 : 401, result.length);
            try (OutputStream stream = exchange.getResponseBody()) { stream.write(result); }
        });
        server.start();
        try {
            ReachAiResources resources = new ReachAiResources(config("http://127.0.0.1:" + server.getAddress().getPort()));
            assertEquals("ok", resources.generateJson("summary", "订单", Summary.class).text);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void returnsEvidenceAndRejectsUnsuccessfulEnvelopes() {
        ReachAiClientConfig config = config("http://example.invalid");
        ReachAiResources resources = new ReachAiResources(() -> config, (url, headers, body) ->
                url.endsWith("/knowledge/search") ? "{\"code\":200,\"data\":[{\"fileId\":\"f1\",\"content\":\"ok\"}]}"
                        : "{\"code\":500,\"data\":null}");
        assertEquals("f1", resources.search("policies", "q", 1).get(0).getFileId());
        assertThrows(IllegalStateException.class, () -> resources.generate("summary", "x"));
    }

    public static class Summary { public String text; }

    private static ReachAiClientConfig config(String endpoint) {
        return ReachAiClientConfig.builder().endpoint(endpoint).projectCode("orders").appKey("key").appSecret("secret").build();
    }
}
