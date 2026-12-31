package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.ProjectModuleCatalog;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Directory;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Project;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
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
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/registry/projects/{projectCode}/business-resources")
public class BusinessResourcesController {
    private final PlatformRequestAuthorization authorization;
    private final BusinessResourceDirectory directory;
    private final BusinessModuleArchive archive;
    private final ModuleSuggestionConfirmation confirmation;
    private final BusinessResourceGovernance governance;

    @GetMapping
    public ResponseEntity<Directory> get(@PathVariable String projectCode, HttpServletRequest request) {
        return response(directory.get(project(projectCode, request, false)));
    }

    @PostMapping("/modules")
    public ResponseEntity<Directory> create(@PathVariable String projectCode, HttpServletRequest request,
                                            @RequestBody ProjectModuleCatalog.Create command) {
        return response(directory.create(project(projectCode, request, true), command));
    }

    @PutMapping("/modules/{moduleKey}")
    public ResponseEntity<Directory> update(@PathVariable String projectCode, @PathVariable String moduleKey,
                                            HttpServletRequest request, @RequestBody ProjectModuleCatalog.Update command) {
        var project = project(projectCode, request, true);
        if ("ARCHIVED".equals(command.status())) {
            var actor = authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE,
                    "PROJECT", null, projectCode);
            archive.archive(project, moduleKey, command.expectedRevision(), actor.user().getId());
            return response(directory.get(project));
        }
        return response(directory.update(project, moduleKey, command));
    }

    @PutMapping("/assignments")
    public ResponseEntity<Directory> assign(@PathVariable String projectCode, HttpServletRequest request,
                                            @RequestBody ProjectModuleCatalog.Assignments command) {
        return response(directory.assign(project(projectCode, request, true), command));
    }

    @PostMapping("/module-suggestions/confirm")
    public ResponseEntity<Directory> confirmSuggestions(@PathVariable String projectCode, HttpServletRequest request,
                                                        @RequestBody ModuleSuggestionConfirmation.Request command) {
        return response(confirmation.confirm(project(projectCode, request, true), command));
    }

    private Project project(String code, HttpServletRequest request, boolean write) {
        var actor = authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_READ,
                "PROJECT", null, code);
        boolean canManage = actor.hasResourcePermission(PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, code);
        if (write && !canManage) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "缺少当前项目的维护权限");
        return directory.project(code, canManage);
    }

    private ResponseEntity<Directory> response(Directory view) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(governance.enrich(view));
    }
}
