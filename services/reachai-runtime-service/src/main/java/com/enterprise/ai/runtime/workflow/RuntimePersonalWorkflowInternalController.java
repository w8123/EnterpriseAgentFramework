package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Only a verified Control platform session can invoke an independent published workflow. */
@RestController
@RequiredArgsConstructor
public class RuntimePersonalWorkflowInternalController {
    private final RuntimeProjectWorkflowExecutionService execution;

    public record Command(String workflowId, String message, Map<String,Object> input) {}
    public record Output(boolean success, boolean waiting, String answer, String workflowId, Long versionId) {}

    @PostMapping("/internal/runtime/workflows/personal/run")
    public ResponseEntity<Output> run(HttpServletRequest request, @RequestBody Command command) {
        if (!(request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR) instanceof VerifiedInternalServiceAuth auth)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                || !InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION.equals(auth.identitySource())
                || !"default".equals(auth.identityTenantId()) || auth.identityUserId() == null
                || !auth.identityUserId().matches("platform-user:[1-9][0-9]{0,18}")) {
            return ResponseEntity.status(401).build();
        }
        if (command == null || (command.input() == null) == (command.message() == null)
                || (command.message() != null && command.message().isBlank())) return ResponseEntity.badRequest().build();
        try {
            var result = execution.runPersonal(auth.identityUserId(), command.workflowId(),command.message(),command.input());
            return ResponseEntity.ok(new Output(result.success(),result.waiting(),
                    result.success() && !result.waiting() ? result.answer() : null, result.workflowId(), result.versionId()));
        } catch (RuntimeProjectWorkflowExecutionService.ExecutionException error) {
            return ResponseEntity.status(error.status()).build();
        }
    }
}
