package com.enterprise.ai.runtime.client.control;

import com.enterprise.ai.common.agent.HostedAgentAccess;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.CallResult;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.Options;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.SearchResult;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;
import java.util.Map;

/** Control resolves the target employee from a signed personal principal or a live project session. */
@FeignClient(name = "reachai-control-personal-business",
        url = "${services.control-service.url:http://localhost:18603}",
        configuration = RuntimeAgentSkillInternalAuthFeignConfig.class)
public interface RuntimePersonalBusinessClient {
    @PostMapping("/internal/control/assistant-capabilities/application/pin")
    PinResult pin(@RequestBody PinRequest request);

    @PostMapping("/internal/control/assistant-capabilities/application/search")
    SearchResult search(@RequestBody SearchRequest request);

    @PostMapping("/internal/control/assistant-capabilities/application/call")
    CallResult call(@RequestBody CallRequest request);

    record PinRequest(String kind, String id, long projectId, String projectCode, AgentCapabilityScope scope) {}
    record Operation(String key, String name, String version) {}
    record PinResult(AgentCapabilityScope scope, List<Operation> operations) {}
    record ProjectEntry(String tenantId, String projectCode, String externalUserId, String sessionId) {}
    record SearchRequest(String kind, String id, String version, long platformUserId, long projectId, String projectCode,
                         AgentCapabilityScope scope, String query, Integer limit, Options options,
                         boolean catalog, List<String> queries, HostedAgentAccess host,
                         @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                         ProjectEntry entry) {
    }
    record CallRequest(String kind, String id, String version, long platformUserId, long projectId, String projectCode,
                       AgentCapabilityScope scope, String toolName, Map<String,Object> arguments, String revision,
                       String rootKind, String rootId, String rootVersion,
                       String parentKind, String parentId, String parentVersion, HostedAgentAccess host,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                       ProjectEntry entry) {
        public CallRequest(String kind, String id, String version, long platformUserId, long projectId, String projectCode,
                           AgentCapabilityScope scope, String toolName, Map<String,Object> arguments, String revision,
                           String rootKind, String rootId, String rootVersion,
                           String parentKind, String parentId, String parentVersion, HostedAgentAccess host) {
            this(kind, id, version, platformUserId, projectId, projectCode, scope, toolName, arguments, revision,
                    rootKind, rootId, rootVersion, parentKind, parentId, parentVersion, host, null);
        }
    }
}
