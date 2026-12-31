package com.enterprise.ai.runtime.client.capability;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.ActiveKeys;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "reachai-capability-service", contextId = "runtimeModuleClient",
        url = "${services.capability-service.url:http://localhost:18605}",
        configuration = RuntimeCapabilityInternalAuthFeignConfig.class)
public interface RuntimeModuleClient {
    @GetMapping("/internal/capability/projects/by-id/{projectId}/modules/active-keys")
    ActiveKeys activeModuleKeys(@PathVariable("projectId") Long projectId);
}
