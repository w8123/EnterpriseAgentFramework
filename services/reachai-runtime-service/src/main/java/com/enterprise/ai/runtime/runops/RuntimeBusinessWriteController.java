package com.enterprise.ai.runtime.runops;

import com.enterprise.ai.common.agent.BusinessWriteContract;
import com.enterprise.ai.common.agent.BusinessWriteContract.Command;
import com.enterprise.ai.common.agent.BusinessWriteContract.Reply;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
public class RuntimeBusinessWriteController {
    private final RuntimeBusinessWriteService writes;

    @PostMapping("/internal/runtime/business-writes/preflight")
    public Reply preflight(HttpServletRequest request, @RequestBody Command command) {
        return writes.preflight(command, employee(request, command));
    }

    @PostMapping("/internal/runtime/business-writes/execute")
    public Reply execute(HttpServletRequest request, @RequestBody Command command) {
        return writes.execute(command, employee(request, command));
    }

    private static WorkflowExecutionIdentity employee(HttpServletRequest request, Command command) {
        if (!(request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR) instanceof VerifiedInternalServiceAuth signed)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(signed.caller())
                || !BusinessWriteContract.SOURCE.equals(signed.identitySource())
                || !StringUtils.hasText(signed.identityTenantId()) || !StringUtils.hasText(signed.identityUserId())
                || command.roles() == null || command.roles().size() > 100
                || command.roles().stream().anyMatch(role -> !StringUtils.hasText(role) || role.length() > 128)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "缺少受信任的员工身份");
        }
        return WorkflowExecutionIdentity.fromMcpEmployee(signed.identityTenantId(), command.projectId(),
                command.projectCode(), signed.identityUserId(), command.roles());
    }
}
