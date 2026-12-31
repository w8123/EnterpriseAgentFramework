package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.application.port.McpPlatformApiMarketPort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.util.Map;

@Service
@RequiredArgsConstructor
public class McpPlatformApiMarketService {
    private final McpPlatformApiMarketPort market;

    public ResponseEntity<?> read(ConnectionIdentity actor, McpPlatformApiMarketPort.Read read, String key, Map<String, String> query) {
        return market.read(actor.session(), read, key, query);
    }
}
