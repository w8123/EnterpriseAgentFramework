package com.enterprise.ai.runtime.client.control;

import com.enterprise.ai.common.resources.SdkResourceBinding;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(name = "reachai-control-sdk-grants", url = "${services.control-service.url:http://localhost:18603}",
        configuration = RuntimeAgentSkillInternalAuthFeignConfig.class)
public interface RuntimeSdkResourceGrantClient {
    @PostMapping("/internal/control/sdk-resource-grants/check")
    SdkResourceBinding.Decision check(@RequestBody SdkResourceBinding.Check request);
}
