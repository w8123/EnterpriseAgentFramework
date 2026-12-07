-- Existing ReachAI databases. Adds inbound Webhook trigger columns to Runtime's runtime_automation_version table.
-- Idempotent for MySQL 8.0+; safe to apply before upgrading reachai-runtime-service & reachai-control-service.
-- Existing CRON / ONCE automation versions remain untouched (all new columns default to NULL).

SET @col_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_automation_version' AND COLUMN_NAME = 'webhook_auth_mode'
);
SET @sql := IF(@col_exists = 0,
  "ALTER TABLE `runtime_automation_version` ADD COLUMN `webhook_auth_mode` VARCHAR(24) DEFAULT NULL COMMENT 'WEBHOOK 鉴权模式：BEARER / HMAC_SHA256' AFTER `time_zone`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_automation_version' AND COLUMN_NAME = 'webhook_secret_hash'
);
SET @sql := IF(@col_exists = 0,
  "ALTER TABLE `runtime_automation_version` ADD COLUMN `webhook_secret_hash` VARCHAR(64) DEFAULT NULL COMMENT 'WEBHOOK 秘钥 SHA-256 摘要' AFTER `webhook_auth_mode`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_automation_version' AND COLUMN_NAME = 'webhook_secret_ciphertext'
);
SET @sql := IF(@col_exists = 0,
  "ALTER TABLE `runtime_automation_version` ADD COLUMN `webhook_secret_ciphertext` TEXT DEFAULT NULL COMMENT 'WEBHOOK 秘钥 AES-GCM 密文（HMAC_SHA256 验签用）' AFTER `webhook_secret_hash`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_automation_version' AND COLUMN_NAME = 'webhook_secret_hint'
);
SET @sql := IF(@col_exists = 0,
  "ALTER TABLE `runtime_automation_version` ADD COLUMN `webhook_secret_hint` VARCHAR(24) DEFAULT NULL COMMENT 'WEBHOOK 秘钥脱敏提示' AFTER `webhook_secret_ciphertext`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_automation_version' AND COLUMN_NAME = 'webhook_payload_mapping_json'
);
SET @sql := IF(@col_exists = 0,
  "ALTER TABLE `runtime_automation_version` ADD COLUMN `webhook_payload_mapping_json` MEDIUMTEXT DEFAULT NULL COMMENT 'WEBHOOK 入站 JSON 字段映射规则' AFTER `webhook_secret_hint`",
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
