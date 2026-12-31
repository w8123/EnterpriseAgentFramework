package com.enterprise.ai.control.compat;

import com.enterprise.ai.database.SqlScriptSplitter;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class SdkAgentRegistrationAttemptsTest {
    @Test void ignoresSupersededAttemptsAndHidesCompletedRows() throws Exception {
        var db = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:attempts;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        String baseline = new ClassPathResource("reachai/schema/initV2.sql").getContentAsString(StandardCharsets.UTF_8);
        db.execute(SqlScriptSplitter.split(baseline).stream()
                .filter(sql -> sql.startsWith("CREATE TABLE IF NOT EXISTS `control_sdk_agent_registration_attempt`"))
                .findFirst().orElseThrow());
        var ledger = new SdkAgentRegistrationAttempts(db);
        var first = ledger.begin(7, "mall", "order", 1, "test");
        var newer = ledger.begin(7, "mall", "order", 2, "looks like a private payload");
        ledger.finish(7, "order", newer, 2, "SDK_AGENT_MODEL_GRANT_REQUIRED");
        ledger.finish(7, "order", first, 1, "REGISTERED");
        var pending = ledger.pending(7, "mall");
        assertEquals(1, pending.size());
        assertEquals(2, pending.get(0).revision());
        assertNull(pending.get(0).modelAlias());
        assertEquals(newer, ledger.begin(7, "mall", "order", 1, "old"));
        assertTrue(ledger.pending(6, "mall").isEmpty());
        assertTrue(ledger.pending(7, "other").isEmpty());
        var retry = ledger.begin(7, "mall", "order", 2, "test");
        ledger.finish(7, "order", retry, 3, "REGISTERED");
        ledger.finish(7, "order", newer, 2, "SDK_AGENT_MODEL_GRANT_REQUIRED");
        assertTrue(ledger.pending(7, "mall").isEmpty());
        assertEquals(3, ledger.begin(7, "mall", "order", 2, "test").revision());

        // Concurrent same-revision replicas: replica A succeeds after replica B started,
        // and replica B's late transient failure must not overwrite REGISTERED.
        var replicaA = ledger.begin(7, "mall", "concurrent", 5, "chat");
        var replicaB = ledger.begin(7, "mall", "concurrent", 5, "chat");
        assertEquals(1, replicaA.sequence());
        assertEquals(2, replicaB.sequence());
        ledger.finish(7, "concurrent", replicaA, 5, "REGISTERED");
        ledger.finish(7, "concurrent", replicaB, 5, "SDK_AGENT_SERVICE_UNAVAILABLE");
        assertTrue(ledger.pending(7, "mall").isEmpty());
    }
}
