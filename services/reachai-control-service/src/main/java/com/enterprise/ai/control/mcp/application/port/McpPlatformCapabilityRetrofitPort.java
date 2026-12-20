package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import org.springframework.http.ResponseEntity;

import java.util.Map;

/**
 * Platform MCP port for reading and reporting project AI transformation records.
 */
public interface McpPlatformCapabilityRetrofitPort {

    ResponseEntity<?> readRecords(ConnectionIdentity actor, String projectCode, String recordCode, Map<String, Object> query);

    ResponseEntity<?> reportRecord(ConnectionIdentity actor, Map<String, Object> command);
}
