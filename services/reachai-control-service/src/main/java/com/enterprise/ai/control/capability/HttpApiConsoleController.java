package com.enterprise.ai.control.capability;

import com.enterprise.ai.common.capability.HttpApiConsoleContracts;
import com.enterprise.ai.common.capability.HttpApiRequestPolicy;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Platform-session facade: Capability owns the API and Runtime owns its project connection and calls. */
@RestController
@RequiredArgsConstructor
public class HttpApiConsoleController {
    private static final String PROJECT = "PROJECT";
    private final CapabilityReviewGateway capability;
    private final RuntimeHttpApiConsoleGateway runtime;
    private final PlatformRequestAuthorization authorization;
    private final ControlToolAclDecisionService acl;
    private final ObjectMapper json;

    @GetMapping("/api/apis")
    public ResponseEntity<Object> list(HttpServletRequest request,
                                       @RequestParam Long projectId,
                                       @RequestParam(required = false) String environment,
                                       @RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) String method,
                                       @RequestParam(required = false) String sourceStatus,
                                       @RequestParam(defaultValue = "1") int current,
                                       @RequestParam(defaultValue = "20") int size) {
        PlatformAuthenticatedSession session = authorization.requirePermission(request, PlatformPermissions.PLATFORM_READ);
        if (projectId == null || projectId <= 0 || current <= 0 || size <= 0 || size > 100) {
            return error(HttpStatus.BAD_REQUEST, "HTTP_API_LIST_INVALID", "项目或分页条件无效");
        }
        CatalogReadAuthorization.rejectRetiredFilters(request);
        ResponseEntity<Object> raw = capability.listHttpApis(projectId, environment, keyword, method, sourceStatus,
                current, size, actor(session), CatalogReadAuthorization.body(session, projectId));
        ResponseEntity<Object> page = CatalogReadAuthorization.verifyResponse(request, projectId, raw, authorization);
        if (!page.getStatusCode().is2xxSuccessful()) return page;
        return validatedCatalog(page, projectId, CatalogReadAuthorization.projectCode(raw));
    }

    @GetMapping("/api/apis/{id}")
    public ResponseEntity<Object> detail(HttpServletRequest request, @PathVariable long id) {
        PlatformAuthenticatedSession session = authorization.requirePermission(request, PlatformPermissions.PLATFORM_READ);
        OwnerResolution resolved = owner(id, actor(session), CatalogReadAuthorization.resourceBody(session, PlatformPermissions.PLATFORM_READ));
        if (resolved.failure() != null) return resolved.failure();
        authorizeProject(request, PlatformPermissions.PLATFORM_READ, resolved.owner());
        return resolved.response();
    }

    @PostMapping("/api/apis/{id}/accept")
    public ResponseEntity<Object> accept(HttpServletRequest request, @PathVariable long id,
                                         @RequestBody(required = false) Map<String, Object> body) {
        PlatformAuthenticatedSession session = authorization.requirePermission(request, PlatformPermissions.PLATFORM_WRITE);
        if (body == null || !body.keySet().equals(Set.of("expectedSourceSetRevision"))
                || !(body.get("expectedSourceSetRevision") instanceof String revision)
                || !revision.matches("[a-f0-9]{64}")) {
            return error(HttpStatus.BAD_REQUEST, "HTTP_API_ACCEPT_INVALID", "接纳修订无效");
        }
        OwnerResolution resolved = owner(id, actor(session), CatalogReadAuthorization.resourceBody(session, PlatformPermissions.PLATFORM_WRITE));
        if (resolved.failure() != null) return resolved.failure();
        authorizeProject(request, PlatformPermissions.PLATFORM_WRITE, resolved.owner());
        return forward(capability.acceptHttpApi(id, revision, actor(session)));
    }

    @PostMapping("/api/apis/batch-accept")
    public ResponseEntity<Object> batchAccept(HttpServletRequest request,
                                              @RequestBody(required = false) Map<String, Object> body) {
        PlatformAuthenticatedSession session = authorization.requirePermission(request, PlatformPermissions.PLATFORM_WRITE);
        if (body == null || !Set.of("projectId", "environment", "method", "keyword", "apiIds", "readOnlyOnly", "limit")
                .containsAll(body.keySet())) {
            return error(HttpStatus.BAD_REQUEST, "HTTP_API_BATCH_ACCEPT_INVALID", "批量接纳请求格式无效");
        }
        Long projectId = batchProjectId(body);
        if (projectId == null) {
            return error(HttpStatus.BAD_REQUEST, "HTTP_API_BATCH_ACCEPT_INVALID", "项目编号无效");
        }
        ResponseEntity<Object> projectResp = capability.getProjectById(projectId, actor(session));
        if (projectResp == null || projectResp.getStatusCode().value() == 404) {
            return ResponseEntity.notFound().build();
        }
        if (!projectResp.getStatusCode().is2xxSuccessful() || !(projectResp.getBody() instanceof Map<?, ?> proj)
                || proj.containsKey("id") || !projectId.equals(batchProjectId(proj))
                || text(proj.get("projectCode")) == null) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "HTTP_API_OWNER_UNAVAILABLE", "项目归属暂不可用");
        }
        String projectCode = text(proj.get("projectCode"));
        authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE, PROJECT, null, projectCode);
        return forward(capability.batchAcceptHttpApis(body, actor(session)));
    }

    private Long batchProjectId(Map<?, ?> source) {
        Object value = source.get("projectId");
        return value instanceof Integer || value instanceof Long ? positive(value) : null;
    }

    @GetMapping("/api/apis/{id}/connection")
    public ResponseEntity<Object> connection(HttpServletRequest request, @PathVariable long id) {
        PlatformAuthenticatedSession session = authorization.requirePermission(request, PlatformPermissions.PLATFORM_READ);
        OwnerResolution resolved = identity(id, actor(session), CatalogReadAuthorization.resourceBody(session, PlatformPermissions.PLATFORM_READ));
        if (resolved.failure() != null) return resolved.failure();
        authorizeProject(request, PlatformPermissions.PLATFORM_READ, resolved.owner());
        try {
            return forward(runtime.readConnection(command(resolved.owner(), null), actor(session)));
        } catch (RuntimeException unavailable) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "HTTP_API_RUNTIME_UNAVAILABLE", "连接查询服务暂不可用");
        }
    }

    @PutMapping("/api/apis/{id}/connection")
    public ResponseEntity<Object> saveConnection(HttpServletRequest request, @PathVariable long id,
                                                  @RequestBody(required = false) Map<String, Object> body) {
        PlatformAuthenticatedSession session = authorization.requirePermission(request, PlatformPermissions.PLATFORM_WRITE);
        HttpApiConsoleContracts.ConnectionSaveRequest save;
        try { save = HttpApiConsoleContracts.ConnectionSaveRequest.fromWire(body); }
        catch (IllegalArgumentException invalid) {
            return error(HttpStatus.BAD_REQUEST, "HTTP_API_CONNECTION_INVALID", "连接配置格式无效");
        }
        OwnerResolution resolved = identity(id, actor(session), CatalogReadAuthorization.resourceBody(session, PlatformPermissions.PLATFORM_WRITE));
        if (resolved.failure() != null) return resolved.failure();
        authorizeProject(request, PlatformPermissions.PLATFORM_WRITE, resolved.owner());
        try {
            return forward(runtime.saveConnection(command(resolved.owner(), save), actor(session)));
        } catch (RuntimeException unavailable) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "HTTP_API_RUNTIME_UNAVAILABLE", "连接保存服务暂不可用");
        }
    }

    /** Project + environment default connection, resolved from this API's verified owner (D27). */
    @GetMapping("/api/apis/{id}/connection/project-default")
    public ResponseEntity<Object> projectDefaultConnection(HttpServletRequest request, @PathVariable long id) {
        ResponseEntity<Object> response = connection(request, id);
        if (!response.getStatusCode().is2xxSuccessful()) return response;
        Object fallback;
        try {
            fallback = response.getBody() == null ? null : json.convertValue(response.getBody(),
                    new TypeReference<LinkedHashMap<String, Object>>() { }).get("projectDefault");
        } catch (IllegalArgumentException invalid) { fallback = null; }
        if (!(fallback instanceof Map<?, ?>)) {
            return error(HttpStatus.BAD_GATEWAY, "HTTP_API_RUNTIME_RESPONSE_INVALID", "项目默认连接返回无效");
        }
        return ResponseEntity.ok(fallback);
    }

    /** Saves the project default; {@code expectedRevision} is {@code projectDefault.revision} (null before the first save). */
    @PutMapping("/api/apis/{id}/connection/project-default")
    public ResponseEntity<Object> saveProjectDefaultConnection(HttpServletRequest request, @PathVariable long id,
                                                               @RequestBody(required = false) Map<String, Object> body) {
        PlatformAuthenticatedSession session = authorization.requirePermission(request, PlatformPermissions.PLATFORM_WRITE);
        HttpApiConsoleContracts.ConnectionSaveRequest save;
        try { save = HttpApiConsoleContracts.ConnectionSaveRequest.fromWire(body); }
        catch (IllegalArgumentException invalid) {
            return error(HttpStatus.BAD_REQUEST, "HTTP_API_CONNECTION_INVALID", "项目默认连接格式无效");
        }
        OwnerResolution resolved = identity(id, actor(session), CatalogReadAuthorization.resourceBody(session, PlatformPermissions.PLATFORM_WRITE));
        if (resolved.failure() != null) return resolved.failure();
        authorizeProject(request, PlatformPermissions.PLATFORM_WRITE, resolved.owner());
        try {
            return forward(runtime.saveProjectDefaultConnection(command(resolved.owner(), save), actor(session)));
        } catch (RuntimeException unavailable) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "HTTP_API_RUNTIME_UNAVAILABLE", "项目默认连接保存服务暂不可用");
        }
    }

    /** Removes this API's override so it inherits the project default again. */
    @DeleteMapping("/api/apis/{id}/connection/override")
    public ResponseEntity<Object> removeConnectionOverride(HttpServletRequest request, @PathVariable long id,
                                                           @RequestParam(required = false) Long expectedRevision) {
        PlatformAuthenticatedSession session = authorization.requirePermission(request, PlatformPermissions.PLATFORM_WRITE);
        if (expectedRevision == null || expectedRevision <= 0) {
            return error(HttpStatus.BAD_REQUEST, "HTTP_API_CONNECTION_INVALID", "覆盖连接修订无效");
        }
        OwnerResolution resolved = identity(id, actor(session), CatalogReadAuthorization.resourceBody(session, PlatformPermissions.PLATFORM_WRITE));
        if (resolved.failure() != null) return resolved.failure();
        authorizeProject(request, PlatformPermissions.PLATFORM_WRITE, resolved.owner());
        try {
            return forward(runtime.removeConnectionOverride(command(resolved.owner(),
                    new HttpApiConsoleContracts.ConnectionSaveRequest(null, null, null, expectedRevision)), actor(session)));
        } catch (RuntimeException unavailable) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "HTTP_API_RUNTIME_UNAVAILABLE", "覆盖连接移除服务暂不可用");
        }
    }

    @PostMapping("/api/apis/{id}/invocations")
    public ResponseEntity<Object> invoke(HttpServletRequest request, @PathVariable long id,
                                         @RequestBody(required = false) Map<String, Object> body) {
        HttpApiConsoleContracts.PublicInvocationRequest input;
        try { input = HttpApiConsoleContracts.PublicInvocationRequest.fromWire(body); }
        catch (IllegalArgumentException invalid) {
            return error(HttpStatus.BAD_REQUEST, "HTTP_API_INVOCATION_INVALID", "试调用请求格式无效");
        }
        PlatformAuthenticatedSession session = authorization.requirePermission(request, PlatformPermissions.PLATFORM_READ);
        authorization.requirePermission(request, PlatformPermissions.CAPABILITY_INVOKE);
        OwnerResolution resolved = owner(id, actor(session), CatalogReadAuthorization.resourceBody(session, PlatformPermissions.PLATFORM_READ));
        if (resolved.failure() != null) return resolved.failure();
        Owner owner = resolved.owner();
        ResponseEntity<Object> denied = invokePermission(request, session, owner.projectId(),
                owner.projectCode(), owner.qualifiedName());
        if (denied != null) return denied;
        if (!owner.sourceConfirmed() || !"ACCEPTED".equals(owner.sourceStatus())
                || !Objects.equals(owner.candidateHash(), owner.acceptedHash())
                || !Objects.equals(owner.acceptedHash(), input.expectedContractHash())
                || (input.expectedSourceSetRevision() != null
                    && !Objects.equals(owner.sourceSetRevision(), input.expectedSourceSetRevision()))) {
            return error(HttpStatus.CONFLICT, "HTTP_API_CONTRACT_CHANGED", "API 来源或契约已变化，请刷新后重试");
        }
        if (HttpApiRequestPolicy.requiresWriteConfirmation(owner.sideEffect()) && (!input.confirmedSideEffect()
                || !Objects.equals(owner.sourceSetRevision(), input.expectedSourceSetRevision()))) {
            return error(HttpStatus.CONFLICT, "HTTP_API_CONFIRMATION_REQUIRED", "写 API 需要确认当前来源、连接与输入后提交");
        }
        HttpApiConsoleContracts.InvocationCommand command = new HttpApiConsoleContracts.InvocationCommand(
                HttpApiConsoleContracts.VERSION, input.invocationId(), actor(session), id,
                owner.qualifiedName(), owner.projectId(), owner.projectCode(), owner.environment(),
                owner.acceptedHash(), owner.sourceSetRevision(), input.connectionRevision(),
                input.pathParams(), input.queryParams(), System.currentTimeMillis() + 45_000,
                input.body(), input.confirmedSideEffect(), input.expectedCredentialRevision());
        try {
            ResponseEntity<Object> response = runtime.invoke(command, actor(session));
            if (response == null || !response.getStatusCode().is2xxSuccessful()) return forward(response);
            HttpApiConsoleContracts.InvocationOutcome result = outcome(response.getBody());
            if (!matches(result, command)) return unconfirmed(input.invocationId());
            return response;
        } catch (RuntimeException outcomeUnconfirmed) {
            return unconfirmed(input.invocationId());
        }
    }

    /** Internal preflight for a human-reviewed platform AI write; it uses the same owner and ACL as invoke. */
    ResponseEntity<Object> platformAiWriteContext(HttpServletRequest request, long id) {
        PlatformAuthenticatedSession session = authorization.requirePermission(request, PlatformPermissions.PLATFORM_READ);
        authorization.requirePermission(request, PlatformPermissions.CAPABILITY_INVOKE);
        OwnerResolution resolved = owner(id, actor(session), CatalogReadAuthorization.resourceBody(session, PlatformPermissions.PLATFORM_READ));
        if (resolved.failure() != null) return resolved.failure();
        Owner owner = resolved.owner();
        ResponseEntity<Object> denied = invokePermission(request, session, owner.projectId(), owner.projectCode(), owner.qualifiedName());
        if (denied != null) return denied;
        if (!owner.sourceConfirmed() || !"ACCEPTED".equals(owner.sourceStatus())
                || owner.acceptedHash() == null || !owner.acceptedHash().matches("[a-f0-9]{64}")
                || !Objects.equals(owner.candidateHash(), owner.acceptedHash())
                || owner.sourceSetRevision() == null || !owner.sourceSetRevision().matches("[a-f0-9]{64}")
                || owner.sideEffect() == null || !Set.of("WRITE", "IDEMPOTENT_WRITE", "IRREVERSIBLE").contains(owner.sideEffect())) {
            return error(HttpStatus.CONFLICT, "HTTP_API_CONTRACT_CHANGED", "API 写入来源或契约尚未确认");
        }
        if (!(resolved.response().getBody() instanceof Map<?, ?> body)
                || !(body.get("acceptedContract") instanceof Map<?, ?> contract)
                || !(contract.get("identity") instanceof Map<?, ?> identity)
                || !(identity.get("method") instanceof String method)
                || !(identity.get("routeTemplate") instanceof String route)
                || HttpApiRequestPolicy.unsupportedReason(json.valueToTree(contract)) != null) {
            return error(HttpStatus.CONFLICT, "HTTP_API_CONTRACT_CHANGED", "API 写入契约不受当前试调用支持");
        }
        return ResponseEntity.ok(Map.ofEntries(Map.entry("apiId", owner.id()), Map.entry("qualifiedName", owner.qualifiedName()),
                Map.entry("projectId", owner.projectId()), Map.entry("projectCode", owner.projectCode()),
                Map.entry("environment", owner.environment()), Map.entry("sideEffect", owner.sideEffect()),
                Map.entry("httpMethod", method), Map.entry("routeTemplate", route),
                Map.entry("acceptedContractHash", owner.acceptedHash()), Map.entry("sourceSetRevision", owner.sourceSetRevision())));
    }

    @GetMapping("/api/api-invocations/{invocationId}")
    public ResponseEntity<Object> getInvocation(HttpServletRequest request, @PathVariable String invocationId,
                                                @RequestParam String projectCode) {
        PlatformAuthenticatedSession session = authorization.requirePermission(request, PlatformPermissions.PLATFORM_READ);
        authorization.requirePermission(request, PlatformPermissions.CAPABILITY_INVOKE);
        if (!StringUtils.hasText(projectCode) || !projectCode.matches("[A-Za-z0-9._:-]{1,96}")) {
            return error(HttpStatus.BAD_REQUEST, "HTTP_API_PROJECT_INVALID", "项目编码无效");
        }
        authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_READ, PROJECT, null, projectCode);
        authorization.requireResourcePermission(request, PlatformPermissions.CAPABILITY_INVOKE, PROJECT, null, projectCode);
        ResponseEntity<Object> response;
        try { response = runtime.getInvocation(invocationId, projectCode, actor(session)); }
        catch (IllegalArgumentException invalid) { return ResponseEntity.notFound().build(); }
        catch (RuntimeException unavailable) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "HTTP_API_RUNTIME_UNAVAILABLE", "调用结果查询暂不可用");
        }
        if (response == null || response.getStatusCode().value() == 404) return ResponseEntity.notFound().build();
        if (!response.getStatusCode().is2xxSuccessful()) return forward(response);
        HttpApiConsoleContracts.InvocationOutcome result = outcome(response.getBody());
        if (result == null || !"HTTP_API".equals(result.targetType())
                || !invocationId.equals(result.invocationId())
                || !projectCode.equals(result.projectCode()) || result.projectId() == null
                || !StringUtils.hasText(result.qualifiedName())) {
            return error(HttpStatus.BAD_GATEWAY, "HTTP_API_RUNTIME_RESPONSE_INVALID", "调用记录无效");
        }
        ResponseEntity<Object> denied = invokePermission(request, session, result.projectId(),
                result.projectCode(), result.qualifiedName());
        return denied == null ? response : denied;
    }

    private OwnerResolution identity(long id, String actor, Map<String, Object> grant) {
        return resolveOwner(id, actor, true, grant);
    }

    private OwnerResolution owner(long id, String actor, Map<String, Object> grant) {
        return resolveOwner(id, actor, false, grant);
    }

    private OwnerResolution resolveOwner(long id, String actor, boolean identityOnly, Map<String, Object> grant) {
        if (id <= 0) return new OwnerResolution(null, null,
                error(HttpStatus.BAD_REQUEST, "HTTP_API_ID_INVALID", "API 标识无效"));
        ResponseEntity<Object> response = identityOnly ? capability.getHttpApiIdentity(id, actor, grant) : capability.getHttpApi(id, actor, grant);
        if (response == null || response.getStatusCode().value() == 404) {
            return new OwnerResolution(null, null, ResponseEntity.notFound().build());
        }
        if (response.getStatusCode().value() == 403) return new OwnerResolution(null, null,
                ResponseEntity.status(HttpStatus.FORBIDDEN).body(response.getBody()));
        if (!response.getStatusCode().is2xxSuccessful() || !(response.getBody() instanceof Map<?, ?> body)) {
            return new OwnerResolution(null, null,
                    error(HttpStatus.SERVICE_UNAVAILABLE, "HTTP_API_OWNER_UNAVAILABLE", "API owner 暂不可用"));
        }
        Map<?, ?> summary = identityOnly ? body : body.get("summary") instanceof Map<?, ?> detail ? detail : null;
        if (summary == null) return new OwnerResolution(null, null,
                error(HttpStatus.BAD_GATEWAY, "HTTP_API_OWNER_INVALID", "API owner 返回无效身份"));
        Long returnedId = positive(summary.get("id"));
        Long projectId = positive(summary.get("projectId"));
        String projectCode = text(summary.get("projectCode"));
        String qualifiedName = text(summary.get("qualifiedName"));
        String environment = text(summary.get("environment"));
        if (!Objects.equals(returnedId, id) || projectId == null || projectCode == null
                || qualifiedName == null || environment == null) {
            return new OwnerResolution(null, null,
                    error(HttpStatus.BAD_GATEWAY, "HTTP_API_OWNER_INVALID", "API owner 返回无效身份"));
        }
        if (!CatalogReadAuthorization.matchesOwner(response, projectId, projectCode)) return new OwnerResolution(null, null,
                error(HttpStatus.BAD_GATEWAY, "HTTP_API_OWNER_INVALID", "API owner 与读取授权身份不一致"));
        Owner owner = new Owner(id, projectId, projectCode, qualifiedName, environment,
                Boolean.TRUE.equals(summary.get("sourceConfirmed")),
                text(summary.get("sourceStatus")), text(summary.get("candidateContractHash")),
                text(summary.get("acceptedContractHash")), text(summary.get("sourceSetRevision")),
                body.get("acceptedContract") instanceof Map<?, ?> contract ? text(contract.get("sideEffect")) : null);
        return new OwnerResolution(owner, ResponseEntity.status(response.getStatusCode()).body(response.getBody()), null);
    }

    private ResponseEntity<Object> validatedCatalog(ResponseEntity<Object> response, long projectId,
                                                    String projectCode) {
        Map<String, Object> page;
        try { page = json.convertValue(response.getBody(), new TypeReference<LinkedHashMap<String, Object>>() { }); }
        catch (IllegalArgumentException invalid) {
            return error(HttpStatus.BAD_GATEWAY, "HTTP_API_CATALOG_INVALID", "API 目录返回格式无效");
        }
        if (page == null || !(page.get("records") instanceof List<?> records) || records.size() > 100) {
            return error(HttpStatus.BAD_GATEWAY, "HTTP_API_CATALOG_INVALID", "API 目录返回格式无效");
        }
        Set<String> names = new HashSet<>();
        for (Object raw : records) {
            if (!(raw instanceof Map<?, ?> item) || !Objects.equals(positive(item.get("projectId")), projectId)
                    || !Objects.equals(text(item.get("projectCode")), projectCode)
                    || positive(item.get("id")) == null || text(item.get("qualifiedName")) == null) {
                return error(HttpStatus.BAD_GATEWAY, "HTTP_API_CATALOG_INVALID", "API 目录项目归属无效");
            }
            String name = text(item.get("qualifiedName"));
            if (name.length() > 200) return error(HttpStatus.BAD_GATEWAY,
                    "HTTP_API_CATALOG_INVALID", "API 目录身份无效");
            if (!names.add(name)) return error(HttpStatus.BAD_GATEWAY,
                    "HTTP_API_CATALOG_INVALID", "API 目录身份重复");
        }
        return response;
    }

    private void authorizeProject(HttpServletRequest request, String permission, Owner owner) {
        authorization.requireResourcePermission(request, permission, PROJECT, null, owner.projectCode());
    }

    private ResponseEntity<Object> invokePermission(HttpServletRequest request, PlatformAuthenticatedSession session,
                                                    Long projectId, String projectCode, String qualifiedName) {
        authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_READ, PROJECT, null, projectCode);
        authorization.requireResourcePermission(request, PlatformPermissions.CAPABILITY_INVOKE, PROJECT, null, projectCode);
        try {
            String decision = acl.decide(session.roles(), projectId, projectCode, "TOOL", qualifiedName);
            if (!ControlToolAclDecisionService.DECISION_ALLOW.equals(decision)) {
                return error(HttpStatus.FORBIDDEN, "HTTP_API_ACL_DENIED", "当前角色无此 API 的试调用权限");
            }
            return null;
        } catch (RuntimeException unavailable) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "HTTP_API_ACL_UNAVAILABLE", "调用权限暂不可用");
        }
    }

    private HttpApiConsoleContracts.ConnectionCommand command(Owner owner,
            HttpApiConsoleContracts.ConnectionSaveRequest save) {
        return new HttpApiConsoleContracts.ConnectionCommand(HttpApiConsoleContracts.VERSION,
                owner.id(), owner.qualifiedName(), owner.projectId(), owner.projectCode(), owner.environment(), save);
    }

    private HttpApiConsoleContracts.InvocationOutcome outcome(Object value) {
        try { return json.convertValue(value, HttpApiConsoleContracts.InvocationOutcome.class); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    private boolean matches(HttpApiConsoleContracts.InvocationOutcome result,
                            HttpApiConsoleContracts.InvocationCommand command) {
        return result != null && result.contractVersion() == HttpApiConsoleContracts.VERSION
                && "HTTP_API".equals(result.targetType())
                && Objects.equals(result.invocationId(), command.invocationId())
                && Objects.equals(result.qualifiedName(), command.qualifiedName())
                && Objects.equals(result.projectId(), command.projectId())
                && Objects.equals(result.projectCode(), command.projectCode())
                && Objects.equals(result.environment(), command.environment())
                && Objects.equals(result.expectedContractHash(), command.expectedContractHash())
                && Objects.equals(result.sourceSetRevision(), command.expectedSourceSetRevision())
                && Objects.equals(result.connectionRevision(), command.connectionRevision());
    }

    private ResponseEntity<Object> unconfirmed(String invocationId) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("success", false,
                "code", "HTTP_API_OUTCOME_UNCONFIRMED", "invocationId", invocationId,
                "status", "UNKNOWN", "terminal", false, "queryable", true,
                "message", "本次结果尚未确认，请用同一调用 ID 查询，不要重试 HTTP 请求"));
    }

    private ResponseEntity<Object> forward(ResponseEntity<Object> response) {
        if (response == null) return error(HttpStatus.SERVICE_UNAVAILABLE, "HTTP_API_SERVICE_UNAVAILABLE", "服务暂不可用");
        int status = response.getStatusCode().value();
        if (status == 400 || status == 404 || status == 409) return response;
        if (response.getStatusCode().is2xxSuccessful()) return response;
        return error(HttpStatus.SERVICE_UNAVAILABLE, "HTTP_API_SERVICE_UNAVAILABLE", "服务暂不可用");
    }

    private String actor(PlatformAuthenticatedSession session) {
        if (session == null || session.user() == null || session.user().getId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "platform session userId required");
        }
        return String.valueOf(session.user().getId());
    }

    private Long positive(Object value) {
        return value instanceof Number number && number.longValue() > 0 ? number.longValue() : null;
    }

    private String text(Object value) {
        return value instanceof String source && StringUtils.hasText(source) ? source.trim() : null;
    }

    private ResponseEntity<Object> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(Map.of("success", false, "code", code, "message", message));
    }

    private record Owner(long id, Long projectId, String projectCode, String qualifiedName,
                         String environment, boolean sourceConfirmed, String sourceStatus,
                         String candidateHash, String acceptedHash, String sourceSetRevision, String sideEffect) { }
    private record OwnerResolution(Owner owner, ResponseEntity<Object> response, ResponseEntity<Object> failure) { }
}
