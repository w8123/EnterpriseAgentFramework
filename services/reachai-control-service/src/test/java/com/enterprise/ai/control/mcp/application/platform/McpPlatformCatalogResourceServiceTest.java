package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.mcp.application.port.McpPlatformCatalogResourcePort;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class McpPlatformCatalogResourceServiceTest {
    private final McpPlatformCatalogResourcePort catalog = mock(McpPlatformCatalogResourcePort.class);
    private final McpPlatformCatalogResourceService service = new McpPlatformCatalogResourceService(catalog);
    private final PlatformAiConnectionService.ConnectionIdentity actor = new PlatformAiConnectionService.ConnectionIdentity(19L, "CODEX",
            new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "operator", "操作员"), "session", null, List.of(),
                    List.of("platform:read", "platform:write"), List.of()));

    @Test void readForwardsQueryToCatalogResourcePort() {
        doReturn(ResponseEntity.ok(List.of(Map.of("id", 4L, "displayName", "订单"))))
                .when(catalog).call(actor.session(), "GET", 7L, "/groups", Map.of(), null);
        var response = service.read(actor, 7L, "/groups", Map.of());
        assertEquals(200, response.getStatusCode().value());
        verify(catalog).call(actor.session(), "GET", 7L, "/groups", Map.of(), null);
    }

    @Test void lostDirectWriteIsUnknownAndRunsOnce() {
        doReturn(ResponseEntity.status(503).build()).when(catalog)
                .call(actor.session(), "POST", 7L, "/groups", Map.of(), Map.of("displayName", "订单"));
        assertEquals(202, service.write(actor, "POST", 7L, "/groups", Map.of(), Map.of("displayName", "订单")).getStatusCode().value());
        verify(catalog, times(1)).call(actor.session(), "POST", 7L, "/groups", Map.of(), Map.of("displayName", "订单"));
    }
}
