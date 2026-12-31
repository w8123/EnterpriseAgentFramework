package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.client.knowledge.KnowledgeWorkflowFileClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService;
import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService.EmployeeOwner;
import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService.SystemOption;
import com.enterprise.ai.control.runtime.WorkflowExternalApiAccessService;
import com.enterprise.ai.control.runtime.WorkflowExternalApiAccessService.EnabledWorkflowAccess;
import com.enterprise.ai.control.runtime.WorkflowExternalApiRateLimiter;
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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 员工个人页（/my/ai-tools）工作流应用入口。
 *
 * <p>仅向已验证的员工个人页会话开放：该员工有权接入的业务系统（{@link AiToolConnectionService#options}）中，
 * 已开启对外应用开关（{@code control_workflow_api_access.enabled = 1}）且存在已发布 ACTIVE 版本的工作流。
 * 员工无需平台管理员账号，也无法访问未授权系统或未发布草稿。
 */
@RestController
@RequestMapping("/api/employee-portal/workflows")
public class EmployeePortalWorkflowController {

    private static final String PRINCIPAL_PREFIX = "wf-api:";
    private static final int MAX_BODY_BYTES = 262_144;
    private static final long MAX_UPLOAD_BYTES = 12L * 1024 * 1024;
    private static final int EMPLOYEE_WORKFLOW_RATE_LIMIT_PER_MIN = 30;
    private static final String WORKFLOW_ID_PATTERN = "[A-Za-z0-9._:-]{1,128}";
    private static final Set<String> RUN_ALLOWED_FIELDS = Set.of("inputs", "message", "conversationId");

    private final EmployeePortalSessionService sessions;
    private final AiToolConnectionService connectionService;
    private final WorkflowExternalApiAccessService accessService;
    private final InternalServiceAuthSigner signer;
    private final RuntimeProxyClient runtime;
    private final WorkflowExternalApiRateLimiter rateLimiter;
    private final PlatformAuthAuditService audit;
    private final ObjectMapper json;
    private KnowledgeWorkflowFileClient workflowFileClient;

    @Autowired
    public EmployeePortalWorkflowController(EmployeePortalSessionService sessions,
                                            AiToolConnectionService connectionService,
                                            WorkflowExternalApiAccessService accessService,
                                            InternalServiceAuthSigner signer,
                                            RuntimeProxyClient runtime,
                                            WorkflowExternalApiRateLimiter rateLimiter,
                                            PlatformAuthAuditService audit,
                                            ObjectMapper json) {
        this.sessions = sessions;
        this.connectionService = connectionService;
        this.accessService = accessService;
        this.signer = signer;
        this.runtime = runtime;
        this.rateLimiter = java.util.Objects.requireNonNull(rateLimiter);
        this.audit = audit;
        this.json = json;
    }

    @Autowired(required = false)
    public void setWorkflowFileClient(KnowledgeWorkflowFileClient workflowFileClient) {
        this.workflowFileClient = workflowFileClient;
    }

    @GetMapping
    public ResponseEntity<ApiResult<List<EmployeeWorkflowAppView>>> list(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        EmployeeOwner owner = requireEmployee(authorization);
        Map<String, String> systems = authorizedSystems(owner);
        if (systems.isEmpty()) {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(List.of()));
        }
        List<EnabledWorkflowAccess> enabled =
                accessService.listEnabledByProjectCodes(List.copyOf(systems.keySet()));
        if (enabled == null || enabled.isEmpty()) {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(List.of()));
        }
        List<EmployeeWorkflowAppView> apps = new ArrayList<>();
        for (EnabledWorkflowAccess access : enabled) {
            if (access == null || !StringUtils.hasText(access.workflowId())) {
                continue;
            }
            String wfId = access.workflowId().trim();
            String projectCode = access.projectCode();
            if (!StringUtils.hasText(projectCode) || !systems.containsKey(projectCode)) {
                continue;
            }
            EmployeeWorkflowAppView view = loadPublishedAppView(wfId, projectCode, systems.get(projectCode));
            if (view != null) {
                apps.add(view);
            }
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.ok(apps));
    }

    @GetMapping("/{workflowId}/parameters")
    public ResponseEntity<ApiResult<Object>> parameters(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable String workflowId) {
        EmployeeOwner owner = requireEmployee(authorization);
        EnabledWorkflowAccess access = authorizeWorkflow(owner, workflowId);
        String wfId = access.workflowId().trim();
        String path = "/internal/runtime/external-workflows/" + wfId + "/parameters";
        Map<String, String> headers = signRuntime("GET", path, access, new byte[0]);
        try {
            ResponseEntity<Object> upstream = runtime.getExternalWorkflowParameters(wfId, headers);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(upstream.getBody()));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    @PostMapping("/{workflowId}/run")
    public ResponseEntity<ApiResult<Object>> run(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable String workflowId,
            HttpServletRequest request) throws IOException {
        EmployeeOwner owner = requireEmployee(authorization);
        EnabledWorkflowAccess access = authorizeWorkflow(owner, workflowId);
        String wfId = access.workflowId().trim();
        enforceRateLimit(owner, wfId);
        PreparedRunPayload prepared = buildRunPayload(owner, readBody(request));
        recordAudit(owner, access, "RUN");
        String path = "/internal/runtime/external-workflows/" + wfId + "/run";
        byte[] exactBody = json.writeValueAsBytes(prepared.runtimeBody());
        Map<String, String> headers = signRuntime("POST", path, access, exactBody);
        try {
            ResponseEntity<Object> upstream = runtime.runExternalWorkflow(wfId, headers, exactBody);
            Object responseBody = rewriteConversationIdInResponse(
                    upstream.getBody(), prepared.clientConversationId());
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(responseBody));
        } catch (FeignException ex) {
            return mapRuntimeFailure(ex);
        }
    }

    @PostMapping(value = "/{workflowId}/files/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResult<Object>> uploadFile(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable String workflowId,
            @RequestPart("file") MultipartFile file) throws IOException {
        EmployeeOwner owner = requireEmployee(authorization);
        EnabledWorkflowAccess access = authorizeWorkflow(owner, workflowId);
        String wfId = access.workflowId().trim();
        enforceRateLimit(owner, wfId);
        if (workflowFileClient == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "文件上传存储服务暂不可用");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传文件不能为空");
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "上传文件超过 12MB 上限");
        }
        recordAudit(owner, access, "FILE_UPLOAD");
        String base64 = Base64.getEncoder().encodeToString(file.getBytes());
        try {
            ApiResult<Map<String, Object>> uploaded = workflowFileClient.upload(
                    new KnowledgeWorkflowFileClient.UploadRequest(
                            wfId,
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

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResult<Object>> handleStatusException(ResponseStatusException ex) {
        int status = ex.getStatusCode().value();
        String message = StringUtils.hasText(ex.getReason()) ? ex.getReason() : "请求失败";
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.fail(status, message));
    }

    private EmployeeOwner requireEmployee(String authorization) {
        EmployeeOwner owner = sessions.resolve(bearer(authorization)).orElse(null);
        if (owner == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "登录已过期，请回到业务系统的 AI 对话面板重新打开");
        }
        return owner;
    }

    private Map<String, String> authorizedSystems(EmployeeOwner owner) {
        Map<String, String> systems = new LinkedHashMap<>();
        List<SystemOption> options = connectionService.options(owner);
        if (options != null) {
            for (SystemOption option : options) {
                if (option != null && StringUtils.hasText(option.projectCode())) {
                    systems.put(option.projectCode().trim(),
                            StringUtils.hasText(option.name()) ? option.name().trim() : option.projectCode().trim());
                }
            }
        }
        return systems;
    }

    private EnabledWorkflowAccess authorizeWorkflow(EmployeeOwner owner, String rawWorkflowId) {
        if (!StringUtils.hasText(rawWorkflowId) || !rawWorkflowId.trim().matches(WORKFLOW_ID_PATTERN)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "工作流 ID 无效");
        }
        String wfId = rawWorkflowId.trim();
        EnabledWorkflowAccess access = accessService.findEnabledWorkflow(wfId).orElse(null);
        if (access == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该工作流应用未开放或已下线");
        }
        Map<String, String> systems = authorizedSystems(owner);
        if (!StringUtils.hasText(access.projectCode()) || !systems.containsKey(access.projectCode().trim())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "你没有该业务系统工作流应用的访问权限");
        }
        return access;
    }

    private EmployeeWorkflowAppView loadPublishedAppView(String wfId, String projectCode, String systemName) {
        EnabledWorkflowAccess stub = new EnabledWorkflowAccess(wfId, null, projectCode);
        String path = "/internal/runtime/external-workflows/" + wfId + "/parameters";
        Map<String, String> headers = signRuntime("GET", path, stub, new byte[0]);
        try {
            ResponseEntity<Object> response = runtime.getExternalWorkflowParameters(wfId, headers);
            if (!response.getStatusCode().is2xxSuccessful() || !(response.getBody() instanceof Map<?, ?> body)) {
                return null;
            }
            String name = stringOrNull(body.get("workflowName"));
            if (!StringUtils.hasText(name)) {
                name = stringOrNull(body.get("workflowCode"));
            }
            if (!StringUtils.hasText(name)) {
                name = wfId;
            }
            Long versionId = body.get("versionId") instanceof Number num ? num.longValue() : null;
            String version = stringOrNull(body.get("version"));
            String description = stringOrNull(body.get("description"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> fields = body.get("fields") instanceof List<?> list
                    ? (List<Map<String, Object>>) list
                    : List.of();
            @SuppressWarnings("unchecked")
            Map<String, Object> inputSchema = body.get("inputSchema") instanceof Map<?, ?> schema
                    ? (Map<String, Object>) schema
                    : Map.of();
            return new EmployeeWorkflowAppView(
                    wfId,
                    projectCode,
                    systemName,
                    name,
                    description,
                    versionId,
                    version,
                    fields,
                    inputSchema);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private void enforceRateLimit(EmployeeOwner owner, String workflowId) {
        String bucket = "emp:" + owner.projectCode() + ":" + owner.externalUserId() + ":" + workflowId;
        WorkflowExternalApiRateLimiter.Decision decision =
                rateLimiter.tryAcquire(bucket, EMPLOYEE_WORKFLOW_RATE_LIMIT_PER_MIN);
        if (!decision.allowed()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "操作过于频繁，请在 " + decision.retryAfterSeconds() + " 秒后重试");
        }
    }

    private PreparedRunPayload buildRunPayload(EmployeeOwner owner, byte[] body) {
        if (body == null || body.length == 0) {
            return new PreparedRunPayload(new LinkedHashMap<>(), null);
        }
        JsonNode input;
        try {
            input = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体必须是合法 JSON 对象");
        }
        if (input == null || !input.isObject()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体必须是 JSON 对象");
        }
        var names = input.fieldNames();
        while (names.hasNext()) {
            String field = names.next();
            if (!RUN_ALLOWED_FIELDS.contains(field)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的请求字段: " + field);
            }
        }
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        String clientConversationId = null;
        if (input.has("message") && !input.get("message").isNull()) {
            if (!input.get("message").isTextual()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "message 必须是字符串");
            }
            String text = input.get("message").textValue().trim();
            if (text.length() > 32_000) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "message 长度超过上限");
            }
            if (!text.isEmpty()) {
                runtimeBody.put("message", text);
            }
        }
        if (input.has("conversationId") && !input.get("conversationId").isNull()) {
            if (!input.get("conversationId").isTextual()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "conversationId 必须是字符串");
            }
            String convId = input.get("conversationId").textValue().trim();
            if (!convId.isEmpty()) {
                if (!convId.matches("[A-Za-z0-9._:-]{1,60}")) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "conversationId 格式不合法");
                }
                clientConversationId = convId;
                runtimeBody.put("conversationId", deriveRuntimeConversationId(owner, convId));
            }
        }
        if (input.has("inputs") && !input.get("inputs").isNull()) {
            if (!input.get("inputs").isObject()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "inputs 必须是 JSON 对象");
            }
            runtimeBody.put("inputs", json.convertValue(input.get("inputs"), Map.class));
        }
        return new PreparedRunPayload(runtimeBody, clientConversationId);
    }

    static String deriveRuntimeConversationId(EmployeeOwner owner, String clientConvId) {
        String tenantId = owner == null || owner.tenantId() == null ? "" : owner.tenantId();
        String projectCode = owner == null || owner.projectCode() == null ? "" : owner.projectCode();
        String externalUserId = owner == null || owner.externalUserId() == null ? "" : owner.externalUserId();
        String raw = tenantId + "|" + projectCode + "|" + externalUserId + "|" + clientConvId;
        return "emp_" + sha256Hex(raw).substring(0, 48);
    }

    private static Object rewriteConversationIdInResponse(Object body, String clientConversationId) {
        if (!(body instanceof Map<?, ?> map)) {
            return body;
        }
        if (!map.containsKey("conversationId") && clientConversationId == null) {
            return body;
        }
        Map<String, Object> rewritten = new LinkedHashMap<>();
        map.forEach((k, v) -> {
            if (k != null) {
                rewritten.put(String.valueOf(k), v);
            }
        });
        if (clientConversationId != null && rewritten.containsKey("conversationId")) {
            rewritten.put("conversationId", clientConversationId);
        } else if (clientConversationId == null
                && rewritten.get("conversationId") instanceof String internalConv
                && internalConv.startsWith("emp_")) {
            rewritten.remove("conversationId");
        }
        return rewritten;
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private record PreparedRunPayload(
            Map<String, Object> runtimeBody,
            String clientConversationId) {
    }

    private static byte[] readBody(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "请求体超过大小限制");
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "请求体超过大小限制");
        }
        String trimmed = new String(body, StandardCharsets.UTF_8).trim();
        return trimmed.isEmpty() ? new byte[0] : body;
    }

    private Map<String, String> signRuntime(String method,
                                            String path,
                                            EnabledWorkflowAccess access,
                                            byte[] exactBody) {
        if (!StringUtils.hasText(access.projectCode())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "工作流未绑定授权项目");
        }
        String tenantId = access.projectCode().trim();
        return signer.sign(method, path,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY,
                tenantId,
                PRINCIPAL_PREFIX + access.workflowId().trim(),
                exactBody);
    }

    private void recordAudit(EmployeeOwner owner, EnabledWorkflowAccess access, String action) {
        if (audit == null) {
            return;
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("workflowId", access.workflowId());
        detail.put("projectCode", access.projectCode());
        detail.put("externalUserId", owner.externalUserId());
        if (StringUtils.hasText(owner.userName())) {
            detail.put("userName", owner.userName());
        }
        audit.record(null, "EMPLOYEE_PORTAL_WORKFLOW_RUN", action, access.workflowId(), detail);
    }

    private ResponseEntity<ApiResult<Object>> mapRuntimeFailure(FeignException ex) {
        int status = ex.status() > 0 ? ex.status() : 502;
        String message = "工作流执行失败，请稍后重试";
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

    private static String bearer(String authorization) {
        if (!StringUtils.hasText(authorization) || !authorization.startsWith("Bearer ")) {
            return null;
        }
        return authorization.substring("Bearer ".length()).trim();
    }

    private static String stringOrNull(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    public record EmployeeWorkflowAppView(
            String workflowId,
            String projectCode,
            String systemName,
            String name,
            String description,
            Long versionId,
            String version,
            List<Map<String, Object>> fields,
            Map<String, Object> inputSchema) {
    }
}
