-- Existing ReachAI databases. Creates Control-owned project AI retrofit record table:
-- control_project_retrofit_record: durable batch ledger reported by a developer's connected AI tool
-- (WorkBuddy, Codex, Claude Code, Cursor, TRAE, etc.) recording transformation goals, plans, excluded boundaries,
-- code/test evidence, and declared capabilities; live acceptance and publication status are verified dynamically.
-- Safe and idempotent to apply before upgrading reachai-control-service.

CREATE TABLE IF NOT EXISTS `control_project_retrofit_record` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `record_code` VARCHAR(64) NOT NULL COMMENT 'rf_<hex> 改造记录稳定标识',
  `project_id` BIGINT NOT NULL COMMENT '所属项目 ID',
  `project_code` VARCHAR(128) NOT NULL COMMENT '所属项目编码快照',
  `title` VARCHAR(200) NOT NULL COMMENT '改造标题',
  `objective` VARCHAR(2000) NOT NULL COMMENT '原始改造需求与目标',
  `stage` VARCHAR(32) NOT NULL DEFAULT 'IMPLEMENTED' COMMENT 'PLANNED 方案评估 / IMPLEMENTED 已实施改造',
  `mode` VARCHAR(32) NOT NULL DEFAULT 'SDK_DECLARATION' COMMENT 'SDK_DECLARATION / OPENAPI_IMPORT / HYBRID',
  `plan_summary` TEXT NOT NULL COMMENT '改造方案与设计说明',
  `detail_json` MEDIUMTEXT NOT NULL COMMENT '结构化改造详情 JSON (reachai.retrofit-record.v1)',
  `tool_kind` VARCHAR(64) NOT NULL DEFAULT 'MCP_CLIENT' COMMENT '服务端提取的 AI 工具类型',
  `tool_label` VARCHAR(128) DEFAULT NULL COMMENT '服务端提取的平台 AI 连接名称',
  `connection_id` BIGINT DEFAULT NULL COMMENT '关联的平台 AI 连接 ID',
  `client_record_key` VARCHAR(128) DEFAULT NULL COMMENT '客户端幂等键',
  `client_key_hash` CHAR(64) DEFAULT NULL COMMENT 'projectId+createdBy+clientRecordKey 的 SHA-256 幂等摘要',
  `revision` INT NOT NULL DEFAULT 1 COMMENT '修订版本号',
  `reviewer_note` VARCHAR(2000) DEFAULT NULL COMMENT '团队人工评审备注',
  `reviewer_updated_by` VARCHAR(128) DEFAULT NULL,
  `reviewer_updated_at` DATETIME DEFAULT NULL,
  `archived` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否已归档',
  `archived_by` VARCHAR(128) DEFAULT NULL,
  `archived_at` DATETIME DEFAULT NULL,
  `created_by` VARCHAR(128) NOT NULL,
  `updated_by` VARCHAR(128) NOT NULL,
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_cprr_record_code` (`record_code`),
  UNIQUE KEY `uk_cprr_client_key_hash` (`client_key_hash`),
  KEY `idx_cprr_project_archived_updated` (`project_id`, `archived`, `updated_at`),
  KEY `idx_cprr_project_code_updated` (`project_code`, `archived`, `updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='项目 AI 改造记录（方案档案与涉及能力声明快照）';
