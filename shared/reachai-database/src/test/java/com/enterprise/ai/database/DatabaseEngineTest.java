package com.enterprise.ai.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.sql.DriverManager;
import java.sql.Connection;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Requires an isolated initialized test schema. No existing development credentials are used. */
@EnabledIfEnvironmentVariable(named = "REACHAI_DB_TEST_SCHEMA", matches = "(?i)(reachai_test_\\w+|ralab\\w+|reachai_fresh)")
class DatabaseEngineTest {
    @Test
    void verifiesPackagedReleaseAndSessionExclusion() throws Exception {
        var cfg = DatabaseSettings.from(System::getenv);
        try (var a = DriverManager.getConnection(cfg.url(),cfg.username(),cfg.password());
             var b = DriverManager.getConnection(cfg.url(),cfg.username(),cfg.password())) {
            assertEquals(System.getenv("REACHAI_DB_TEST_SCHEMA"),
                    cfg.vendor() == DatabaseVendor.DM ? a.getSchema() : a.getCatalog());
            if (cfg.vendor() == DatabaseVendor.DM) {
                var source = new DriverManagerDataSource(cfg.url(), cfg.username(), cfg.password());
                var template = new TransactionTemplate(new DmTransactionConfiguration.SnapshotTransactionManager(source));
                template.setReadOnly(true);
                template.setIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ);
                template.executeWithoutResult(status -> {
                    var transactional = DataSourceUtils.getConnection(source);
                    assertEquals(Connection.TRANSACTION_SERIALIZABLE,
                            assertDoesNotThrow(transactional::getTransactionIsolation));
                });
            }
            var manager = new SchemaManager(cfg.vendor());
            var report = manager.inspect(a);
            assertEquals(SchemaManager.State.READY, report.state());
            assertEquals("", manager.export(report));
            assertThrows(java.sql.SQLException.class, () -> manager.execute(a, report, "wrong"));
            a.setAutoCommit(false);
            try (var mutation = a.prepareStatement("UPDATE control_schema_history SET script_hash=? WHERE version_id=?")) {
                mutation.setString(1, "0".repeat(64));
                mutation.setString(2, manager.target());
                assertEquals(1, mutation.executeUpdate());
                var altered = manager.inspect(a);
                assertEquals(SchemaManager.State.CONFLICT, altered.state());
                assertThrows(IllegalStateException.class, () -> manager.export(altered));
                a.rollback();
                try (var interrupted = a.createStatement()) {
                    interrupted.executeUpdate("UPDATE control_schema_history SET change_kind='STARTED'");
                    var partial = manager.inspect(a);
                    assertEquals(SchemaManager.State.INCOMPLETE, partial.state());
                    assertThrows(IllegalStateException.class, () -> manager.export(partial));
                }
            } finally {
                a.rollback();
                a.setAutoCommit(true);
            }
            assertEquals(SchemaManager.State.READY, manager.inspect(a).state());
            String name = "reachai.test." + UUID.randomUUID();
            assertTrue(SessionLock.acquire(a, cfg.vendor(), name, 0));
            assertFalse(SessionLock.acquire(b, cfg.vendor(), name, 0));
            SessionLock.release(a, cfg.vendor(), name);
            assertTrue(SessionLock.acquire(b, cfg.vendor(), name, 0));
            SessionLock.release(b, cfg.vendor(), name);
        }
    }
}
