-- 2026-12-06: Runtime-owned multi-turn workflow conversation state (conversation.* variables + bounded LLM memory turns)
-- Owner: reachai-runtime-service
-- Safe & idempotent for MySQL 5.7+ and MySQL 8.0+; applies without mutating any existing tables.

CREATE TABLE IF NOT EXISTS `runtime_workflow_conversation` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `scope_key` VARCHAR(96) NOT NULL,
  `workflow_id` VARCHAR(96) NOT NULL,
  `conversation_id` VARCHAR(60) NOT NULL,
  `variables_json` LONGTEXT DEFAULT NULL,
  `messages_json` LONGTEXT DEFAULT NULL,
  `turn_count` INT NOT NULL DEFAULT 0,
  `created_at` DATETIME(6) NOT NULL,
  `updated_at` DATETIME(6) NOT NULL,
  `expires_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wf_conv_scope_wf_conv` (`scope_key`, `workflow_id`, `conversation_id`),
  KEY `idx_wf_conv_expires` (`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Runtime-owned multi-turn workflow conversation variables and bounded turn history';

SET @conv_scope_narrow := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_workflow_conversation'
    AND COLUMN_NAME = 'scope_key' AND CHARACTER_MAXIMUM_LENGTH < 96
);
SET @sql := IF(@conv_scope_narrow > 0,
  'ALTER TABLE `runtime_workflow_conversation` MODIFY COLUMN `scope_key` VARCHAR(96) NOT NULL',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @conv_wf_narrow := (
  SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_workflow_conversation'
    AND COLUMN_NAME = 'workflow_id' AND CHARACTER_MAXIMUM_LENGTH < 96
);
SET @sql := IF(@conv_wf_narrow > 0,
  'ALTER TABLE `runtime_workflow_conversation` MODIFY COLUMN `workflow_id` VARCHAR(96) NOT NULL',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
