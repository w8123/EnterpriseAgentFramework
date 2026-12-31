package com.enterprise.ai.capability.internal;

import com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodCatalogService;
import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CapabilityInvocationAssetResolverTest {
    @Test void resolvesOnlyTheAcceptedBusinessMethodOwner() {
        var catalog = mock(BusinessMethodCatalogService.class);
        var method = new BusinessMethodExecutionFixtures("orders:queryOrder");
        method.title = "Query order";
        when(catalog.find("orders:queryOrder")).thenReturn(Optional.of(method.definition()));
        var apis = mock(HttpApiCatalogService.class);
        var resolver = new CapabilityInvocationAssetResolver(catalog, apis);
        var resolved = resolver.require("orders:queryOrder");
        assertEquals("orders_queryOrder", resolved.name());
        verifyNoInteractions(apis);
        var missing = assertThrows(CapabilityInvocationPolicyException.class,
                () -> resolver.require("http-api:orders:dev:missing"));
        assertEquals("CAPABILITY_HTTP_API_NOT_FOUND", missing.code());
        verify(apis).detailByQualifiedName("http-api:orders:dev:missing");
        assertEquals(CapabilityInvocationAsset.Source.BUSINESS_METHOD, resolved.source());
        assertEquals("CATALOG_HTTP", resolved.executorType()); assertEquals("Query order", resolved.title());
        assertEquals("orders", resolved.capabilityCode());
    }
    @Test void aMissingOwnerCannotFallBackToAnIndependentKernelAsset() {
        var catalog = mock(BusinessMethodCatalogService.class);
        when(catalog.find("system.echo")).thenReturn(Optional.empty());
        var error = assertThrows(CapabilityInvocationPolicyException.class,
                () -> new CapabilityInvocationAssetResolver(catalog, mock(HttpApiCatalogService.class)).require("system.echo"));
        assertEquals(CapabilityInvocationFailureCategory.NOT_FOUND, error.category());
    }
}
