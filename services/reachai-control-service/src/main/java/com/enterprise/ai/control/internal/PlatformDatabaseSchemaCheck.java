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
 * Read-only JDBC catalog metadata check for required baseline and recent {@code sql/upgrade-*.sql}
 * tables and columns.
 *
 * <p>Uses standard {@link DatabaseMetaData} rather than cross-service table queries so no data rows
 * are read and table ownership boundaries remain strictly preserved.</p>
 */
@Component
public class PlatformDatabaseSchemaCheck {

    public record SchemaRequirement(
            String tableName,
            List<String> requiredColumns,
            String upgradeScript) {
    }

    public record InspectionResult(
            boolean ready,
            int checkedTables,
            List<String> missingItems,
            List<String> recommendedScripts,
            String errorDetail) {
    }

    static final List<SchemaRequirement> REQUIRED_SCHEMA = List.of(
            new SchemaRequirement("control_internal_auth_nonce", List.of(), "sql/initV2.sql"),
            new SchemaRequirement("runtime_internal_auth_nonce", List.of(), "sql/initV2.sql"),
            new SchemaRequirement("capability_internal_auth_nonce", List.of(), "sql/initV2.sql"),
            new SchemaRequirement("knowledge_internal_auth_nonce", List.of(), "sql/upgrade-20261028-knowledge-internal-auth-nonce.sql"),
            new SchemaRequirement("model_internal_auth_nonce", List.of(), "sql/upgrade-20261104-model-internal-auth-nonce.sql"),
            new SchemaRequirement("runtime_project_eval_setting", List.of(), "sql/upgrade-20261112-project-eval.sql"),
            new SchemaRequirement("control_project_resource_grant", List.of(), "sql/upgrade-20261205-project-resource-grants.sql"),
            new SchemaRequirement("control_activity_insight", List.of("tenant_id"), "sql/upgrade-20261206-audit-hardening.sql"),
            new SchemaRequirement("control_employee_business_token", List.of(), "sql/upgrade-20261206-audit-hardening.sql"),
            new SchemaRequirement("runtime_http_egress_host", List.of("port", "project_code"), "sql/upgrade-20261206-audit-hardening.sql"),
            new SchemaRequirement("runtime_automation_version", List.of("webhook_auth_mode"), "sql/upgrade-20261206-automation-webhook-trigger.sql"),
            new SchemaRequirement("runtime_project_workflow_execution", List.of(), "sql/upgrade-20261206-project-workflow-executions.sql"),
            new SchemaRequirement("control_workflow_api_access", List.of(), "sql/upgrade-20261206-workflow-external-api.sql"),
            new SchemaRequirement("control_workflow_api_key", List.of(), "sql/upgrade-20261206-workflow-api-keys.sql"),
            new SchemaRequirement("runtime_workflow_conversation", List.of(), "sql/upgrade-20261206-workflow-conversation.sql"),
            new SchemaRequirement("control_platform_user", List.of("wecom_user_id", "feishu_user_id"), "sql/upgrade-20261208-im-mobile-sso.sql"),
            new SchemaRequirement("control_business_user", List.of("wecom_user_id", "feishu_user_id"), "sql/upgrade-20261208-im-mobile-sso.sql"),
            new SchemaRequirement("control_employee_portal_session", List.of(), "sql/upgrade-20261208-control-ha-state.sql"),
            new SchemaRequirement("control_mcp_platform_upload", List.of(), "sql/upgrade-20261208-control-ha-state.sql"),
            new SchemaRequirement("control_project_retrofit_record", List.of(), "sql/upgrade-20261208-project-retrofit-record.sql"),
            new SchemaRequirement("control_project_onboarding_checkpoint", List.of("stage", "last_heartbeat_at", "checkpoint_json"), "sql/upgrade-20261209-onboarding-module-checkpoint.sql"),
            new SchemaRequirement("control_page_action", List.of("submit_policy"), "sql/upgrade-20261209-onboarding-module-checkpoint.sql"),
            new SchemaRequirement("runtime_workflow_checkpoint", List.of("checkpoint_id", "execution_id", "project_code", "state_json", "side_effect_committed"), "sql/upgrade-20261212-p1-developer-platform.sql"),
            new SchemaRequirement("runtime_execution_feedback", List.of("feedback_id", "execution_id", "project_code", "feedback_key"), "sql/upgrade-20261212-p1-developer-platform.sql"),
            new SchemaRequirement("control_prompt_template", List.of("project_code", "prompt_key", "latest_version", "labels_json"), "sql/upgrade-20261212-p1-developer-platform.sql"),
            new SchemaRequirement("control_prompt_version", List.of("template_id", "project_code", "prompt_key", "version_number", "content_digest"), "sql/upgrade-20261212-p1-developer-platform.sql"),
            new SchemaRequirement("control_project_entity_store", List.of("project_code", "namespace_path", "item_key", "value_json", "content_digest"), "sql/upgrade-20261212-p2-developer-platform.sql"));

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
                    List.of(),
                    "当前未装配 DataSource，无法校验数据库升级表结构");
        }
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData metaData = connection.getMetaData();
            String catalog = emptyToNull(connection.getCatalog());
            String schema = emptyToNull(connection.getSchema());
            Map<String, String> actualTablesByLower = loadTableNames(metaData, catalog, schema);

            List<String> missingItems = new ArrayList<>();
            Set<String> scripts = new LinkedHashSet<>();

            for (SchemaRequirement req : requirements) {
                String lowerTable = req.tableName().toLowerCase(Locale.ROOT);
                String actualTable = actualTablesByLower.get(lowerTable);
                if (actualTable == null) {
                    missingItems.add(req.tableName());
                    scripts.add(req.upgradeScript());
                    continue;
                }
                if (!req.requiredColumns().isEmpty()) {
                    Set<String> columnsLower = loadColumnsLower(metaData, catalog, schema, actualTable);
                    for (String col : req.requiredColumns()) {
                        if (!columnsLower.contains(col.toLowerCase(Locale.ROOT))) {
                            missingItems.add(req.tableName() + "." + col);
                            scripts.add(req.upgradeScript());
                        }
                    }
                }
            }
            return new InspectionResult(
                    missingItems.isEmpty(),
                    requirements.size(),
                    List.copyOf(missingItems),
                    List.copyOf(scripts),
                    null);
        } catch (SQLException ex) {
            return new InspectionResult(
                    false,
                    requirements.size(),
                    List.of(),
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
