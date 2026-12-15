-- ============================================================================
-- Upgrade: Schema Alignment (Identifier Column Widths, Default Value & Revision Type)
-- Target: Existing ReachAI MySQL 8.0+ databases (idempotent INFORMATION_SCHEMA checks)
-- Owning services:
--   - reachai-control-service: control_employee_business_token, control_employee_portal_session, control_mcp_publication_revision
--   - reachai-runtime-service: runtime_http_egress_host
--   - reachai-model-service: model_instance
--   - reachai-knowledge-service: knowledge_business_index
-- Impact:
--   1. Widens narrowed VARCHAR(64) project_code / tenant_id columns (and model_instance.project_scope_key stored generated column)
--      to the standard VARCHAR(96) width while preserving exact existing NULL/NOT NULL, DEFAULT, and COMMENT attributes.
--   2. Backfills NULL knowledge_business_index.tenant_id rows to 'default' and aligns column default to DEFAULT 'default'.
--   3. Aligns control_mcp_publication_revision.revision_no from BIGINT to INT NOT NULL (matching control_mcp_write_approval.revision_no
--      and Java Integer entity mapping) when all existing rows fit within 32-bit signed INT.
-- Execution order: Safe to execute repeatedly on any existing database after prior table-creating upgrades.
-- ============================================================================

SET NAMES utf8mb4;

-- 1. control_employee_business_token.project_code -> VARCHAR(96) NOT NULL
SET @cebt_col_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'control_employee_business_token'
      AND COLUMN_NAME = 'project_code'
);
SET @sql := IF(@cebt_col_exists > 0,
    'ALTER TABLE `control_employee_business_token` MODIFY COLUMN `project_code` VARCHAR(96) NOT NULL',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. runtime_http_egress_host.project_code -> VARCHAR(96) NOT NULL DEFAULT ''
SET @rheh_col_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'runtime_http_egress_host'
      AND COLUMN_NAME = 'project_code'
);
SET @sql := IF(@rheh_col_exists > 0,
    "ALTER TABLE `runtime_http_egress_host` MODIFY COLUMN `project_code` VARCHAR(96) NOT NULL DEFAULT '' COMMENT '空字符串表示全局；非空仅限该业务系统使用'",
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 3. model_instance.project_code (and generated column project_scope_key) -> VARCHAR(96)
SET @mi_proj_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'model_instance'
      AND COLUMN_NAME = 'project_code'
);
SET @mi_scope_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'model_instance'
      AND COLUMN_NAME = 'project_scope_key'
);
SET @sql := IF(@mi_proj_exists > 0 AND @mi_scope_exists > 0,
    "ALTER TABLE `model_instance` MODIFY COLUMN `project_code` VARCHAR(96) DEFAULT NULL COMMENT 'NULL = global; non-null reserved for future project scope', MODIFY COLUMN `project_scope_key` VARCHAR(96) GENERATED ALWAYS AS (IFNULL(`project_code`, '')) STORED COMMENT 'Generated unique-scope key from project_code'",
    IF(@mi_proj_exists > 0,
        "ALTER TABLE `model_instance` MODIFY COLUMN `project_code` VARCHAR(96) DEFAULT NULL COMMENT 'NULL = global; non-null reserved for future project scope'",
        'SELECT 1'));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 4. control_employee_portal_session.tenant_id -> VARCHAR(96) DEFAULT NULL
SET @ceps_col_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'control_employee_portal_session'
      AND COLUMN_NAME = 'tenant_id'
);
SET @sql := IF(@ceps_col_exists > 0,
    'ALTER TABLE `control_employee_portal_session` MODIFY COLUMN `tenant_id` VARCHAR(96) DEFAULT NULL',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 5. knowledge_business_index.tenant_id -> backfill NULL to 'default' & MODIFY COLUMN VARCHAR(96) DEFAULT 'default'
SET @kbi_col_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'knowledge_business_index'
      AND COLUMN_NAME = 'tenant_id'
);
SET @sql := IF(@kbi_col_exists > 0,
    "UPDATE `knowledge_business_index` SET `tenant_id` = 'default' WHERE `tenant_id` IS NULL",
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := IF(@kbi_col_exists > 0,
    "ALTER TABLE `knowledge_business_index` MODIFY COLUMN `tenant_id` VARCHAR(96) DEFAULT 'default' COMMENT '租户'",
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 6. control_mcp_publication_revision.revision_no -> INT NOT NULL (guarded by 32-bit INT range check)
SET @cmpr_is_bigint := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'control_mcp_publication_revision'
      AND COLUMN_NAME = 'revision_no'
      AND DATA_TYPE = 'bigint'
);
SET @cmpr_out_of_range := 0;
SET @sql := IF(@cmpr_is_bigint > 0,
    'SELECT COUNT(*) INTO @cmpr_out_of_range FROM `control_mcp_publication_revision` WHERE `revision_no` > 2147483647 OR `revision_no` < -2147483648',
    'DO 0');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := IF(@cmpr_is_bigint > 0 AND @cmpr_out_of_range = 0,
    "ALTER TABLE `control_mcp_publication_revision` MODIFY COLUMN `revision_no` INT NOT NULL COMMENT '发布修订号，从 1 递增'",
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- Read-back verification: remaining_narrow_or_unaligned_columns should be 0 when all target tables exist.
SELECT COUNT(*) AS remaining_narrow_or_unaligned_columns
FROM INFORMATION_SCHEMA.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND (
      (TABLE_NAME IN ('control_employee_business_token', 'runtime_http_egress_host', 'model_instance')
          AND COLUMN_NAME = 'project_code' AND CHARACTER_MAXIMUM_LENGTH < 96)
      OR (TABLE_NAME = 'control_employee_portal_session'
          AND COLUMN_NAME = 'tenant_id' AND CHARACTER_MAXIMUM_LENGTH < 96)
      OR (TABLE_NAME = 'knowledge_business_index'
          AND COLUMN_NAME = 'tenant_id' AND (COLUMN_DEFAULT IS NULL OR COLUMN_DEFAULT <> 'default'))
  );
