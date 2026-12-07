-- Existing ReachAI databases. Creates the Control-owned dynamic project resource grant table.
-- Safe to apply before restarting reachai-control-service; YAML reachai.project-resources remains the baseline.
CREATE TABLE IF NOT EXISTS `control_project_resource_grant` (
  `project_id` BIGINT NOT NULL,
  `project_code` VARCHAR(96) NOT NULL,
  `workspace_id` VARCHAR(128) DEFAULT NULL,
  `models_json` LONGTEXT DEFAULT NULL,
  `executors_json` LONGTEXT DEFAULT NULL,
  `knowledge_json` LONGTEXT DEFAULT NULL,
  `updated_by` VARCHAR(128) DEFAULT NULL,
  `updated_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`project_id`),
  UNIQUE KEY `uk_control_project_resource_grant_code` (`project_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Control-managed dynamic project model, executor and knowledge alias grants overlaying YAML baseline';
