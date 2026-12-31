package com.enterprise.ai.capability.catalog.businessmethod;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityRegistration;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BusinessMethodCatalogInternalControllerTest {
    @Test void obsoleteFiltersAreRejectedBeforeAnyOwnerQuery() throws Exception {
        var catalog = mock(BusinessMethodCatalogService.class);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(new BusinessMethodCatalogInternalController(catalog)).build();
        for (String key : List.of("groupId", "ungrouped")) {
            for (String value : List.of("", "false", "4")) {
                mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .get("/internal/capability/business-methods").param(key, value))
                        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
            }
        }
        verifyNoInteractions(catalog);
    }
    @Test void readsOwnerIdentityAndAcceptedSourceThroughTheExistingRoutes() throws Exception {
        assertArrayEquals(new String[]{"/internal/capability/business-methods"},
                BusinessMethodCatalogInternalController.class.getAnnotation(RequestMapping.class).value());
        assertArrayEquals(new String[]{"/{name}"}, BusinessMethodCatalogInternalController.class
                .getDeclaredMethod("get", String.class).getAnnotation(GetMapping.class).value());
        var catalog = mock(BusinessMethodCatalogService.class);
        var controller = new BusinessMethodCatalogInternalController(catalog);
        var asset = new BusinessMethodAssetEntity();
        asset.setId(8L); asset.setMethodCode("create"); asset.setInvocationName("orders_create");
        asset.setProjectId(7L); asset.setProjectCode("orders"); asset.setQualifiedName("orders:create");
        asset.setStatus("ACCEPTED"); asset.setEnabled(true);
        var revision = new BusinessMethodRevisionEntity();
        revision.setId(12L); revision.setContractHash("a".repeat(64));
        var declaration = new CapabilityRegistration("create", "创建订单", "创建业务订单", "POST", null, null,
                "/sdk/create", null, null, "WRITE", true, List.of(), Map.of("assetType", "BUSINESS_METHOD"));
        var method = new BusinessMethodDefinition(asset, revision, declaration, "订单系统", "READY", null);
        var page = new Page<BusinessMethodDefinition>(1, 20, 1); page.setRecords(List.of(method));
        when(catalog.page(1, 20, "order", true, 7L)).thenReturn(page);
        when(catalog.find("orders:create")).thenReturn(Optional.of(method));
        var list = controller.list(1, 20, "order", true, 7L, Map.of()).getBody();
        var detail = controller.get("orders:create").getBody();
        assertNotNull(list); assertNotNull(detail);
        assertEquals(8L, detail.assetId()); assertEquals(12L, detail.acceptedRevisionId());
        assertEquals("BUSINESS_METHOD", list.records().get(0).assetType());
        assertEquals("orders_create", detail.name());
        assertEquals("创建订单", detail.title());
        assertEquals("orders:create", detail.sourceQualifiedName());
        assertEquals("orders:create", list.records().get(0).qualifiedName());
        assertEquals("READY", detail.sourceAvailability());
        verify(catalog).page(1, 20, "order", true, 7L);
        verify(catalog).find("orders:create");
    }
    @Test void toolOnlyRecordsHaveNoMethodDetail() {
        var catalog = mock(BusinessMethodCatalogService.class);
        when(catalog.find("projection_without_method")).thenReturn(Optional.empty());
        assertEquals(HttpStatus.NOT_FOUND, new BusinessMethodCatalogInternalController(catalog)
                .get("projection_without_method").getStatusCode());
    }

    @Test void methodsStayWithinEachProjectEvenWhenPageRowsShareNumericAssetIds() {
        var catalog = mock(BusinessMethodCatalogService.class);
        var first = new BusinessMethodAssetEntity();
        first.setId(8L); first.setProjectId(7L); first.setProjectCode("orders"); first.setMethodCode("read");
        first.setInvocationName("orders_read"); first.setQualifiedName("orders:read"); first.setStatus("ACCEPTED");
        var second = new BusinessMethodAssetEntity();
        second.setId(8L); second.setProjectId(9L); second.setProjectCode("billing"); second.setMethodCode("read");
        second.setInvocationName("billing_read"); second.setQualifiedName("billing:read"); second.setStatus("ACCEPTED");
        var revision = new BusinessMethodRevisionEntity(); revision.setId(12L);
        var declaration = new CapabilityRegistration("read", "查询", "", "GET", null, null, "/read", null, null,
                "READ_ONLY", false, List.of(), Map.of());
        var page = new Page<BusinessMethodDefinition>(1, 20, 2);
        page.setRecords(List.of(new BusinessMethodDefinition(first, revision, declaration, "订单系统", "READY", null),
                new BusinessMethodDefinition(second, revision, declaration, "结算系统", "READY", null)));
        when(catalog.page(1, 20, null, null, null)).thenReturn(page);
        var controller = new BusinessMethodCatalogInternalController(catalog);
        var response = controller.list(1, 20, null, null, null, Map.of()).getBody();
        assertNotNull(response);
        assertEquals(List.of("orders:read", "billing:read"),
                response.records().stream().map(BusinessMethodCatalogInternalController.BusinessMethodInfoDTO::qualifiedName).toList());
        assertEquals(List.of(7L, 9L),
                response.records().stream().map(BusinessMethodCatalogInternalController.BusinessMethodInfoDTO::projectId).toList());
    }
}
