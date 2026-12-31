package com.enterprise.ai.runtime.automation;

import java.util.Map;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.AutomationDetailView;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.AutomationSummaryView;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.OccurrenceView;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.ReadinessView;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.UpsertCommand;
import static com.enterprise.ai.runtime.automation.RuntimeAutomationViews.WebhookTriggerRequest;

@RestController
@RequiredArgsConstructor
public class RuntimeAutomationInternalController {

    private final RuntimeAutomationService service;

    @GetMapping("/internal/runtime/automations")
    public List<AutomationSummaryView> list(
            HttpServletRequest request,
            @RequestParam(required = false) String tenantId,
            @RequestParam(required = false) String projectCode,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "200") int limit) {
        return service.list(tenantId, projectCode, status, keyword, limit, requireActor(request));
    }

    @GetMapping("/internal/runtime/automations/page")
    public RuntimeAutomationViews.Page<AutomationSummaryView> page(HttpServletRequest request,
            @RequestParam(required = false) String projectCode, @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword, @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId, @RequestParam(defaultValue = "false") boolean attention,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return service.page(projectCode, status, keyword, targetType, targetId, attention, page, size, requireActor(request));
    }

    @GetMapping("/internal/runtime/automations/{automationKey}/scope")
    public Object scope(HttpServletRequest request, @PathVariable String automationKey) {
        return service.scope(automationKey, requireActor(request));
    }

    @PostMapping("/internal/runtime/automations/preview")
    public RuntimeAutomationViews.Preview preview(HttpServletRequest request, @RequestBody UpsertCommand command) {
        return service.preview(command.projectCode(), command.projectId(), command.target(), command.schedule(),
                command.executionPolicy() == null ? null : command.executionPolicy().requireEmployee(), requireActor(request));
    }

    @GetMapping("/internal/runtime/automations/personal-work/items")
    public List<RuntimeAutomationService.WorkItem> personalWork(HttpServletRequest request) {
        var subject = requireActor(request);
        var verified = (VerifiedInternalServiceAuth) request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR);
        if (!InternalServiceAuthHeaders.CALLER_CONTROL.equals(verified.caller())
                || !subject.userId().matches("platform-user:[1-9][0-9]*")) {
            throw new RuntimeAutomationException(HttpStatus.UNAUTHORIZED,
                    "AUTOMATION_PLATFORM_IDENTITY_REQUIRED", "Control-attested platform identity is required");
        }
        return service.personalWork(subject);
    }

    @GetMapping("/internal/runtime/automations/{automationKey}/occurrences/page")
    public RuntimeAutomationViews.Page<OccurrenceView> historyPage(HttpServletRequest request,
            @PathVariable String automationKey, @RequestParam(required = false) String status,
            @RequestParam(required = false) Long occurrenceId,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return service.historyPage(automationKey, status, page, size, requireActor(request), occurrenceId);
    }

    @PostMapping("/internal/runtime/automations/{automationKey}/occurrences/{occurrenceId}:review")
    public OccurrenceView review(HttpServletRequest request, @PathVariable String automationKey,
            @PathVariable Long occurrenceId, @RequestBody RuntimeAutomationViews.ReviewCommand command) {
        return service.review(automationKey, occurrenceId, command.note(), requireActor(request));
    }

    @GetMapping("/internal/runtime/automations/readiness")
    public ReadinessView readiness(HttpServletRequest request) {
        requireActor(request);
        return service.readiness();
    }

    @PostMapping("/internal/runtime/automations")
    public ResponseEntity<AutomationDetailView> create(
            HttpServletRequest request,
            @RequestBody UpsertCommand command) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(command, requireActor(request)));
    }

    @GetMapping("/internal/runtime/automations/{automationKey}")
    public AutomationDetailView get(HttpServletRequest request, @PathVariable String automationKey) {
        return service.get(automationKey, requireActor(request));
    }

    @PutMapping("/internal/runtime/automations/{automationKey}")
    public AutomationDetailView update(
            HttpServletRequest request,
            @PathVariable String automationKey,
            @RequestBody UpsertCommand command) {
        return service.update(automationKey, command, requireActor(request));
    }

    @PostMapping("/internal/runtime/automations/{automationKey}:pause")
    public AutomationDetailView pause(
            HttpServletRequest request,
            @PathVariable String automationKey,
            @RequestBody RevisionCommand command) {
        return service.pause(automationKey, revision(command), requireActor(request));
    }

    @PostMapping("/internal/runtime/automations/{automationKey}:resume")
    public AutomationDetailView resume(
            HttpServletRequest request,
            @PathVariable String automationKey,
            @RequestBody RevisionCommand command) {
        return service.resume(automationKey, revision(command), requireActor(request));
    }

    @DeleteMapping("/internal/runtime/automations/{automationKey}")
    public AutomationDetailView archive(
            HttpServletRequest request,
            @PathVariable String automationKey,
            @RequestParam Long expectedRevision) {
        return service.archive(automationKey, expectedRevision, requireActor(request));
    }

    @PostMapping("/internal/runtime/automations/{automationKey}:run")
    public ResponseEntity<OccurrenceView> runNow(
            HttpServletRequest request,
            @PathVariable String automationKey, @RequestBody RuntimeAutomationViews.RunCommand command) {
        return ResponseEntity.accepted().body(service.runNow(automationKey, command, requireActor(request)));
    }

    @PostMapping("/internal/runtime/automations/{automationKey}:rotate-webhook-secret")
    public AutomationDetailView rotateWebhookSecret(
            HttpServletRequest request,
            @PathVariable String automationKey,
            @RequestBody RevisionCommand command) {
        return service.rotateWebhookSecret(automationKey, revision(command), requireActor(request));
    }

    @PostMapping("/internal/runtime/automations/{automationKey}:webhook")
    public ResponseEntity<OccurrenceView> triggerWebhook(
            HttpServletRequest request,
            @PathVariable String automationKey,
            @RequestBody(required = false) WebhookTriggerRequest body) {
        requireControlWebhookIngress(request, automationKey);
        return ResponseEntity.accepted().body(service.triggerWebhook(automationKey, body));
    }

    @GetMapping("/internal/runtime/automations/{automationKey}/occurrences")
    public List<OccurrenceView> occurrences(
            HttpServletRequest request,
            @PathVariable String automationKey,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "200") int limit) {
        return service.occurrences(automationKey, status, limit, requireActor(request));
    }

    @PostMapping("/internal/runtime/automations/{automationKey}/occurrences/{occurrenceId}:retry")
    public ResponseEntity<OccurrenceView> retry(
            HttpServletRequest request,
            @PathVariable String automationKey,
            @PathVariable Long occurrenceId,
            @RequestBody(required = false) Map<String, Object> body) {
        if (body != null && !body.isEmpty()) {
            if (body.size() != 1 || !(body.get("deliveryId") instanceof String deliveryId)) {
                throw RuntimeAutomationException.badRequest("AUTOMATION_DELIVERY_INVALID", "缺少交付标识");
            }
            return ResponseEntity.ok(service.retryDelivery(automationKey, occurrenceId, deliveryId, requireActor(request)));
        }
        return ResponseEntity.accepted().body(
                service.retry(automationKey, occurrenceId, requireActor(request)));
    }

    @PostMapping("/internal/runtime/automations/{automationKey}/occurrences/{occurrenceId}:cancel")
    public OccurrenceView cancelOccurrence(
            HttpServletRequest request,
            @PathVariable String automationKey,
            @PathVariable Long occurrenceId,
            @RequestBody(required = false) CancelCommand command) {
        return service.cancelOccurrence(automationKey, occurrenceId,
                command == null ? null : command.reason(), requireActor(request));
    }

    private RuntimeAutomationService.Actor requireActor(HttpServletRequest request) {
        Object value = request == null ? null
                : request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR);
        if (!(value instanceof VerifiedInternalServiceAuth verified)
                || !InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION.equals(verified.identitySource())
                || verified.identityUserId() == null || verified.identityUserId().isBlank()) {
            throw new RuntimeAutomationException(
                    HttpStatus.UNAUTHORIZED,
                    "AUTOMATION_PLATFORM_IDENTITY_REQUIRED",
                    "Control-attested platform identity is required");
        }
        return new RuntimeAutomationService.Actor(verified.identityTenantId(), verified.identityUserId());
    }

    private void requireControlWebhookIngress(HttpServletRequest request, String automationKey) {
        Object value = request == null ? null
                : request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR);
        String expectedUser = "webhook:" + (automationKey == null ? "" : automationKey.trim());
        if (!(value instanceof VerifiedInternalServiceAuth verified)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(verified.caller())
                || !InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY.equals(verified.identitySource())
                || verified.identityUserId() == null
                || !expectedUser.equals(verified.identityUserId().trim())) {
            throw new RuntimeAutomationException(
                    HttpStatus.UNAUTHORIZED,
                    "AUTOMATION_WEBHOOK_INGRESS_UNAUTHORIZED",
                    "Control-signed internal webhook forwarding is required");
        }
    }

    private Long revision(RevisionCommand command) {
        return command == null ? null : command.expectedRevision();
    }

    public record RevisionCommand(Long expectedRevision) {
    }

    public record CancelCommand(String reason) {
    }
}
