-- ============================================================================
-- Upgrade: Project Background on capability_scan_project (2026-12-15)
-- Target: Existing ReachAI MySQL 8.0+ databases (idempotent INFORMATION_SCHEMA check)
-- Owning service:
--   - reachai-capability-service: capability_scan_project
-- Impact:
--   Adds nullable column `project_background` (TEXT DEFAULT NULL) to `capability_scan_project`
--   for storing optional plain-text / Markdown business system background context (up to 3000
--   UTF-16 code units enforced by service validation, no credentials/secrets). Existing project
--   rows, `description` projection, and SDK registration metadata remain unchanged.
-- Execution order:
--   Backup target database first. Execute this script BEFORE upgrading reachai-capability-service.
--   MySQL DDL may implicitly commit; safe to execute repeatedly.
-- ============================================================================

SET NAMES utf8mb4;

SET @csp_table_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'capability_scan_project'
);

SET @csp_bg_col_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'capability_scan_project'
      AND COLUMN_NAME = 'project_background'
);

SET @ddl := IF(@csp_table_exists > 0 AND @csp_bg_col_exists = 0,
    'ALTER TABLE `capability_scan_project` ADD COLUMN `project_background` TEXT DEFAULT NULL COMMENT ''业务系统项目背景说明（纯文本或 Markdown，不含凭据）'' AFTER `context_path`',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- Read-back verification: project_background_column_present should be 1 when capability_scan_project exists.
SELECT COUNT(*) AS project_background_column_present
FROM INFORMATION_SCHEMA.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'capability_scan_project'
  AND COLUMN_NAME = 'project_background';
