-- ============================================================================
-- Upgrade: Document Workspace Service (reachai-document-service)
-- Target: Existing ReachAI MySQL 8.0+ databases (idempotent CREATE TABLE IF NOT EXISTS)
-- Owning service:
--   - reachai-document-service:
--       document_internal_auth_nonce
--       document_workspace_doc
--       document_workspace_version
-- Impact: Pure additive tables; does not alter existing tables or business data.
-- Execution order: Apply before starting or upgrading reachai-document-service.
-- ============================================================================

CREATE TABLE IF NOT EXISTS `document_internal_auth_nonce` (
  `nonce` VARCHAR(128) NOT NULL COMMENT '调用 Document 服务的内部签名防重放随机串',
  `caller` VARCHAR(96) NOT NULL COMMENT '调用方服务标识（如 reachai-control-service）',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '首次消费时间（UTC）',
  PRIMARY KEY (`nonce`),
  KEY `idx_document_internal_auth_nonce_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Document 服务内部签名防重放表';

CREATE TABLE IF NOT EXISTS `document_workspace_doc` (
  `id` VARCHAR(64) NOT NULL COMMENT '文档稳定唯一标识（UUID）',
  `tenant_id` VARCHAR(96) NOT NULL COMMENT '已验证租户标识',
  `identity_source` VARCHAR(32) NOT NULL COMMENT '已验证身份来源（PLATFORM / EMBED_SESSION）',
  `user_id` VARCHAR(128) NOT NULL COMMENT '已验证用户标识',
  `project_code` VARCHAR(96) NOT NULL COMMENT '受控项目编码（平台固定 _personal，嵌入取自已验证会话项目）',
  `scope_hash` CHAR(64) NOT NULL COMMENT '隔离四元组（tenant_id, identity_source, user_id, project_code）大小写敏感 SHA-256',
  `external_ref` VARCHAR(512) DEFAULT NULL COMMENT '可选的同人同项目业务文件稳定标识',
  `external_ref_hash` CHAR(64) NOT NULL COMMENT 'external_ref 非空时为 ref:<external_ref> 的 SHA-256，为空时为 doc:<id> 的 SHA-256',
  `title` VARCHAR(255) NOT NULL COMMENT '当前版本文档标题',
  `current_revision` INT NOT NULL COMMENT '当前乐观锁版本号（从 1 单调递增）',
  `label` VARCHAR(128) DEFAULT NULL COMMENT '当前版本可选标签',
  `content_json` LONGTEXT NOT NULL COMMENT '当前版本有界结构化文档 JSON（上限 12 MiB）',
  `content_bytes` INT NOT NULL COMMENT 'content_json 的 UTF-8 字节长度',
  `content_sha256` CHAR(64) NOT NULL COMMENT 'content_json 的 SHA-256 摘要',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间（UTC）',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最新版本更新时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_document_workspace_doc_ext_ref` (`scope_hash`, `external_ref_hash`),
  KEY `idx_document_workspace_doc_list` (`scope_hash`, `updated_at`, `current_revision`, `id`),
  KEY `idx_document_workspace_doc_owner` (`tenant_id`, `identity_source`, `user_id`, `project_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Document 工作区文档当前投影与乐观锁主表';

CREATE TABLE IF NOT EXISTS `document_workspace_version` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '版本记录自增主键',
  `doc_id` VARCHAR(64) NOT NULL COMMENT '所属文档 ID（关联 document_workspace_doc.id）',
  `revision` INT NOT NULL COMMENT '不可变版本号（从 1 开始连续递增）',
  `title` VARCHAR(255) NOT NULL COMMENT '该版本文档标题快照',
  `label` VARCHAR(128) DEFAULT NULL COMMENT '该版本可选标签快照',
  `content_json` LONGTEXT NOT NULL COMMENT '该版本有界结构化文档 JSON 快照（上限 12 MiB）',
  `content_bytes` INT NOT NULL COMMENT 'content_json 的 UTF-8 字节长度',
  `content_sha256` CHAR(64) NOT NULL COMMENT 'content_json 的 SHA-256 摘要',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '该版本创建时间（UTC）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_document_workspace_ver_doc_rev` (`doc_id`, `revision`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Document 工作区文档不可变历史版本表';
