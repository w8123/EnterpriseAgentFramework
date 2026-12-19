package com.enterprise.ai.runtime.trace.usage;

import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RuntimeUsageBillingTest {
    @Test void groupsDoNotClipTokensOrMultiplyRunsAcrossModelsAndDays() throws Exception {
        try (var db = new RuntimeQueryTestDatabase(List.of("runtime_run", "runtime_model_usage"), RuntimeModelUsageMapper.class)) {
            var mapper = db.mapper(RuntimeModelUsageMapper.class);
            var now = LocalDateTime.now().plusHours(1);
            db.jdbc().update("""
                    INSERT INTO runtime_run(id, trace_id, run_type, entry_type, status, project_code, started_at)
                    VALUES (1,'r','AGENT','EMBED','COMPLETED','erp',CURRENT_TIMESTAMP)
                    """);
            db.jdbc().update("""
                    INSERT INTO runtime_model_usage(id, trace_id, model_instance_id, usage_source, input_tokens, output_tokens, created_at)
                    SELECT x, 'r', CONCAT('m',x), 'AGENT', 100,0,CURRENT_TIMESTAMP FROM SYSTEM_RANGE(1,20001) AS seq(x)
                    """);
            db.jdbc().update("""
                    INSERT INTO runtime_model_usage(id, trace_id, model_instance_id, usage_source, input_tokens, output_tokens, created_at)
                    VALUES(20002,'r','m1','AGENT',1,1,DATEADD('DAY',-1,CURRENT_TIMESTAMP))
                    """);
            var rows = mapper.selectUsage(now.minusDays(7), now, "erp");
            assertEquals(2000101, rows.stream().mapToLong(RuntimeModelUsageRow::getInputTokens).sum());
            assertEquals(1, rows.stream().mapToLong(RuntimeModelUsageRow::getRuns).sum());
            assertEquals(2, rows.stream().mapToLong(RuntimeModelUsageRow::getDayRuns).sum());
            assertEquals(20001, rows.stream().mapToLong(RuntimeModelUsageRow::getModelRuns).sum());
            assertEquals(0, mapper.selectUsage(now.minusDays(7), now, "elsewhere").size());
        }
    }
}
