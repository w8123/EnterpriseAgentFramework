package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;

@Component
public class RuntimeOfficeGateway {

    static final String OFFICE_FILES_PATH = "/internal/runtime/office-files";
    static final int MAX_RESPONSE_BYTES = 6 * 1024 * 1024;
    private static final int READ_BUFFER_BYTES = 8192;
    private static final int ERROR_DRAIN_BYTES = 4096;
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(30);

    private final URI endpointUri;
    private final InternalServiceAuthSigner authSigner;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Duration requestTimeout;

    public record GatewayResult(int statusCode, JsonNode body) {
        public boolean isSuccess() {
            return statusCode == HttpStatus.OK.value() && body != null;
        }
    }

    @Autowired
    public RuntimeOfficeGateway(
            @Value("${services.runtime-service.url:http://localhost:18604}") String runtimeServiceUrl,
            InternalServiceAuthSigner authSigner) {
        this(runtimeServiceUrl, authSigner, DEFAULT_CONNECT_TIMEOUT, DEFAULT_REQUEST_TIMEOUT);
    }

    public RuntimeOfficeGateway(
            String runtimeServiceUrl,
            InternalServiceAuthSigner authSigner,
            Duration connectTimeout,
            Duration requestTimeout) {
        this.endpointUri = buildEndpointUri(runtimeServiceUrl);
        this.authSigner = Objects.requireNonNull(authSigner, "authSigner must not be null");
        Duration resolvedConnectTimeout = connectTimeout == null ? DEFAULT_CONNECT_TIMEOUT : connectTimeout;
        this.requestTimeout = requestTimeout == null ? DEFAULT_REQUEST_TIMEOUT : requestTimeout;
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(resolvedConnectTimeout)
                .build();
        this.objectMapper = new ObjectMapper()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    public GatewayResult list(
            String projectCode,
            String agentId,
            String sessionId,
            long epoch,
            String identitySource,
            String identityTenantId,
            String identityUserId) {
        Map<String, Object> payload = basePayload("LIST", projectCode, agentId, sessionId, epoch);
        return execute(payload, identitySource, identityTenantId, identityUserId);
    }

    public GatewayResult upload(
            String projectCode,
            String agentId,
            String sessionId,
            long epoch,
            String name,
            String contentBase64,
            String identitySource,
            String identityTenantId,
            String identityUserId) {
        Map<String, Object> payload = basePayload("UPLOAD", projectCode, agentId, sessionId, epoch);
        payload.put("name", Objects.requireNonNull(name, "name must not be null"));
        payload.put("contentBase64", Objects.requireNonNull(contentBase64, "contentBase64 must not be null"));
        return execute(payload, identitySource, identityTenantId, identityUserId);
    }

    public GatewayResult download(
            String projectCode,
            String agentId,
            String sessionId,
            long epoch,
            String fileId,
            String identitySource,
            String identityTenantId,
            String identityUserId) {
        Map<String, Object> payload = basePayload("DOWNLOAD", projectCode, agentId, sessionId, epoch);
        payload.put("fileId", Objects.requireNonNull(fileId, "fileId must not be null"));
        return execute(payload, identitySource, identityTenantId, identityUserId);
    }

    public GatewayResult delete(
            String projectCode,
            String agentId,
            String sessionId,
            long epoch,
            String fileId,
            String identitySource,
            String identityTenantId,
            String identityUserId) {
        Map<String, Object> payload = basePayload("DELETE", projectCode, agentId, sessionId, epoch);
        payload.put("fileId", Objects.requireNonNull(fileId, "fileId must not be null"));
        return execute(payload, identitySource, identityTenantId, identityUserId);
    }

    public GatewayResult transfer(String action, String projectCode, String agentId, String sessionId,
                                  long epoch, String tenant, String actor, String fileId, String recipientId) {
        Map<String, Object> payload = basePayload(action, projectCode, agentId, sessionId, epoch);
        if (fileId != null) payload.put("fileId", fileId);
        if (recipientId != null) payload.put("recipientId", recipientId);
        return execute(payload, "EMBED_SESSION", tenant, actor);
    }

    private static Map<String, Object> basePayload(
            String action,
            String projectCode,
            String agentId,
            String sessionId,
            long epoch) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(agentId) || !StringUtils.hasText(sessionId)) {
            throw new IllegalArgumentException("projectCode, agentId, and sessionId are required");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", action);
        payload.put("projectCode", projectCode);
        payload.put("agentId", agentId);
        payload.put("sessionId", sessionId);
        payload.put("epoch", epoch);
        return payload;
    }

    private GatewayResult execute(
            Map<String, Object> payload,
            String identitySource,
            String identityTenantId,
            String identityUserId) {
        if (!StringUtils.hasText(identityUserId)) {
            throw new IllegalArgumentException("identityUserId is required");
        }
        if (!authSigner.secretConfigured()) {
            return new GatewayResult(HttpStatus.SERVICE_UNAVAILABLE.value(), null);
        }
        try {
            byte[] bodyBytes = objectMapper.writeValueAsBytes(payload);
            Map<String, String> authHeaders = authSigner.sign(
                    "POST",
                    endpointUri.getRawPath(),
                    identitySource,
                    identityTenantId,
                    identityUserId,
                    bodyBytes);
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(endpointUri)
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(bodyBytes));
            for (Map.Entry<String, String> headerEntry : authHeaders.entrySet()) {
                requestBuilder.header(headerEntry.getKey(), headerEntry.getValue());
            }
            HttpResponse<InputStream> response = httpClient.send(
                    requestBuilder.build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            int statusCode = response.statusCode();
            try (InputStream responseStream = response.body()) {
                if (statusCode != HttpStatus.OK.value()) {
                    drainQuietly(responseStream);
                    return new GatewayResult(statusCode, null);
                }
                OptionalLong contentLength = response.headers().firstValueAsLong("Content-Length");
                if (contentLength.isPresent() && contentLength.getAsLong() > MAX_RESPONSE_BYTES) {
                    return new GatewayResult(HttpStatus.BAD_GATEWAY.value(), null);
                }
                byte[] responseBytes = readBounded(responseStream, MAX_RESPONSE_BYTES);
                if (responseBytes.length == 0) {
                    return new GatewayResult(HttpStatus.BAD_GATEWAY.value(), null);
                }
                JsonNode responseJson = objectMapper.readTree(responseBytes);
                if (responseJson == null || responseJson.isMissingNode() || responseJson.isNull()) {
                    return new GatewayResult(HttpStatus.BAD_GATEWAY.value(), null);
                }
                return new GatewayResult(HttpStatus.OK.value(), responseJson);
            }
        } catch (IllegalStateException illegalState) {
            return new GatewayResult(HttpStatus.SERVICE_UNAVAILABLE.value(), null);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new GatewayResult(HttpStatus.BAD_GATEWAY.value(), null);
        } catch (IOException ioFailure) {
            return new GatewayResult(HttpStatus.BAD_GATEWAY.value(), null);
        }
    }

    private static URI buildEndpointUri(String runtimeServiceUrl) {
        String baseUrl = runtimeServiceUrl == null ? "" : runtimeServiceUrl.trim();
        while (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        if (!StringUtils.hasText(baseUrl)) {
            throw new IllegalArgumentException("services.runtime-service.url must not be blank");
        }
        URI parsedUri = URI.create(baseUrl + OFFICE_FILES_PATH);
        String scheme = parsedUri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("services.runtime-service.url must use http or https");
        }
        return parsedUri;
    }

    private static byte[] readBounded(InputStream responseStream, int maxBytes) throws IOException {
        if (responseStream == null) {
            return new byte[0];
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[READ_BUFFER_BYTES];
        int totalRead = 0;
        int bytesRead;
        while ((bytesRead = responseStream.read(buffer)) != -1) {
            if (bytesRead > maxBytes - totalRead) {
                throw new IOException("Response body exceeds maximum allowed size");
            }
            output.write(buffer, 0, bytesRead);
            totalRead += bytesRead;
        }
        return output.toByteArray();
    }

    private static void drainQuietly(InputStream responseStream) {
        if (responseStream == null) {
            return;
        }
        byte[] buffer = new byte[ERROR_DRAIN_BYTES];
        int remaining = ERROR_DRAIN_BYTES;
        try {
            while (remaining > 0) {
                int bytesRead = responseStream.read(buffer, 0, remaining);
                if (bytesRead <= 0) {
                    break;
                }
                remaining -= bytesRead;
            }
        } catch (IOException ignoredError) {
            return;
        }
    }
}
