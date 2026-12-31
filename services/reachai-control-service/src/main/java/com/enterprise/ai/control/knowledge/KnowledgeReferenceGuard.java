package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.common.knowledge.WorkflowKnowledgeScope;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/** Inspect the unfiltered Runtime projection. Never disclose hidden workflow names or project identities. */
@Component
@RequiredArgsConstructor
public class KnowledgeReferenceGuard {
    private final RuntimeProxyClient runtime;
    private final ObjectMapper json;

    public void beforeDelete(String code) {
        verify(code, null);
    }

    public void beforeMove(String code, JsonNode target) {
        verify(code, target);
    }

    private void verify(String code, JsonNode target) {
        JsonNode usage;
        try {
            var result = runtime.listKnowledgeUsage(List.of(code));
            if (result == null || !result.getStatusCode().is2xxSuccessful()) throw unavailable();
            usage = json.valueToTree(result.getBody());
        } catch (RuntimeException error) {
            throw unavailable();
        }
        if (usage == null || !usage.isArray() || usage.size() != 1 || !code.equals(usage.get(0).path("knowledgeBaseCode").asText())
                || !usage.get(0).path("workflows").isArray()) throw unavailable();
        for (var flow : usage.get(0).path("workflows")) {
            if (!flow.path("publishedReference").isBoolean()) throw unavailable();
            if (!flow.path("publishedReference").asBoolean()) continue;
            if (target == null) throw conflict("已发布的工作流仍在引用该库，请先移除引用再删除");
            if (!flow.path("publishedWriteReference").isBoolean()) throw unavailable();
            var project = flow.path("projectCode").asText(null);
            String scope = target.path("scope").asText();
            if ((flow.path("publishedWriteReference").asBoolean() && !"PROJECT".equals(scope))
                    || !new WorkflowKnowledgeScope(project, target.path("id").asLong(),
                            project == null && "RESOURCE".equals(scope)).inScope(scope, target.path("workspaceId").asText(null),
                            target.path("projectCode").asText(null))) {
                throw conflict("变更将影响已发布工作流的检索或写入，请先调整引用");
            }
        }
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂时无法核实已发布的知识库引用，请稍后重试");
    }
}
