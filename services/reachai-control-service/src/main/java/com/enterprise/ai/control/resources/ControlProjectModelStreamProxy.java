package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.ModelServiceRequestAuth;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * Relays signed project-chat SSE events from reachai-model-service without buffering the stream.
 */
@Component
public class ControlProjectModelStreamProxy {

    public static final String INTERNAL_STREAM_PATH = "/internal/model/project-chat/stream";
    private static final Duration REQUEST_TIMEOUT = Duration.ofMinutes(8);

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String modelServiceBaseUrl;
    private String internalServiceSecret = "";

    @Autowired
    public ControlProjectModelStreamProxy(
            ObjectMapper objectMapper,
            @Value("${services.model-service.url:http://localhost:18601}") String modelServiceBaseUrl) {
        this(objectMapper,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build(),
                modelServiceBaseUrl);
    }

    ControlProjectModelStreamProxy(ObjectMapper objectMapper, HttpClient httpClient, String modelServiceBaseUrl) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.modelServiceBaseUrl = modelServiceBaseUrl.endsWith("/")
                ? modelServiceBaseUrl.substring(0, modelServiceBaseUrl.length() - 1)
                : modelServiceBaseUrl;
    }

    @Autowired(required = false)
    public void configureInternalServiceSecret(
            @Value("${reachai.internal.service-secret:${REACHAI_INTERNAL_SERVICE_SECRET:}}") String secret) {
        this.internalServiceSecret = secret == null ? "" : secret;
    }

    public void streamProjectChat(ControlModelChatClient.ProjectChatRequest requestPayload,
                                  OutputStream downstream) throws IOException {
        byte[] bodyBytes = objectMapper.writeValueAsBytes(requestPayload);
        String targetUrl = modelServiceBaseUrl + INTERNAL_STREAM_PATH;
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(targetUrl))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bodyBytes));
        Map<String, String> signedHeaders = ModelServiceRequestAuth.sign(
                internalServiceSecret,
                InternalServiceAuthHeaders.CALLER_CONTROL,
                "POST",
                targetUrl,
                bodyBytes);
        signedHeaders.forEach(builder::header);
        try {
            HttpResponse<InputStream> response = httpClient.send(
                    builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String message = response.statusCode() == 403
                        ? "project resource is not granted"
                        : "model stream failed with HTTP " + response.statusCode();
                writeSseEvent(downstream, "error", objectMapper.writeValueAsString(Map.of(
                        "type", "error",
                        "code", response.statusCode() == 403 ? "PROJECT_RESOURCE_DENIED" : "MODEL_STREAM_ERROR",
                        "httpStatus", response.statusCode(),
                        "message", message)));
                return;
            }
            try (InputStream body = response.body();
                 BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
                String line;
                StringBuilder dataBuffer = new StringBuilder();
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        if (dataBuffer.length() > 0) {
                            forwardFrame(downstream, dataBuffer.toString());
                            dataBuffer.setLength(0);
                        }
                        continue;
                    }
                    if (line.startsWith(":")) {
                        continue;
                    }
                    if (line.startsWith("data:")) {
                        if (dataBuffer.length() > 0) {
                            dataBuffer.append('\n');
                        }
                        String piece = line.substring(5);
                        dataBuffer.append(piece.startsWith(" ") ? piece.substring(1) : piece);
                    }
                }
                if (dataBuffer.length() > 0) {
                    forwardFrame(downstream, dataBuffer.toString());
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Model stream interrupted", interrupted);
        }
    }

    private void forwardFrame(OutputStream downstream, String jsonData) throws IOException {
        String eventName = "message";
        try {
            JsonNode parsed = objectMapper.readTree(jsonData);
            if (parsed != null && parsed.hasNonNull("type")) {
                eventName = parsed.get("type").asText("message");
            }
        } catch (Exception ignored) {
            // Keep raw frame intact if non-JSON.
        }
        writeSseEvent(downstream, eventName, jsonData);
    }

    static void writeSseEvent(OutputStream downstream, String event, String data) throws IOException {
        StringBuilder frame = new StringBuilder();
        if (event != null && !event.isBlank()) {
            frame.append("event: ").append(event.trim()).append('\n');
        }
        String safeData = data == null ? "{}" : data;
        for (String line : safeData.split("\r?\n", -1)) {
            frame.append("data: ").append(line).append('\n');
        }
        frame.append('\n');
        downstream.write(frame.toString().getBytes(StandardCharsets.UTF_8));
        downstream.flush();
    }
}
