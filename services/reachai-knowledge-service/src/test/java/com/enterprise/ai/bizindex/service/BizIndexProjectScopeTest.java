package com.enterprise.ai.bizindex.service;

import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import com.enterprise.ai.bizindex.repository.BusinessIndexRepository;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BizIndexProjectScopeTest {
    @Test
    void credentialMustMatchBothProjectIdentifiersAndTheIndependentGrant() {
        var indexes = mock(BusinessIndexRepository.class);
        var index = new BusinessIndex();
        index.setIndexCode("orders_idx");
        index.setConsoleTenantId("a");
        index.setProjectCode("orders");
        index.setProjectId(10L);
        index.setCollectionName("biz_active");
        index.setSdkWriteEnabled(true);
        when(indexes.byCode("orders_idx")).thenReturn(index);
        var access = new BizIndexAccess(indexes);
        assertSame(index, access.project(new BizIndexAccess.Project(10L, "orders"), "orders_idx", false));
        assertThrows(ResponseStatusException.class,
                () -> access.project(new BizIndexAccess.Project(10L, "orders"), "orders_idx", true));
        for (var wrong : java.util.List.of(new BizIndexAccess.Project(10L, "duplicate"),
                new BizIndexAccess.Project(11L, "orders"))) {
            var failure = assertThrows(ResponseStatusException.class, () -> access.project(wrong, "orders_idx", false));
            assertEquals(403, failure.getStatusCode().value());
        }
        assertThrows(ResponseStatusException.class, () -> access.console("b", "orders_idx"));
        index.setStatus("DELETED");
        assertThrows(ResponseStatusException.class,
                () -> access.project(new BizIndexAccess.Project(10L, "orders"), "orders_idx", false));
    }
}
