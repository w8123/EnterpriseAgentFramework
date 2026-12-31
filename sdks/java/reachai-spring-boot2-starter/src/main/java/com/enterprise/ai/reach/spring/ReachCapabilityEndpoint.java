package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import com.enterprise.ai.reach.sdk.capability.ReachBusinessRefusal;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/reachai/capabilities")
public class ReachCapabilityEndpoint {

    private final ReachCapabilityInvoker invoker;
    private final ReachCapabilityInvocationVerifier invocationVerifier;
    private final List<ReachAiSecurityContextBridge> securityContextBridges;

    public ReachCapabilityEndpoint(ReachCapabilityInvoker invoker,
                                   ReachCapabilityInvocationVerifier invocationVerifier,
                                   List<ReachAiSecurityContextBridge> securityContextBridges) {
        this.invoker = invoker;
        this.invocationVerifier = java.util.Objects.requireNonNull(invocationVerifier, "invocationVerifier");
        this.securityContextBridges = securityContextBridges == null
                ? Collections.<ReachAiSecurityContextBridge>emptyList()
                : securityContextBridges;
    }

    @PostMapping("/{capabilityName}/invoke")
    public Object invoke(@PathVariable String capabilityName,
                         @RequestHeader(value = ReachAiInvocationToken.HEADER_NAME, required = false) String invocationToken,
                         @RequestBody(required = false) Map<String, Object> arguments) {
        return invokeRevision(capabilityName, null, invocationToken, arguments);
    }

    @PostMapping("/{capabilityName}/revisions/{implementationRevision}/invoke")
    public Object invokeRevision(@PathVariable String capabilityName, @PathVariable String implementationRevision,
                                @RequestHeader(value = ReachAiInvocationToken.HEADER_NAME, required = false) String invocationToken,
                                @RequestBody(required = false) Map<String, Object> arguments) {
        ReachAiInvocationContext context = verifyInvocation(capabilityName, implementationRevision, invocationToken);
        if (!invoker.servesRevision(capabilityName, implementationRevision)) {
            Map<String, Object> error = new LinkedHashMap<String, Object>();
            error.put("success", false);
            error.put("code", "BUSINESS_METHOD_IMPLEMENTATION_REVISION_MISMATCH");
            return ResponseEntity.status(HttpStatus.CONFLICT.value()).body(error);
        }
        if (invoker.requiresBusinessIdentity(capabilityName) && !StringUtils.hasText(context.getExternalUserId())
                && !StringUtils.hasText(context.getGlobalUserId())) {
            Map<String, Object> error = new LinkedHashMap<String, Object>();
            error.put("success", false);
            error.put("code", "CAPABILITY_BUSINESS_IDENTITY_REQUIRED");
            return ResponseEntity.status(HttpStatus.FORBIDDEN.value()).body(error);
        }
        try {
            return invokeWithContext(context, capabilityName, arguments);
        } catch (BusinessExecutionFailure executionFailure) {
            if (executionFailure.getCause() instanceof ReachCapabilityInvoker.InvalidArgument) {
                ReachCapabilityInvoker.InvalidArgument invalid =
                        (ReachCapabilityInvoker.InvalidArgument) executionFailure.getCause();
                return ReachAiInvocationExceptionHandler.invalidParameterResponse(
                        Collections.singletonList(invalid.parameter), "Parameter type mismatch: " + invalid.parameter);
            }
            // Host applications often translate all exceptions into HTTP 200 responses using
            // their own envelope. Keep failures at this signed endpoint unambiguous without
            // exposing exception messages or changing the host application's other routes.
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            body.put("success", false);
            if (isSpringAccessDenied(executionFailure.getCause())) {
                body.put("code", "CAPABILITY_ACCESS_DENIED");
                body.put("message", "当前员工无权执行此业务操作");
                return ResponseEntity.status(HttpStatus.FORBIDDEN.value()).body(body);
            }
            if (invoker.isReadOnly(capabilityName)
                    && executionFailure.getCause() instanceof ReachBusinessRefusal) {
                body.put("code", ReachBusinessRefusal.CODE);
                body.put("publicMessage", executionFailure.getCause().getMessage());
                return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY.value()).body(body);
            }
            body.put("code", "CAPABILITY_EXECUTION_FAILED");
            body.put("message", "业务方法执行失败");
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR.value()).body(body);
        }
    }

    // Spring Security is optional. Match its exception and subclasses without loading it
    // on unsecured hosts. The invoker already unwraps the reflected method's exception.
    private static boolean isSpringAccessDenied(Throwable failure) {
        for (Class<?> type = failure.getClass(); type != null; type = type.getSuperclass()) {
            if ("org.springframework.security.access.AccessDeniedException".equals(type.getName())) {
                return true;
            }
        }
        return false;
    }

    private ReachAiInvocationContext verifyInvocation(String capabilityName, String revision, String invocationToken) {
        try {
            ReachAiInvocationContext verified = invocationVerifier.verify(capabilityName, revision, invocationToken);
            if (verified == null) throw new ReachAiInvocationUnauthorizedException("Missing verified invocation", null);
            return verified;
        } catch (IllegalArgumentException ex) {
            throw new ReachAiInvocationUnauthorizedException(ex.getMessage(), ex);
        }
    }

    private Object invokeWithContext(ReachAiInvocationContext context,
                                     String capabilityName,
                                     Map<String, Object> arguments) {
        ReachAiInvocationContextHolder.set(context);
        try {
            return business(() -> invokeBridge(0, context, capabilityName, arguments));
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("ReachAI capability security bridge failed", ex);
        } finally {
            ReachAiInvocationContextHolder.clear();
        }
    }

    private Object invokeBridge(int index,
                                ReachAiInvocationContext context,
                                String capabilityName,
                                Map<String, Object> arguments) throws Exception {
        if (index >= securityContextBridges.size()) {
            return invoker.invoke(capabilityName, arguments);
        }
        ReachAiSecurityContextBridge bridge = securityContextBridges.get(index);
        return bridge.runWith(context, new ReachAiSecurityContextBridge.Invocation() {
            @Override
            public Object proceed() throws Exception {
                return invokeBridge(index + 1, context, capabilityName, arguments);
            }
        });
    }

    private interface BusinessCall {
        Object call() throws Exception;
    }

    private static Object business(BusinessCall call) {
        try {
            return call.call();
        } catch (RuntimeException failure) {
            throw new BusinessExecutionFailure(failure);
        } catch (Exception failure) {
            throw new IllegalStateException("ReachAI capability security bridge failed", failure);
        }
    }

    /** Marks a failure raised by the business method, as opposed to a ReachAI guard refusal. */
    private static final class BusinessExecutionFailure extends RuntimeException {
        BusinessExecutionFailure(RuntimeException cause) {
            super(cause);
        }
    }
}
