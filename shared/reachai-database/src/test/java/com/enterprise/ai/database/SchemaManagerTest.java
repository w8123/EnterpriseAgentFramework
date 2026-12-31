package com.enterprise.ai.database;

import com.enterprise.ai.database.SchemaManager.Receipt;
import com.enterprise.ai.database.SchemaManager.Report;
import com.enterprise.ai.database.SchemaManager.State;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SchemaManagerTest {
    private static final List<String> VERSIONS = List.copyOf(
            SchemaManager.sections(SchemaManager.resource("database/upgrade.schema")).keySet());

    private static Report report(DatabaseVendor vendor, int applied) {
        var history = VERSIONS.subList(0, applied).stream().map(v -> new Receipt(v, "BASELINE", "")).toList();
        var state = applied == 0 ? State.EMPTY : applied == VERSIONS.size() ? State.READY : State.PENDING;
        return new Report(vendor.id, "8", applied == 0 ? null : VERSIONS.get(applied - 1),
                VERSIONS.get(VERSIONS.size() - 1), state, VERSIONS.subList(applied, VERSIONS.size()), history, List.of());
    }

    @Test
    void freshInstallWritesBaselineAndOnlyPendingIncrementsAreExported() {
        assertEquals("20261230.01", VERSIONS.get(0));
        for (var vendor : DatabaseVendor.values()) {
            var manager = new SchemaManager(vendor);
            String baseline = manager.export(report(vendor, 0));
            var sqlStatements = SqlScriptSplitter.split(baseline, vendor == DatabaseVendor.MYSQL);
            assertTrue(sqlStatements.get(0).contains("requires_empty_schema"));
            assertEquals(manager.migrationSql(VERSIONS.get(0)).strip().replaceFirst(";$", ""), sqlStatements.get(1));
            assertTrue(sqlStatements.get(sqlStatements.size() - 1).contains("'BASELINE'"));
            for (String version : VERSIONS) {
                var receipt = "'" + version + "', '" + SchemaManager.sha256(manager.migrationSql(version)) + "', 'BASELINE'";
                assertTrue(baseline.contains(receipt), version);
                assertEquals(baseline.indexOf(receipt), baseline.lastIndexOf(receipt));
            }
            for (int applied = 1; applied <= VERSIONS.size(); applied++) {
                var before = report(vendor, applied);
                String sql = manager.export(before);
                assertEquals(before.pending(), sql.lines().filter(l -> l.startsWith("-- ReachAI "))
                        .map(l -> l.substring("-- ReachAI ".length())).toList());
                for (String v : before.pending()) {
                    assertTrue(sql.contains(manager.migrationSql(v).strip()));
                    assertTrue(sql.contains("WHERE version_id='" + v + "' AND change_kind='STARTED'"));
                }
                if (before.state() == State.READY) assertTrue(sql.isEmpty());
            }
        }
    }

    private static Connection ledger(DatabaseVendor vendor, String version, String hash, String kind) throws SQLException {
        var c = mock(Connection.class);
        var metadata = mock(DatabaseMetaData.class);
        when(c.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn(vendor.name());
        when(metadata.getDatabaseMajorVersion()).thenReturn(8);
        when(c.getCatalog()).thenReturn("testdb");
        when(c.getSchema()).thenReturn("TESTDB");
        var s = mock(Statement.class);
        when(c.createStatement()).thenReturn(s);
        var mode = mock(ResultSet.class);
        when(s.executeQuery(startsWith("SELECT CASE WHEN"))).thenReturn(mode);
        when(mode.next()).thenReturn(true, false);
        when(mode.getInt(1)).thenReturn(1);
        var columns = mock(ResultSet.class);
        when(s.executeQuery(startsWith("SELECT table_name,column_name"))).thenReturn(columns);
        when(columns.next()).thenReturn(true, false);
        when(columns.getString(1)).thenReturn("control_schema_history");
        when(columns.getString(2)).thenReturn("version_id");
        var receipts = mock(ResultSet.class);
        when(s.executeQuery(startsWith("SELECT version_id"))).thenReturn(receipts);
        when(receipts.next()).thenReturn(version != null, false);
        when(receipts.getString(1)).thenReturn(version);
        when(receipts.getString(2)).thenReturn(hash);
        when(receipts.getString(3)).thenReturn(kind);
        var keys = mock(ResultSet.class);
        when(s.executeQuery(startsWith("SELECT table_name," + (vendor == DatabaseVendor.DM
                ? "index_name" : " GROUP_CONCAT")))).thenReturn(keys);
        return c;
    }

    @Test
    void previousChainInvalidReceiptsAndPartialInstallNeverYieldPlans() throws SQLException {
        for (var vendor : DatabaseVendor.values()) {
            var manager = new SchemaManager(vendor);
            String first = VERSIONS.get(0);
            String hash = SchemaManager.sha256(manager.migrationSql(first));
            for (var invalid : List.of(
                    ledger(vendor, "20261228.01", hash, "BASELINE"),
                    ledger(vendor, first, "0".repeat(64), "BASELINE"),
                    ledger(vendor, first, hash, "UPGRADE"))) {
                var report = manager.inspect(invalid);
                assertEquals(State.CONFLICT, report.state());
                assertTrue(report.pending().isEmpty());
                assertThrows(IllegalStateException.class, () -> manager.export(report));
            }
            for (var partial : List.of(ledger(vendor, null, null, null), ledger(vendor, first, hash, "STARTED"))) {
                var report = manager.inspect(partial);
                assertEquals(State.INCOMPLETE, report.state());
                assertThrows(IllegalStateException.class, () -> manager.export(report));
            }
            var drift = manager.inspect(ledger(vendor, first, hash, "BASELINE"));
            assertEquals(State.DRIFT, drift.state());
            assertTrue(drift.missing().contains("control_tool_acl"));
            assertThrows(IllegalStateException.class, () -> manager.export(drift));
        }
    }

    @Test
    void futureReleaseDetectsPendingStepAndExportsItOnceWithoutReinstalling() throws SQLException {
        String first = VERSIONS.get(0);
        String next = "99991231.01";
        String header = "-- @version " + first + "\n";
        String nextHeader = "-- @version " + next + "\n";
        String checksum = "# sql/initV2.sql " + "0".repeat(64) + "\n";
        String increment = "CREATE TABLE next_table (id INT PRIMARY KEY);\n";
        for (var vendor : DatabaseVendor.values()) {
            String initial = new SchemaManager(vendor).migrationSql(first);
            var manager = new SchemaManager(vendor, header + initial + nextHeader + increment,
                    header + checksum + "control_schema_history|version_id||\n"
                            + nextHeader + checksum + "next_table|id||\n");
            var report = manager.inspect(ledger(vendor, first, SchemaManager.sha256(initial), "BASELINE"));
            assertEquals(State.PENDING, report.state());
            assertEquals(List.of(next), report.pending());
            assertEquals(2, manager.schemaAt(next).size());
            var sql = SqlScriptSplitter.split(manager.export(report), vendor == DatabaseVendor.MYSQL);
            assertEquals(3, sql.size());
            assertTrue(sql.get(0).contains("'" + next + "', '" + SchemaManager.sha256(increment) + "', 'STARTED'"));
            assertEquals("CREATE TABLE next_table (id INT PRIMARY KEY)", sql.get(1));
            assertTrue(sql.get(2).contains("change_kind='UPGRADE'"));
            assertTrue(sql.get(2).contains("WHERE version_id='" + next + "' AND change_kind='STARTED'"));
        }
    }

    @Test
    void refusesNonemptyUnmanagedAndPartialSchemas() throws SQLException {
        var manager = new SchemaManager(DatabaseVendor.MYSQL);
        var connection = mock(Connection.class);
        var metadata = mock(DatabaseMetaData.class);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("MySQL");
        when(metadata.getDatabaseMajorVersion()).thenReturn(8);
        when(connection.getCatalog()).thenReturn("testdb");
        var statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);
        var columns = mock(java.sql.ResultSet.class);
        when(statement.executeQuery(anyString())).thenReturn(columns);
        when(columns.next()).thenReturn(true, false);
        when(columns.getString(1)).thenReturn("existing_table");
        when(columns.getString(2)).thenReturn("id");
        var found = manager.inspect(connection);
        assertEquals(State.CONFLICT, found.state());
        assertTrue(found.pending().isEmpty());
        assertThrows(IllegalStateException.class, () -> manager.export(found));
        for (var state : List.of(State.DRIFT, State.INCOMPLETE)) {
            var invalid = new Report("mysql", "8", null, manager.target(), state, List.of(), List.of(), List.of());
            assertThrows(IllegalStateException.class, () -> manager.export(invalid));
        }
    }

    @Test
    void executionRequiresReviewedDigestAndReadbackOfFullBaseline() throws SQLException {
        var manager = spy(new SchemaManager(DatabaseVendor.MYSQL));
        var connection = mock(Connection.class);
        when(connection.getMetaData()).thenReturn(mock(DatabaseMetaData.class));
        when(connection.createStatement()).thenReturn(mock(Statement.class));
        var before = report(DatabaseVendor.MYSQL, 0);
        var ready = report(DatabaseVendor.MYSQL, VERSIONS.size());
        String digest = manager.digest(connection, manager.export(before));
        doReturn(ready, before, ready, before, before).when(manager).inspect(connection);
        assertThrows(SQLException.class, () -> manager.execute(connection, before, "unexpected"));
        assertThrows(SQLException.class, () -> manager.execute(connection, before, digest));
        verify(connection, never()).createStatement();
        assertEquals(ready, manager.execute(connection, before, digest));
        assertThrows(SQLException.class, () -> manager.execute(connection, before, digest));
    }

    @Test
    void rejectMissingDuplicateOrReorderedBoundaries() {
        String step = "-- @version 20261227.01\nSELECT 1;\n";
        for (String malformed : List.of("SELECT 1;\n", step + step, "SELECT 2;\n" + step,
                step + "-- @version 20261227.02\n", step + "-- @version 20261226.01\nSELECT 2;\n")) {
            assertThrows(IllegalStateException.class, () -> SchemaManager.sections(malformed));
        }
    }
}
