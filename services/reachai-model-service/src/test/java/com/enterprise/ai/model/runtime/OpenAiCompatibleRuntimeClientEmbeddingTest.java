package com.enterprise.ai.model.runtime;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.instance.ModelInstanceRuntime;
import com.enterprise.ai.model.service.EmbeddingResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OpenAiCompatibleRuntimeClientEmbeddingTest {
    @Test
    void embeddingSendsProviderOptionsWithoutRoutingMetadata() {
        var model = ModelInstanceRuntime.builder().modelName("embedding")
                .defaultOptions(Map.of("reachai", Map.of("space", "local"),
                        "fallbackInstanceIds", List.of("backup"), "dimensions", 128)).build();
        var body = client.buildEmbeddingBody(model, List.of("sample"));
        assertEquals(128, body.path("dimensions").asInt());
        org.junit.jupiter.api.Assertions.assertFalse(body.has("reachai"));
        org.junit.jupiter.api.Assertions.assertFalse(body.has("fallbackInstanceIds"));
    }

    private final ObjectMapper json = new ObjectMapper();
    private final OpenAiCompatibleRuntimeClient client = ModelRuntimeTestSupport.client(json);
    private final List<Integer> sizes = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private volatile boolean dropLast;
    private volatile boolean changeDimension;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/embeddings", exchange -> {
            try (exchange) {
                var input = json.readTree(exchange.getRequestBody()).path("input");
                sizes.add(input.size());
                var result = json.createObjectNode();
                var data = result.putArray("data");
                for (var item : input) {
                    if (dropLast && item.asInt() == 10) {
                        continue;
                    }
                    var vector = data.addObject().putArray("embedding").add(item.asInt());
                    if (changeDimension && item.asInt() == 10) {
                        vector.add(0);
                    }
                }
                byte[] body = json.writeValueAsBytes(result);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private EmbeddingResponse embed(String provider, String model, int count) {
        var runtime = ModelInstanceRuntime.builder().provider(provider).modelName(model)
                .modelType("EMBEDDING").connectionConfig(Map.of(
                        "baseUrl", "http://127.0.0.1:" + server.getAddress().getPort())).build();
        return client.embed(runtime, IntStream.range(0, count).mapToObj(Integer::toString).toList());
    }

    @Test
    void splitsAtTenAndPreservesParagraphOrder() {
        var response = embed("tongyi", "text-embedding-v4", 23);
        assertEquals(List.of(10, 10, 3), sizes);
        assertEquals(1, response.getDimension());
        assertEquals(IntStream.range(0, 23).mapToObj(i -> List.of((float) i)).toList(), response.getEmbeddings());
    }

    @Test
    void leavesOtherModelsAndExactLimitAlone() {
        embed("tongyi", "text-embedding-v4", 10);
        embed("custom", "text-embedding-v4", 11);
        embed("tongyi", "another-model", 11);
        assertEquals(List.of(10, 11, 11), sizes);
    }

    @Test
    void rejectsIncompleteBatchBeforeProcessingRemainingParagraphs() {
        dropLast = true;
        assertThrows(BizException.class, () -> embed("tongyi", "text-embedding-v4", 21));
        assertEquals(List.of(10, 10), sizes);
    }

    @Test
    void rejectsInconsistentDimensionsBetweenBatches() {
        changeDimension = true;
        assertThrows(BizException.class, () -> embed("tongyi", "text-embedding-v4", 11));
        assertEquals(List.of(10, 1), sizes);
    }
}
