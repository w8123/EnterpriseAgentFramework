package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.application.port.McpPlatformCapabilityRetrofitPort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Platform MCP facade for reading and reporting project AI transformation records.
 *
 * <p>Reporting only records transformation plans and claimed capabilities; capability acceptance
 * and MCP publication remain human-governed platform operations.</p>
 */
@Service
@RequiredArgsConstructor
public class McpPlatformCapabilityRetrofitService {
    private final McpPlatformCapabilityRetrofitPort retrofit;

    public ResponseEntity<?> readRecords(ConnectionIdentity actor, String projectCode, String recordCode, Map<String, Object> query) {
        return retrofit.readRecords(actor, projectCode, recordCode, query);
    }

    public ResponseEntity<?> reportRecord(ConnectionIdentity actor, Map<String, Object> command) {
        return PlatformAiDirectWrites.once(() -> retrofit.reportRecord(actor, command),
                "改造记录是否已保存未确认，请先用 reachai_retrofit_records 查询实际状态；不要盲目新建重试（或使用相同的 clientRecordKey 重放）。");
    }
}
