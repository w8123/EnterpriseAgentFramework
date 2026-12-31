package com.enterprise.ai.control.client.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/** Only Runtime knows the configured Workers. The console cannot choose an upstream address or actor. */
@Service
public class RuntimeSandboxAdminGateway {
    public enum Action { OVERVIEW, CHECK, PROBE_IMAGE, POLICY, ENVIRONMENT, DELETE_ENVIRONMENT, EXECUTORS, EXECUTOR_CHANGE, EXECUTOR_OPTIONS, PLUGIN_TOOL_TEST, PLUGIN_DRAFT_TEST }

    private static final String PATH = "/internal/runtime/sandbox/admin";
    private static final int MAX_RESPONSE = 2 * 1024 * 1024;
    private final InternalServiceAuthSigner signer;
    private final ObjectMapper mapper;
    private final URI endpoint;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();

    public RuntimeSandboxAdminGateway(InternalServiceAuthSigner signer, ObjectMapper mapper,
            @Value("${services.runtime-service.url:http://localhost:18604}") String runtimeUrl) {
        this.signer = signer;
        this.mapper = mapper;
        this.endpoint = URI.create(runtimeUrl.replaceFirst("/+$", "") + PATH);
    }

    public JsonNode execute(Action action, String actor, Object payload) {
        return execute(action, actor, null, payload);
    }

    public JsonNode execute(Action action, String actor, String actorName, Object payload) {
        try {
            Map<String, Object> envelope = new java.util.LinkedHashMap<>();
            envelope.put("action", action.name());
            envelope.put("actor", actor);
            envelope.put("payload", payload);
            if (actorName != null && !actorName.isBlank()) {
                envelope.put("actorName", actorName.trim());
            }
            byte[] bytes = mapper.writeValueAsBytes(envelope);
            if (bytes.length > 64 * 1024) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "沙箱配置过大，请减少绑定项");
            }
            var builder = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(action == Action.PROBE_IMAGE || action == Action.EXECUTOR_CHANGE ? 180 : 30))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(bytes));
            signer.sign("POST", PATH, InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                    "default", actor, bytes).forEach(builder::header);
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (var stream = response.body()) {
                int status = response.statusCode();
                if (status != 200 && status != 400 && status != 404 && status != 409 && status != 422) {
                    throw unavailable();
                }
                var body = stream.readNBytes(MAX_RESPONSE + 1);
                if (body.length > MAX_RESPONSE) throw unavailable();
                JsonNode result = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
                if (result == null || !result.isObject()) throw unavailable();
                if (status != 200) {
                    String reason = result.path("message").asText("");
                    if (reason.isBlank() || reason.length() > 240) {
                        reason = status == 409 ? "配置已更新，请刷新后重试" : "沙箱配置未通过校验";
                    }
                    throw new ResponseStatusException(HttpStatus.valueOf(status), reason);
                }
                if (action == Action.PLUGIN_TOOL_TEST || action == Action.PLUGIN_DRAFT_TEST) {
                    if (!result.hasNonNull("result") || result.get("result").isContainerNode()) throw unavailable();
                    if (action == Action.PLUGIN_DRAFT_TEST && (!"PROCESS".equals(result.path("runtime").asText())
                            || !result.path("logs").isArray() || !result.path("elapsedMs").isIntegralNumber())) {
                        throw unavailable();
                    }
                    return result;
                }
                if (action == Action.EXECUTOR_OPTIONS) {
                    if (!result.path("providers").isArray()) throw unavailable();
                    return result;
                }
                if (action == Action.EXECUTORS || action == Action.EXECUTOR_CHANGE) {
                    if (!result.path("executors").isArray() || !result.path("revision").isIntegralNumber()) throw unavailable();
                    return result;
                }
                if (!result.path("workers").isArray() || !result.path("environments").isArray()
                        || !result.path("revision").isIntegralNumber()) throw unavailable();
                return result;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | IllegalStateException unavailable) {
            throw unavailable();
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "未取得沙箱管理结果，请检查运行服务并刷新确认当前状态");
    }
}
