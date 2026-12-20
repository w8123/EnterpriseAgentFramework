package com.enterprise.ai.control.mcp.application.calllog;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Read model for the MCP call log list. Bodies are excluded by default; the
 * detail endpoint returns them only under the payload-read permission.
 */
public interface McpCallLogReader {

    Page page(List<String> projects, String direction, Long publicationId, Long clientId, Long connectionId, String method,
              String toolName, Boolean success, String errorCategory, Integer days,
              int limit, int offset);

    Entry detail(long id);

    /** Newest calls made through the given personal connections, without bodies. */
    List<Entry> recentByConnections(List<Long> connectionIds, int limit);

    record Entry(
            Long id,
            String direction,
            Long publicationId,
            Long clientId,
            String clientName,
            String method,
            String toolName,
            Long projectId,
            String projectCode,
            String environment,
            String tenantId,
            Boolean success,
            Long latencyMs,
            String errorCategory,
            String requestBody,
            String responseBody,
            String errorMessage,
            String traceId,
            String runId,
            String remoteIp,
            LocalDateTime createdAt,
            /** Set on calls an employee made from their own AI tool; clientName then holds the employee name. */
            Long connectionId,
            String externalUserId,
            String toolClientName) {

        public Entry(Long id, String direction, Long publicationId, Long clientId, String clientName,
                     String method, String toolName, Long projectId, String projectCode, String environment,
                     String tenantId, Boolean success, Long latencyMs, String errorCategory,
                     String requestBody, String responseBody, String errorMessage, String traceId,
                     String runId, String remoteIp, LocalDateTime createdAt) {
            this(id, direction, publicationId, clientId, clientName, method, toolName, projectId, projectCode,
                    environment, tenantId, success, latencyMs, errorCategory, requestBody, responseBody,
                    errorMessage, traceId, runId, remoteIp, createdAt, null, null, null);
        }

        public Entry withoutBodies() {
            return new Entry(id, direction, publicationId, clientId, clientName, method,
                    toolName, projectId, projectCode, environment, tenantId,
                    success, latencyMs, errorCategory, null, null, errorMessage,
                    traceId, runId, remoteIp, createdAt, connectionId, externalUserId, toolClientName);
        }
    }

    record Page(List<Entry> items, long total, int limit, int offset) {
        public Page {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }
}
