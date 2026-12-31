package com.enterprise.ai.control.client.capability;

import com.enterprise.ai.common.capability.ProjectModuleCatalog;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(name = "reachai-capability-project-modules",
        url = "${services.capability-service.url:http://localhost:18605}",
        configuration = CapabilityProjectOnboardingFeignConfig.class)
public interface ProjectModuleClient {
    @GetMapping("/internal/capability/projects/by-id/{projectId}/modules")
    ProjectModuleCatalog get(@PathVariable("projectId") Long projectId);

    @GetMapping("/internal/capability/projects/by-id/{projectId}/modules/scope")
    ProjectModuleCatalog.Scope scope(@PathVariable("projectId") Long projectId);

    @PostMapping("/internal/capability/projects/by-id/{projectId}/modules/create")
    ProjectModuleCatalog create(@PathVariable("projectId") Long projectId,
                                @RequestBody ProjectModuleCatalog.Create request);

    @PostMapping("/internal/capability/projects/by-id/{projectId}/modules/{moduleKey}/update")
    ProjectModuleCatalog update(@PathVariable("projectId") Long projectId,
                                @PathVariable("moduleKey") String moduleKey,
                                @RequestBody ProjectModuleCatalog.Update request);

    @PostMapping("/internal/capability/projects/by-id/{projectId}/modules/{moduleKey}/archive")
    ProjectModuleCatalog.Entry archive(@PathVariable("projectId") Long projectId,
                                       @PathVariable("moduleKey") String moduleKey,
                                       @RequestBody ProjectModuleCatalog.Archive request);

    @PostMapping("/internal/capability/projects/by-id/{projectId}/modules/assign")
    ProjectModuleCatalog assign(@PathVariable("projectId") Long projectId,
                                @RequestBody ProjectModuleCatalog.Assignments request);
}
