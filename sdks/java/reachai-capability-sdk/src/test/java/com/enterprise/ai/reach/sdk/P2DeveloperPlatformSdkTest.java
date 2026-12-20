package com.enterprise.ai.reach.sdk;

import com.enterprise.ai.reach.sdk.client.ReachAiClient;
import com.enterprise.ai.reach.sdk.client.ReachAiClientConfig;
import com.enterprise.ai.reach.sdk.client.ReachAiResources;
import com.enterprise.ai.reach.sdk.client.ReachWorkflowClient;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class P2DeveloperPlatformSdkTest {

    @Test
    void storeClientAndAdvancedKnowledgeSearchSignAndParseP2Payloads() {
        ReachAiClientConfig cfg = ReachAiClientConfig.builder()
                .endpoint("https://reach.example.com")
                .projectCode("crm-service")
                .appKey("ak_p2")
                .appSecret("sk_p2")
                .build();
        final List<String> seenRequests = new ArrayList<String>();

        ReachAiResources resources = new ReachAiResources(
                () -> cfg,
                (url, headers, body) -> {
                    String bodyStr = new String(body, StandardCharsets.UTF_8);
                    seenRequests.add(url + " " + bodyStr);
                    if (url.endsWith("/store/put")) {
                        return "{\"code\":200,\"data\":{\"projectCode\":\"crm-service\",\"namespace\":[\"customer\",\"cust_1024\"],\"namespacePath\":\"customer/cust_1024\",\"key\":\"prefs\",\"value\":{\"tier\":\"VIP\"},\"contentDigest\":\"abc123\",\"embeddingModel\":\"bge-m3\"}}";
                    }
                    if (url.endsWith("/store/get")) {
                        if (bodyStr.contains("\"missing\"")) {
                            return "{\"code\":200,\"data\":{\"found\":false,\"item\":null}}";
                        }
                        return "{\"code\":200,\"data\":{\"found\":true,\"item\":{\"projectCode\":\"crm-service\",\"namespace\":[\"customer\",\"cust_1024\"],\"namespacePath\":\"customer/cust_1024\",\"key\":\"prefs\",\"value\":{\"tier\":\"VIP\"}}}}";
                    }
                    if (url.endsWith("/store/delete")) {
                        return "{\"code\":200,\"data\":{\"deleted\":true,\"namespace\":[\"customer\",\"cust_1024\"],\"namespacePath\":\"customer/cust_1024\",\"key\":\"prefs\"}}";
                    }
                    if (url.endsWith("/store/search")) {
                        return "{\"code\":200,\"data\":[{\"namespace\":[\"customer\",\"cust_1024\"],\"namespacePath\":\"customer/cust_1024\",\"key\":\"prefs\",\"value\":{\"tier\":\"VIP\"},\"score\":0.92,\"matchType\":\"HYBRID\"}]}";
                    }
                    if (url.endsWith("/store/namespaces")) {
                        return "{\"code\":200,\"data\":[{\"namespace\":[\"customer\"],\"namespacePath\":\"customer\",\"itemCount\":3}]}";
                    }
                    if (url.endsWith("/knowledge/search")) {
                        return "{\"code\":200,\"data\":[{\"chunkId\":\"c1\",\"fileId\":\"f1\",\"title\":\"Refund Policy\",\"score\":0.88,\"content\":\"Core clause\",\"sectionPath\":\"2.1\",\"parentContext\":\"Full section 2.1 context\"}]}";
                    }
                    throw new IllegalStateException("Unexpected URL: " + url);
                });

        ReachWorkflowClient workflows = new ReachWorkflowClient(
                () -> cfg,
                (method, url, headers, body) -> "{\"code\":200,\"data\":{}}",
                null);
        ReachAiClient client = new ReachAiClient(() -> cfg, resources, workflows);

        Map<String, Object> val = new LinkedHashMap<String, Object>();
        val.put("tier", "VIP");
        ReachAiResources.StoreItem put = client.storePut(
                Arrays.asList("customer", "cust_1024"),
                "prefs",
                val,
                ReachAiResources.StorePutOptions.defaults().embeddingAlias("default_embed").ttlSeconds(3600));
        assertEquals("customer/cust_1024", put.getNamespacePath());
        assertEquals("VIP", put.getValue().get("tier"));
        assertTrue(seenRequests.get(0).contains("\"embeddingAlias\":\"default_embed\""));

        ReachAiResources.StoreItem got = client.storeGet(Arrays.asList("customer", "cust_1024"), "prefs");
        assertNotNull(got);
        assertEquals("VIP", got.getValue().get("tier"));
        assertNull(client.storeGet(Arrays.asList("customer", "cust_1024"), "missing"));

        List<ReachAiResources.StoreSearchHit> hits = client.storeSearch(
                ReachAiResources.StoreSearchOptions.defaults()
                        .namespacePrefix("customer")
                        .query("VIP refund")
                        .filter(Collections.<String, Object>singletonMap("tier", "VIP"))
                        .embeddingAlias("default_embed")
                        .limit(5));
        assertEquals(1, hits.size());
        assertEquals("HYBRID", hits.get(0).getMatchType());

        List<ReachAiResources.StoreNamespaceSummary> ns = client.storeNamespaces(
                Collections.singletonList("customer"), Integer.valueOf(2), Integer.valueOf(10));
        assertEquals(1, ns.size());
        assertEquals(3L, ns.get(0).getItemCount());

        assertTrue(client.storeDelete(Arrays.asList("customer", "cust_1024"), "prefs"));

        List<ReachAiResources.Evidence> ev = client.searchKnowledge(
                "kb_policy", "refund", 4, Arrays.asList("return policy", "cold chain refund"), Integer.valueOf(1));
        assertEquals(1, ev.size());
        assertEquals("Full section 2.1 context", ev.get(0).getParentContext());
        assertTrue(seenRequests.get(seenRequests.size() - 1).contains("\"contextWindowChunks\":1"));

        assertThrows(IllegalArgumentException.class,
                () -> client.storeGet(Arrays.asList("customer", ".."), "prefs"));
    }
}
