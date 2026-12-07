-- Apply to existing databases with runtime_agent (idempotent, MySQL 8.0+).
-- Existing identities remain Studio-owned. MySQL DDL commits implicitly.

SET @ra_tbl_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_agent'
);

SET @ra_auth_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_agent' AND COLUMN_NAME = 'definition_authority'
);
SET @sql := IF(@ra_tbl_exists > 0 AND @ra_auth_exists = 0,
  "ALTER TABLE `runtime_agent` ADD COLUMN `definition_authority` VARCHAR(16) NOT NULL DEFAULT 'STUDIO'",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ra_src_code_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_agent' AND COLUMN_NAME = 'source_code'
);
SET @sql := IF(@ra_tbl_exists > 0 AND @ra_src_code_exists = 0,
  'ALTER TABLE `runtime_agent` ADD COLUMN `source_code` VARCHAR(96) DEFAULT NULL',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ra_src_rev_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_agent' AND COLUMN_NAME = 'source_revision'
);
SET @sql := IF(@ra_tbl_exists > 0 AND @ra_src_rev_exists = 0,
  'ALTER TABLE `runtime_agent` ADD COLUMN `source_revision` BIGINT DEFAULT NULL',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ra_src_dig_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_agent' AND COLUMN_NAME = 'source_digest'
);
SET @sql := IF(@ra_tbl_exists > 0 AND @ra_src_dig_exists = 0,
  'ALTER TABLE `runtime_agent` ADD COLUMN `source_digest` CHAR(64) DEFAULT NULL',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ra_uk_src_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_agent' AND INDEX_NAME = 'uk_runtime_agent_source'
);
SET @sql := IF(@ra_tbl_exists > 0 AND @ra_uk_src_exists = 0,
  'ALTER TABLE `runtime_agent` ADD UNIQUE KEY `uk_runtime_agent_source` (`project_id`, `source_code`)',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
