package com.enterprise.ai.capability.module;

import com.enterprise.ai.capability.internalauth.CapabilityVerifiedInternalServiceAuth;
import com.enterprise.ai.common.capability.ProjectModuleCatalog;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.*;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Control owns writes and checks project ACLs. Runtime can only resolve active keys. */
@RestController
@RequestMapping("/internal/capability/projects/by-id/{projectId}/modules")
@RequiredArgsConstructor
public class ProjectModuleInternalController {
    private final ProjectModuleService modules;

    @GetMapping("/active-keys")
    public ActiveKeys activeKeys(@PathVariable("projectId") Long projectId) {
        return modules.activeKeys(projectId);
    }

    @PostMapping("/{moduleKey}/archive")
    public Entry archive(@PathVariable("projectId") Long projectId, @PathVariable("moduleKey") String key,
                         @RequestBody Archive body, HttpServletRequest request) {
        return modules.archive(projectId, key, body, actor(request));
    }

    @GetMapping
    public ProjectModuleCatalog get(@PathVariable("projectId") Long projectId) {
        return modules.get(projectId);
    }

    @GetMapping("/scope")
    public ProjectModuleCatalog.Scope scope(@PathVariable("projectId") Long projectId) {
        return modules.scope(projectId);
    }

    @PostMapping("/create")
    public ProjectModuleCatalog create(@PathVariable("projectId") Long projectId, @RequestBody Create body,
                                       HttpServletRequest request) {
        return modules.create(projectId, body, actor(request));
    }

    @PostMapping("/{moduleKey}/update")
    public ProjectModuleCatalog update(@PathVariable("projectId") Long projectId,
                                       @PathVariable("moduleKey") String moduleKey, @RequestBody Update body,
                                       HttpServletRequest request) {
        return modules.update(projectId, moduleKey, body, actor(request));
    }

    @PostMapping("/assign")
    public ProjectModuleCatalog assign(@PathVariable("projectId") Long projectId, @RequestBody Assignments body,
                                       HttpServletRequest request) {
        return modules.assign(projectId, body, actor(request));
    }

    private static Long actor(HttpServletRequest request) {
        Object identity = request.getAttribute(CapabilityVerifiedInternalServiceAuth.REQUEST_ATTR);
        if (!(identity instanceof CapabilityVerifiedInternalServiceAuth auth)) {
            throw new IllegalArgumentException("缺少受信调用身份");
        }
        if ("control-service".equals(auth.identityUserId())) return null;
        try {
            long id = Long.parseLong(auth.identityUserId());
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {
            // Do not echo a malformed actor in the response.
        }
        throw new IllegalArgumentException("调用身份无效");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> invalid(IllegalArgumentException invalid) {
        return Map.of("code", "INVALID_PROJECT_MODULE", "message", invalid.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> conflict(IllegalStateException conflict) {
        return Map.of("code", "PROJECT_MODULE_CONFLICT", "message", conflict.getMessage());
    }
}
