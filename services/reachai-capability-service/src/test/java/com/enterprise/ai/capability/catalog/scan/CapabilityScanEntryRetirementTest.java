package com.enterprise.ai.capability.catalog.scan;

import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Retired source observation, reconcile, sensitive scan, and scan-settings endpoints have no route. */
class CapabilityScanEntryRetirementTest {
    @Test void retiredSourceObservationMaintenanceAndExecutionRoutesHaveNoHandlerOrOwnerLookup() throws Exception {
        var service = mock(CapabilityScanProjectCatalogService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new CapabilityScanProjectCatalogController(service, mock(CapabilitySdkSyncTriggerService.class)))
                .setMessageConverters(new MappingJackson2HttpMessageConverter()).build();
        for (String action : List.of("promote-to-tool", "push-to-global-tool", "unpromote-from-global", "test", "rescan-from-source")) {
            mvc.perform(post("/api/scan-projects/7/scan-tools/11/" + action))
                    .andExpect(status().isNotFound()).andExpect(content().string(""));
        }
        mvc.perform(post("/api/scan-projects/7/scan-tools/promote-by-module"))
                .andExpect(status().isNotFound()).andExpect(content().string(""));
        mvc.perform(post("/api/scan-projects/7/tools/reconcile"))
                .andExpect(status().isNotFound()).andExpect(content().string(""));
        mvc.perform(post("/api/scan-projects/7/sensitive-data/scan"))
                .andExpect(status().isNotFound()).andExpect(content().string(""));
        mvc.perform(patch("/api/scan-projects/7/scan-settings")
                .contentType("application/json").content("{}"))
                .andExpect(status().isNotFound()).andExpect(content().string(""));
        for (String path : List.of("/api/scan-projects/7/tools", "/api/scan-projects/7/sources",
                "/api/scan-projects/7/scan-tools/11", "/api/scan-projects/7/sensitive-data/status")) {
            mvc.perform(get(path))
                    .andExpect(status().isNotFound()).andExpect(content().string(""));
        }
        for (String suffix : List.of("", "/toggle")) {
            mvc.perform(put("/api/scan-projects/7/scan-tools/11" + suffix)
                    .contentType("application/json").content("{}"))
                    .andExpect(status().isNotFound()).andExpect(content().string(""));
        }
        verifyNoInteractions(service);
    }

    @Test void projectOperationIsExplicitAndDeletionReturnsTypedOwnerEvidence() throws Exception {
        var service = mock(CapabilityScanProjectCatalogService.class);
        var blockers = new com.enterprise.ai.agent.capability.catalog.scan.ScanProjectBlockers(true, List.of(), List.of(),
                List.of(new com.enterprise.ai.agent.capability.catalog.scan.ScanProjectBlockers.AssetRef(
                        "BUSINESS_METHOD", 21L, "orders:read", "查询订单")));
        when(service.operationBlockers(7L, com.enterprise.ai.agent.capability.catalog.scan.ScanProjectBlockers.Operation.DELETE))
                .thenReturn(blockers);
        when(service.operationBlockers(7L, com.enterprise.ai.agent.capability.catalog.scan.ScanProjectBlockers.Operation.RESCAN))
                .thenReturn(com.enterprise.ai.agent.capability.catalog.scan.ScanProjectBlockers.empty());
        var mvc = MockMvcBuilders.standaloneSetup(new CapabilityScanProjectCatalogController(service, mock(CapabilitySdkSyncTriggerService.class)))
                .setMessageConverters(new MappingJackson2HttpMessageConverter()).build();
        mvc.perform(get("/api/scan-projects/7/operation-blockers"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/scan-projects/7/operation-blockers").param("operation", "CREATE"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/scan-projects/7/operation-blockers").param("operation", "DELETE"))
                .andExpect(status().isOk()).andExpect(jsonPath("blocked").value(true))
                .andExpect(jsonPath("assets[0].assetType").value("BUSINESS_METHOD"))
                .andExpect(jsonPath("assets[0].assetId").value(21))
                .andExpect(jsonPath("assets[0].qualifiedName").value("orders:read"))
                .andExpect(jsonPath("tools").isArray()).andExpect(jsonPath("agents").isArray());
        mvc.perform(get("/api/scan-projects/7/operation-blockers").param("operation", "RESCAN"))
                .andExpect(status().isOk()).andExpect(jsonPath("blocked").value(false));
        assertEquals(2, mockingDetails(service).getInvocations().size(), "invalid operations must not reach the service");
    }
}
