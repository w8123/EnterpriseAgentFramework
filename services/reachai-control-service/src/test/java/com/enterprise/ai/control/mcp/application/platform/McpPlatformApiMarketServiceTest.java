package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.mcp.application.port.McpPlatformApiMarketPort;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class McpPlatformApiMarketServiceTest {
    private final McpPlatformApiMarketPort market = mock(McpPlatformApiMarketPort.class);
    private final McpPlatformApiMarketService service = new McpPlatformApiMarketService(market);
    private final PlatformAiConnectionService.ConnectionIdentity actor = new PlatformAiConnectionService.ConnectionIdentity(19L, "CODEX",
            new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "operator", "操作员"), "session", null, List.of(),
                    List.of("platform:read", "platform:write"), List.of()));

    @Test void onlyDiscoveryOperationsDelegateWithTheAuthenticatedSession() {
        assertEquals(List.of("ENTRIES", "ENTRY", "STATS", "CATEGORIES", "SOURCES"),
                Arrays.stream(McpPlatformApiMarketPort.Read.values()).map(Enum::name).toList());
        for (var operation : McpPlatformApiMarketPort.Read.values()) {
            String key = operation == McpPlatformApiMarketPort.Read.ENTRY ? "erp.customer" : null;
            Map<String, String> query = operation == McpPlatformApiMarketPort.Read.ENTRIES
                    ? Map.of("keyword", "customer") : Map.of();
            var response = ResponseEntity.ok(Map.of("result", operation.name()));
            doReturn(response).when(market).read(actor.session(), operation, key, query);
            assertSame(response, service.read(actor, operation, key, query));
            verify(market).read(actor.session(), operation, key, query);
        }
        verifyNoMoreInteractions(market);
    }
}
