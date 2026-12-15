package com.enterprise.ai.runtime.sandbox;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.minio.MinioClient;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class S3OfficeSnapshotBackendTest {
    private static final String BUCKET = "bucket-name";
    private static final String KEY = "0123456789abcdef".repeat(4);
    private record StoredObject(byte[] data, String etag) {}
    private final Map<String, StoredObject> objects = new HashMap<>();
    private long etagSequence;

    @Test
    void casLifecycleAcrossIndependentClients() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handleS3);
        server.start();
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
            S3OfficeSnapshotBackend firstClient = new S3OfficeSnapshotBackend(buildMinio(endpoint), BUCKET);
            S3OfficeSnapshotBackend secondClient = new S3OfficeSnapshotBackend(buildMinio(endpoint), BUCKET);
            OfficeSnapshotBackend.Revision missing = firstClient.read(KEY);
            Assertions.assertNull(missing.data());
            Assertions.assertNull(missing.version());

            byte[] createdBytes = "{\"rev\":1}".getBytes(StandardCharsets.UTF_8);
            Assertions.assertTrue(firstClient.compareAndSet(KEY, null, createdBytes));
            Assertions.assertFalse(secondClient.compareAndSet(KEY, null, "{\"rev\":0}".getBytes(StandardCharsets.UTF_8)));
            OfficeSnapshotBackend.Revision firstRead = firstClient.read(KEY);
            OfficeSnapshotBackend.Revision secondRead = secondClient.read(KEY);
            Assertions.assertArrayEquals(createdBytes, firstRead.data());
            Assertions.assertNotNull(firstRead.version());
            Assertions.assertArrayEquals(createdBytes, secondRead.data());
            Assertions.assertEquals(firstRead.version(), secondRead.version());

            byte[] firstUpdate = "{\"rev\":2,\"by\":1}".getBytes(StandardCharsets.UTF_8);
            byte[] secondUpdate = "{\"rev\":2,\"by\":2}".getBytes(StandardCharsets.UTF_8);
            CompletableFuture<Boolean> firstAttempt =
                CompletableFuture.supplyAsync(() -> firstClient.compareAndSet(KEY, firstRead.version(), firstUpdate));
            CompletableFuture<Boolean> secondAttempt =
                CompletableFuture.supplyAsync(() -> secondClient.compareAndSet(KEY, secondRead.version(), secondUpdate));
            boolean firstUpdated = firstAttempt.join();
            Assertions.assertNotEquals(firstUpdated, secondAttempt.join());

            byte[] winningBytes = firstUpdated ? firstUpdate : secondUpdate;
            OfficeSnapshotBackend.Revision latest = secondClient.read(KEY);
            Assertions.assertArrayEquals(winningBytes, latest.data());
            Assertions.assertNotNull(latest.version());
            Assertions.assertNotEquals(firstRead.version(), latest.version());
            byte[] staleBytes = "{\"rev\":3}".getBytes(StandardCharsets.UTF_8);
            Assertions.assertFalse(firstClient.compareAndSet(KEY, firstRead.version(), staleBytes));
            Assertions.assertArrayEquals(winningBytes, firstClient.read(KEY).data());
        } finally {
            server.stop(0);
        }
    }

    private static MinioClient buildMinio(String endpoint) {
        return MinioClient.builder().endpoint(endpoint).region("us-east-1").credentials("testKey", "testSecret").build();
    }

    private synchronized void handleS3(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        byte[] requestBody = exchange.getRequestBody().readAllBytes();
        if (!path.equals("/" + BUCKET + "/reachai-office/v1/" + KEY + ".json")) {
            sendXmlError(exchange, 404, "NoSuchKey", path);
            return;
        }
        StoredObject current = objects.get(path);
        if ("GET".equals(method)) {
            if (current == null) {
                sendXmlError(exchange, 404, "NoSuchKey", path);
            } else {
                exchange.getResponseHeaders().set("ETag", current.etag());
                sendBytes(exchange, 200, "application/json", current.data());
            }
            return;
        }
        String ifNoneMatch = exchange.getRequestHeaders().getFirst("If-None-Match");
        String ifMatch = exchange.getRequestHeaders().getFirst("If-Match");
        boolean createOnly = "*".equals(ifNoneMatch) && ifMatch == null;
        boolean matchVersion = ifMatch != null && ifMatch.length() >= 3
            && ifMatch.startsWith("\"") && ifMatch.endsWith("\"") && ifNoneMatch == null;
        if (!"PUT".equals(method) || (!createOnly && !matchVersion)) {
            sendXmlError(exchange, 400, "InvalidRequest", path);
            return;
        }
        if ((createOnly && current != null) || (matchVersion && (current == null || !current.etag().equals(ifMatch)))) {
            sendXmlError(exchange, 412, "PreconditionFailed", path);
            return;
        }
        String nextEtag = "\"%032x\"".formatted(++etagSequence);
        objects.put(path, new StoredObject(requestBody, nextEtag));
        exchange.getResponseHeaders().set("ETag", nextEtag);
        exchange.sendResponseHeaders(200, -1);
        exchange.close();
    }

    private static void sendXmlError(HttpExchange exchange, int status, String code, String resource) throws IOException {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>" + code + "</Code><Message>" + code
            + "</Message><BucketName>" + BUCKET + "</BucketName><Resource>" + resource + "</Resource></Error>";
        sendBytes(exchange, status, "application/xml", xml.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendBytes(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
