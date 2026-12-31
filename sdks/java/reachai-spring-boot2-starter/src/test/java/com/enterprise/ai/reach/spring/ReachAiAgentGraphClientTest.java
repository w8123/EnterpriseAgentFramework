package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestHeaders;
import com.enterprise.ai.reach.sdk.graph.ReachAgentGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraphSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.security.MessageDigest;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReachAiAgentGraphClientTest {

    @Test
    void refusesRetiredFieldsBeforeSigningAMutatedGraph() {
        ReachAiAgentGraphClient client = new ReachAiAgentGraphClient(new ReachAiRegistryProperties(),
                (method, target, sent, payload) -> { throw new AssertionError("Invalid graph reached transport"); });
        ReachAgentGraph graph = ReachGraph.workflow("check").knowledgeWrite("w", "kb", "title", "input").build();
        ReachGraphSpec.Node node = graph.getGraphSpec().getNodes().get(0);
        node.setConfig(Collections.<String, Object>singletonMap("mode", "draft"));
        assertThrows(IllegalArgumentException.class, () -> client.sync(Collections.singletonList(graph)));
        node.setConfig(Collections.<String, Object>singletonMap("tags", Collections.emptyList()));
        assertThrows(IllegalArgumentException.class, () -> client.sync(Collections.singletonList(graph)));
        node.setType("HUMAN_APPROVAL");
        node.setConfig(Collections.<String, Object>singletonMap("approvers", Collections.emptyList()));
        assertThrows(IllegalArgumentException.class, () -> client.sync(Collections.singletonList(graph)));
    }

    @Test
    void postsGraphsWithRequestBoundProjectSignature() throws Exception {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com/");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("demo");
        AtomicReference<String> url = new AtomicReference<String>();
        AtomicReference<Map<String, String>> headers = new AtomicReference<Map<String, String>>();
        AtomicReference<byte[]> body = new AtomicReference<byte[]>();
        ReachAiAgentGraphClient client = new ReachAiAgentGraphClient(properties, (method, target, sent, payload) -> {
            url.set(target);
            headers.set(sent);
            body.set((byte[]) payload);
            return "{}";
        });

        client.sync(Collections.singletonList(new ReachAgentGraph("order-helper", "订单助手", null, null, null,
                1L, new ReachGraphSpec(), null)));

        assertEquals("https://reachai.example.com/api/registry/projects/demo/agent-graphs/sync", url.get());
        assertEquals("demo-key", headers.get().get(ReachAiProjectRequestHeaders.APP_KEY));
        assertNotNull(headers.get().get(ReachAiProjectRequestHeaders.SIGNATURE));
        assertEquals(sha256Hex(body.get()), headers.get().get(ReachAiProjectRequestHeaders.BODY_SHA256));
        JsonNode json = new ObjectMapper().readTree(body.get());
        assertEquals("STARTER", json.get("source").asText());
        assertEquals(true, json.path("apply").asBoolean());
        assertEquals(1L, json.at("/graphs/0/sourceRevision").longValue());
        assertEquals("order-helper", json.get("graphs").get(0).get("code").asText());
    }

    @Test
    void postsOnlySignedHostRunMetadata() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("orders");
        UUID id = UUID.randomUUID();
        ReachAiAgentGraphClient client = new ReachAiAgentGraphClient(properties, (method, url, headers, data) -> {
            assertEquals("POST", method);
            assertEquals("https://reachai.example.com/api/registry/projects/orders/workflow-run-events", url);
            byte[] body = (byte[]) data;
            assertEquals(com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner.bodySha256Hex(body),
                    headers.get(ReachAiProjectRequestHeaders.BODY_SHA256));
            assertNotNull(headers.get(ReachAiProjectRequestHeaders.SIGNATURE));
            JsonNode event = new ObjectMapper().readTree(body);
            assertEquals(6, event.size());
            assertEquals(id.toString(), event.path("runId").asText());
            assertEquals("refund", event.path("workflowCode").asText());
            assertEquals(2L, event.path("sourceRevision").asLong());
            assertEquals("calculate", event.path("stepId").asText());
            assertEquals("COMPLETED", event.path("state").asText());
            assertEquals(100L, event.path("timestampMs").asLong());
            return "received";
        });
        assertEquals("received", client.reportWorkflowEvent(id, "refund", 2L, "calculate", "COMPLETED", 100L));
    }

    @Test
    void sendsAgentsToTheirOwnSignedEndpoint() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getProject().setCode("orders");
        properties.getRegistry().setAppKey("key");
        properties.getRegistry().setAppSecret("secret");
        ReachAiAgentGraphClient client = new ReachAiAgentGraphClient(properties, (method, url, headers, data) -> {
            assertEquals("https://reachai.example.com/api/registry/projects/orders/agents/sync", url);
            JsonNode body = new ObjectMapper().readTree((byte[]) data);
            assertEquals(false, body.has("apply"));
            assertEquals("refunds", body.at("/agents/0/code").asText());
            assertEquals("refund-quote", body.at("/agents/0/workflows/0").asText());
            assertEquals("1.2.0", body.at("/agents/0/skills/acme~1refund").asText());
            assertEquals("erp", body.at("/agents/0/businessDiscovery/systems/0/projectCode").asText());
            assertEquals("false", body.at("/agents/0/businessDiscovery/ownerEnabled").asText());
            assertEquals("erp.refund", body.at("/agents/0/businessDiscovery/writeRequests/0/sourceRef").asText());
            assertEquals(17, body.at("/agents/0/marketTools/0/connectionId").asInt());
            assertEquals(com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner.bodySha256Hex((byte[]) data), headers.get(ReachAiProjectRequestHeaders.BODY_SHA256));
            return "{}";
        });
        client.syncAgents(Collections.singletonList(com.enterprise.ai.reach.sdk.agent.ReachAgent.define("refunds")
                .instructions("Check the policy").model("orders-model").workflow("refund-quote")
                .linkedProject(8, "erp").requestWrite(8, "erp", "CAPABILITY", "erp.refund")
                .marketTool(17, 4, 20, "b".repeat(64))
                .skill("acme/refund", "1.2.0").build()));
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }
}
