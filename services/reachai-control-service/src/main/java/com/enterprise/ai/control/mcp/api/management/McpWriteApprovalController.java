package com.enterprise.ai.control.mcp.api.management;

import com.enterprise.ai.control.identity.BusinessWriteReviewAccess;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.mcp.application.employee.McpWriteApprovalService;
import com.enterprise.ai.control.mcp.application.employee.McpWriteApprovalService.ApprovalView;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 写操作审批: write calls from employees' own AI tools waiting for an approver. */
@RestController
@RequestMapping("/api/mcp/write-approvals")
public class McpWriteApprovalController {

    private final McpWriteApprovalService service;
    private final McpHubManagementAccess access;
    private final PlatformAuthAuditService auditService;
    private final PersonalBusinessIdentity identities;

    public McpWriteApprovalController(McpWriteApprovalService service,
                                      McpHubManagementAccess access,
                                      PlatformAuthAuditService auditService, PersonalBusinessIdentity identities) {
        this.service = service;
        this.access = access;
        this.auditService = auditService;
        this.identities = identities;
    }

    @GetMapping
    public McpWriteApprovalService.Page list(HttpServletRequest request,
                                             @RequestParam(required = false) String projectCode,
                                             @RequestParam(required = false) String state,
                                             @RequestParam(required = false) String keyword,
                                             @RequestParam(required = false) Integer limit,
                                             @RequestParam(required = false) Integer offset) {
        PlatformAuthenticatedSession session = access.require(request, McpHubManagementAccess.READ);
        int safeLimit = Math.min(Math.max(limit == null ? 20 : limit, 1), 200);
        var readable = McpHubManagementAccess.readableProjects(session, projectCode);
        return service.list(readable, state, keyword, safeLimit, Math.max(offset == null ? 0 : offset, 0),
                code -> seesArguments(session, code), approvableProjects(session, readable), identities.personnel(session.user().getId()));
    }

    @GetMapping("/{id}")
    public ApprovalView get(HttpServletRequest request, @PathVariable long id) {
        PlatformAuthenticatedSession session = access.require(request, McpHubManagementAccess.READ);
        String code = service.projectCode(id);
        McpHubManagementAccess.checkProject(session, McpHubManagementAccess.READ, code);
        return service.get(id, seesArguments(session, code), identities.personnel(session.user().getId()));
    }

    @PostMapping("/{id}/approve")
    public ApprovalView approve(HttpServletRequest request, @PathVariable long id,
                                @RequestBody(required = false) DecisionRequest body) {
        PlatformAuthenticatedSession session = access.require(request, McpHubManagementAccess.MANAGE_WRITE_APPROVALS);
        checkApprover(session, id);
        ApprovalView decided = service.approve(id, access.actor(session), body == null ? null : body.comment());
        auditService.record(session, "MCP_WRITE_APPROVAL_APPROVED", "MCP_WRITE_APPROVAL", String.valueOf(id),
                Map.of("toolName", decided.toolName(), "state", decided.state()));
        return decided;
    }

    @PostMapping("/{id}/reject")
    public ApprovalView reject(HttpServletRequest request, @PathVariable long id,
                               @RequestBody(required = false) DecisionRequest body) {
        PlatformAuthenticatedSession session = access.require(request, McpHubManagementAccess.MANAGE_WRITE_APPROVALS);
        checkApprover(session, id);
        ApprovalView decided = service.reject(id, access.actor(session), body == null ? null : body.comment());
        auditService.record(session, "MCP_WRITE_APPROVAL_REJECTED", "MCP_WRITE_APPROVAL", String.valueOf(id),
                Map.of("toolName", decided.toolName()));
        return decided;
    }

    private void checkApprover(PlatformAuthenticatedSession session, long id) {
        String projectCode = service.projectCode(id);
        McpHubManagementAccess.checkProject(session, McpHubManagementAccess.READ, projectCode);
        McpHubManagementAccess.checkProject(session, McpHubManagementAccess.MANAGE_WRITE_APPROVALS, projectCode);
        if (identities.personnel(session.user().getId()).contains(service.applicant(id))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "本人发起的写入需由其他审批人处理");
        }
    }

    /** The badge counts actionable requests only. A null scope means all projects, an empty one means none. */
    private static List<String> approvableProjects(PlatformAuthenticatedSession session, List<String> readable) {
        var scope = BusinessWriteReviewAccess.projects(session);
        if (scope == null) return readable;
        return readable == null ? scope : readable.stream().filter(scope::contains).toList();
    }

    /** Approvers must see what they approve; other readers only with the payload permission. */
    private static boolean seesArguments(PlatformAuthenticatedSession session, String code) {
        return session.hasResourcePermission(McpHubManagementAccess.MANAGE_WRITE_APPROVALS, "PROJECT", null, code)
                || session.hasResourcePermission(McpHubManagementAccess.READ_PAYLOAD, "PROJECT", null, code);
    }

    public record DecisionRequest(String comment) {
    }
}
