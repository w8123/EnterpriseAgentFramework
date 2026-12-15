package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.application.port.McpPlatformCatalogResourcePort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Group and classification edits carry the revision the caller read and only organize catalog metadata,
 * so they run directly. A lost result is reported as unknown, never resent.
 */
@Service
@RequiredArgsConstructor
public class McpPlatformCatalogResourceService {
    private final McpPlatformCatalogResourcePort catalog;

    public ResponseEntity<?> read(ConnectionIdentity actor, long projectId, String path, Map<String, String> query) {
        return catalog.call(actor.session(), "GET", projectId, path, query, null);
    }

    public ResponseEntity<?> write(ConnectionIdentity actor, String method, long projectId, String path,
                                   Map<String, String> query, Object body) {
        return PlatformAiDirectWrites.once(() -> catalog.call(actor.session(), method, projectId, path, query, body),
                "修改结果未确认，请重新读取后再决定；不要直接重试。");
    }
}
