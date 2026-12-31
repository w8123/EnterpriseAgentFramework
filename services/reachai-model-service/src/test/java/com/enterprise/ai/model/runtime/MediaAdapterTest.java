package com.enterprise.ai.model.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.instance.ModelInstanceRuntime;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.*;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

class MediaAdapterTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicReference<String> wire = new AtomicReference<>();
    private final AtomicReference<String> reply = new AtomicReference<>();
    private final MediaAdapter adapter =
            new MediaAdapter(
                    ModelRuntimeTestSupport.client(
                            json, host -> new InetAddress[] {InetAddress.getByName("192.0.2.51")}),
                    json, ModelRuntimeTestSupport.meter());
    private HttpServer server;

    private ModelInstanceRuntime model(String type, boolean privateJson) {
        return ModelInstanceRuntime.builder()
                .id("fixture")
                .modelName("example")
                .modelType(type)
                .protocol(privateJson ? "MEDIA_JSON" : "OPENAI_COMPATIBLE")
                .connectionConfig(
                        Map.of(
                                "baseUrl",
                                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1"))
                .defaultOptions(Map.of("reachai", Map.of("voice", "sample", "unitPrice", 3)))
                .build();
    }

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/",
                exchange -> {
                    wire.set(
                            exchange.getRequestURI().getPath()
                                    + "\n"
                                    + exchange.getRequestHeaders().getFirst("Content-Type")
                                    + "\n"
                                    + new String(
                                            exchange.getRequestBody().readAllBytes(),
                                            StandardCharsets.UTF_8));
                    byte[] result = reply.get().getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, result.length);
                    try (var out = exchange.getResponseBody()) {
                        out.write(result);
                    }
                });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void handlesBinaryAndPrivateSpeechAndRejectsErrorPayloads() {
        var input = new MediaAdapter.Input("你好", null, null, null, null, 1.1, "mp3");
        reply.set("ID3exampleAudio");
        var data = adapter.run(model("TTS", false), input);
        assertEquals("audio/mpeg", data.path("mimeType").asText());
        assertTrue(wire.get().contains("/audio/speech"));
        assertTrue(wire.get().contains("\"voice\":\"sample\""));
        assertFalse(wire.get().contains("unitPrice"));
        reply.set(data.toString());
        assertEquals(data, adapter.run(model("TTS", true), input));
        assertTrue(wire.get().contains("\"operation\":\"TTS\""));
        reply.set("{\"error\":\"not audio\"}");
        assertThrows(BizException.class, () -> adapter.run(model("TTS", false), input));
    }

    @Test
    void readsImagePdfAndAudioUsingTheirActualProtocols() {
        String data =
                Base64.getEncoder().encodeToString("fixture".getBytes(StandardCharsets.UTF_8));
        var audio = new MediaAdapter.Input(null, data, "audio/wav", null, "zh", null, null);
        reply.set("{\"text\":\"transcript\",\"segments\":[],\"token\":\"private\"}");
        var asr = adapter.run(model("ASR", false), audio);
        assertTrue(wire.get().contains("multipart/form-data"));
        assertTrue(wire.get().contains("fixture"));
        assertEquals("transcript", asr.path("text").asText());
        assertFalse(asr.has("token"));
        var pdf = new MediaAdapter.Input(null, data, "application/pdf", null, null, null, null);
        assertThrows(BizException.class, () -> adapter.run(model("OCR", false), pdf));
        assertEquals("transcript", adapter.run(model("OCR", true), pdf).path("text").asText());
        assertTrue(wire.get().contains("\"mimeType\":\"application/pdf\""));
        var image = new MediaAdapter.Input(null, data, "image/png", null, null, null, null);
        reply.set("{\"choices\":[{\"message\":{\"content\":\"receipt\"}}]}");
        assertEquals("receipt", adapter.run(model("OCR", false), image).path("text").asText());
        assertTrue(wire.get().contains("data:image/png;base64," + data));
        assertThrows(BizException.class, () -> adapter.run(model("OCR", true), audio));
    }
}
