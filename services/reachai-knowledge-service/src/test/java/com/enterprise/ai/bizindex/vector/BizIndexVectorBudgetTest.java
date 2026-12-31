package com.enterprise.ai.bizindex.vector;

import io.milvus.client.MilvusServiceClient;
import io.milvus.param.dml.SearchParam;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BizIndexVectorBudgetTest {
    @Test
    void aSpentBudgetStartsNoSearchAndAShortBudgetCannotTriggerAReload() {
        var client = mock(MilvusServiceClient.class);
        var vectors = new BizVectorService(client);
        String collection = "biz_" + "0".repeat(32);
        var query = List.of(0f, 1f);
        assertThrows(IllegalStateException.class, () -> vectors.search(collection, query, 5, null, System.nanoTime()));
        verifyNoInteractions(client);
        when(client.withTimeout(anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(client);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(900);
        assertThrows(IllegalStateException.class, () -> vectors.search(collection, query, 5, null, deadline));
        verify(client).withTimeout(longThat(t -> t > 0 && t <= 900), eq(TimeUnit.MILLISECONDS));
        verify(client).search(any(SearchParam.class));
        verifyNoMoreInteractions(client);
    }
}
