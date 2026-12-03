package com.enterprise.ai.control.resources;

import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GrantedProjectModelCatalogTest {
    private final ControlModelCatalogClient models = mock(ControlModelCatalogClient.class);
    private final GrantedProjectModelCatalog catalog = new GrantedProjectModelCatalog(models);

    @Test
    void sdkModelBindingRequiresOwnerAttestedScopeAndAnActiveLlm() {
        var model = new java.util.LinkedHashMap<String, Object>(Map.of("id", "m", "status", "ACTIVE", "modelType", "LLM"));
        when(models.get("m")).thenReturn(ResponseEntity.ok(Map.of("code", 200, "data", model)));
        assertThrows(IllegalArgumentException.class, () -> catalog.resolveGrantedProjectModel("orders", "m"));
        model.put("projectCode", null);
        assertEquals("m", catalog.resolveGrantedProjectModel("orders", "m"));
        model.put("projectCode", "orders");
        assertEquals("m", catalog.resolveGrantedProjectModel("orders", "m"));
        model.put("projectCode", "finance");
        assertThrows(IllegalArgumentException.class, () -> catalog.resolveGrantedProjectModel("orders", "m"));
        model.put("projectCode", "orders");
        model.put("status", "DISABLED");
        assertThrows(IllegalArgumentException.class, () -> catalog.resolveGrantedProjectModel("orders", "m"));
        model.put("status", "ACTIVE");
        model.put("modelType", "EMBEDDING");
        assertThrows(IllegalArgumentException.class, () -> catalog.resolveGrantedProjectModel("orders", "m"));
    }
}
