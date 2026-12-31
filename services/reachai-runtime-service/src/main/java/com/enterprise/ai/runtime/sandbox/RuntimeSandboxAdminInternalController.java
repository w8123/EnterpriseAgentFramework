package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.AdminRequest;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.ErrorBody;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.Overview;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;

/**
 * Single HMAC-authenticated Control → Runtime administration endpoint for sandbox management.
 * Successful responses depend on the action. Failures use {@code {"message": "<中文>"}}.
 */
@RestController
@RequiredArgsConstructor
public class RuntimeSandboxAdminInternalController {

    public static final String PATH = "/internal/runtime/sandbox/admin";

    private final RuntimeSandboxAdminService adminService;
    private final PluginToolExecutionPort pluginTools;

    @org.springframework.beans.factory.annotation.Autowired
    private ExecutorCatalogService executors;

    @PostMapping(PATH)
    public ResponseEntity<?> handle(HttpServletRequest servletRequest,
                                           @RequestBody(required = false) AdminRequest request) {
        VerifiedInternalServiceAuth auth = requireVerifiedControlPlatformAdmin(servletRequest);
        if (request == null || !StringUtils.hasText(request.action())) {
            throw SandboxAdminException.badRequest("缺少沙箱管理请求参数 action");
        }
        String signedActor = auth.identityUserId().trim();
        if (StringUtils.hasText(request.actor()) && !signedActor.equals(request.actor().trim())) {
            throw SandboxAdminException.forbidden("请求体操作人与内部签名管理员身份不一致");
        }
        String actionUpper = request.action().trim().toUpperCase(Locale.ROOT);
        if (("POLICY".equals(actionUpper) || "ENVIRONMENT".equals(actionUpper) || "DELETE_ENVIRONMENT".equals(actionUpper))
                && !StringUtils.hasText(request.actor())) {
            throw SandboxAdminException.badRequest("配置变更操作必须提供平台管理员标识 actor");
        }
        if (actionUpper.equals("PLUGIN_TOOL_TEST") || actionUpper.equals("PLUGIN_DRAFT_TEST")) {
            if (!StringUtils.hasText(request.actor())) throw SandboxAdminException.forbidden("试运行须提供平台身份");
            return ResponseEntity.ok(actionUpper.equals("PLUGIN_DRAFT_TEST")
                    ? pluginTools.debug(request.payload()) : pluginTools.run(request.payload()));
        }
        if (actionUpper.equals("EXECUTORS")) return ResponseEntity.ok(executors.snapshot());
        if (actionUpper.equals("EXECUTOR_OPTIONS")) return ResponseEntity.ok(executors.options());
        if (actionUpper.equals("EXECUTOR_CHANGE")) {
            return ResponseEntity.ok(executors.change(signedActor, request.payload()));
        }
        Overview overview = adminService.execute(actionUpper, signedActor, request.actorName(), request.payload());
        return ResponseEntity.ok(overview);
    }

    @ExceptionHandler(SandboxAdminException.class)
    public ResponseEntity<ErrorBody> handleSandboxException(SandboxAdminException ex) {
        return ResponseEntity.status(ex.status())
                .body(new ErrorBody(StringUtils.hasText(ex.getMessage()) ? ex.getMessage() : "沙箱管理请求处理失败"));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorBody> handleUnreadableJson(HttpMessageNotReadableException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorBody("请求体 JSON 格式无效"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorBody> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorBody("请求参数不合法"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorBody> handleUnexpected(Exception ex) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ErrorBody("沙箱管理服务内部异常"));
    }

    private static VerifiedInternalServiceAuth requireVerifiedControlPlatformAdmin(HttpServletRequest request) {
        Object raw = request == null ? null : request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR);
        if (!(raw instanceof VerifiedInternalServiceAuth auth)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                || !InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION.equals(auth.identitySource())
                || !StringUtils.hasText(auth.identityUserId())) {
            throw SandboxAdminException.unauthorized("需要经 Control 签名的平台管理员身份");
        }
        return auth;
    }
}
