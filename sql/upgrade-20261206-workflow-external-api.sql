-- Existing ReachAI databases. Creates the Control-owned per-workflow external API access table.
-- Safe to apply before upgrading reachai-control-service; stores only SHA-256 secret digests (never plaintext).
CREATE TABLE IF NOT EXISTS `control_workflow_api_access` (
  `workflow_id` VARCHAR(96) NOT NULL,
  `project_id` BIGINT DEFAULT NULL,
  `project_code` VARCHAR(96) DEFAULT NULL,
  `enabled` TINYINT(1) NOT NULL DEFAULT 0,
  `secret_hash` VARCHAR(64) DEFAULT NULL,
  `secret_hint` VARCHAR(24) DEFAULT NULL,
  `secret_version` INT NOT NULL DEFAULT 0,
  `created_by_user_id` BIGINT DEFAULT NULL,
  `updated_by_user_id` BIGINT DEFAULT NULL,
  `secret_rotated_at` DATETIME(6) DEFAULT NULL,
  `last_used_at` DATETIME(6) DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `updated_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`workflow_id`),
  KEY `idx_cwaa_project_enabled` (`project_code`, `enabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Control-owned per-workflow external API toggle and single SHA-256 secret credential';
