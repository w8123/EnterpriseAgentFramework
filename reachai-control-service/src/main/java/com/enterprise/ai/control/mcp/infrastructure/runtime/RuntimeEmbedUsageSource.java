package com.enterprise.ai.control.mcp.infrastructure.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.mcp.application.usage.EmbedUsageSource;
import com.enterprise.ai.control.mcp.application.usage.UsageEvidence;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Component
public class RuntimeEmbedUsageSource implements EmbedUsageSource {

    private final RuntimeProxyClient runtimeClient;

    private final RuntimeUsageRequestSigner signer;

    public RuntimeEmbedUsageSource(RuntimeProxyClient runtimeClient, RuntimeUsageRequestSigner signer) {
        this.runtimeClient = runtimeClient;
        this.signer = signer;
    }

    @Override
    public List<EmbedUserRow> embedUsers(String projectCode, int days, long asOf) {
        ResponseEntity<List<Map<String, Object>>> response = runtimeClient.employeeDays(
                signer.headers("/internal/runtime/usage/employee-days"), projectCode, days, asOf);
        if (response == null || !response.getStatusCode().is2xxSuccessful()) {
            throw new IllegalStateException("runtime embed usage returned "
                    + (response == null ? "nothing" : response.getStatusCode()));
        }
        List<Map<String, Object>> body = response.getBody();
        if (body == null) {
            throw new IllegalStateException("empty employee usage response");
        }
        return body.stream()
                .map(row -> new EmbedUserRow(text(row.get("appId")), text(row.get("projectCode")),
                        text(row.get("externalUserId")), number(row.get("runCount")),
                        number(row.get("sessionCount")), number(row.get("failedCount")),
                        time(row.get("lastStartedAt")), text(row.get("tenantId")), text(row.get("globalUserId")),
                        number(row.get("completedCount")), number(row.get("timedOutCount")),
                        number(row.get("cancelledCount")), number(row.get("suspendedCount"))))
                .filter(row -> row.externalUserId() != null)
                .toList();
    }

    private static String text(Object value) {
        return value == null || String.valueOf(value).isBlank() ? null : String.valueOf(value).trim();
    }

    private static long number(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return value == null ? 0 : Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    /** Runtime serializes LocalDateTime as ISO text (or, with timestamps on, as an array). */
    public static LocalDateTime time(Object value) {
        if (value instanceof String text && !text.isBlank()) {
            try {
                return LocalDateTime.parse(text.trim().replace(' ', 'T'));
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        if (value instanceof List<?> parts && parts.size() >= 3) {
            int[] values = new int[6];
            for (int index = 0; index < Math.min(parts.size(), 6); index++) {
                values[index] = parts.get(index) instanceof Number number ? number.intValue() : 0;
            }
            return LocalDateTime.of(values[0], values[1], values[2], values[3], values[4], values[5]);
        }
        return null;
    }

    @Override
    public List<UsageEvidence.Row> runs(UsageEvidence.Query query, String tenantId, String appId, String userId, String globalId) {
        var window = query.window();
        var response = runtimeClient.employeeRuns(signer.headers("/internal/runtime/usage/employee-runs"),
                window.project(), window.days(), window.asOf(), query.failures(), tenantId, appId, userId, globalId,
                UsageEvidence.Page.SIZE + 1, query.offset());
        if (response == null || !response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new IllegalStateException("运行明细暂时不可用");
        }
        return response.getBody().stream().map(row -> new UsageEvidence.Row(null, time(row.get("startedAt")),
                text(row.get("projectCode")), userId, text(row.get("agentName")), text(row.get("status")),
                text(row.get("errorCode")), text(row.get("traceId")))).toList();
    }

}
