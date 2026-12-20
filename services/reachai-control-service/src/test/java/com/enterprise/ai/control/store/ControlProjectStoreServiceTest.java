package com.enterprise.ai.control.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ControlProjectStoreServiceTest {

    private ControlProjectStoreService storeService;

    @BeforeEach
    void setUp() {
        storeService = new ControlProjectStoreService(null, new ObjectMapper());
    }

    @Test
    void putGetUpdateDeleteAndIsolateProjectsAcrossNamespaces() {
        var saved = storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                10L,
                "crm-service",
                List.of("customer", "cust_1024"),
                "preferences",
                Map.of("tier", "VIP", "channel", "飞书", "profile", Map.of("region", "CN-East")),
                null,
                null,
                null,
                3600), "sdk-tester");

        assertThat(saved.namespacePath()).isEqualTo("customer/cust_1024");
        assertThat(saved.namespace()).containsExactly("customer", "cust_1024");
        assertThat(saved.contentDigest()).hasSize(64);
        assertThat(saved.expiresAt()).isNotBlank();

        var fetched = storeService.getItem("crm-service", "customer/cust_1024", "preferences");
        assertThat(fetched.found()).isTrue();
        assertThat(fetched.item().value()).containsEntry("tier", "VIP");

        // Cross-project isolation
        var otherProj = storeService.getItem("erp-service", List.of("customer", "cust_1024"), "preferences");
        assertThat(otherProj.found()).isFalse();
        assertThat(otherProj.item()).isNull();

        // Update preserves key and updates digest
        var updated = storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                10L,
                "crm-service",
                "customer/cust_1024",
                "preferences",
                Map.of("tier", "SVIP", "channel", "企微"),
                null,
                null,
                null,
                null), "sdk-tester");
        assertThat(updated.contentDigest()).isNotEqualTo(saved.contentDigest());
        assertThat(updated.createdAt()).isEqualTo(saved.createdAt());

        var deleted = storeService.deleteItem("crm-service", List.of("customer", "cust_1024"), "preferences");
        assertThat(deleted.deleted()).isTrue();
        assertThat(storeService.getItem("crm-service", "customer/cust_1024", "preferences").found()).isFalse();
    }

    @Test
    void searchSupportsMetadataFilterLexicalCjkAndVectorHybridRanking() {
        storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                1L, "crm-service", List.of("ticket", "after_sales"), "t_101",
                Map.of("category", "refund", "summary", "客户申请冷链破损全额退款", "meta", Map.of("priority", "P0")),
                null, List.of(0.95f, 0.05f, 0.0f), "bge-m3", null), "tester");

        storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                1L, "crm-service", List.of("ticket", "after_sales"), "t_102",
                Map.of("category", "invoice", "summary", "增值税专用发票重开申请", "meta", Map.of("priority", "P2")),
                null, List.of(0.05f, 0.95f, 0.0f), "bge-m3", null), "tester");

        storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                1L, "crm-service", List.of("customer", "vip"), "c_201",
                Map.of("category", "refund", "summary", "历史退货白名单策略", "meta", Map.of("priority", "P0")),
                null, List.of(0.85f, 0.15f, 0.0f), "bge-m3", null), "tester");

        // 1) Namespace prefix + nested filter + CJK lexical query
        var lexicalHits = storeService.searchItems(new ControlProjectStoreService.SearchStoreCommand(
                "crm-service",
                List.of("ticket"),
                "冷链破损退款",
                null,
                Map.of("meta.priority", "P0"),
                10));
        assertThat(lexicalHits).hasSize(1);
        assertThat(lexicalHits.get(0).key()).isEqualTo("t_101");
        assertThat(lexicalHits.get(0).matchType()).isEqualTo("LEXICAL");

        // 2) Vector semantic search ranks t_102 first when querying invoice embedding direction
        var vectorHits = storeService.searchItems(new ControlProjectStoreService.SearchStoreCommand(
                "crm-service",
                "ticket",
                null,
                List.of(0.0f, 1.0f, 0.0f),
                null,
                10));
        assertThat(vectorHits).isNotEmpty();
        assertThat(vectorHits.get(0).key()).isEqualTo("t_102");
        assertThat(vectorHits.get(0).matchType()).isEqualTo("SEMANTIC");

        // 3) Namespace aggregation with maxDepth=1
        var topNamespaces = storeService.listNamespaces("crm-service", null, 1, 20);
        assertThat(topNamespaces).extracting(ControlProjectStoreService.StoreNamespaceSummary::namespacePath)
                .containsExactly("customer", "ticket");
        assertThat(topNamespaces.get(1).itemCount()).isEqualTo(2L);
    }

    @Test
    void rejectsInvalidNamespaceDepthOrCharacters() {
        assertThatThrownBy(() -> storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                1L, "crm-service", List.of("a", "b", "c", "d", "e", "f", "g"),
                "k1", Map.of("ok", true), null, null, null, null), "tester"))
                .isInstanceOf(ResponseStatusException.class);

        assertThatThrownBy(() -> storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                1L, "crm-service", "bad/../segment",
                "k1", Map.of("ok", true), null, null, null, null), "tester"))
                .isInstanceOf(ResponseStatusException.class);
    }
}
