package com.enterprise.ai.service.impl;

import com.enterprise.ai.bizindex.service.BizIndexFixture;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BizIndexDimensionTest extends BizIndexFixture {
    @Test
    void missingDimensionUsesTheSelectedEmbeddingBeforeInsertingAnIndex() {
        when(embeddings.embed(eq("embedding-selected"), anyString())).thenAnswer(call -> {
            assertNull(indexes.byCode(CODE));
            verifyNoInteractions(vectors);
            return List.of(0.1f, 0.2f, 0.3f);
        });
        var req = request();
        req.setDimension(null);
        service.create(TENANT, req);
        var index = indexes.byCode(CODE);
        assertEquals(3, index.getDimension());
        assertEquals("embedding-selected", index.getEmbeddingModelInstanceId());
        assertTrue(active().matches("biz_[0-9a-f]{32}"));
        verifyNoInteractions(vectors);
    }

    @Test
    void explicitDimensionAvoidsAnExtraProviderCall() {
        service.create(TENANT, request());
        assertEquals(2, indexes.byCode(CODE).getDimension());
        verifyNoInteractions(embeddings, vectors);
    }

    @Test
    void providerFailureOrInvalidVectorDoesNotInsertOrCreateACollection() {
        var req = request();
        req.setDimension(null);
        when(embeddings.embed(eq("embedding-selected"), anyString())).thenThrow(new IllegalStateException("Unavailable"));
        assertThrows(IllegalStateException.class, () -> service.create(TENANT, req));
        assertNull(indexes.byCode(CODE));
        reset(embeddings);
        when(embeddings.embed(eq("embedding-selected"), anyString())).thenReturn(List.of(Float.NaN));
        assertThrows(IllegalArgumentException.class, () -> service.create(TENANT, req));
        assertNull(indexes.byCode(CODE));
        verifyNoInteractions(vectors);
    }

    @Test
    void modelChangeRotatesEmptyGenerationAndStagesPopulatedGeneration() {
        service.create(TENANT, request());
        var req = updateRequest();
        var old = active();
        req.setEmbeddingModelInstanceId("v2");
        service.update(TENANT, CODE, req);
        assertNotEquals(old, active());
        assertEquals("v2", indexes.byCode(CODE).getEmbeddingModelInstanceId());
        old = active();
        assertEquals(1, write(row("a", 1, "报价", 42)).accepted());
        req = updateRequest();
        req.setEmbeddingModelInstanceId("v3");
        service.update(TENANT, CODE, req);
        var index = indexes.byCode(CODE);
        assertEquals("REBUILDING", index.getStatus());
        assertEquals(old, active());
        assertNotEquals(old, index.getBuildingCollection());
        assertEquals("v2", index.getEmbeddingModelInstanceId());
    }
}
