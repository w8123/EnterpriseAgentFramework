package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.enterprise.ai.control.client.model.ControlModelChatClient.*;
import com.enterprise.ai.control.mcp.application.employee.BusinessHybridSearch.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BusinessHybridSearchTest {
    private final ControlModelChatClient models = mock(ControlModelChatClient.class);
    private final BusinessHybridSearch search = new BusinessHybridSearch(models, "embed", "rerank");
    private final List<Document> docs = List.of(new Document("stock", "库存", "warehouse"),
            new Document("po", "采购订单", "procurement"));

    @AfterEach void close() { search.close(); }

    @Test void lexicalOnlyIsBoundedAndMatchesChineseAndIdentifiers() {
        var options = new BusinessHybridSearch.Options(false, "embed", "rerank");
        assertEquals(List.of(1), search.rank("t", "p", "ACTION", "订单", docs, 1, options));
        assertEquals(List.of(0), search.rank("t", "p", "ACTION", "STOCK", docs, 1, options));
        assertTrue(search.rank("t", "p", "ACTION", "工资", docs, 8, options).isEmpty());
        var score = BusinessBm25.scores("ORDER", List.of("order", "order order", "invoice"));
        assertTrue(score[1] > score[0] && score[0] > 0 && score[2] == 0);
        verifyNoInteractions(models);
    }

    @Test void semanticOnlyMatchCachesDocumentsWithinTenantProjectAndKind() {
        List<Integer> sizes = new ArrayList<>();
        when(models.embedForProject(any())).thenAnswer(inv -> {
            ProjectEmbeddingRequest request = inv.getArgument(0);
            sizes.add(request.texts().size());
            assertEquals("embed", request.modelInstanceId());
            return ApiResult.ok(new ProjectEmbeddingResponse("m", "p", 2, request.texts().stream()
                    .map(t -> t.startsWith("po ") ? List.of(0f, 1f) : List.of(1f, 0f)).toList()));
        });
        for (String tenant : List.of("a", "a", "b"))
            assertEquals(List.of(0), search.rank(tenant, "p", "PAGE", "余量", docs, 8, null));
        search.rank("a", "q", "PAGE", "余量", docs, 8, null);
        search.rank("a", "p", "ACTION", "余量", docs, 8, null);
        search.rank("a", "p", "PAGE", "余量", List.of(new Document("stock", "新版", "")), 8, null);
        assertEquals(List.of(3, 1, 3, 3, 3, 2), sizes);
    }

    @Test void slowModelFallsBackAndDoesNotBlockTheTurn() {
        search.timeoutMs = 80;
        var started = new java.util.concurrent.CountDownLatch(1);
        when(models.embedForProject(any())).thenAnswer(inv -> {
            started.countDown();
            Thread.sleep(5000);
            return null;
        });
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), () ->
                assertEquals(List.of(0), search.rank("t", "p", "INTERFACE", "库存", docs, 5, null)));
        assertEquals(0, started.getCount());
    }

    @Test void coldCatalogBatchesVectorsAndKeepsPublishedWorkflowsOutOfModels() throws Exception {
        var catalog = new ArrayList<Document>();
        catalog.add(new Document("flow", "库存流程", "", false, "FLOW.CODE"));
        for (int i = 0; i < 160; i++) catalog.add(new Document("item" + i, "库存", "", true, "erp." + i));
        var inputs = new java.util.concurrent.CopyOnWriteArrayList<List<String>>();
        var batches = new java.util.concurrent.CountDownLatch(4);
        when(models.embedForProject(any())).thenAnswer(inv -> {
            ProjectEmbeddingRequest req = inv.getArgument(0);
            inputs.add(req.texts());
            batches.countDown();
            return ApiResult.ok(new ProjectEmbeddingResponse("m", "p", 2, req.texts().stream()
                    .map(t -> List.of(1f, 0f)).toList()));
        });
        var hits = search.rank("t", "p", "INTERFACE", "erp.159", catalog, 8, null);
        assertEquals(160, hits.get(0));
        assertEquals(8, hits.size());
        assertTrue(batches.await(3, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(List.of(49, 48, 48, 16), inputs.stream().map(List::size).toList());
        assertFalse(inputs.stream().flatMap(List::stream).anyMatch(t -> t.contains("FLOW.CODE")));
        assertEquals(0, search.rank("t", "p", "INTERFACE", "FLOW.CODE", catalog, 1, null).get(0));
        var requests = org.mockito.ArgumentCaptor.forClass(ProjectRerankRequest.class);
        verify(models, atLeastOnce()).rerankForProject(requests.capture());
        assertTrue(requests.getAllValues().stream().flatMap(req -> req.documents().stream())
                .noneMatch(t -> t.contains("FLOW.CODE")));
    }

    @Test void rerankCanReorderButCannotDisplaceExactOrInjectForeignCandidates() {
        when(models.embedForProject(any())).thenThrow(new IllegalStateException("offline"));
        var items = List.of(new Document("a", "订单", ""), new Document("b", "销售订单", ""));
        when(models.rerankForProject(any())).thenReturn(ApiResult.ok(new ProjectRerankResponse("m", "p",
                List.of(new RerankItem(1, 1, "foreign")))));
        assertEquals(List.of(1, 0), search.rank("a", "p", "ACTION", "查订单", items, 8, null));
        assertEquals(List.of(0, 1), search.rank("a", "p", "ACTION", "订单", items, 8, null));
        when(models.rerankForProject(any())).thenReturn(ApiResult.ok(new ProjectRerankResponse("m", "p",
                List.of(new RerankItem(33, 1, "foreign")))));
        assertEquals(List.of(0, 1), search.rank("a", "p", "ACTION", "查订单", items, 8, null));
    }
}
