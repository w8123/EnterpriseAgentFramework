package com.enterprise.ai.control.internal;

import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SchemaManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Read-only JDBC catalog metadata check for required baseline tables and columns.
 *
 * <p>Uses standard {@link DatabaseMetaData} rather than cross-service table queries so no data rows
 * are read and table ownership boundaries remain strictly preserved.</p>
 */
@Component
public class PlatformDatabaseSchemaCheck {

    public record SchemaRequirement(String tableName, List<String> requiredColumns) {
    }

    public record InspectionResult(
            boolean ready,
            int checkedTables,
            List<String> missingItems,
            String errorDetail) {
    }

    static final List<SchemaRequirement> REQUIRED_SCHEMA = List.of(
            new SchemaRequirement("control_internal_auth_nonce", List.of()),
            new SchemaRequirement("runtime_internal_auth_nonce", List.of()),
            new SchemaRequirement("capability_internal_auth_nonce", List.of()),
            new SchemaRequirement("knowledge_internal_auth_nonce", List.of()),
            new SchemaRequirement("model_internal_auth_nonce", List.of()),
            new SchemaRequirement("runtime_project_eval_setting", List.of()),
            new SchemaRequirement("control_project_resource_grant", List.of()),
            new SchemaRequirement("control_activity_insight", List.of("tenant_id")),
            new SchemaRequirement("control_employee_business_token", List.of()),
            new SchemaRequirement("runtime_http_egress_host", List.of("port", "project_code")),
            new SchemaRequirement("runtime_automation_version", List.of("webhook_auth_mode")),
            new SchemaRequirement("runtime_project_workflow_execution", List.of()),
            new SchemaRequirement("control_workflow_api_access", List.of()),
            new SchemaRequirement("control_workflow_api_key", List.of()),
            new SchemaRequirement("runtime_workflow_conversation", List.of()),
            new SchemaRequirement("control_platform_user", List.of("wecom_user_id", "feishu_user_id")),
            new SchemaRequirement("control_business_user", List.of("wecom_user_id", "feishu_user_id")),
            new SchemaRequirement("control_employee_portal_session", List.of()),
            new SchemaRequirement("control_mcp_platform_upload", List.of()),
            new SchemaRequirement("control_project_retrofit_record", List.of()),
            new SchemaRequirement("control_project_onboarding_checkpoint", List.of("stage", "last_heartbeat_at", "checkpoint_json")),
            new SchemaRequirement("control_page_action", List.of("submit_policy")),
            new SchemaRequirement("runtime_workflow_checkpoint", List.of("checkpoint_id", "execution_id", "project_code", "state_json", "side_effect_committed")),
            new SchemaRequirement("runtime_execution_feedback", List.of("feedback_id", "execution_id", "project_code", "feedback_key")),
            new SchemaRequirement("control_prompt_template", List.of("project_code", "prompt_key", "latest_version", "labels_json")),
            new SchemaRequirement("control_prompt_version", List.of("template_id", "project_code", "prompt_key", "version_number", "content_digest")),
            new SchemaRequirement("control_project_entity_store", List.of("project_id", "project_code", "namespace_path", "item_key", "value_json", "content_digest")));

    private final DataSource dataSource;
    private final List<SchemaRequirement> requirements;

    @Autowired
    public PlatformDatabaseSchemaCheck(@Autowired(required = false) DataSource dataSource) {
        this(dataSource, REQUIRED_SCHEMA);
    }

    PlatformDatabaseSchemaCheck(DataSource dataSource, List<SchemaRequirement> requirements) {
        this.dataSource = dataSource;
        this.requirements = requirements == null ? REQUIRED_SCHEMA : List.copyOf(requirements);
    }

    public SchemaManager.Report versions() throws SQLException {
        if (dataSource == null) throw new SQLException("No data source");
        try (Connection c = dataSource.getConnection()) {
            return new SchemaManager(DatabaseVendor.detect(c)).inspect(c);
        }
    }

    public InspectionResult inspect() {
        if (dataSource == null) {
            return new InspectionResult(
                    false,
                    requirements.size(),
                    List.of(),
                    "当前未装配 DataSource，无法校验数据库升级表结构");
        }
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData metaData = connection.getMetaData();
            String catalog = emptyToNull(connection.getCatalog());
            String schema = emptyToNull(connection.getSchema());
            Map<String, String> actualTablesByLower = loadTableNames(metaData, catalog, schema);

            List<String> missingItems = new ArrayList<>();

            for (SchemaRequirement req : requirements) {
                String lowerTable = req.tableName().toLowerCase(Locale.ROOT);
                String actualTable = actualTablesByLower.get(lowerTable);
                if (actualTable == null) {
                    missingItems.add(req.tableName());
                } else if (!req.requiredColumns().isEmpty()) {
                    Set<String> columnsLower = loadColumnsLower(metaData, catalog, schema, actualTable);
                    for (String col : req.requiredColumns()) {
                        if (!columnsLower.contains(col.toLowerCase(Locale.ROOT))) {
                            missingItems.add(req.tableName() + "." + col);
                        }
                    }
                }
            }
            return new InspectionResult(
                    missingItems.isEmpty(),
                    requirements.size(),
                    List.copyOf(missingItems),
                    null);
        } catch (SQLException ex) {
            return new InspectionResult(
                    false,
                    requirements.size(),
                    List.of(),
                    "SQLState=" + ex.getSQLState());
        }
    }

    private static Map<String, String> loadTableNames(DatabaseMetaData metaData, String catalog, String schema)
            throws SQLException {
        Map<String, String> byLower = new LinkedHashMap<>();
        try (ResultSet rs = metaData.getTables(catalog, schema, "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                String name = rs.getString("TABLE_NAME");
                if (name != null && !name.isBlank()) {
                    byLower.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
                }
            }
        }
        return byLower;
    }

    private static Set<String> loadColumnsLower(DatabaseMetaData metaData, String catalog, String schema, String tableName)
            throws SQLException {
        Set<String> columns = new LinkedHashSet<>();
        try (ResultSet rs = metaData.getColumns(catalog, schema, tableName, "%")) {
            while (rs.next()) {
                String col = rs.getString("COLUMN_NAME");
                if (col != null && !col.isBlank()) {
                    columns.add(col.toLowerCase(Locale.ROOT));
                }
            }
        }
        return columns;
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
