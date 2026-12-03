-- Existing ReachAI databases. Creates the Control-owned SDK Agent registration status table only.
CREATE TABLE IF NOT EXISTS `control_sdk_agent_registration_attempt` (
  `project_id` BIGINT NOT NULL,
  `project_code` VARCHAR(96) NOT NULL,
  `agent_code` VARCHAR(96) NOT NULL,
  `source_revision` BIGINT NOT NULL,
  `attempt_number` BIGINT NOT NULL DEFAULT 0,
  `model_alias` VARCHAR(128) DEFAULT NULL,
  `diagnostic` VARCHAR(48) NOT NULL,
  `attempted_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`project_id`, `agent_code`),
  KEY `idx_control_sdk_agent_attempt_project` (`project_id`, `project_code`, `attempted_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
