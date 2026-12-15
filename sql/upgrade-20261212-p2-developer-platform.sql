-- ============================================================================
-- Upgrade: P2 Developer Platform (Project Entity Store ReachStore)
-- Target: Existing ReachAI MySQL 8.0+ databases (idempotent CREATE TABLE IF NOT EXISTS)
-- Owning service:
--   - reachai-control-service: control_project_entity_store
-- Impact: Pure additive table; does not alter existing tables or business data.
-- Execution order: Apply before upgrading reachai-control-service.
-- ============================================================================

CREATE TABLE IF NOT EXISTS `control_project_entity_store` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `project_id` BIGINT DEFAULT NULL COMMENT '所属项目 ID（可选）',
  `project_code` VARCHAR(96) NOT NULL COMMENT '所属项目编码',
  `namespace_path` VARCHAR(255) NOT NULL COMMENT '规范化命名空间路径（以 / 分隔，最多 6 级，如 customer/cust_1024）',
  `item_key` VARCHAR(128) NOT NULL COMMENT '命名空间内实体键',
  `value_json` MEDIUMTEXT NOT NULL COMMENT '结构化 JSON 对象载荷（最大 64 KB）',
  `index_text` TEXT DEFAULT NULL COMMENT '用于词法与语义检索的展平摘要文本',
  `embedding_json` MEDIUMTEXT DEFAULT NULL COMMENT '可选语义向量 JSON',
  `embedding_model` VARCHAR(128) DEFAULT NULL COMMENT '生成语义向量所用的模型标识',
  `content_digest` CHAR(64) NOT NULL COMMENT '载荷 SHA-256 摘要',
  `expires_at` DATETIME DEFAULT NULL COMMENT '可选过期时间（到期后自动失效）',
  `updated_by` VARCHAR(128) DEFAULT NULL COMMENT '最近写入来源或操作人',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_cpes_proj_ns_key` (`project_code`, `namespace_path`, `item_key`),
  KEY `idx_cpes_proj_ns_upd` (`project_code`, `namespace_path`, `updated_at`),
  KEY `idx_cpes_expires` (`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Control 项目隔离的通用业务实体存储表（ReachStore）';
