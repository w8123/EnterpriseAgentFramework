package com.enterprise.ai.control.prompt;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService.IndependentSummary;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService.IndependentVersion;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService.PublishPromptCommand;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/prompts/resources/templates")
public class IndependentPromptController {

    private static final String KIND = "PROMPT";
    private final ControlPromptRegistryService registry;
    private final PlatformRequestAuthorization authorization;
    private final ResourceAccessService resources;
    private final PlatformAuthAuditService audit;

    @GetMapping
    public ApiResult<List<IndependentSummary>> list(HttpServletRequest request) {
        var session = authorization.requireAuthenticated(request);
        var actions = resources.actionsById(session, KIND);
        var readable = actions.entrySet().stream().filter(entry -> entry.getValue().contains("READ"))
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
        return ApiResult.ok(registry.listIndependent(readable).stream()
                .map(row -> new IndependentSummary(row.templateId(), row.summary(),
                        actions.get(Long.toString(row.templateId()))))
                .toList());
    }

    @GetMapping("/{id}/versions")
    public ApiResult<List<IndependentVersion>> versions(HttpServletRequest request, @PathVariable long id) {
        require(request, id, "READ");
        return ApiResult.ok(registry.listIndependentVersions(id));
    }

    @GetMapping("/{id}")
    public ApiResult<IndependentVersion> get(HttpServletRequest request, @PathVariable long id,
                                              @RequestParam(required = false) Integer version,
                                              @RequestParam(required = false) String label) {
        require(request, id, "READ");
        return ApiResult.ok(registry.getIndependent(id, version, label));
    }

    @GetMapping("/{id}/diff")
    public ApiResult<ControlPromptRegistryService.PromptVersionDiffView> diff(
            HttpServletRequest request, @PathVariable long id, @RequestParam int fromVersion, @RequestParam int toVersion) {
        require(request, id, "READ");
        return ApiResult.ok(registry.diff(registry.getIndependent(id, fromVersion, null).view(),
                registry.getIndependent(id, toVersion, null).view()));
    }

    @PostMapping("/{id}/render")
    public ApiResult<ControlPromptRegistryService.RenderedPromptView> render(
            HttpServletRequest request, @PathVariable long id, @RequestBody PromptRegistryController.RenderPromptRequest body) {
        require(request, id, "READ");
        rejectProject(body.projectCode());
        return ApiResult.ok(registry.render(registry.getIndependent(id, body.version(), body.label()).view(),
                body.variables() == null ? Map.of() : body.variables()));
    }

    @Transactional
    @PostMapping
    public ApiResult<IndependentVersion> create(HttpServletRequest request, @RequestBody PublishPromptCommand command) {
        var session = authorization.requireAuthenticated(request);
        if (!resources.canCreate(session, KIND)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Prompt creation denied");
        }
        var created = registry.publishIndependent(null, command, session.user().getUsername());
        resources.register(session, KIND, Long.toString(created.templateId()));
        return published(session, created);
    }

    @Transactional
    @PostMapping("/{id}/versions")
    public ApiResult<IndependentVersion> publish(HttpServletRequest request, @PathVariable long id,
                                                 @RequestBody PublishPromptCommand command) {
        var session = require(request, id, "WRITE");
        if (!resources.allows(session, KIND, Long.toString(id), "PUBLISH")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Prompt publication denied");
        }
        return published(session, registry.publishIndependent(id, command, session.user().getUsername()));
    }

    private ApiResult<IndependentVersion> published(PlatformAuthenticatedSession session, IndependentVersion version) {
        audit.record(session, "PROMPT_VERSION_PUBLISHED", KIND, Long.toString(version.templateId()),
                Map.of("version", version.view().version(), "digest", version.view().contentDigest()));
        return ApiResult.ok(version);
    }

    @Transactional
    @PutMapping("/{id}/labels/{label}")
    public ApiResult<IndependentSummary> label(HttpServletRequest request, @PathVariable long id,
                                               @PathVariable String label,
                                               @RequestBody PromptRegistryController.AssignLabelRequest body) {
        var session = require(request, id, "PUBLISH");
        rejectProject(body.projectCode());
        if (body.version() == null || body.version() < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Version must be positive");
        }
        var updated = registry.assignIndependentLabel(id, label, body.version(), session.user().getUsername());
        audit.record(session, "PROMPT_LABEL_ASSIGNED", KIND, Long.toString(id),
                Map.of("label", label, "version", body.version()));
        return ApiResult.ok(new IndependentSummary(id, updated.summary(), resources.actions(session, KIND, Long.toString(id))));
    }

    private PlatformAuthenticatedSession require(HttpServletRequest request, long id, String action) {
        var session = authorization.requireAuthenticated(request);
        if (id <= 0 || !resources.allows(session, KIND, Long.toString(id), action)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Prompt resource access denied");
        }
        return session;
    }

    private static void rejectProject(String projectCode) {
        if (StringUtils.hasText(projectCode)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Independent prompts have no project scope");
        }
    }
}
