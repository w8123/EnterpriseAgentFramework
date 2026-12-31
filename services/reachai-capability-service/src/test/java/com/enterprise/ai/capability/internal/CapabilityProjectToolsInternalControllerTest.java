package com.enterprise.ai.capability.internal;

import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodCatalogService;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class CapabilityProjectToolsInternalControllerTest {

    @Test
    void returns404WhenProjectMissing() {
        var methods = mock(BusinessMethodCatalogService.class);
        var apis = mock(HttpApiCatalogService.class);
        var controller = new CapabilityProjectToolsInternalController(
                mock(ScanProjectMapper.class), methods, apis, new ObjectMapper());

        var response = controller.listProjectTools(99L);

        assertEquals(404, response.getStatusCode().value());
        verifyNoInteractions(methods, apis);
    }
}
