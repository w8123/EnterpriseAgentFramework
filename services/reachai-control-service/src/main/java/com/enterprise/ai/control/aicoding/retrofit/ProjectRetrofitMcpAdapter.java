package com.enterprise.ai.control.aicoding.retrofit;

import com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitRecordService.ListQuery;
import com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitRecordService.UpsertCommand;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.application.port.McpPlatformCapabilityRetrofitPort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bridges Platform MCP tools {@code reachai_retrofit_records} and {@code reachai_retrofit_record}
 * to {@link ProjectRetrofitRecordService}.
 */
@Component
@RequiredArgsConstructor
class ProjectRetrofitMcpAdapter implements McpPlatformCapabilityRetrofitPort {

    private final ProjectRetrofitRecordService recordService;

    @Override
    public ResponseEntity<?> readRecords(ConnectionIdentity actor, String projectCode, String recordCode, Map<String, Object> query) {
        Map<String, Object> q = query == null ? Map.of() : query;
        boolean includeArchived = Boolean.TRUE.equals(q.get("includeArchived"));
        String stage = stringOrNull(q.get("stage"));
        String deliveryStatus = stringOrNull(q.get("deliveryStatus"));
        String toolKind = stringOrNull(q.get("toolKind"));
        String keyword = stringOrNull(q.get("keyword"));
        int limit = q.get("limit") instanceof Number num ? num.intValue() : 50;
        Map<String, Object> body = recordService.listOrDetailForMcp(
                actor, projectCode, recordCode,
                new ListQuery(includeArchived, stage, deliveryStatus, toolKind, keyword, limit));
        return ResponseEntity.ok(body);
    }

    @Override
    public ResponseEntity<?> reportRecord(ConnectionIdentity actor, Map<String, Object> command) {
        if (command == null) {
            throw new IllegalArgumentException("改造记录内容不能为空");
        }
        try {
            UpsertCommand upsert = new UpsertCommand(
                    stringOrNull(command.get("projectCode")),
                    stringOrNull(command.get("recordCode")),
                    command.get("expectedRevision") instanceof Number rev ? rev.intValue() : null,
                    stringOrNull(command.get("clientRecordKey")),
                    stringOrNull(command.get("clientTool")),
                    stringOrNull(command.get("title")),
                    stringOrNull(command.get("objective")),
                    stringOrNull(command.get("stage")),
                    stringOrNull(command.get("mode")),
                    stringOrNull(command.get("planSummary")),
                    mapList(command.get("capabilities"), "capabilities"),
                    mapList(command.get("excludedItems"), "excludedItems"),
                    mapList(command.get("relatedAssets"), "relatedAssets"),
                    stringList(command.get("changedFiles"), "changedFiles"),
                    stringOrNull(command.get("gitBranch")),
                    stringOrNull(command.get("gitCommit")),
                    mapList(command.get("tests"), "tests"),
                    command.get("triggerSdkSync") instanceof Boolean sync ? sync : null);
            return ResponseEntity.ok(recordService.upsertFromMcp(actor, upsert));
        } catch (IllegalStateException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, conflict.getMessage(), conflict);
        }
    }

    private static String stringOrNull(Object raw) {
        if (raw == null) return null;
        String text = String.valueOf(raw).trim();
        return text.isEmpty() ? null : text;
    }

    private static List<Map<String, Object>> mapList(Object raw, String field) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> rows)) {
            throw new IllegalArgumentException(field + " 必须是数组");
        }
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> item)) {
                throw new IllegalArgumentException(field + "[] 必须是对象");
            }
            Map<String, Object> copy = new LinkedHashMap<>();
            item.forEach((k, v) -> copy.put(String.valueOf(k), v));
            out.add(copy);
        }
        return out;
    }

    private static List<String> stringList(Object raw, String field) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> rows)) {
            throw new IllegalArgumentException(field + " 必须是字符串数组");
        }
        List<String> out = new ArrayList<>(rows.size());
        for (Object row : rows) {
            if (row != null) {
                out.add(String.valueOf(row));
            }
        }
        return out;
    }
}
