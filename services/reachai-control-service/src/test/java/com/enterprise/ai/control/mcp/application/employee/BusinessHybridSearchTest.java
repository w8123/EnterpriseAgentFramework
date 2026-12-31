package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.enterprise.ai.control.client.model.ControlModelChatClient.*;
import com.enterprise.ai.control.mcp.application.employee.BusinessHybridSearch.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BusinessHybridSearchTest {
    private final ControlModelChatClient models = mock(ControlModelChatClient.class);
    private final BusinessHybridSearch search = new BusinessHybridSearch(models, "embed", "rerank");
    private final List<Document> docs = List.of(new Document("stock", "库存", "warehouse"),
            new Document("po", "采购订单", "procurement"));

    @AfterEach void close() { search.close(); }

    private static List<Document> longCatalog(int size) {
        return java.util.stream.IntStream.range(0, size)
                .mapToObj(i -> new Document("op" + i, "details", "x".repeat(1600))).toList();
    }

    private static ApiResult<ProjectEmbeddingResponse> embed(ProjectEmbeddingRequest request) {
        if (request.texts().size() > 64 || request.texts().stream().mapToInt(String::length).sum() > 64_000)
            throw new IllegalArgumentException("project embedding input exceeds the model service limit");
        return ApiResult.ok(new ProjectEmbeddingResponse("m", "p", 2, request.texts().stream()
                .map(t -> t.startsWith("op") && !t.startsWith("op0 ") ? List.of(0f, 1f) : List.of(1f, 0f)).toList()));
    }

    @Test void coldQueryAndDeferredBatchesBothRespectTheTotalCharacterLimit() throws Exception {
        var requests = new CopyOnWriteArrayList<List<String>>();
        var batches = new CountDownLatch(3);
        when(models.embedForProject(any())).thenAnswer(call -> {
            ProjectEmbeddingRequest request = call.getArgument(0);
            requests.add(request.texts());
            var response = embed(request);
            batches.countDown();
            return response;
        });
        var result = search.discover("tenant", "p", List.of("余量"), longCatalog(89), 8, null);
        assertEquals(List.of(0), result.hits(), "the cold search can already use semantic-only matches");
        assertTrue(batches.await(3, TimeUnit.SECONDS));
        assertEquals(List.of(40, 40, 10), requests.stream().map(List::size).toList());
        assertEquals(90, requests.stream().flatMap(Collection::stream).distinct().count());
        assertEquals(64_000, requests.get(1).stream().mapToInt(String::length).sum());
    }

    @Test void largeProjectGetsAnImmediateVectorMatchBeforeItsFullIndexIsBuilt() throws Exception {
        var store = mock(DiscoveryVectorStore.class);
        var saved = new CountDownLatch(1);
        doAnswer(call -> { saved.countDown(); return null; }).when(store).save(anyString(), anyMap());
        search.storage(store);
        var requests = new CopyOnWriteArrayList<List<String>>();
        var release = new CountDownLatch(1);
        when(models.embedForProject(any())).thenAnswer(call -> {
            ProjectEmbeddingRequest request = call.getArgument(0);
            requests.add(request.texts());
            if (!request.texts().contains("余量")) release.await(4, TimeUnit.SECONDS);
            return embed(request);
        });
        var catalog = longCatalog(1_333);
        try {
            var result = search.discover("tenant", "p", List.of("余量"), catalog, 8, null);
            assertEquals(List.of(0), result.hits());
            assertEquals("PARTIAL", result.diagnostics().get("embedding"));
            assertTrue(requests.get(0).size() <= 10);
            assertEquals(requests.get(0).size() - 1, result.diagnostics().get("indexed"));
        } finally { release.countDown(); }
        assertTrue(saved.await(5, TimeUnit.SECONDS));
        verify(store).save(anyString(), argThat(snapshot -> snapshot.size() == catalog.size()));
        assertEquals(1_334, requests.stream().flatMap(Collection::stream).distinct().count());
        assertEquals(1_334, requests.stream().mapToInt(List::size).sum());
        var next = search.discover("tenant", "p", List.of("余量"), catalog, 8, null);
        assertEquals("READY", next.diagnostics().get("embedding"));
        assertEquals(1_333, next.diagnostics().get("indexed"));
        assertEquals(List.of("余量"), requests.get(requests.size() - 1));
    }

    @Test void queryTimeoutFallsBackAndPrewarmsOnlyTheAuthorizedDirectoryWithoutTheQuery() throws Exception {
        var catalog = new ArrayList<>(longCatalog(300));
        catalog.add(new Document("flow", "excluded", "", false, "FLOW"));
        var embedded = new CountDownLatch(300);
        var background = new CopyOnWriteArrayList<String>();
        search.timeoutMs = 250;
        when(models.embedForProject(any())).thenAnswer(call -> {
            ProjectEmbeddingRequest request = call.getArgument(0);
            if (request.texts().contains("op299")) {
                Thread.sleep(5_000);
                return null;
            }
            var response = embed(request);
            background.addAll(request.texts());
            request.texts().forEach(t -> embedded.countDown());
            return response;
        });
        var result = search.discover("tenant", "p", List.of("op299"), catalog, 1, null);
        assertEquals(List.of(299), result.hits());
        assertEquals("UNAVAILABLE", result.diagnostics().get("embedding"));
        assertTrue(embedded.await(3, TimeUnit.SECONDS));
        assertEquals(300, background.size());
        assertTrue(background.stream().allMatch(t -> t.startsWith("op") && !t.equals("op299")));
    }

    @Test void thousandSimilarOperationsPreserveCrossModuleCoverageAndOneSlotPerTool() {
        var rows = new ArrayList<Document>();
        for (int i = 0; i < 1333; i++)
            rows.add(new Document("op" + i, "分页查询", "月度档案", true, "ref" + i, "预算", ""));
        rows.add(new Document("journal", "工作记录", "归属月份", true, "log", "项目管理", ""));
        for (int i = 0; i < 64; i++)
            rows.add(new Document("journal", "检查记录" + i, "项目管理", true, "log", "项目管理", "use" + i));
        rows.add(new Document("journal", "现场整改进度", "整治跟踪", true, "log", "项目管理", "progress"));
        rows.add(new Document("people", "责任部门", "组织机构", true, "org", "公共服务", ""));
        rows.add(new Document("asset", "设备清单", "设备编号", true, "eq", "资产管理", ""));
        var topics = List.of("11月现场整改进度", "责任部门", "设备清单");
        var result = search.discover("t", "p", topics, rows, 3, new BusinessHybridSearch.Options(false, null, null));
        var chosen = result.hits().stream().map(rows::get).toList();
        assertEquals(Set.of("journal","people","asset"), chosen.stream().map(Document::key).collect(java.util.stream.Collectors.toSet()));
        assertTrue(chosen.stream().anyMatch(row -> "progress".equals(row.usage())));
        assertEquals(3, ((List<?>)result.diagnostics().get("topics")).size());
        verifyNoInteractions(models);
    }

    @Test void projectVectorsAreReusedAfterRestartAndOnlyChangedDocumentsAreEmbedded(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) throws Exception {
        var savedScopes = new LinkedBlockingQueue<String>();
        var store = spy(new DiscoveryVectorStore(folder.toString()));
        doAnswer(invocation -> {
            invocation.callRealMethod();
            savedScopes.add(invocation.getArgument(0, String.class));
            return null;
        }).when(store).save(anyString(), anyMap());
        search.storage(store);
        var inputs = new CopyOnWriteArrayList<List<String>>();
        when(models.embedForProject(any())).thenAnswer(inv -> {
            ProjectEmbeddingRequest req = inv.getArgument(0);
            inputs.add(req.texts());
            return ApiResult.ok(new ProjectEmbeddingResponse("model", "provider", 2, req.texts().stream()
                    .map(t -> List.of(1f, 0f)).toList()));
        });
        search.warm("tenant", "p", docs, null);
        String scope = savedScopes.poll(5, TimeUnit.SECONDS);
        assertNotNull(scope);
        var file = folder.resolve(scope + ".vectors");
        assertFalse(new String(java.nio.file.Files.readAllBytes(file),java.nio.charset.StandardCharsets.UTF_8).contains("warehouse"));
        assertEquals(2, inputs.get(0).size());
        var restarted = new BusinessHybridSearch(models, "embed", "");
        restarted.storage(store);
        try {
            var result = restarted.discover("tenant", "p", List.of("采购订单"), docs, 1, null);
            assertEquals("READY", result.diagnostics().get("embedding"));
            assertEquals(2, result.diagnostics().get("indexed"));
            assertEquals(List.of("采购订单"), inputs.get(1));
            var changed = List.of(docs.get(0), new Document("po","采购单","changed"));
            restarted.discover("tenant","p",List.of("采购"), changed, 1, null);
            assertEquals(2, inputs.get(2).size());
            assertTrue(inputs.get(2).get(1).contains("changed"));
            restarted.discover("other","p",List.of("采购"), docs, 1, null);
            assertEquals(3, inputs.get(3).size());

            // Both discoveries queue writes. Let the real saves finish before JUnit removes the directory.
            assertEquals(scope, savedScopes.poll(5, TimeUnit.SECONDS));
            String otherScope = savedScopes.poll(5, TimeUnit.SECONDS);
            assertNotNull(otherScope);
            assertNotEquals(scope, otherScope);
            assertTrue(java.nio.file.Files.isRegularFile(folder.resolve(otherScope + ".vectors")));
        } finally { restarted.close(); }
    }

    @Test void diagnosticsDistinguishDisabledUnconfiguredAndFailedModels() {
        var plain = new BusinessHybridSearch(models, "", "");
        try {
            assertEquals("NOT_CONFIGURED", plain.discover("a","p",List.of("库存"),docs,5,null).diagnostics().get("embedding"));
            assertEquals("DISABLED", search.discover("a","p",List.of("库存"),docs,5,
                    new BusinessHybridSearch.Options(false,null,null)).diagnostics().get("embedding"));
            when(models.embedForProject(any())).thenThrow(new IllegalStateException("private diagnostic"));
            var fallback = search.discover("a","p",List.of("库存"),docs,5,null);
            assertEquals("UNAVAILABLE", fallback.diagnostics().get("embedding"));
            assertEquals(List.of(0), fallback.hits());
            assertFalse(fallback.toString().contains("private diagnostic"));
        } finally { plain.close(); }
    }

    @Test void reciprocalRanksCombineEvidenceAndKeepTheTailOfLongIndexText() {
        var rows = List.of(new Document("one", "orders", ""), new Document("two", "stock", ""),
                new Document("both", "orders stock", "x".repeat(1050) + " 尾部指标 " + "y".repeat(1000)));
        assertEquals(1600, rows.get(2).text().length());
        var lexical = new BusinessHybridSearch.Options(false, null, null);
        assertEquals(List.of(2, 0, 1), search.discover("t", "p", List.of("orders", "stock"), rows, 12, lexical).hits());
        assertEquals(List.of(2), search.discover("t", "p", List.of("尾部指标"), rows, 5, lexical).hits());
        verifyNoInteractions(models);
    }

    @Test void largeCatalogFusesConcurrentHybridSearchesAndReturnsBothTopics() {
        var catalog = new ArrayList<Document>();
        for (int i = 0; i < 1200; i++) catalog.add(new Document("t" + i, "商品", ""));
        catalog.add(new Document("supplier", "供应商", ""));
        catalog.add(new Document("contract", "合同", ""));
        var both = new java.util.concurrent.CountDownLatch(2);
        var concurrent = new java.util.concurrent.atomic.AtomicInteger();
        when(models.embedForProject(any())).thenAnswer(inv -> {
            both.countDown();
            if (both.await(2, java.util.concurrent.TimeUnit.SECONDS)) concurrent.incrementAndGet();
            throw new IllegalStateException("offline");
        });
        var result = search.discover("tenant", "shop", List.of("供应商", "合同"), catalog, 12, null).hits();
        // 商品 shares a BM25 unigram with 供应商, so weaker candidates legitimately fill the remaining slots.
        assertEquals(List.of(1200, 1201), result.subList(0, 2));
        assertEquals(12, result.size());
        assertEquals(12, new HashSet<>(result).size());
        assertEquals(2, concurrent.get());
        verify(models, times(2)).embedForProject(any());
    }

    @Test void independentDiscoveryOnlySendsAuthorizedDocumentsToExplicitlyGrantedModels() {
        var access = mock(com.enterprise.ai.control.identity.ResourceAccessService.class);
        search.resourceAccess(access);
        var options = new BusinessHybridSearch.Options(true, "app-embed", "app-rerank");
        assertEquals(List.of(0), search.discover("caller", "AGENT:CaseA", List.of("库存"), docs, 1, null).hits());
        assertEquals(List.of(0), search.discover("caller", "AGENT:CaseA", List.of("库存"), docs, 1, options).hits());
        verifyNoInteractions(models);
        when(access.allowsUse("AGENT","CaseA","MODEL","app-embed")).thenReturn(true);
        when(models.embedForProject(any())).thenThrow(new IllegalStateException("unavailable"));
        assertEquals(List.of(0), search.discover("caller", "AGENT:CaseA", List.of("库存"), docs, 1, options).hits());
        verify(models).embedForProject(argThat(request -> request.projectCode().equals("AGENT:CaseA")
                && "AGENT".equals(request.callSource()) && "app-embed".equals(request.modelInstanceId())
                && request.fallbackModelInstanceIds()==null));
        when(access.allowsUse("AGENT","CaseA","MODEL","app-embed")).thenReturn(false);
        assertEquals(List.of(0), search.discover("caller", "AGENT:CaseA", List.of("库存"), docs, 1, options).hits());
        verifyNoMoreInteractions(models);
    }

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
