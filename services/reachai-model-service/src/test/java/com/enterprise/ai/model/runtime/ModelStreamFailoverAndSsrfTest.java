package com.enterprise.ai.model.runtime;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.instance.ModelInstanceEntity;
import com.enterprise.ai.model.instance.ModelInstanceRuntime;
import com.enterprise.ai.model.instance.ModelInstanceRuntimeCache;
import com.enterprise.ai.model.instance.ModelInstanceService;
import com.enterprise.ai.model.instance.ModelType;
import com.enterprise.ai.model.service.ChatRequest;
import com.enterprise.ai.model.service.ModelRoutingService;
import com.enterprise.ai.model.service.ModelStreamEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * End-to-end regression tests for:
 * 1) [A3-12] ModelRoutingService + OpenAiCompatibleRuntimeClient real HTTP streaming failover chain;
 * 2) [A3-13] Downstream subscription cancellation immediately releasing upstream HTTP stream;
 * 3) [H-04] Outbound SSRF protection (cloud metadata IPs, platform internal ports, redirect blocking).
 */
class ModelStreamFailoverAndSsrfTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @Timeout(15)
    void streamFailsOverCleanlyWhenPrimaryReturns502Or429OrRefusesConnectionWithoutLeakingPrimaryErrorEvent() throws Exception {
        String backupSse = ""
                + "data: {\"choices\":[{\"delta\":{\"content\":\"backup-\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"content\":\"success\"},\"finish_reason\":\"stop\"}]}\n\n"
                + "data: [DONE]\n\n";

        try (HttpFixture primary502 = HttpFixture.fixed(502, "application/json", "{\"error\":\"upstream bad gateway\"}");
             HttpFixture primary429 = HttpFixture.fixed(429, "application/json", "{\"error\":\"rate limit exceeded\"}");
             HttpFixture backup = HttpFixture.fixed(200, "text/event-stream", backupSse)) {

            int closedPort;
            try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                closedPort = probe.getLocalPort();
            }

            ModelInstanceService instanceService = mock(ModelInstanceService.class);
            OpenAiCompatibleRuntimeClient runtimeClient = ModelRuntimeTestSupport.client(objectMapper);
            ModelRoutingService routing = new ModelRoutingService(
                    instanceService,
                    new ModelInstanceRuntimeCache(ModelInstanceRuntimeCache.DEFAULT_TTL_MS),
                    runtimeClient);

            stubLlmInstance(instanceService, "p-502", primary502.baseUrl(), List.of("b-ok"));
            stubLlmInstance(instanceService, "p-429", primary429.baseUrl(), List.of("b-ok"));
            stubLlmInstance(instanceService, "p-conn-fail", "http://127.0.0.1:" + closedPort, List.of("b-ok"));
            stubLlmInstance(instanceService, "b-ok", backup.baseUrl(), List.of());

            for (String primaryId : List.of("p-502", "p-429", "p-conn-fail")) {
                List<ModelStreamEvent> events = routing.chatStreamEvents(chatRequest(primaryId))
                        .collectList()
                        .block(Duration.ofSeconds(8));

                assertNotNull(events, "Events must not be null for " + primaryId);
                assertFalse(events.stream().anyMatch(ev -> ModelStreamEvent.ERROR.equals(ev.getType())),
                        "Primary error event must never leak downstream when fallback succeeds for " + primaryId);
                assertEquals(List.of(
                        ModelStreamEvent.CONTENT_DELTA,
                        ModelStreamEvent.CONTENT_DELTA,
                        ModelStreamEvent.COMPLETED),
                        events.stream().map(ModelStreamEvent::getType).toList());
                assertEquals("backup-", events.get(0).getText());
                assertEquals("success", events.get(1).getText());
            }
            assertEquals(1, primary502.hits.get());
            assertEquals(1, primary429.hits.get());
            assertEquals(3, backup.hits.get());
        }
    }

    @Test
    @Timeout(15)
    void streamDoesNotSwitchToBackupAfterTwoContentChunksHaveAlreadyBeenEmitted() throws Exception {
        CountDownLatch twoChunksReceived = new CountDownLatch(2);
        try (MidStreamAbortProvider primary = new MidStreamAbortProvider(twoChunksReceived);
             HttpFixture backup = HttpFixture.fixed(200, "text/event-stream",
                     "data: {\"choices\":[{\"delta\":{\"content\":\"should-not-run\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")) {

            ModelInstanceService instanceService = mock(ModelInstanceService.class);
            OpenAiCompatibleRuntimeClient runtimeClient = ModelRuntimeTestSupport.client(objectMapper);
            ModelRoutingService routing = new ModelRoutingService(
                    instanceService,
                    new ModelInstanceRuntimeCache(ModelInstanceRuntimeCache.DEFAULT_TTL_MS),
                    runtimeClient);

            stubLlmInstance(instanceService, "p-mid-drop", primary.baseUrl(), List.of("b-never"));
            stubLlmInstance(instanceService, "b-never", backup.baseUrl(), List.of());

            List<ModelStreamEvent> received = new ArrayList<>();
            AtomicReference<Throwable> terminalFailure = new AtomicReference<>();
            routing.chatStreamEvents(chatRequest("p-mid-drop"))
                    .doOnNext(ev -> {
                        received.add(ev);
                        if (ModelStreamEvent.CONTENT_DELTA.equals(ev.getType())) {
                            twoChunksReceived.countDown();
                        }
                    })
                    .onErrorResume(err -> {
                        terminalFailure.set(err);
                        return reactor.core.publisher.Flux.empty();
                    })
                    .collectList()
                    .block(Duration.ofSeconds(8));

            assertEquals(0, backup.hits.get(), "Backup must NEVER be invoked after content chunks were already emitted");
            List<String> contentChunks = received.stream()
                    .filter(ev -> ModelStreamEvent.CONTENT_DELTA.equals(ev.getType()))
                    .map(ModelStreamEvent::getText)
                    .toList();
            assertEquals(List.of("chunk-1 ", "chunk-2 "), contentChunks);
            boolean hasErrorEvent = received.stream().anyMatch(ev -> ModelStreamEvent.ERROR.equals(ev.getType()));
            assertTrue(hasErrorEvent || terminalFailure.get() != null,
                    "Mid-stream disconnect must report interruption/error without switching models");
        }
    }

    @Test
    @Timeout(15)
    void streamEmitsSafeFinalErrorWhenAllFallbackCandidatesFail() throws Exception {
        String primarySecret = "PRIMARY_UPSTREAM_RAW_SECRET_111";
        String backupSecret = "BACKUP_UPSTREAM_RAW_SECRET_222";
        try (HttpFixture primary = HttpFixture.fixed(502, "application/json", "{\"error\":\"" + primarySecret + "\"}");
             HttpFixture backup = HttpFixture.fixed(503, "application/json", "{\"error\":\"" + backupSecret + "\"}")) {

            ModelInstanceService instanceService = mock(ModelInstanceService.class);
            OpenAiCompatibleRuntimeClient runtimeClient = ModelRuntimeTestSupport.client(objectMapper);
            ModelRoutingService routing = new ModelRoutingService(
                    instanceService,
                    new ModelInstanceRuntimeCache(ModelInstanceRuntimeCache.DEFAULT_TTL_MS),
                    runtimeClient);

            stubLlmInstance(instanceService, "p-fail", primary.baseUrl(), List.of("b-fail"));
            stubLlmInstance(instanceService, "b-fail", backup.baseUrl(), List.of());

            List<ModelStreamEvent> received = new ArrayList<>();
            AtomicReference<Throwable> terminalError = new AtomicReference<>();
            routing.chatStreamEvents(chatRequest("p-fail"))
                    .doOnNext(received::add)
                    .onErrorResume(err -> {
                        terminalError.set(err);
                        return reactor.core.publisher.Flux.empty();
                    })
                    .collectList()
                    .block(Duration.ofSeconds(8));

            assertEquals(1, primary.hits.get());
            assertEquals(1, backup.hits.get());
            assertNotNull(terminalError.get());
            assertTrue(terminalError.get() instanceof BizException);
            assertEquals(503, ((BizException) terminalError.get()).getCode());
            assertEquals(1, received.size(), "Only the final exhausted error event should be emitted");
            assertEquals(ModelStreamEvent.ERROR, received.get(0).getType());
            String serialized = objectMapper.writeValueAsString(received) + " " + terminalError.get().getMessage();
            assertFalse(serialized.contains(primarySecret));
            assertFalse(serialized.contains(backupSecret));
        }
    }

    @Test
    @Timeout(10)
    void cancellingDownstreamSubscriptionImmediatelyClosesUpstreamHttpStream() throws Exception {
        try (HangingSseProvider provider = new HangingSseProvider()) {
            OpenAiCompatibleRuntimeClient runtimeClient = ModelRuntimeTestSupport.client(objectMapper);
            ModelInstanceRuntime runtime = ModelInstanceRuntime.builder()
                    .id("cancel-fixture")
                    .provider("fixture")
                    .modelName("fixture-model")
                    .modelType(ModelType.LLM.name())
                    .protocol("OPENAI_COMPATIBLE")
                    .connectionConfig(Map.of("baseUrl", provider.baseUrl()))
                    .build();

            ModelStreamEvent first = runtimeClient.chatStreamEvents(runtime, chatRequest("cancel-fixture"))
                    .take(1)
                    .blockFirst(Duration.ofSeconds(5));

            assertNotNull(first);
            assertEquals("first-token", first.getText());
            assertTrue(provider.clientClosedSocket.await(3, TimeUnit.SECONDS),
                    "Upstream HTTP socket/stream must be closed promptly upon downstream cancellation");
        }
    }

    @Test
    @Timeout(10)
    void blocksDnsResolvedCloudMetadataAndPlatformInternalPortsAndDisablesRedirects() throws Exception {
        // 1) DNS resolving to Alibaba Cloud / AWS IPv4 & IPv6 metadata addresses must be rejected
        for (String deniedResolvedIp : List.of(
                "169.254.169.254",
                "100.100.100.200",
                "100.64.10.20",
                "fd00:ec2::254",
                "::ffff:100.100.100.200",
                "64:ff9b::169.254.169.254")) {
            InetAddress resolved = InetAddress.getByName(deniedResolvedIp);
            OpenAiCompatibleRuntimeClient client = ModelRuntimeTestSupport.client(
                    objectMapper, host -> new InetAddress[]{resolved});
            ModelInstanceRuntime runtime = ModelInstanceRuntime.builder()
                    .id("ssrf-dns")
                    .provider("custom")
                    .modelName("m")
                    .connectionConfig(Map.of("baseUrl", "http://rebind.example.com:8080/v1"))
                    .build();
            BizException ex = assertThrows(BizException.class,
                    () -> client.chat(runtime, chatRequest("ssrf-dns"), Duration.ofSeconds(2)));
            assertEquals(400, ex.getCode());
        }

        // 2) ReachAI internal service ports (18601..18605, 18608) must be rejected on ANY IP (loopback or LAN/container IP)
        InetAddress lanAddress = InetAddress.getByName("192.168.10.25");
        OpenAiCompatibleRuntimeClient lanClient = ModelRuntimeTestSupport.client(
                objectMapper, host -> new InetAddress[]{lanAddress});
        for (int port : List.of(18601, 18602, 18603, 18604, 18605, 18608, 18609)) {
            ModelInstanceRuntime runtime = ModelInstanceRuntime.builder()
                    .id("ssrf-port-" + port)
                    .provider("custom")
                    .modelName("m")
                    .connectionConfig(Map.of("baseUrl", "http://internal-host.corp.local:" + port + "/v1"))
                    .build();
            BizException ex = assertThrows(BizException.class, () -> lanClient.listModels(runtime));
            assertEquals(400, ex.getCode());
        }

        // 3) Automatic HTTP 302 redirect must NOT be followed
        AtomicInteger redirectTargetHits = new AtomicInteger();
        HttpServer targetServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        targetServer.createContext("/models", exchange -> {
            redirectTargetHits.incrementAndGet();
            byte[] payload = "{\"data\":[{\"id\":\"stolen\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        targetServer.start();

        HttpServer redirector = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        redirector.createContext("/v1/models", exchange -> {
            exchange.getResponseHeaders().set("Location",
                    "http://127.0.0.1:" + targetServer.getAddress().getPort() + "/models");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        redirector.start();
        try {
            OpenAiCompatibleRuntimeClient client = ModelRuntimeTestSupport.client(objectMapper);
            ModelInstanceRuntime runtime = ModelInstanceRuntime.builder()
                    .id("redirect-fixture")
                    .provider("custom")
                    .modelName("m")
                    .connectionConfig(Map.of("baseUrl", "http://127.0.0.1:" + redirector.getAddress().getPort() + "/v1"))
                    .build();
            BizException redirectError = assertThrows(BizException.class, () -> client.listModels(runtime));
            assertEquals(302, redirectError.getCode());
            assertEquals(0, redirectTargetHits.get(), "Client must never follow upstream 302 redirects");
        } finally {
            redirector.stop(0);
            targetServer.stop(0);
        }
    }

    private static void stubLlmInstance(ModelInstanceService service,
                                        String id,
                                        String baseUrl,
                                        List<String> fallbacks) {
        ModelInstanceEntity entity = new ModelInstanceEntity();
        entity.setId(id);
        entity.setStatus("ACTIVE");
        entity.setModelType(ModelType.LLM.name());
        when(service.getActiveEntity(id)).thenReturn(entity);
        ModelInstanceRuntime runtime = ModelInstanceRuntime.builder()
                .id(id)
                .revision("revision-" + id)
                .capabilities(java.util.Set.of("chat", "stream"))
                .provider("fixture")
                .modelName("fixture-model")
                .modelType(ModelType.LLM.name())
                .protocol("OPENAI_COMPATIBLE")
                .connectionConfig(Map.of("baseUrl", baseUrl))
                .defaultOptions(fallbacks.isEmpty() ? Map.of() : Map.of("fallbackInstanceIds", fallbacks))
                .build();
        when(service.toRuntime(entity)).thenReturn(runtime);
    }

    private static ChatRequest chatRequest(String modelInstanceId) {
        return ChatRequest.builder()
                .modelInstanceId(modelInstanceId)
                .messages(List.of(ChatRequest.ChatMessage.builder().role("user").content("hello").build()))
                .build();
    }

    private static final class HttpFixture implements AutoCloseable {
        private final HttpServer server;
        private final AtomicInteger hits = new AtomicInteger();

        private HttpFixture(int status, String contentType, String body) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            server.createContext("/chat/completions", exchange -> {
                hits.incrementAndGet();
                try {
                    exchange.getRequestBody().readAllBytes();
                    exchange.getResponseHeaders().set("Content-Type", contentType);
                    exchange.sendResponseHeaders(status, bytes.length);
                    exchange.getResponseBody().write(bytes);
                } finally {
                    exchange.close();
                }
            });
            server.start();
        }

        static HttpFixture fixed(int status, String contentType, String body) throws IOException {
            return new HttpFixture(status, contentType, body);
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    /** Emits 2 SSE content delta chunks and then abruptly resets the TCP socket mid-stream. */
    private static final class MidStreamAbortProvider implements AutoCloseable {
        private final ServerSocket server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());

        private MidStreamAbortProvider(CountDownLatch twoChunksReceived) throws IOException {
            Thread acceptor = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket socket = server.accept()) {
                        BufferedReader reader = new BufferedReader(
                                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                        int contentLength = 0;
                        String line;
                        while ((line = reader.readLine()) != null && !line.isEmpty()) {
                            if (line.toLowerCase().startsWith("content-length:")) {
                                contentLength = Integer.parseInt(line.substring(15).trim());
                            }
                        }
                        if (contentLength > 0) {
                            reader.skip(contentLength);
                        }
                        OutputStream out = socket.getOutputStream();
                        String partial = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n";
                        byte[] chunk1 = "data: {\"choices\":[{\"delta\":{\"content\":\"chunk-1 \"}}]}\n\n".getBytes(StandardCharsets.UTF_8);
                        byte[] chunk2 = "data: {\"choices\":[{\"delta\":{\"content\":\"chunk-2 \"}}]}\n\n".getBytes(StandardCharsets.UTF_8);
                        out.write(partial.getBytes(StandardCharsets.UTF_8));
                        out.write((Integer.toHexString(chunk1.length) + "\r\n").getBytes(StandardCharsets.UTF_8));
                        out.write(chunk1);
                        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
                        out.write((Integer.toHexString(chunk2.length) + "\r\n").getBytes(StandardCharsets.UTF_8));
                        out.write(chunk2);
                        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
                        out.flush();
                        try {
                            twoChunksReceived.await(5, java.util.concurrent.TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                        socket.setSoLinger(true, 0);
                    } catch (IOException ignored) {
                        // closed
                    }
                }
            }, "mid-stream-abort-fixture");
            acceptor.setDaemon(true);
            acceptor.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    /** Sends one SSE chunk and monitors when the client closes the TCP connection upon cancellation. */
    private static final class HangingSseProvider implements AutoCloseable {
        private final ServerSocket server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        private final CountDownLatch clientClosedSocket = new CountDownLatch(1);

        private HangingSseProvider() throws IOException {
            Thread acceptor = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    int contentLength = 0;
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) {
                        if (line.toLowerCase().startsWith("content-length:")) {
                            contentLength = Integer.parseInt(line.substring(15).trim());
                        }
                    }
                    if (contentLength > 0) {
                        reader.skip(contentLength);
                    }
                    OutputStream out = socket.getOutputStream();
                    String firstChunk = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\n"
                            + "data: {\"choices\":[{\"delta\":{\"content\":\"first-token\"}}]}\n\n";
                    out.write(firstChunk.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    // Read from client input stream: returns -1 or throws IOException as soon as client closes socket
                    try {
                        while (socket.getInputStream().read() != -1) {
                            // wait for client disconnect
                        }
                    } catch (IOException ignored) {
                        // client closed with RST
                    } finally {
                        clientClosedSocket.countDown();
                    }
                } catch (IOException ignored) {
                    // server closed
                }
            }, "hanging-sse-cancel-fixture");
            acceptor.setDaemon(true);
            acceptor.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
