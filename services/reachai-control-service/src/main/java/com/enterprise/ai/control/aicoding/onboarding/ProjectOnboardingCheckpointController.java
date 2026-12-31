package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.ModuleSelectionCommand;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.OpenConfirmationCommand;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.RiskDecisionCommand;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * Console endpoints backing the unified ReachAI Project Onboarding Workbench:
 * live progress & disconnection status, direct module card selection, sensitive
 * interface decisions, and final confirmation to open modules to employees.
 */
@RestController
@RequestMapping("/api/registry/projects/{projectCode}/onboarding-checkpoint")
@RequiredArgsConstructor
public class ProjectOnboardingCheckpointController {

    private final ProjectOnboardingCheckpointService checkpointService;

    @GetMapping
    public ResponseEntity<Map<String, Object>> getCheckpoint(
            @PathVariable String projectCode,
            @RequestParam(defaultValue = "full") String view,
            @RequestParam(required = false) Integer knownRevision,
            HttpServletRequest request) {
        var actor = requireSession(request);
        Map<String, Object> body = switch (view) {
            case "full" -> checkpointService.getForConsole(actor, projectCode);
            case "workbench" -> checkpointService.getForWorkbench(actor, projectCode, knownRevision);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的接入检查点视图");
        };
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PutMapping("/module-selection")
    public ResponseEntity<Map<String, Object>> updateModuleSelection(
            @PathVariable String projectCode,
            @RequestBody ModuleSelectionCommand command,
            HttpServletRequest request) {
        Map<String, Object> body = checkpointService.updateModuleSelection(requireSession(request), projectCode, command);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PostMapping("/take-over")
    public ResponseEntity<Map<String, Object>> takeOver(
            @PathVariable String projectCode,
            @RequestBody ProjectOnboardingCheckpointService.TakeOverCommand command,
            HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                checkpointService.takeOver(requireSession(request), projectCode, command));
    }

    @PostMapping("/risk-decisions")
    public ResponseEntity<Map<String, Object>> resolveRiskDecision(
            @PathVariable String projectCode,
            @RequestBody RiskDecisionCommand command,
            HttpServletRequest request) {
        Map<String, Object> body = checkpointService.resolveRiskDecision(requireSession(request), projectCode, command);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PostMapping("/open")
    public ResponseEntity<Map<String, Object>> confirmAndOpen(
            @PathVariable String projectCode,
            @RequestBody(required = false) OpenConfirmationCommand command,
            HttpServletRequest request) {
        Map<String, Object> body = checkpointService.confirmAndOpen(requireSession(request), projectCode, command);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static PlatformAuthenticatedSession requireSession(HttpServletRequest request) {
        Object candidate = request == null ? null
                : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        if (!(candidate instanceof PlatformAuthenticatedSession session)
                || session.user() == null
                || session.user().getId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "platform session is required");
        }
        return session;
    }
}
