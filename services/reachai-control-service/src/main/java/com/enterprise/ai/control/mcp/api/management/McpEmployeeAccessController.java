package com.enterprise.ai.control.mcp.api.management;

import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeAccessService;
import com.enterprise.ai.control.mcp.domain.employee.McpEmployeeAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 「员工可用」: lets employees of one business system use this publication from their own AI tools. */
@RestController
@RequestMapping("/api/mcp")
public class McpEmployeeAccessController {

    private final McpEmployeeAccessService service;
    private final McpHubManagementAccess access;
    private final PlatformAuthAuditService auditService;
    private final com.enterprise.ai.control.mcp.application.port.McpPublicationRepository publications;

    public McpEmployeeAccessController(McpEmployeeAccessService service,
                                       McpHubManagementAccess access,
                                       PlatformAuthAuditService auditService,
                                       com.enterprise.ai.control.mcp.application.port.McpPublicationRepository publications) {
        this.publications = publications;
        this.service = service;
        this.access = access;
        this.auditService = auditService;
    }

    @GetMapping("/publications/{publicationId}/employee-access")
    public EmployeeAccessView get(HttpServletRequest request, @PathVariable long publicationId) {
        access.require(request, McpHubManagementAccess.READ);
        return withHiddenTools(service.find(publicationId).map(EmployeeAccessView::of)
                .orElse(new EmployeeAccessView(publicationId, null, null, null, false, true, 0, 0)));
    }

    /** Single-call lookup of the project's employee publication to avoid N+1 scans from project onboarding/publish UIs. */
    @GetMapping("/employee-access/by-project")
    public ProjectEmployeeAccessView getByProject(HttpServletRequest request, @RequestParam String projectCode) {
        String code = projectCode == null ? "" : projectCode.trim();
        access.requireScoped(request, McpHubManagementAccess.READ, code);
        return service.findByProjectCode(code)
                .map(found -> {
                    EmployeeAccessView enriched = withHiddenTools(EmployeeAccessView.of(found));
                    var pub = publications.findById(found.publicationId()).orElse(null);
                    return new ProjectEmployeeAccessView(
                            true,
                            found.publicationId(),
                            pub == null ? null : pub.name(),
                            pub == null || pub.state() == null ? null : pub.state().name(),
                            enriched.projectId(),
                            enriched.projectCode(),
                            enriched.displayName(),
                            enriched.enabled(),
                            enriched.writeApprovalRequired(),
                            enriched.toolCount(),
                            enriched.hiddenToolCount());
                })
                .orElse(new ProjectEmployeeAccessView(
                        false, null, null, null, null, code.isEmpty() ? null : code, null, false, true, 0, 0));
    }

    /**
     * Tools of the live revision that employees and the assistant cannot see: a revision published before
     * risk contracts carries none, so every tool is withheld until the publication is published again.
     */
    private EmployeeAccessView withHiddenTools(EmployeeAccessView view) {
        return publications.findById(view.publicationId())
                .filter(publication -> publication.currentRevisionId() != null)
                .flatMap(publication -> publications.findRevision(publication.id(), publication.currentRevisionId()))
                .map(revision -> {
                    int total = revision.tools().size();
                    int hidden = (int) revision.tools().stream().filter(tool -> !tool.hasTrustedRiskContract()).count();
                    return new EmployeeAccessView(view.publicationId(), view.projectId(), view.projectCode(),
                            view.displayName(), view.enabled(), view.writeApprovalRequired(), total, hidden);
                })
                .orElse(view);
    }

    @PutMapping("/publications/{publicationId}/employee-access")
    public EmployeeAccessView save(HttpServletRequest request, @PathVariable long publicationId,
                                   @RequestBody SaveRequest body) {
        PlatformAuthenticatedSession session = access.require(request, McpHubManagementAccess.MANAGE_PUBLICATIONS);
        McpEmployeeAccess saved = service.save(publicationId, body.projectId(), body.projectCode(), body.displayName(),
                body.enabled() == null || body.enabled(), body.writeApprovalRequired());
        auditService.record(session, "MCP_EMPLOYEE_ACCESS_SAVED", "MCP_PUBLICATION",
                String.valueOf(publicationId),
                Map.of("projectCode", saved.projectCode(), "enabled", saved.enabled(),
                        "writeApprovalRequired", saved.writeApprovalRequired()));
        return withHiddenTools(EmployeeAccessView.of(saved));
    }

    public record SaveRequest(Long projectId, String projectCode, String displayName, Boolean enabled,
                              Boolean writeApprovalRequired) {
    }

    public record EmployeeAccessView(long publicationId, Long projectId, String projectCode, String displayName,
                                     boolean enabled, boolean writeApprovalRequired,
                                     int toolCount, int hiddenToolCount) {
        static EmployeeAccessView of(McpEmployeeAccess access) {
            return new EmployeeAccessView(access.publicationId(), access.projectId(), access.projectCode(),
                    access.displayName(), access.enabled(), access.writeApprovalRequired(), 0, 0);
        }
    }

    public record ProjectEmployeeAccessView(boolean found, Long publicationId, String publicationName,
                                            String publicationState, Long projectId, String projectCode,
                                            String displayName, boolean enabled, boolean writeApprovalRequired,
                                            int toolCount, int hiddenToolCount) {
    }
}
