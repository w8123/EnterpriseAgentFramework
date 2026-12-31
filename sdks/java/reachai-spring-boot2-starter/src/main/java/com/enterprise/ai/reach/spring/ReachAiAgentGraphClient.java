package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestHeaders;
import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner;
import com.enterprise.ai.reach.sdk.graph.ReachAgentGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraphSpec;
import com.enterprise.ai.reach.sdk.agent.ReachAgent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Pushes code-defined {@link ReachAgentGraph} beans to ReachAI as Workflows.
 * Requests carry the request-bound project signature; ReachAI rejects unsigned sync.
 */
public class ReachAiAgentGraphClient {

    private final ReachAiRegistryProperties properties;
    private final ReachAiRegistryTransport transport;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ReachAiAgentGraphClient(ReachAiRegistryProperties properties,
                                   ReachAiRegistryTransport transport) {
        this.properties = properties;
        this.transport = transport;
    }

    public String sync(List<ReachAgentGraph> graphs) {
        List<ReachAgentGraph> definitions = graphs == null ? new ArrayList<ReachAgentGraph>() : graphs;
        for (ReachAgentGraph graph : definitions) {
            for (ReachGraphSpec.Node node : graph.getGraphSpec().getNodes()) {
                String type = node.getType().trim().toUpperCase(java.util.Locale.ROOT);
                String invalid = ReachGraph.invalidNodeField(type,
                        node.getConfig() == null ? java.util.Collections.emptyMap() : node.getConfig());
                if (invalid != null) throw new IllegalArgumentException(type + " invalid config." + invalid);
            }
        }
        return syncDefinitions("agent-graphs", "graphs", definitions);
    }

    public String syncAgents(List<ReachAgent> definitions) {
        return syncDefinitions("agents", "agents", definitions);
    }

    private String syncDefinitions(String resource, String collection, List<?> definitions) {
        requireConfigured();
        String projectCode = properties.getProject().getCode().trim();
        if (!projectCode.matches("[a-z0-9][a-z0-9_-]{0,95}")) {
            throw new IllegalStateException("ReachAI project code must be normalized before agent graph sync");
        }
        Map<String, Object> request = new LinkedHashMap<String, Object>();
        request.put("syncId", UUID.randomUUID().toString());
        request.put("source", "STARTER");
        if ("agent-graphs".equals(resource)) request.put("apply", Boolean.TRUE);
        request.put(collection, definitions);
        return post(projectCode, resource + "/sync", request);
    }

    /** Optional JVM host telemetry. The request contains no employee identity, business values or exception messages. */
    public String reportWorkflowEvent(UUID runId, String workflowCode, Long sourceRevision, String stepId,
                                      String state, long timestampMs) {
        requireConfigured();
        if (sourceRevision == null || sourceRevision <= 0) throw new IllegalArgumentException("Workflow telemetry requires a positive source revision");
        Map<String, Object> event = new LinkedHashMap<String, Object>();
        event.put("runId", runId); event.put("workflowCode", workflowCode); event.put("sourceRevision", sourceRevision);
        event.put("stepId", stepId); event.put("state", state); event.put("timestampMs", timestampMs);
        return post(properties.getProject().getCode().trim(), "workflow-run-events", event);
    }

    private String post(String projectCode, String operation, Map<String, Object> request) {
        if (!projectCode.matches("[a-z0-9][a-z0-9_-]{0,95}")) throw new IllegalStateException("Invalid ReachAI project code");
        String path = "/api/registry/projects/" + projectCode + "/" + operation;
        try {
            byte[] exactBody = objectMapper.writeValueAsBytes(request);
            ReachAiProjectRequestHeaders signed = ReachAiProjectRequestSigner.sign(
                    properties.getRegistry().getAppKey(),
                    properties.getRegistry().getAppSecret(),
                    projectCode,
                    "POST",
                    path,
                    exactBody);
            return transport.exchange("POST", trimTrailingSlash(properties.getRegistry().getUrl()) + path,
                    signed.toHttpHeaders(), exactBody);
        } catch (Exception failure) {
            throw new IllegalStateException("ReachAI " + operation + " failed", failure);
        }
    }

    private void requireConfigured() {
        if (properties == null
                || !StringUtils.hasText(properties.getRegistry().getUrl())
                || !StringUtils.hasText(properties.getProject().getCode())
                || !StringUtils.hasText(properties.getRegistry().getAppKey())
                || !StringUtils.hasText(properties.getRegistry().getAppSecret())) {
            throw new IllegalStateException(
                    "ReachAI project code, registry URL, app key and app secret are required for agent graph sync");
        }
    }

    private static String trimTrailingSlash(String value) {
        String normalized = value == null ? "" : value.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }
}
