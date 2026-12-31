package com.enterprise.ai.control.compat;

import com.enterprise.ai.common.internalauth.InternalHttpPathCanonicalizer;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.mcp.application.port.McpPlatformModelCatalogPort;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings.Redirects;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.RequestEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Signed Control proxy for Model console routes.
 * Knowledge console routes have been consolidated into signed {@code /api/knowledge/**} BFF endpoints.
 */
@RestController
public class KnowledgeModelConsoleProxyController {

    static final String MODEL_CHAT_PATH = "/model/chat";
    static final String MODEL_STREAM_PATH = "/model/chat/stream/events";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Pattern MODEL_WRITE_PATH = Pattern.compile("/model/instances/(?!(?:provider-accounts|test-draft|discover-models|from-template)(?:/|$))([^/]+)(/.*)?");
    private static final Pattern MODEL_PROVIDER_ACCOUNTS_PATH = Pattern.compile("/model/instances/provider-accounts(?:/.*)?");
    private static final Pattern MODEL_PLATFORM_WRITE_PATH = Pattern.compile(
            "/model/catalog/.*|/model/instances/provider-accounts(?!/discover$)(/.*)?");
    private static final Pattern MODEL_DRAFT_PATH = Pattern.compile("/model/instances/(?:test-draft|discover-models)");
    private static final Pattern MODEL_CONNECTION_TEST_PATH = Pattern.compile("/model/instances/[^/]+/test-connection-model");
    private static final Pattern MODEL_CONNECTION_CREATE_PATH = Pattern.compile("/model/instances/[^/]+/connection-models");
    private static final Pattern MODEL_FROM_TEMPLATE_PATH = Pattern.compile("/model/instances/from-template/[^/]+");

    /** Headers that must not cross the boundary: hop-by-hop plus the console's own credentials. */
    private static final List<String> DROPPED_HEADERS = List.of(
            HttpHeaders.CONNECTION,
            HttpHeaders.CONTENT_LENGTH,
            HttpHeaders.HOST,
            HttpHeaders.COOKIE,
            HttpHeaders.AUTHORIZATION,
            "X-ReachAI-CSRF",
            "Keep-Alive",
            "Proxy-Authenticate",
            "Proxy-Authorization",
            "TE",
            "Trailer",
            "Transfer-Encoding",
            "Upgrade"
    );

    private final RestTemplate restTemplate;
    private final HttpClient streamClient;
    private McpPlatformModelCatalogPort modelScope;
    private ResourceAccessService resources;
    private static final Pattern PROVIDER_BATCH = Pattern.compile("/model/instances/provider-accounts/[^/]+/instances");

    @Autowired
    void setResources(ResourceAccessService resources) {
        this.resources = resources;
    }

    private final String modelServiceUrl;
    private String modelServiceSecret = "";

    @Autowired
    public void configureModelServiceSecret(
            @Value("${reachai.internal.service-secret:${REACHAI_INTERNAL_SERVICE_SECRET:}}") String secret) {
        this.modelServiceSecret = secret;
    }

    @Autowired
    public KnowledgeModelConsoleProxyController(
            RestTemplateBuilder restTemplateBuilder,
            @Value("${services.model-service.url:http://localhost:18601}") String modelServiceUrl) {
        this(restTemplateBuilder.redirects(Redirects.DONT_FOLLOW).readTimeout(Duration.ofMinutes(10)).build(),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
                modelServiceUrl);
    }

    KnowledgeModelConsoleProxyController(RestTemplate restTemplate,
                                         HttpClient streamClient,
                                         String modelServiceUrl) {
        this.restTemplate = restTemplate;
        this.streamClient = streamClient;
        this.modelServiceUrl = normalizeBaseUrl(modelServiceUrl, "http://localhost:18601");
    }

    @RequestMapping(path = {
            "/model/templates",
            "/model/templates/{*path}",
            "/model/catalog/{*path}",
            "/model/chat",
            "/model/chat/probe",
            "/model/instances/provider-accounts",
            "/model/instances/provider-accounts/{*path}",
            "/model/instances/{id}/{*action}",
            "/model/instances/{id}"
    })
    public ResponseEntity<byte[]> model(RequestEntity<byte[]> requestEntity, HttpServletRequest request) {
        String requestPath = InternalHttpPathCanonicalizer.canonicalize(request);
        if (InternalHttpPathCanonicalizer.isMalformedPath(requestPath)) {
            return ResponseEntity.badRequest().build();
        }
        if (MODEL_CHAT_PATH.equals(requestPath) || "/model/chat/probe".equals(requestPath)) {
            if (!"POST".equalsIgnoreCase(request.getMethod())) {
                return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).build();
            }
            HttpStatus denied = modelChatDenied(request, requestEntity.getBody());
            if (denied != null) return ResponseEntity.status(denied).build();
        }
        if (requestPath.startsWith("/model/catalog/governance")
                && !(request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE) instanceof PlatformAuthenticatedSession admin
                && canManageModels(admin, null))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        if (MODEL_PROVIDER_ACCOUNTS_PATH.matcher(requestPath).matches()
                && ("GET".equalsIgnoreCase(request.getMethod()) || "HEAD".equalsIgnoreCase(request.getMethod()))
                && !(request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE) instanceof PlatformAuthenticatedSession reader
                    && hasGlobalModelReadOrManage(reader))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        if (MODEL_CONNECTION_TEST_PATH.matcher(requestPath).matches()
                && (!"POST".equalsIgnoreCase(request.getMethod()) || !validConnectionModelTest(requestEntity.getBody()))) {
            return ResponseEntity.badRequest().build();
        }
        if (MODEL_CONNECTION_CREATE_PATH.matcher(requestPath).matches()
                && (!"POST".equalsIgnoreCase(request.getMethod()) || !validConnectionModelCreate(requestEntity.getBody()))) {
            return ResponseEntity.badRequest().build();
        }
        var modelWrite = MODEL_WRITE_PATH.matcher(requestPath);
        if (modelWrite.matches()) {
            if ("GET".equalsIgnoreCase(request.getMethod()) || "HEAD".equalsIgnoreCase(request.getMethod())) {
                if (!(request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE)
                        instanceof PlatformAuthenticatedSession session)) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
                HttpStatus denied = modelReadDenied(session, modelWrite.group(1), false);
                if (denied != null) return ResponseEntity.status(denied).build();
            } else {
                HttpStatus denied = modelWriteDenied(request, requestPath, modelWrite.group(1), requestEntity.getBody());
                if (denied != null) return ResponseEntity.status(denied).build();
            }
        }
        if (MODEL_PLATFORM_WRITE_PATH.matcher(requestPath).matches() && !"GET".equalsIgnoreCase(request.getMethod())
                && !(request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE) instanceof PlatformAuthenticatedSession manager
                    && canManageModels(manager, null))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        if (MODEL_DRAFT_PATH.matcher(requestPath).matches() && "POST".equalsIgnoreCase(request.getMethod())) {
            String savedId = draftInstanceId(requestEntity.getBody());
            if (savedId == null) return ResponseEntity.badRequest().build();
            if (!savedId.isEmpty()) {
                HttpStatus denied = modelWriteDenied(request, requestPath, savedId, requestEntity.getBody());
                if (denied != null) return ResponseEntity.status(denied).build();
            }
        }
        if (MODEL_FROM_TEMPLATE_PATH.matcher(requestPath).matches() && "POST".equalsIgnoreCase(request.getMethod())) {
            HttpStatus denied = !(request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE) instanceof PlatformAuthenticatedSession session)
                    ? HttpStatus.FORBIDDEN : requestedProjectDenied(session, requestEntity.getBody(), true);
            if (denied != null) return ResponseEntity.status(denied).build();
        }
        boolean creates = "POST".equalsIgnoreCase(request.getMethod())
                && (PROVIDER_BATCH.matcher(requestPath).matches() || MODEL_CONNECTION_CREATE_PATH.matcher(requestPath).matches()
                    || MODEL_FROM_TEMPLATE_PATH.matcher(requestPath).matches());
        var response = forward(modelServiceUrl, requestEntity, request, "MODEL_SERVICE_UNAVAILABLE");
        if (!creates || !response.getStatusCode().is2xxSuccessful()) return response;
        if (!(request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE)
                instanceof PlatformAuthenticatedSession actor)) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        try {
            var envelope = OBJECT_MAPPER.readTree(response.getBody());
            if (envelope == null) return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
            if (envelope.path("code").asInt(200) != 200) return response;
            var data = envelope.path("data");
            if (PROVIDER_BATCH.matcher(requestPath).matches()) {
                var created = data.path("created");
                if (!created.isArray()) return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
                for (var model : created) registerModel(actor, model);
            } else {
                registerModel(actor, data);
            }
        } catch (IOException | IllegalArgumentException malformed) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }
        return response;
    }

    private void registerModel(PlatformAuthenticatedSession actor, JsonNode model) {
        if (!model.path("id").isTextual()) throw new IllegalArgumentException("Missing created model ID");
        if (model.path("projectCode").asText("").isBlank()) {
            resources.register(actor, "MODEL", model.get("id").asText());
        }
    }

    private static boolean validConnectionModelTest(byte[] body) {
        if (body == null || body.length == 0 || body.length > 4096) return false;
        try {
            var value = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body);
            if (value == null || !value.isObject() || value.size() != 2) return false;
            var type = value.get("modelType");
            var name = value.get("modelName");
            return type != null && type.isTextual() && Set.of("LLM", "EMBEDDING", "RERANKER", "OCR", "TTS", "ASR").contains(type.asText())
                    && name != null && name.isTextual() && !name.asText().isBlank() && name.asText().length() <= 256;
        } catch (IOException invalid) {
            return false;
        }
    }

    private static boolean validConnectionModelCreate(byte[] body) {
        if (body == null || body.length == 0 || body.length > 4096) return false;
        try {
            var value = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body);
            if (value == null || !value.isObject() || value.size() != 3) return false;
            var type = value.get("modelType");
            var name = value.get("modelName");
            var title = value.get("name");
            return type != null && type.isTextual() && Set.of("LLM", "EMBEDDING", "RERANKER", "OCR", "TTS", "ASR").contains(type.asText())
                    && name != null && name.isTextual() && !name.asText().isBlank() && name.asText().length() <= 256
                    && title != null && title.isTextual() && !title.asText().isBlank() && title.asText().length() <= 128;
        } catch (IOException invalid) {
            return false;
        }
    }

    @PostMapping(path = MODEL_STREAM_PATH, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> modelStream(RequestEntity<byte[]> requestEntity,
                                                             HttpServletRequest request,
                                                             HttpServletResponse servletResponse) {
        byte[] body = requestEntity.getBody() == null ? new byte[0] : requestEntity.getBody();
        HttpStatus denied = modelChatDenied(request, body);
        if (denied != null) {
            return ResponseEntity.status(denied).build();
        }
        HttpRequest.Builder upstreamBuilder = HttpRequest.newBuilder()
                .uri(URI.create(modelServiceUrl + MODEL_STREAM_PATH))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        com.enterprise.ai.common.internalauth.ModelServiceRequestAuth.sign(modelServiceSecret,
                com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.CALLER_CONTROL,
                "POST", modelServiceUrl + MODEL_STREAM_PATH, body).forEach(upstreamBuilder::header);
        HttpRequest upstream = upstreamBuilder.build();
        servletResponse.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform");
        servletResponse.setHeader("X-Accel-Buffering", "no");
        StreamingResponseBody stream = output -> {
            try {
                HttpResponse<InputStream> response = streamClient.send(upstream, HttpResponse.BodyHandlers.ofInputStream());
                try (InputStream input = response.body()) {
                    copyFlushing(input, output);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        };
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).body(stream);
    }

    private HttpStatus modelWriteDenied(HttpServletRequest request, String path, String modelId, byte[] body) {
        if (!(request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE) instanceof PlatformAuthenticatedSession session)
                || modelScope == null) {
            return HttpStatus.FORBIDDEN;
        }
        ResponseEntity<?> scoped;
        try { scoped = modelScope.get(session, modelId); }
        catch (org.springframework.web.server.ResponseStatusException refused) {
            return refused.getStatusCode().is4xxClientError() ? HttpStatus.FORBIDDEN : HttpStatus.SERVICE_UNAVAILABLE;
        }
        if (scoped == null || !scoped.getStatusCode().is2xxSuccessful() || !(scoped.getBody() instanceof Map<?, ?> envelope)
                || !(envelope.get("data") instanceof Map<?, ?> model)) {
            return scoped != null && scoped.getStatusCode().is4xxClientError() ? HttpStatus.FORBIDDEN : HttpStatus.SERVICE_UNAVAILABLE;
        }
        if (model.get("projectCode") == null && resources.isRegistered("MODEL", modelId)) {
            boolean reuse = MODEL_CONNECTION_CREATE_PATH.matcher(path).matches()
                    || MODEL_CONNECTION_TEST_PATH.matcher(path).matches();
            try {
                if (body != null && body.length > 0) {
                    var changes = OBJECT_MAPPER.readTree(body);
                    if (changes == null || !changes.isObject()) return HttpStatus.BAD_REQUEST;
                    var project = changes.path("projectCode");
                    if (!(project.isMissingNode() || project.isNull() || project.isTextual() && project.asText().isBlank())) {
                        return HttpStatus.FORBIDDEN;
                    }
                    // A draft probe or edit can also point the saved connection at a different model.
                    for (String key : List.of("modelName", "provider")) {
                        var value = changes.get(key);
                        if (value == null || value.isNull()) continue;
                        if (!value.isTextual()) return HttpStatus.BAD_REQUEST;
                        if (!value.asText().isBlank() && !value.asText().trim().equals(model.get(key))) reuse = true;
                    }
                }
            } catch (IOException invalid) { return HttpStatus.BAD_REQUEST; }
            if (canManageModels(session, null)) return null;
            String action = path.endsWith("/archive") ? "DELETE" : "WRITE";
            if (!resources.allows(session, "MODEL", modelId, action)) return HttpStatus.FORBIDDEN;
            // Cloning creates a separately managed credential copy which outlives a collaborator's WRITE.
            if (reuse && !resources.allows(session, "MODEL", modelId, "MANAGE")) return HttpStatus.FORBIDDEN;
            return null;
        }
        if (!canManageModels(session, model.get("projectCode"))) return HttpStatus.FORBIDDEN;
        return requestedProjectDenied(session, body, false);
    }

    private static String draftInstanceId(byte[] body) {
        if (body == null || body.length == 0) return "";
        try {
            var draft = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body);
            if (draft == null || !draft.isObject()) return null;
            var id = draft.get("id");
            if (id == null || id.isNull() || (id.isTextual() && id.asText().isBlank())) return "";
            return id.isTextual() && id.asText().trim().matches("[A-Za-z0-9_-]{1,64}") ? id.asText().trim() : null;
        } catch (IOException invalid) {
            return null;
        }
    }

    private HttpStatus requestedProjectDenied(PlatformAuthenticatedSession session, byte[] body, boolean creating) {
        com.fasterxml.jackson.databind.JsonNode requested = null;
        if (body != null && body.length > 0) {
            try { requested = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body); }
            catch (IOException invalid) { return HttpStatus.BAD_REQUEST; }
        }
        if (requested == null || !requested.has("projectCode")) {
            return creating && !resources.canCreate(session, "MODEL") ? HttpStatus.FORBIDDEN : null;
        }
        var target = requested.get("projectCode");
        if (!target.isNull() && !target.isTextual()) return HttpStatus.BAD_REQUEST;
        if (creating && target.asText("").isBlank()) return resources.canCreate(session,"MODEL") ? null : HttpStatus.FORBIDDEN;
        return canManageModels(session, target.isNull() ? null : target.asText()) ? null : HttpStatus.FORBIDDEN;
    }

    private HttpStatus modelChatDenied(HttpServletRequest request, byte[] body) {
        if (request == null
                || !(request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE) instanceof PlatformAuthenticatedSession session)
                || modelScope == null) {
            return HttpStatus.FORBIDDEN;
        }
        List<String> targetInstanceIds = extractChatModelInstanceIds(body);
        if (targetInstanceIds == null || targetInstanceIds.isEmpty()) {
            return HttpStatus.BAD_REQUEST;
        }
        for (String modelInstanceId : targetInstanceIds) {
            HttpStatus denied = modelReadDenied(session, modelInstanceId, true);
            if (denied != null) {
                return denied;
            }
        }
        return null;
    }

    private HttpStatus modelReadDenied(PlatformAuthenticatedSession session, String modelId, boolean use) {
        if (resources.allows(session, "MODEL", modelId, use ? "USE" : "READ")) return null;
        ResponseEntity<?> scoped;
        try {
            scoped = modelScope.get(session, modelId);
        } catch (org.springframework.web.server.ResponseStatusException refused) {
            return refused.getStatusCode().is4xxClientError() ? HttpStatus.FORBIDDEN : HttpStatus.SERVICE_UNAVAILABLE;
        }
        if (scoped == null || !scoped.getStatusCode().is2xxSuccessful()
                || !(scoped.getBody() instanceof Map<?, ?> envelope)
                || !(envelope.get("data") instanceof Map<?, ?> model)) {
            return scoped != null && scoped.getStatusCode().is4xxClientError()
                    ? HttpStatus.FORBIDDEN : HttpStatus.SERVICE_UNAVAILABLE;
        }
        return canReadModels(session, model.get("projectCode")) ? null : HttpStatus.FORBIDDEN;
    }

    private static List<String> extractChatModelInstanceIds(byte[] body) {
        if (body == null || body.length == 0) {
            return null;
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(body);
            if (root == null || !root.isObject()) {
                return null;
            }
            JsonNode primary = root.get("modelInstanceId");
            if (primary == null || !primary.isTextual() || primary.asText().isBlank()) {
                return null;
            }
            String primaryId = primary.asText().trim();
            if (primaryId.length() > 128) {
                return null;
            }
            Set<String> ids = new LinkedHashSet<>();
            ids.add(primaryId);
            JsonNode fallbacks = root.get("fallbackModelInstanceIds");
            if (fallbacks != null && !fallbacks.isNull()) {
                if (!fallbacks.isArray() || fallbacks.size() > 32) {
                    return null;
                }
                for (JsonNode item : fallbacks) {
                    if (item == null || !item.isTextual() || item.asText().isBlank()
                            || item.asText().trim().length() > 128) {
                        return null;
                    }
                    ids.add(item.asText().trim());
                }
            }
            return new ArrayList<>(ids);
        } catch (IOException invalid) {
            return null;
        }
    }

    private static boolean hasGlobalModelReadOrManage(PlatformAuthenticatedSession session) {
        return session.permissions().contains(PlatformPermissions.ALL)
                || session.hasGlobalPermission(PlatformPermissions.MODEL_READ)
                || session.hasGlobalPermission(PlatformPermissions.MODEL_MANAGE);
    }

    private static boolean canReadModels(PlatformAuthenticatedSession session, Object projectCode) {
        if (session.permissions().contains(PlatformPermissions.ALL)) {
            return true;
        }
        String project = projectCode instanceof String text && !text.isBlank() ? text.trim() : null;
        return project == null
                ? session.hasGlobalPermission(PlatformPermissions.MODEL_READ)
                || session.hasGlobalPermission(PlatformPermissions.MODEL_MANAGE)
                : session.hasResourcePermission(PlatformPermissions.MODEL_READ, "PROJECT", null, project)
                || session.hasResourcePermission(PlatformPermissions.MODEL_MANAGE, "PROJECT", null, project);
    }

    private static boolean canManageModels(PlatformAuthenticatedSession session, Object projectCode) {
        if (session.permissions().contains(PlatformPermissions.ALL)) {
            return true;
        }
        String project = projectCode instanceof String text && !text.isBlank() ? text.trim() : null;
        return project == null
                ? session.hasGlobalPermission(PlatformPermissions.MODEL_MANAGE)
                : session.hasResourcePermission(PlatformPermissions.MODEL_MANAGE, "PROJECT", null, project);
    }

    /** Model console call for trusted in-process platform adapters, which authorize the exact instance first. */
    ResponseEntity<byte[]> modelSend(HttpMethod method, String path, byte[] body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        signModelHeaders(headers, method.name(), modelServiceUrl + path, body);
        try {
            return restTemplate.exchange(URI.create(modelServiceUrl + path), method,
                    new HttpEntity<>(body == null ? new byte[0] : body, headers), byte[].class);
        } catch (RestClientResponseException ex) {
            return ResponseEntity.status(ex.getStatusCode()).body(ex.getResponseBodyAsByteArray());
        } catch (ResourceAccessException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

    @Autowired
    void setModelScope(McpPlatformModelCatalogPort modelScope) {
        this.modelScope = modelScope;
    }

    private ResponseEntity<byte[]> forward(String baseUrl, RequestEntity<byte[]> requestEntity,
                                           HttpServletRequest request, String unavailableCode) {
        URI target = ConsoleProxyTarget.from(baseUrl, request);
        HttpHeaders headers = forwardHeaders(requestEntity.getHeaders());
        signModelHeaders(headers, requestEntity.getMethod().name(), target.toString(), requestEntity.getBody());
        HttpEntity<byte[]> entity = new HttpEntity<>(requestEntity.getBody(), headers);
        try {
            ResponseEntity<byte[]> response = restTemplate.exchange(target, requestEntity.getMethod(), entity, byte[].class);
            return ResponseEntity.status(response.getStatusCode())
                    .headers(forwardHeaders(response.getHeaders()))
                    .body(response.getBody());
        } catch (RestClientResponseException ex) {
            return ResponseEntity.status(ex.getStatusCode())
                    .headers(forwardHeaders(ex.getResponseHeaders()))
                    .body(ex.getResponseBodyAsByteArray());
        } catch (ResourceAccessException ex) {
            String body = "{\"code\":\"" + unavailableCode + "\",\"message\":\"服务暂不可用，请稍后重试\"}";
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void signModelHeaders(HttpHeaders headers, String method, String target, byte[] body) {
        com.enterprise.ai.common.internalauth.ModelServiceRequestAuth.sign(modelServiceSecret,
                com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.CALLER_CONTROL,
                method, target, body).forEach(headers::set);
    }

    static HttpHeaders forwardHeaders(HttpHeaders source) {
        HttpHeaders headers = new HttpHeaders();
        if (source != null) {
            source.forEach((name, values) -> {
                if (DROPPED_HEADERS.stream().noneMatch(dropped -> dropped.equalsIgnoreCase(name))) {
                    headers.put(name, values);
                }
            });
        }
        return headers;
    }

    private static void copyFlushing(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[4096];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
            output.flush();
        }
    }

    private static String normalizeBaseUrl(String value, String fallback) {
        String trimmed = value == null ? "" : value.trim();
        if (!StringUtils.hasText(trimmed)) {
            return fallback;
        }
        return trimmed.replaceAll("/+$", "");
    }
}
