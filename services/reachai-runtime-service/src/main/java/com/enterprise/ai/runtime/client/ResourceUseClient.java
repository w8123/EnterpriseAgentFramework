package com.enterprise.ai.runtime.client;

import com.enterprise.ai.runtime.client.control.RuntimeAgentSkillInternalAuthFeignConfig;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/** Re-evaluate the application's exact grant, independently of the editor's rights. */
@FeignClient(name = "reachai-control-resource-access", url = "${services.control-service.url:http://localhost:18603}",
        configuration = RuntimeAgentSkillInternalAuthFeignConfig.class)
public interface ResourceUseClient {
    record Request(String appKind, String appId, String resourceKind, String resourceId) {}
    record Decision(boolean allowed, boolean externalQuery) {
    }

    @PostMapping("/internal/control/resource-access/check")
    Decision check(@RequestBody Request request);

    default Decision require(String appKind, String appId, String resourceKind, String resourceId) {
        Decision decision = check(new Request(appKind, appId, resourceKind, resourceId));
        if (decision == null || !decision.allowed())
            throw new IllegalArgumentException("该应用尚未获准使用此资源或授权已失效 (" + resourceKind + ")");
        return decision;
    }
}
