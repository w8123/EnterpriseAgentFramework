package com.enterprise.ai.control.internal;

import com.enterprise.ai.common.bootstrap.ReachAiBootstrapEnvironmentPostProcessor;
import com.enterprise.ai.control.client.knowledge.KnowledgeHealthClient;
import com.enterprise.ai.control.identity.PlatformAuthProperties;
import com.enterprise.ai.control.identity.PlatformDefaultAdminPasswordCheck;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import com.enterprise.ai.control.identity.PlatformUserMapper;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlatformSystemCheckControllerTest {

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final InternalServicesHealthController services = mock(InternalServicesHealthController.class);
    private final KnowledgeHealthClient knowledge = mock(KnowledgeHealthClient.class);
    private final PlatformUserMapper users = mock(PlatformUserMapper.class);
    private final MockEnvironment environment = new MockEnvironment()
            .withProperty("spring.datasource.url", "jdbc:mysql://db.internal:3306/reach_ai?useSSL=false");

    @Test
    void generatedInstallationWarnsAboutMissingSchemaCheckAndDefaultAdminPassword() {
        allServices("UP");
        environment.getPropertySources().addLast(new MapPropertySource(
                ReachAiBootstrapEnvironmentPostProcessor.GENERATED_SECRETS_SOURCE,
                Map.of("reachai.internal.service-secret", "g".repeat(32),
                        ReachAiBootstrapEnvironmentPostProcessor.SECRETS_FILE_PROPERTY, "/srv/reachai/.reachai/secrets.properties")));
        admin("admin123");
        when(knowledge.info()).thenReturn(Map.of("dependencies", Map.of(
                "milvus", Map.of("enabled", true, "address", "localhost:19530", "reachable", false),
                "docling", Map.of("enabled", true, "address", "http://localhost:5001", "reachable", true))));

        Map<String, Object> report = controller().systemCheck();

        assertEquals("WARN", item(report, "database").get("status"));
        assertTrue(!String.valueOf(item(report, "database").get("detail")).contains("db.internal"));
        assertEquals("OK", item(report, "runtime").get("status"));
        assertEquals("OK", item(report, "secrets").get("status"));
        assertTrue(String.valueOf(item(report, "secrets").get("detail")).contains("/srv/reachai/.reachai/secrets.properties"));
        assertEquals("WARN", item(report, "admin-password").get("status"));
        assertEquals("/settings/platform-users", item(report, "admin-password").get("link"));
        assertEquals("OFF", item(report, "milvus").get("status"));
        assertEquals("OK", item(report, "docling").get("status"));
        assertEquals(Map.of("OK", 7, "WARN", 2, "ERROR", 0, "OFF", 1), report.get("summary"));
    }

    @Test
    void downServiceAndShortSigningSecretAreReportedWithFixes() {
        allServices("DOWN");
        environment.setProperty("reachai.internal.service-secret", "too-short-for-production");
        admin("a-much-better-password");

        Map<String, Object> report = controller().systemCheck();

        assertEquals("ERROR", item(report, "knowledge").get("status"));
        assertTrue(String.valueOf(item(report, "knowledge").get("fix")).contains("./dev.sh status"));
        assertEquals("WARN", item(report, "secrets").get("status"));
        org.junit.jupiter.api.Assertions.assertFalse(report.toString().contains("too-short-for-production"));
        assertEquals("OK", item(report, "admin-password").get("status"));
        // Knowledge is down, so its dependencies are not probed.
        verify(knowledge, never()).info();
        assertEquals("WARN", item(report, "milvus").get("status"));
    }

    @Test
    void missingAndExplicitSigningSecretsHaveDistinctChecksWithoutDisclosingValues() {
        allServices("DOWN");
        admin("a-much-better-password");
        assertEquals("ERROR", item(controller().systemCheck(), "secrets").get("status"));
        String explicit = "e".repeat(32);
        environment.setProperty("reachai.internal.service-secret", explicit);
        var report = controller().systemCheck();
        assertEquals("OK", item(report, "secrets").get("status"));
        org.junit.jupiter.api.Assertions.assertFalse(report.toString().contains(explicit));
    }

    @Test
    void databaseSchemaCheckReportsOkWhenAllRequiredTablesAndColumnsExist() throws Exception {
        allServices("UP");
        admin("a-much-better-password");
        when(knowledge.info()).thenReturn(Map.of("dependencies", Map.of()));

        DataSource ds = mockSchemaDataSource(
                List.of("runtime_project_workflow_execution", "control_platform_user"),
                Map.of("control_platform_user", List.of("id", "wecom_user_id", "feishu_user_id")));
        PlatformDatabaseSchemaCheck schemaCheck = new PlatformDatabaseSchemaCheck(ds, List.of(
                new PlatformDatabaseSchemaCheck.SchemaRequirement(
                        "runtime_project_workflow_execution", List.of()),
                new PlatformDatabaseSchemaCheck.SchemaRequirement(
                        "control_platform_user", List.of("wecom_user_id", "feishu_user_id"))));

        Map<String, Object> report = controllerWithSchema(schemaCheck).systemCheck();
        Map<String, Object> schemaItem = item(report, "database-schema");
        assertEquals("OK", schemaItem.get("status"));
        assertNull(schemaItem.get("fix"));
        assertTrue(String.valueOf(schemaItem.get("detail")).contains("2 项"));
    }

    @Test
    void databaseSchemaCheckDirectsUsersToPlanWhenTableOrColumnMissing() throws Exception {
        allServices("UP");
        admin("a-much-better-password");
        when(knowledge.info()).thenReturn(Map.of("dependencies", Map.of()));

        DataSource ds = mockSchemaDataSource(
                List.of("CONTROL_PLATFORM_USER"),
                Map.of("CONTROL_PLATFORM_USER", List.of("ID", "USERNAME")));
        PlatformDatabaseSchemaCheck schemaCheck = new PlatformDatabaseSchemaCheck(ds, List.of(
                new PlatformDatabaseSchemaCheck.SchemaRequirement(
                        "runtime_project_workflow_execution", List.of()),
                new PlatformDatabaseSchemaCheck.SchemaRequirement(
                        "control_platform_user", List.of("wecom_user_id"))));

        Map<String, Object> report = controllerWithSchema(schemaCheck).systemCheck();
        Map<String, Object> schemaItem = item(report, "database-schema");
        assertEquals("WARN", schemaItem.get("status"));
        assertTrue(String.valueOf(schemaItem.get("detail")).contains("runtime_project_workflow_execution"));
        assertTrue(String.valueOf(schemaItem.get("detail")).contains("control_platform_user.wecom_user_id"));
        assertTrue(String.valueOf(schemaItem.get("fix")).contains("sql/README.md"));
        assertTrue(String.valueOf(schemaItem.get("fix")).contains("reachai db plan"));
    }

    @Test
    void databaseSchemaCheckHandlesMetadataSqlExceptionGracefully() throws Exception {
        allServices("UP");
        admin("a-much-better-password");
        when(knowledge.info()).thenReturn(Map.of("dependencies", Map.of()));

        DataSource ds = mock(DataSource.class);
        when(ds.getConnection()).thenThrow(new SQLException("Connection refused", "08001"));
        PlatformDatabaseSchemaCheck schemaCheck = new PlatformDatabaseSchemaCheck(ds);

        Map<String, Object> report = controllerWithSchema(schemaCheck).systemCheck();
        Map<String, Object> schemaItem = item(report, "database-schema");
        assertEquals("WARN", schemaItem.get("status"));
        assertTrue(String.valueOf(schemaItem.get("detail")).contains("SQLState=08001"));
        org.junit.jupiter.api.Assertions.assertFalse(report.toString().contains("Connection refused"));
        assertTrue(String.valueOf(schemaItem.get("fix")).contains("sql/README.md"));
    }

    private PlatformSystemCheckController controller() {
        return controllerWithSchema(null);
    }

    private PlatformSystemCheckController controllerWithSchema(PlatformDatabaseSchemaCheck schemaCheck) {
        return new PlatformSystemCheckController(services, knowledge, environment,
                new PlatformDefaultAdminPasswordCheck(new PlatformAuthProperties(), users, encoder),
                schemaCheck);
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
        java.util.Iterator<String> it = values.iterator();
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

    private void allServices(String status) {
        Map<String, Object> state = Map.of("status", status);
        when(services.health()).thenReturn(ResponseEntity.ok(Map.of("services", Map.of(
                "runtime", state, "capability", state, "model", state, "knowledge", state))));
    }

    private void admin(String password) {
        PlatformUserEntity admin = new PlatformUserEntity();
        admin.setUsername("admin");
        admin.setStatus("ACTIVE");
        admin.setPasswordHash(encoder.encode(password));
        when(users.selectOne(any())).thenReturn(admin);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> item(Map<String, Object> report, String key) {
        return ((List<Map<String, Object>>) report.get("items")).stream()
                .filter(entry -> key.equals(entry.get("key")))
                .findFirst()
                .orElseThrow();
    }
}
