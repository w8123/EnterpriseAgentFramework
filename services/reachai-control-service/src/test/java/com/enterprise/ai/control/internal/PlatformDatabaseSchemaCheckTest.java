package com.enterprise.ai.control.internal;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PlatformDatabaseSchemaCheckTest {

    @Test
    void defaultRequiredSchemaCovers20261212DeveloperPlatformTables() {
        Map<String, PlatformDatabaseSchemaCheck.SchemaRequirement> byTable =
                PlatformDatabaseSchemaCheck.REQUIRED_SCHEMA.stream()
                        .collect(Collectors.toMap(
                                PlatformDatabaseSchemaCheck.SchemaRequirement::tableName,
                                req -> req));

        assertTrue(byTable.containsKey("runtime_workflow_checkpoint"));
        assertEquals("sql/upgrade-20261212-p1-developer-platform.sql",
                byTable.get("runtime_workflow_checkpoint").upgradeScript());
        assertTrue(byTable.get("runtime_workflow_checkpoint").requiredColumns()
                .containsAll(List.of("checkpoint_id", "execution_id", "project_code", "state_json", "side_effect_committed")));

        assertTrue(byTable.containsKey("runtime_execution_feedback"));
        assertEquals("sql/upgrade-20261212-p1-developer-platform.sql",
                byTable.get("runtime_execution_feedback").upgradeScript());
        assertTrue(byTable.get("runtime_execution_feedback").requiredColumns()
                .containsAll(List.of("feedback_id", "execution_id", "project_code", "feedback_key")));

        assertTrue(byTable.containsKey("control_prompt_template"));
        assertEquals("sql/upgrade-20261212-p1-developer-platform.sql",
                byTable.get("control_prompt_template").upgradeScript());
        assertTrue(byTable.get("control_prompt_template").requiredColumns()
                .containsAll(List.of("project_code", "prompt_key", "latest_version", "labels_json")));

        assertTrue(byTable.containsKey("control_prompt_version"));
        assertEquals("sql/upgrade-20261212-p1-developer-platform.sql",
                byTable.get("control_prompt_version").upgradeScript());
        assertTrue(byTable.get("control_prompt_version").requiredColumns()
                .containsAll(List.of("template_id", "project_code", "prompt_key", "version_number", "content_digest")));

        assertTrue(byTable.containsKey("control_project_entity_store"));
        assertEquals("sql/upgrade-20261212-p2-developer-platform.sql",
                byTable.get("control_project_entity_store").upgradeScript());
        assertTrue(byTable.get("control_project_entity_store").requiredColumns()
                .containsAll(List.of("project_code", "namespace_path", "item_key", "value_json", "content_digest")));
    }

    @Test
    void inspectReportsReadyWhenAllDefaultRequiredTablesAndColumnsExist() throws Exception {
        List<String> allTables = new ArrayList<>();
        Map<String, List<String>> columnsByTable = new LinkedHashMap<>();
        for (PlatformDatabaseSchemaCheck.SchemaRequirement req : PlatformDatabaseSchemaCheck.REQUIRED_SCHEMA) {
            allTables.add(req.tableName());
            if (!req.requiredColumns().isEmpty()) {
                columnsByTable.put(req.tableName(), req.requiredColumns());
            }
        }

        DataSource ds = mockSchemaDataSource(allTables, columnsByTable);
        PlatformDatabaseSchemaCheck check = new PlatformDatabaseSchemaCheck(ds);
        PlatformDatabaseSchemaCheck.InspectionResult result = check.inspect();

        assertTrue(result.ready());
        assertEquals(PlatformDatabaseSchemaCheck.REQUIRED_SCHEMA.size(), result.checkedTables());
        assertTrue(result.missingItems().isEmpty());
        assertTrue(result.recommendedScripts().isEmpty());
        assertNull(result.errorDetail());
    }

    @Test
    void inspectDetectsMissing20261212DeveloperPlatformTablesAndRecommendsP1AndP2Scripts() throws Exception {
        Set<String> excluded = Set.of(
                "runtime_workflow_checkpoint",
                "runtime_execution_feedback",
                "control_prompt_template",
                "control_prompt_version",
                "control_project_entity_store");

        List<String> existingTables = new ArrayList<>();
        Map<String, List<String>> columnsByTable = new LinkedHashMap<>();
        for (PlatformDatabaseSchemaCheck.SchemaRequirement req : PlatformDatabaseSchemaCheck.REQUIRED_SCHEMA) {
            if (excluded.contains(req.tableName())) {
                continue;
            }
            existingTables.add(req.tableName());
            if (!req.requiredColumns().isEmpty()) {
                columnsByTable.put(req.tableName(), req.requiredColumns());
            }
        }

        DataSource ds = mockSchemaDataSource(existingTables, columnsByTable);
        PlatformDatabaseSchemaCheck check = new PlatformDatabaseSchemaCheck(ds);
        PlatformDatabaseSchemaCheck.InspectionResult result = check.inspect();

        assertFalse(result.ready());
        assertEquals(List.of(
                "runtime_workflow_checkpoint",
                "runtime_execution_feedback",
                "control_prompt_template",
                "control_prompt_version",
                "control_project_entity_store"), result.missingItems());
        assertEquals(List.of(
                "sql/upgrade-20261212-p1-developer-platform.sql",
                "sql/upgrade-20261212-p2-developer-platform.sql"), result.recommendedScripts());
    }

    private static DataSource mockSchemaDataSource(List<String> tables, Map<String, List<String>> columnsByTable)
            throws SQLException {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        DatabaseMetaData meta = mock(DatabaseMetaData.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.getCatalog()).thenReturn("reach_ai");
        when(conn.getSchema()).thenReturn(null);
        when(conn.getMetaData()).thenReturn(meta);

        ResultSet tableRs = mockSingleColumnResultSet("TABLE_NAME", tables);
        when(meta.getTables(eq("reach_ai"), eq(null), eq("%"), any())).thenReturn(tableRs);

        for (Map.Entry<String, List<String>> entry : columnsByTable.entrySet()) {
            ResultSet colRs = mockSingleColumnResultSet("COLUMN_NAME", entry.getValue());
            when(meta.getColumns(eq("reach_ai"), eq(null), eq(entry.getKey()), eq("%"))).thenReturn(colRs);
        }
        return ds;
    }

    private static ResultSet mockSingleColumnResultSet(String columnLabel, List<String> values) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        Iterator<String> it = values.iterator();
        final String[] current = new String[1];
        when(rs.next()).thenAnswer(inv -> {
            if (it.hasNext()) {
                current[0] = it.next();
                return true;
            }
            return false;
        });
        when(rs.getString(columnLabel)).thenAnswer(inv -> current[0]);
        return rs;
    }
}
