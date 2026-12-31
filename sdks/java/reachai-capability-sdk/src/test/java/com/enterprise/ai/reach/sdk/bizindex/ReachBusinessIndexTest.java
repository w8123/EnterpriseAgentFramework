package com.enterprise.ai.reach.sdk.bizindex;

import com.enterprise.ai.reach.sdk.client.ReachAiClient;
import com.enterprise.ai.reach.sdk.client.ReachAiClientConfig;
import com.enterprise.ai.reach.sdk.client.ReachAiResources;
import com.enterprise.ai.reach.sdk.client.ReachWorkflowClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ReachBusinessIndexTest {
    private final ObjectMapper json = new ObjectMapper();

    @ReachIndex(name = "订单", sourceSystem = "orders")
    static class Order {
        @ReachIndexId long key = 1;
        @ReachIndexRevision long revision = 2;
        @ReachIndexField(semantic = true, keyword = true, label = "名称") String name = "采购";
        @ReachIndexField(filterable = true, type = "number") int quantity = 3;
        String password = "secret";
    }

    @Test
    void projectsOnlyOptedInFieldsAndRequiresMatchingReceipts() {
        List<JsonNode> requests = new ArrayList<>();
        ReachBusinessIndex index = new ReachBusinessIndex("orders", (op, body) -> {
            requests.add(body);
            if ("declare".equals(op)) return json.createObjectNode().put("indexCode", "orders").put("status", "PENDING");
            var receipt = json.createObjectNode().put("received", 1).put("accepted", 0).put("unchanged", 1).put("failed", 0);
            receipt.putArray("items").addObject().put("bizId", "1").put("revision", 2).put("status", "UNCHANGED");
            return receipt;
        });
        assertEquals("PENDING", index.declare(Order.class).get("status").textValue());
        assertTrue(requests.get(0).get("fieldSchema").asText().contains("semantic"));
        index.upsert(new Order());
        assertEquals("采购", requests.get(1).at("/fields/name").textValue());
        assertFalse(requests.toString().contains("secret"));
        List<String> checkpoints = new ArrayList<>();
        assertEquals(1, index.initialize(null, cursor -> new ReachBusinessIndex.Page(
                cursor == null ? List.of(new Order()) : Collections.emptyList(), "next"), checkpoints::add));
        assertEquals(List.of("next"), checkpoints);
        assertThrows(ReachBusinessIndex.WriteException.class, () -> index.initialize("next", cursor ->
                new ReachBusinessIndex.Page(List.of(ReachBusinessIndex.record("2", 1, Map.of("name", "new"))), "bad"),
                checkpoints::add));
        assertEquals(List.of("next"), checkpoints);
        assertThrows(IllegalArgumentException.class, () -> index.delete("1", 0));
        assertThrows(ReachBusinessIndex.WriteException.class, () -> index.delete("1", 3));
    }

    @Test
    void signedClientReturnsOnlyAuthorizedRowsInRankOrder() {
        ReachAiClientConfig config = ReachAiClientConfig.builder().endpoint("http://registry").projectCode("demo")
                .appKey("key").appSecret("secret").build();
        ReachAiResources resources = new ReachAiResources(() -> config, (url, headers, bytes) -> {
            assertTrue(url.endsWith("/projects/demo/biz-index/orders/search"));
            int count = json.readTree(bytes).get("topK").asInt();
            var envelope = json.createObjectNode().put("code", 200);
            var hits = envelope.putObject("data").put("costMs", 2).putArray("results");
            for (int i = 0; i < count; i++) hits.addObject().put("bizId", String.valueOf(i))
                    .put("score", 1.0).put("sourceVersion", "p2").put("text", "hidden");
            return envelope.toString();
        });
        ReachAiClient client = new ReachAiClient(() -> config, resources, new ReachWorkflowClient(config));
        ReachBusinessIndex index = client.businessIndex("orders");
        List<List<String>> batches = new ArrayList<>();
        List<String> visible = index.searchVisible("采购", 2, ids -> {
            batches.add(ids);
            return Map.of("3", "three", "2", "two", "unrequested", "hidden");
        });
        assertEquals(List.of("two", "three"), visible);
        assertEquals(List.of(List.of("0", "1"), List.of("2", "3")), batches);
        assertTrue(index.searchVisible("采购", 1, ids -> Collections.emptyMap()).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> client.businessIndex("../orders"));
    }
}
