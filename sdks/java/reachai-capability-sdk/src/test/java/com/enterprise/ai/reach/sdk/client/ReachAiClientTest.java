package com.enterprise.ai.reach.sdk.client;

import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflow;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflowCall;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflowResult;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReachAiClientTest {

    public static class OrderSummary {
        public String summary;
    }

    static class Orders {
        @ReachCapability(name = "order.summary")
        public OrderSummary summarize(@ReachParam(name = "orderId") String orderId) {
            throw new AssertionError("host only");
        }
    }

    @Test
    void unifiedFacadeDelegatesResourcesWorkflowsAndPublishedClients() {
        ReachAiClientConfig config = ReachAiClientConfig.builder()
                .endpoint("https://reachai.example.com")
                .projectCode("erp")
                .appKey("erp-key")
                .appSecret("erp-secret")
                .build();

        ReachAiResources resources = new ReachAiResources(
                () -> config,
                (url, headers, body) -> {
                    if (url.endsWith("/model/generate")) {
                        String req = new String(body, StandardCharsets.UTF_8);
                        if (req.contains("\"format\":\"json\"")) {
                            return "{\"code\":200,\"data\":{\"summary\":\"JSON摘要\"}}";
                        }
                        return "{\"code\":200,\"data\":\"文本摘要\"}";
                    }
                    if (url.endsWith("/knowledge/search")) {
                        return "{\"code\":200,\"data\":[{\"chunkId\":\"c1\",\"fileId\":\"f1\",\"title\":\"政策\",\"score\":0.92,\"content\":\"七天无理由\"}]}";
                    }
                    throw new IllegalStateException("Unexpected URL: " + url);
                });

        ReachWorkflowClient workflows = new ReachWorkflowClient(
                () -> config,
                (method, url, headers, body) -> {
                    String payload = new String(body, StandardCharsets.UTF_8);
                    assertTrue(payload.contains("\"conversationId\":\"conv-42\""));
                    return "{\"code\":200,\"data\":{\"executionId\":\"wfe_1\",\"traceId\":\"tr_1\",\"status\":\"COMPLETED\","
                            + "\"success\":true,\"waiting\":false,\"conversationId\":\"conv-42\","
                            + "\"structuredOutput\":{\"summary\":\"已处理订单 ORD-9\"}}}";
                },
                (url, headers, body, consumer) -> { });

        ReachAiClient client = new ReachAiClient(() -> config, resources, workflows);

        assertEquals("文本摘要", client.generate("default", "hi"));
        assertEquals("JSON摘要", client.generateJson("default", "hi", OrderSummary.class).summary);
        List<ReachAiResources.Evidence> hits = client.searchKnowledge("policy", "退货", 3);
        assertEquals(1, hits.size());
        assertEquals("七天无理由", hits.get(0).getContent());

        Orders orders = new Orders();
        ReachWorkflow<String, OrderSummary> flow = ReachWorkflow.define("order-summary", String.class, OrderSummary.class)
                .inputName("orderId")
                .step("sum", orders::summarize)
                .build();
        ReachWorkflowCall<String, OrderSummary> call = client.bindWorkflow(
                flow, ReachWorkflowClient.RunOptions.defaults().conversationId("conv-42"));
        ReachWorkflowResult<OrderSummary> typed = call.run("ORD-9");
        assertTrue(typed.isSuccess());
        assertEquals("已处理订单 ORD-9", typed.getOutput().summary);
        assertEquals("wfe_1", typed.getRunId());
        assertEquals("tr_1", typed.getTraceId());

        assertNotNull(client.publishedToolsAsEmployee(() -> "emp-token"));
        assertNotNull(client.publishedToolsAsApp(() -> "app-token"));
        assertNotNull(client.publishedAgent(() -> "a2a-key"));
    }
}
