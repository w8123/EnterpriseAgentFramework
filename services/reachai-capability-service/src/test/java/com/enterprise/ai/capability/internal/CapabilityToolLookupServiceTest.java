package com.enterprise.ai.capability.internal;

import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodCatalogService;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CapabilityToolLookupServiceTest {

    @Test void batchReturnsOwnerIdentityForPublishedMethodValidation() {
        var catalog = mock(BusinessMethodCatalogService.class);
        var lookup = new CapabilityToolLookupService(catalog, mock(com.enterprise.ai.agent.registry.RegistrySecurityService.class));
        var names = List.of("orders:createOrder");
        when(catalog.findByQualifiedNames(7L, "orders", names)).thenReturn(
                List.of(method()));
        var row = lookup.definitions(7L, "orders", names).get(names.get(0));
        assertEquals(12L, row.get("assetId"));
        assertEquals("2026-06-29T10:00", row.get("createTime"));
    }

    private final BusinessMethodCatalogService methods = mock(BusinessMethodCatalogService.class);
    private final CapabilityToolLookupService service = new CapabilityToolLookupService(
            methods, mock(com.enterprise.ai.agent.registry.RegistrySecurityService.class));

    @Test
    void returnsToolDefinitionByQualifiedName() {
        var accepted = method();
        when(methods.find("orders:createOrder")).thenReturn(Optional.of(accepted));

        Map<String, Object> tool = service.getToolDefinition("orders:createOrder");

        assertEquals(12L, tool.get("assetId"));
        assertFalse(tool.containsKey("id"));
        assertFalse(tool.containsKey("moduleId"));
        assertFalse(tool.containsKey("aiDescription"));
        assertEquals("orders_createOrder", tool.get("name"));
        assertEquals("sdk:orders:createOrder", tool.get("sourceLocation"));
        assertEquals(accepted.revision().getInvocationHash(), tool.get("contractHash"));
        assertEquals(accepted.revision().getContractHash(), tool.get("businessContractHash"));
        assertEquals(accepted.revision().getBindingHash(), tool.get("bindingHash"));
        assertEquals(3, java.util.Set.of(tool.get("contractHash"), tool.get("businessContractHash"), tool.get("bindingHash")).size());
        assertEquals("创建订单", tool.get("title"));
        assertEquals("orders:createOrder", tool.get("qualifiedName"));
        assertEquals("orders", tool.get("projectCode"));
        assertEquals("BUSINESS_METHOD", tool.get("assetType"));
        assertEquals(Boolean.TRUE, tool.get("enabled"));
        assertEquals("2026-06-29T10:00", tool.get("createTime"));
    }

    @Test
    void rejectsMissingToolDefinition() {
        when(methods.find("missing.tool")).thenReturn(Optional.empty());

        IllegalArgumentException ex = assertThrows(
                IllegalArgumentException.class,
                () -> service.getToolDefinition("missing.tool")
        );

        assertEquals("Business method not found: missing.tool", ex.getMessage());
    }

    private BusinessMethodDefinition method() {
        var fixture = new BusinessMethodExecutionFixtures("orders:createOrder");
        fixture.assetId = 12L;
        fixture.title = "创建订单";
        fixture.sideEffect = "WRITE";
        fixture.endpointPath = "/create";
        return fixture.definition();
    }
}
