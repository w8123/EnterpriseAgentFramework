package com.enterprise.ai.bizindex.service;

import com.enterprise.ai.bizindex.domain.dto.BizReceipts;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import com.enterprise.ai.bizindex.repository.BizProjectionStore;
import com.enterprise.ai.bizindex.service.impl.BizIndexDataServiceImpl;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.enterprise.ai.bizindex.template.BizSchema;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BizIndexLifecycleTest extends BizIndexFixture {
    @Test
    void chunksRecheckAuthorizationAndShareTheLockAcrossRowsIncludingRepeatedIds() {
        service.create(TENANT, request());
        var access = spy(new BizIndexAccess(indexes));
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db.jdbc().getDataSource()));
        ingest = new BizIndexDataServiceImpl(indexes, records, new BizProjectionStore(db.jdbc()), access, tx);
        var rows = IntStream.rangeClosed(1, 67).mapToObj(i -> row("a", i, "新修订" + i, i)).toArray(JsonNode[]::new);
        assertEquals(67, write(rows).accepted());
        verify(access, times(3)).lock(any());
        assertEquals(67, records.find(indexes.byCode(CODE).getId(), "a").getRevision());
        assertEquals(1, service.stats(TENANT, CODE).getPendingCount());
        doAnswer(inv -> {
            var index = (BusinessIndex) inv.callRealMethod();
            index.setSdkWriteEnabled(false);
            return index;
        }).when(access).lock(any());
        assertThrows(ResponseStatusException.class, () -> write(row("b", 1, "未授权", 2)));
        assertNull(records.find(indexes.byCode(CODE).getId(), "b"));
    }

    @Test
    void aProjectionConstraintFailureRollsBackOnlyTheInvalidRecord() {
        service.create(TENANT, request());
        db.jdbc().execute("ALTER TABLE knowledge_business_index_projection ADD CHECK (revision <> 13)");
        var receipt = write(row("a", 1, "甲", 1), row("x", 13, "乙", 2), row("b", 1, "丙", 3));
        assertEquals(List.of("ACCEPTED", "FAILED", "ACCEPTED"),
                receipt.items().stream().map(BizReceipts.Item::status).toList());
        assertNull(records.find(indexes.byCode(CODE).getId(), "x"));
        assertEquals(2, service.stats(TENANT, CODE).getPendingCount());
    }

    @Test
    void sourceSupportsFullProjectCodeWithoutTruncatingOrAcceptingLongerValues() {
        String code = "p".repeat(96);
        var project = new BizIndexAccess.Project(PROJECT.id(), code);
        var form = request();
        form.setProjectCode(code);
        form.setSourceSystem(code);
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertTrue(validator.validate(form).isEmpty());
            service.create(TENANT, form);
            assertEquals(code, service.detail(TENANT, CODE).getSourceSystem());
            assertEquals("ACTIVE", service.declare(TENANT, project, CODE, "订单", code, FIELDS, form.getTextTemplate()).status());

            form.setSourceSystem(code + "x");
            assertFalse(validator.validateProperty(form, "sourceSystem").isEmpty());
            assertThrows(IllegalArgumentException.class, () ->
                    service.declare(TENANT, project, CODE, "订单", form.getSourceSystem(), FIELDS, form.getTextTemplate()));
        }
    }

    @Test
    void declarationDoesNotGrantAccessOrChangeActivatedDefinition() {
        assertEquals("PENDING", service.declare(TENANT, PROJECT, CODE, "订单", "system", FIELDS, null).status());
        assertThrows(ResponseStatusException.class, () -> write(row("a", 1, "订单", 10)));
        assertEquals("CONFLICT", service.declare(TENANT, PROJECT, CODE, "订单", "x", FIELDS, null).status());
        assertEquals("CONFLICT", service.declare(TENANT, new BizIndexAccess.Project(11, "orders"), CODE,
                "订单", "system", FIELDS, null).status());
        service.update(TENANT, CODE, updateRequest());
        assertEquals("ACTIVE", service.declare(TENANT, PROJECT, CODE, "ignored", "system", FIELDS, "订单：{title}").status());
        assertEquals("订单", service.detail(TENANT, CODE).getIndexName());
        assertEquals(1, service.list(TENANT).size());
        assertTrue(service.list("platform-b").isEmpty());
        var moved = updateRequest();
        moved.setTenantId("new-tenant");
        assertThrows(IllegalArgumentException.class, () -> service.update(TENANT, CODE, moved));
        moved.setTenantId("business-a");
        moved.setSourceSystem("new-source");
        assertThrows(IllegalArgumentException.class, () -> service.update(TENANT, CODE, moved));
        service.delete(TENANT, CODE);
        assertTrue(service.list(TENANT).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.create(TENANT, request()));
        assertThrows(ResponseStatusException.class, () -> write(row("a", 2, "订单", 10)));
    }

    @Test
    void missingEitherSdkSnapshotCannotChangeTheGrants() {
        service.create(TENANT, request());
        var missingWrite = updateRequest();
        missingWrite.setExpectedSdkWriteEnabled(null);
        missingWrite.setSdkSearchEnabled(false);
        var missingSearch = updateRequest();
        missingSearch.setExpectedSdkSearchEnabled(null);
        missingSearch.setSdkWriteEnabled(false);
        assertThrows(IllegalArgumentException.class, () -> service.update(TENANT, CODE, missingWrite));
        assertThrows(IllegalArgumentException.class, () -> service.update(TENANT, CODE, missingSearch));
        assertTrue(indexes.byCode(CODE).getSdkWriteEnabled());
        assertTrue(indexes.byCode(CODE).getSdkSearchEnabled());
    }

    @Test
    void concurrentConsoleEditsCannotReopenAnExplicitlyRevokedGrant() {
        service.create(TENANT, request());
        var previous = updateRequest();
        var revoked = updateRequest();
        revoked.setSdkWriteEnabled(false);
        service.rebuild(TENANT, CODE);
        var building = indexes.byCode(CODE).getBuildingCollection();
        service.update(TENANT, CODE, revoked);
        assertEquals(building, indexes.byCode(CODE).getBuildingCollection());
        assertThrows(IllegalArgumentException.class, () -> service.update(TENANT, CODE, previous));
        assertThrows(ResponseStatusException.class, () -> write(row("a", 1, "报价", 10)));
        assertTrue(indexes.byCode(CODE).getSdkSearchEnabled());
    }

    @Test
    void batchPreservesOrderAndOnlyHigherRevisionsCanResurrect() {
        service.create(TENANT, request());
        var first = row("a", 2, "单号甲", 12);
        var result = write(first, first, row("a", 1, "过期", 7), row("a", 2, "冲突", 12),
                node("{\"bizId\":\"b\",\"revision\":3,\"fields\":{\"title\":\"bad\",\"price\":\"12\"}}"),
                row("c", 1, "单号丙", 35));
        assertEquals(6, result.received());
        assertEquals(2, result.accepted());
        assertEquals(1, result.unchanged());
        assertEquals(3, result.failed());
        assertEquals(List.of("ACCEPTED", "UNCHANGED", "STALE", "FAILED", "FAILED", "ACCEPTED"),
                result.items().stream().map(BizReceipts.Item::status).toList());
        var deleted = node("{\"bizId\":\"a\",\"revision\":3}");
        assertEquals(1, ingest.write(PROJECT, CODE, List.of(deleted), true).accepted());
        assertEquals(1, ingest.write(PROJECT, CODE, List.of(deleted), true).unchanged());
        assertEquals("STALE", write(first).items().get(0).status());
        assertEquals("FAILED", write(row("a", 3, "冲突", 1)).items().get(0).status());
        assertEquals(1, service.stats(TENANT, CODE).getDeletedCount());
        assertNull(records.find(indexes.byCode(CODE).getId(), "a").getFieldsJson());
        var status = ingest.status(PROJECT, CODE, List.of("a", "b", "c", "a")).items();
        assertEquals(List.of("DELETED", "MISSING", "PENDING", "DELETED"), status.stream().map(BizReceipts.Item::status).toList());
        assertEquals(3L, status.get(0).revision());
        assertEquals(1, write(row("a", 4, "恢复", 1)).accepted());
        assertEquals(2, service.stats(TENANT, CODE).getPendingCount());
        assertEquals(0, service.stats(TENANT, CODE).getTotalVectorCount());
        assertEquals(2, service.list(TENANT).get(0).getRecordCount());
        verifyNoInteractions(embeddings, vectors);
    }

    @Test
    void expiredLeaseAndLateCompletionCannotPublishAnOldRevision() {
        service.create(TENANT, request());
        write(row("a", 1, "旧", 1));
        var task = tasks.due().get(0);
        assertTrue(tasks.claim(task, "worker1"));
        assertFalse(tasks.claim(task, "worker2"));
        expire();
        assertTrue(tasks.claim(task, "worker2"));
        assertFalse(tasks.finish(task, "worker1", null));
        write(row("a", 2, "新", 2));
        assertFalse(tasks.finish(task, "worker2", null));
        assertEquals(0, service.stats(TENANT, CODE).getReadyCount());
        successfulEmbedding();
        worker.tick();
        assertEquals(1, service.stats(TENANT, CODE).getReadyCount());
        worker.reclaim();
        verify(vectors).delete(active(), task.vectorId());
    }

    @Test
    void failureIsRetriedWithBoundedAttemptsAndManualRetryDoesNotReinsertRecord() {
        service.create(TENANT, request());
        write(row("a", 1, "新", 2));
        when(embeddings.embedBatch(anyString(), anyList())).thenReturn(List.of(List.of(Float.NaN, 2f)));
        for (int i = 0; i < 5; i++) {
            expire();
            worker.tick();
        }
        assertEquals(1, service.stats(TENANT, CODE).getFailedCount());
        assertEquals(1, service.failures(TENANT, CODE).size());
        assertEquals("FAILED", ingest.status(PROJECT, CODE, List.of("a")).items().get(0).status());
        verifyNoInteractions(vectors);
        assertEquals(1, service.retry(TENANT, CODE, List.of("a", "a")).accepted());
        assertEquals(0, service.retry(TENANT, CODE, List.of("a")).accepted());
        successfulEmbedding();
        worker.tick();
        assertEquals(1, service.stats(TENANT, CODE).getReadyCount());
        assertTrue(service.failures(TENANT, CODE).isEmpty());
    }

    @Test
    void rebuildPagesAndSwitchesOnlyAfterConcurrentUpdatesAndDeletesHaveBeenProjected() {
        service.create(TENANT, request());
        successfulEmbedding();
        var original = active();
        assertEquals(65, write(IntStream.range(0, 65).mapToObj(i -> row("o" + i, 1, "订单", i)).toArray(JsonNode[]::new)).accepted());
        worker.tick();
        worker.tick();
        assertEquals(65, service.stats(TENANT, CODE).getReadyCount());
        service.rebuild(TENANT, CODE);
        worker.tick();
        assertEquals(original, active());
        assertEquals(64, service.stats(TENANT, CODE).getRebuildReadyCount());
        assertEquals(1, write(row("o0", 2, "新订单", 0)).accepted());
        ingest.write(PROJECT, CODE, List.of(node("{\"bizId\":\"o1\",\"revision\":2}")), true);
        worker.tick();
        assertEquals(original, active());
        worker.tick();
        assertNotEquals(original, active());
        assertEquals(64, service.stats(TENANT, CODE).getReadyCount());
        assertEquals(1, service.stats(TENANT, CODE).getDeletedCount());
        assertEquals("ACTIVE", indexes.byCode(CODE).getStatus());
        db.jdbc().update("UPDATE knowledge_business_index_cleanup SET next_attempt_at=CURRENT_TIMESTAMP");
        worker.reclaim();
        verify(vectors).dropCollection(original);
        verify(vectors, never()).dropCollection(active());
    }

    @Test
    void incompatibleRebuildPreservesOldGenerationAndCanBeSuperseded() {
        service.create(TENANT, request());
        successfulEmbedding();
        write(row("a", 1, "订单", 15));
        worker.tick();
        var original = active();
        var incompatible = updateRequest();
        incompatible.setFieldSchema(FIELDS.replace("\"name\":\"sku\"", "\"name\":\"code\""));
        service.update(TENANT, CODE, incompatible);
        worker.tick();
        assertEquals("FAILED", indexes.byCode(CODE).getStatus());
        assertEquals(original, active());
        assertEquals(1, service.stats(TENANT, CODE).getRebuildFailedCount());
        assertEquals(1, service.stats(TENANT, CODE).getReadyCount());
        assertEquals(1, write(row("a", 2, "仍可增量更新", 21)).accepted());
        worker.tick();
        assertEquals(original, active());
        assertEquals(1, service.stats(TENANT, CODE).getReadyCount());
        assertEquals(1, service.stats(TENANT, CODE).getRebuildFailedCount());
        service.update(TENANT, CODE, updateRequest());
        assertEquals("ACTIVE", indexes.byCode(CODE).getStatus());
        assertNull(indexes.byCode(CODE).getBuildingCollection());
    }

    private void expire() {
        db.jdbc().update("UPDATE knowledge_business_index_projection SET next_attempt_at=CURRENT_TIMESTAMP");
    }

    private void successfulEmbedding() {
        when(embeddings.embedBatch(anyString(), anyList())).thenAnswer(inv ->
                Collections.nCopies(((List<?>) inv.getArgument(1)).size(), List.of(0.1f, 0.2f)));
    }

    private static JsonNode node(String json) { return BizSchema.decode(json, JsonNode.class); }
}
