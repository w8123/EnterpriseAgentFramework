package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

/** Match the actual workflow version in the editor, including historical published pins. */
@Service
@RequiredArgsConstructor
public class AgentBusinessReferences {
    private final RuntimeProxyClient runtime;
    private final InternalServiceAuthSigner signer;
    private final ObjectMapper mapper;

    public record Usage(String key, String workflowId, String versionId, String stage) {}
    public record Result(boolean complete, Set<Usage> items) {}

    Result load(String project, Set<String> keys, String actor) {
        Map<String, List<String>> keysByRef = new LinkedHashMap<>();
        for (String k : keys) {
            if (k.startsWith("CAPABILITY:")) {
                keysByRef.computeIfAbsent(k.substring("CAPABILITY:".length()), ignored -> new ArrayList<>()).add(k);
            } else if (k.startsWith("HTTP_API:")) {
                keysByRef.computeIfAbsent(k.substring("HTTP_API:".length()), ignored -> new ArrayList<>()).add(k);
            }
        }
        var refs = List.copyOf(keysByRef.keySet());
        boolean complete = true;
        Set<Usage> items = new LinkedHashSet<>();
        try {
            for (int i = 0; i < refs.size(); i += 500) {
                var batch = refs.subList(i, Math.min(refs.size(), i + 500)).stream()
                        .filter(k -> k.startsWith(project + ":") || k.startsWith("http-api:" + project + ":"))
                        .map(k -> Map.of("qualifiedName", k)).toList();
                if (batch.size() < Math.min(refs.size() - i, 500)) complete = false;
                if (batch.isEmpty()) continue;
                byte[] body = mapper.writeValueAsBytes(Map.of("projectCode", project, "capabilities", batch));
                var data = runtime.capabilityReferences(signer.sign("POST", "/internal/runtime/capability-references",
                        InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, actor, body), body);
                if (!"COMPLETE".equals(data.get("state"))) complete = false;
                if (!(data.get("usages") instanceof List<?> usages)) return new Result(false, items);
                for (var row : usages) {
                    if (!(row instanceof Map<?, ?> use) || !"WORKFLOW".equals(use.get("kind"))
                            || use.get("versionId") == null) continue;
                    List<String> matchedKeys = keysByRef.get(String.valueOf(use.get("qualifiedName")));
                    if (matchedKeys == null) continue;
                    for (String matchedKey : matchedKeys) {
                        items.add(new Usage(matchedKey, String.valueOf(use.get("workflowId")),
                                String.valueOf(use.get("versionId")), String.valueOf(use.get("stage"))));
                    }
                }
            }
        } catch (Exception unavailable) {
            complete = false;
        }
        return new Result(complete, items);
    }
}
