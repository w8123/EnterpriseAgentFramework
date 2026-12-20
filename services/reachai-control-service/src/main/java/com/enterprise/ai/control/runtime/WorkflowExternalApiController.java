package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.net.EgressIpPolicy;
import com.enterprise.ai.control.client.knowledge.KnowledgeWorkflowFileClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Public Control boundary for external callers invoking a single Workflow with
 * {@code workflowId} in the URL path and the workflow's API secret in HTTP headers
 * ({@code Authorization: Bearer <secret>} or {@code X-Workflow-Secret: <secret>}).
 */
@RestController
@RequestMapping("/api/v1/workflows/{workflowId}")
public class WorkflowExternalApiController {

    public static final String SECRET_HEADER = "X-Workflow-Secret";
    private static final String PRINCIPAL_PREFIX = "wf-api:";
    private static final int MAX_BODY_BYTES = 262_144;
    private static final String EXECUTION_ID_PATTERN = "[A-Za-z0-9_-]{4,96}";

    private static final Set<String> RUN_ALLOWED_FIELDS = Set.of(
            "versionId", "message", "inputs", "timeoutMs",
            "idempotencyKey", "businessKey", "callbackUrl", "callbackSecret", "webhookFormat", "conversationId");

    private final WorkflowExternalApiAccessService accessService;
    private final InternalServiceAuthSigner signer;
    private final RuntimeProxyClient runtime;
    private final RuntimeAgentStreamProxy streamProxy;
    private final PlatformAuthAuditService audit;
    private final ObjectMapper json;
    private final WorkflowExternalApiRateLimiter rateLimiter;
    private KnowledgeWorkflowFileClient workflowFileClient;
    private HostResolver hostResolver = InetAddress::getAllByName;

    @FunctionalInterface
    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    void setHostResolver(HostResolver hostResolver) {
        this.hostResolver = hostResolver == null ? InetAddress::getAllByName : hostResolver;
    }

    @Autowired
    public WorkflowExternalApiController(WorkflowExternalApiAccessService accessService,
                                         InternalServiceAuthSigner signer,
                                         RuntimeProxyClient runtime,
                                         RuntimeAgentStreamProxy streamProxy,
                                         PlatformAuthAuditService audit,
                                         ObjectMapper json,
                                         WorkflowExternalApiRateLimiter rateLimiter) {
        this.accessService = accessService;
        this.signer = signer;
        this.runtime = runtime;
        this.streamProxy = streamProxy;
        this.audit = audit;
        this.json = json;
        this.rateLimiter = rateLimiter == null ? WorkflowExternalApiRateLimiter.unlimited() : rateLimiter;
    }

    @Autowired(required = false)
    public void setWorkflowFileClient(KnowledgeWorkflowFileClient workflowFileClient) {
        this.workflowFileClient = workflowFileClient;
    }

    public WorkflowExternalApiController(WorkflowExternalApiAccessService accessService,
                                         InternalServiceAuthSigner signer,
                                         RuntimeProxyClient runtime,
                                         RuntimeAgentStreamProxy streamProxy,
                                         PlatformAuthAuditService audit,
                                         ObjectMapper json) {
        this(accessService, signer, runtime, streamProxy, audit, json, WorkflowExternalApiRateLimiter.unlimited());
    }

    @PostMapping(value = "/files/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResult<Object>> uploadFile(HttpServletRequest request,
                                                        @PathVariable String workflowId,
                                                        @RequestPart("file") MultipartFile file) throws IOException {
        rejectQueryString(request);
        WorkflowExternalApiAccessService.VerifiedAccess access = authenticate(request, workflowId);
        enforceRateLimit(access);
        if (workflowFileClient == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "文件上传存储服务暂不可用");
        }
        if (file == null || file.isEmpty()) {
            throw invalid("上传文件不能为空");
        }
        if (file.getSize() > 12 * 1024 * 1024L) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "上传文件超过 12MB 上限");
        }
        String base64 = java.util.Base64.getEncoder().encodeToString(file.getBytes());
        recordAudit(access, "FILE_UPLOAD", access.workflowId());
        try {
            ApiResult<Map<String, Object>> uploaded = workflowFileClient.upload(
                    new KnowledgeWorkflowFileClient.UploadRequest(
                            access.workflowId(),
                            file.getOriginalFilename(),
                            file.getContentType(),
                            base64));
            if (uploaded == null || uploaded.getCode() != 200 || uploaded.getData() == null) {
                String msg = uploaded != null && StringUtils.hasText(uploaded.getMessage())
                        ? uploaded.getMessage() : "文件上传失败";
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .cacheControl(CacheControl.noStore())
                        .body(ApiResult.fail(400, msg));
            }
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(uploaded.getData()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    @GetMapping("/parameters")
    public ResponseEntity<ApiResult<Object>> getParameters(HttpServletRequest request,
                                                           @PathVariable String workflowId) {
        rejectQueryString(request);
        WorkflowExternalApiAccessService.VerifiedAccess access = authenticate(request, workflowId);
        String path = "/internal/runtime/external-workflows/" + access.workflowId() + "/parameters";
        Map<String, String> headers = signRuntime("GET", path, access, new byte[0]);
        try {
            ResponseEntity<Object> upstream = runtime.getExternalWorkflowParameters(access.workflowId(), headers);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    @PostMapping("/run")
    public ResponseEntity<ApiResult<Object>> run(HttpServletRequest request,
                                                 @PathVariable String workflowId) throws IOException {
        rejectQueryString(request);
        WorkflowExternalApiAccessService.VerifiedAccess access = authenticate(request, workflowId);
        enforceRateLimit(access);
        Map<String, Object> runtimeBody = buildRunPayload(readBody(request));
        recordAudit(access, "RUN", access.workflowId());
        String path = "/internal/runtime/external-workflows/" + access.workflowId() + "/run";
        return forwardJson(path, "POST", access, runtimeBody,
                (headers, exactBody) -> runtime.runExternalWorkflow(access.workflowId(), headers, exactBody));
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> stream(HttpServletRequest request,
                                                        @PathVariable String workflowId) throws IOException {
        rejectQueryString(request);
        WorkflowExternalApiAccessService.VerifiedAccess access = authenticate(request, workflowId);
        enforceRateLimit(access);
        Map<String, Object> runtimeBody = buildRunPayload(readBody(request));
        recordAudit(access, "STREAM", access.workflowId());
        byte[] exactBody = json.writeValueAsBytes(runtimeBody);
        String streamPath = RuntimeAgentStreamProxy.externalWorkflowStreamPath(access.workflowId());
        Map<String, String> signedHeaders = signRuntime("POST", streamPath, access, exactBody);
        StreamingResponseBody stream = outputStream ->
                streamProxy.streamSignedExternalWorkflow(access.workflowId(), exactBody, signedHeaders, outputStream);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(stream);
    }

    @PostMapping("/start")
    public ResponseEntity<ApiResult<Object>> start(HttpServletRequest request,
                                                   @PathVariable String workflowId) throws IOException {
        rejectQueryString(request);
        WorkflowExternalApiAccessService.VerifiedAccess access = authenticate(request, workflowId);
        enforceRateLimit(access);
        Map<String, Object> runtimeBody = buildRunPayload(readBody(request));
        recordAudit(access, "START", access.workflowId());
        String path = "/internal/runtime/external-workflows/" + access.workflowId() + "/start";
        return forwardJson(path, "POST", access, runtimeBody,
                (headers, exactBody) -> runtime.startExternalWorkflow(access.workflowId(), headers, exactBody));
    }

    @GetMapping("/executions/{executionId}")
    public ResponseEntity<ApiResult<Object>> getExecution(HttpServletRequest request,
                                                          @PathVariable String workflowId,
                                                          @PathVariable String executionId) {
        rejectQueryString(request);
        String execId = validateExecutionId(executionId);
        WorkflowExternalApiAccessService.VerifiedAccess access = authenticate(request, workflowId);
        String path = "/internal/runtime/external-workflows/" + access.workflowId() + "/executions/" + execId;
        Map<String, String> headers = signRuntime("GET", path, access, new byte[0]);
        try {
            ResponseEntity<Object> upstream = runtime.getExternalWorkflowExecution(access.workflowId(), execId, headers);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    @GetMapping("/executions/{executionId}/trace")
    public ResponseEntity<ApiResult<Object>> getExecutionTrace(HttpServletRequest request,
                                                               @PathVariable String workflowId,
                                                               @PathVariable String executionId) {
        rejectQueryString(request);
        String execId = validateExecutionId(executionId);
        WorkflowExternalApiAccessService.VerifiedAccess access = authenticate(request, workflowId);
        String path = "/internal/runtime/external-workflows/" + access.workflowId() + "/executions/" + execId + "/trace";
        Map<String, String> headers = signRuntime("GET", path, access, new byte[0]);
        try {
            ResponseEntity<Object> upstream = runtime.getExternalWorkflowExecutionTrace(access.workflowId(), execId, headers);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    @PostMapping("/executions/{executionId}/cancel")
    public ResponseEntity<ApiResult<Object>> cancelExecution(HttpServletRequest request,
                                                             @PathVariable String workflowId,
                                                             @PathVariable String executionId) {
        rejectQueryString(request);
        String execId = validateExecutionId(executionId);
        WorkflowExternalApiAccessService.VerifiedAccess access = authenticate(request, workflowId);
        recordAudit(access, "CANCEL", execId);
        String path = "/internal/runtime/external-workflows/" + access.workflowId() + "/executions/" + execId + "/cancel";
        Map<String, String> headers = signRuntime("POST", path, access, new byte[0]);
        try {
            ResponseEntity<Object> upstream = runtime.cancelExternalWorkflowExecution(access.workflowId(), execId, headers);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResult<Object>> handleStatusException(ResponseStatusException ex) {
        int status = ex.getStatusCode().value();
        String message = StringUtils.hasText(ex.getReason()) ? ex.getReason() : "Request failed";
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.fail(status, message));
    }

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<ApiResult<Object>> handleRateLimitException(RateLimitExceededException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.retryAfterSeconds()))
                .header("X-RateLimit-Limit", String.valueOf(ex.limit()))
                .header("X-RateLimit-Remaining", "0")
                .body(ApiResult.fail(429, "工作流外部 API 调用频率超限，请在 " + ex.retryAfterSeconds() + " 秒后重试"));
    }

    private void enforceRateLimit(WorkflowExternalApiAccessService.VerifiedAccess access) {
        String bucket = StringUtils.hasText(access.keyId())
                ? access.workflowId() + ":key:" + access.keyId()
                : access.workflowId();
        WorkflowExternalApiRateLimiter.Decision decision =
                rateLimiter.tryAcquire(bucket, access.rateLimitPerMinute());
        if (!decision.allowed()) {
            throw new RateLimitExceededException(decision.limit(), decision.retryAfterSeconds());
        }
    }

    static final class RateLimitExceededException extends RuntimeException {
        private final int limit;
        private final long retryAfterSeconds;

        RateLimitExceededException(int limit, long retryAfterSeconds) {
            super("Rate limit exceeded");
            this.limit = limit;
            this.retryAfterSeconds = retryAfterSeconds;
        }

        int limit() {
            return limit;
        }

        long retryAfterSeconds() {
            return retryAfterSeconds;
        }
    }

    private WorkflowExternalApiAccessService.VerifiedAccess authenticate(HttpServletRequest request, String workflowId) {
        String secret = extractSecretFromHeaders(request);
        return accessService.authenticate(workflowId, secret);
    }

    private static String extractSecretFromHeaders(HttpServletRequest request) {
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        String customHeader = request.getHeader(SECRET_HEADER);
        String bearerToken = null;
        if (StringUtils.hasText(authHeader)) {
            String trimmed = authHeader.trim();
            if (trimmed.length() < 7 || !trimmed.substring(0, 7).toLowerCase(Locale.ROOT).equals("bearer ")) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "工作流 ID 或访问秘钥无效");
            }
            bearerToken = trimmed.substring(7).trim();
            if (bearerToken.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "工作流 ID 或访问秘钥无效");
            }
        }
        String customToken = StringUtils.hasText(customHeader) ? customHeader.trim() : null;
        if (bearerToken != null && customToken != null) {
            if (!MessageDigest.isEqual(
                    bearerToken.getBytes(StandardCharsets.UTF_8),
                    customToken.getBytes(StandardCharsets.UTF_8))) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "工作流 ID 或访问秘钥无效");
            }
            return bearerToken;
        }
        if (bearerToken != null) {
            return bearerToken;
        }
        if (customToken != null) {
            return customToken;
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请通过 Authorization: Bearer 或 X-Workflow-Secret 请求头提供访问秘钥");
    }

    private static void rejectQueryString(HttpServletRequest request) {
        if (StringUtils.hasText(request.getQueryString())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "外部工作流 API 不接受 URL 查询参数，请通过请求头传递秘钥、通过 JSON 请求体传递输入");
        }
    }

    private Map<String, Object> buildRunPayload(byte[] body) {
        if (body == null || body.length == 0) {
            return new LinkedHashMap<>();
        }
        JsonNode input = parseAllowedObject(body, RUN_ALLOWED_FIELDS);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        if (input.has("versionId") && !input.get("versionId").isNull()) {
            if (!input.get("versionId").isIntegralNumber() || input.get("versionId").longValue() <= 0) {
                throw invalid("versionId must be a positive integer");
            }
            runtimeBody.put("versionId", input.get("versionId").longValue());
        }
        copyOptionalText(input, "message", runtimeBody, 32_000);
        copyOptionalText(input, "idempotencyKey", runtimeBody, 128);
        copyOptionalText(input, "businessKey", runtimeBody, 128);
        copyOptionalText(input, "callbackUrl", runtimeBody, 2_048);
        if (runtimeBody.get("callbackUrl") instanceof String callbackUrl) {
            validatePublicCallbackUrl(callbackUrl);
        }
        copyOptionalText(input, "callbackSecret", runtimeBody, 256);
        copyOptionalText(input, "webhookFormat", runtimeBody, 32);
        copyOptionalText(input, "conversationId", runtimeBody, 60);
        if (input.has("timeoutMs") && !input.get("timeoutMs").isNull()) {
            if (!input.get("timeoutMs").isIntegralNumber() || input.get("timeoutMs").longValue() <= 0) {
                throw invalid("timeoutMs must be positive");
            }
            runtimeBody.put("timeoutMs", input.get("timeoutMs").longValue());
        }
        if (input.has("inputs") && !input.get("inputs").isNull()) {
            if (!input.get("inputs").isObject()) {
                throw invalid("inputs must be a JSON object");
            }
            runtimeBody.put("inputs", json.convertValue(input.get("inputs"), Map.class));
        }
        return runtimeBody;
    }

    @FunctionalInterface
    private interface RuntimeCall {
        ResponseEntity<Object> execute(Map<String, String> headers, byte[] exactBody);
    }

    private ResponseEntity<ApiResult<Object>> forwardJson(String path,
                                                          String method,
                                                          WorkflowExternalApiAccessService.VerifiedAccess access,
                                                          Map<String, Object> payload,
                                                          RuntimeCall call) throws IOException {
        byte[] exactBody = json.writeValueAsBytes(payload);
        Map<String, String> headers = signRuntime(method, path, access, exactBody);
        try {
            ResponseEntity<Object> upstream = call.execute(headers, exactBody);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    private ResponseEntity<ApiResult<Object>> mapRuntimeFailure(FeignException ex) {
        int status = ex.status() > 0 ? ex.status() : 502;
        String message = "Workflow execution failed";
        try {
            JsonNode err = json.readTree(ex.contentUTF8());
            if (err != null && err.hasNonNull("message")) {
                message = err.get("message").asText();
            } else if (err != null && err.hasNonNull("code")) {
                message = err.get("code").asText();
            }
        } catch (Exception ignored) {
            // Keep safe message.
        }
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.fail(status, message));
    }

    private Map<String, String> signRuntime(String method,
                                            String path,
                                            WorkflowExternalApiAccessService.VerifiedAccess access,
                                            byte[] exactBody) {
        String tenantId = StringUtils.hasText(access.projectCode()) ? access.projectCode() : "__global__";
        return signer.sign(method, path,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY,
                tenantId,
                PRINCIPAL_PREFIX + access.workflowId(),
                exactBody);
    }

    private static byte[] readBody(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Request body exceeds maximum size");
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Request body exceeds maximum size");
        }
        String trimmed = new String(body, StandardCharsets.UTF_8).trim();
        return trimmed.isEmpty() ? new byte[0] : body;
    }

    private JsonNode parseAllowedObject(byte[] body, Set<String> allowedFields) {
        try {
            JsonNode node = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
            if (node == null || !node.isObject()) {
                throw invalid("JSON object body is required");
            }
            var names = node.fieldNames();
            while (names.hasNext()) {
                String field = names.next();
                if (!allowedFields.contains(field)) {
                    throw invalid("Unsupported field in workflow execution request: " + field);
                }
            }
            return node;
        } catch (IOException malformed) {
            throw invalid("Malformed JSON request body");
        }
    }

    private static void copyOptionalText(JsonNode input, String field, Map<String, Object> target, int maxLength) {
        if (!input.has(field) || input.get(field).isNull()) {
            return;
        }
        JsonNode node = input.get(field);
        if (!node.isTextual() || node.textValue().length() > maxLength) {
            throw invalid("Invalid field: " + field);
        }
        String text = node.textValue().trim();
        if (!text.isEmpty()) {
            target.put(field, text);
        }
    }

    private static String validateExecutionId(String executionId) {
        if (executionId == null || !executionId.matches(EXECUTION_ID_PATTERN)) {
            throw invalid("Invalid executionId");
        }
        return executionId;
    }

    private void recordAudit(WorkflowExternalApiAccessService.VerifiedAccess access,
                             String action,
                             String target) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("workflowId", access.workflowId());
        detail.put("secretVersion", access.secretVersion());
        if (StringUtils.hasText(access.keyId())) {
            detail.put("keyId", access.keyId());
        }
        if (StringUtils.hasText(access.projectCode())) {
            detail.put("projectCode", access.projectCode());
        }
        audit.record(null, "WORKFLOW_EXTERNAL_API_INVOKED", action, target, detail);
    }

    private void validatePublicCallbackUrl(String rawUrl) {
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (Exception ex) {
            throw invalid("Invalid callbackUrl");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            throw invalid("callbackUrl must use http or https");
        }
        if (StringUtils.hasText(uri.getUserInfo()) || !StringUtils.hasText(uri.getHost())) {
            throw invalid("callbackUrl must have a valid host without credentials");
        }
        if (uri.getPort() > 65535) {
            throw invalid("callbackUrl port is invalid");
        }
        String host = uri.getHost().trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        if ("localhost".equals(host)
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal")
                || EgressIpPolicy.isAlwaysDeniedHostLiteral(host)) {
            throw invalid("外部工作流 API 的 callbackUrl 禁止指向本机、内网或受保护元数据地址");
        }
        InetAddress[] addresses;
        try {
            addresses = hostResolver.resolve(host);
        } catch (UnknownHostException ex) {
            throw invalid("callbackUrl 主机名无法解析");
        }
        if (addresses == null || addresses.length == 0) {
            throw invalid("callbackUrl 主机名无法解析");
        }
        for (InetAddress address : addresses) {
            if (EgressIpPolicy.isAlwaysDeniedAddress(address)
                    || EgressIpPolicy.isPrivateOrLoopback(address)
                    || EgressIpPolicy.isDeniedLoopbackPlatformPort(uri, address)) {
                throw invalid("外部工作流 API 的 callbackUrl 禁止指向本机、内网或受保护元数据地址");
            }
        }
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
