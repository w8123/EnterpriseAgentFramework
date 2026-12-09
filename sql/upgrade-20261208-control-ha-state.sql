-- Existing ReachAI databases. Creates Control-owned multi-instance HA state tables:
-- 1) control_employee_portal_session: SHA-256 token_digest keyed employee portal tickets & sessions (never stores raw tokens).
-- 2) control_mcp_platform_upload: /mcp/platform/uploads temporary upload blobs (max 20 MB, 1-hour TTL, single-use consume).
-- Safe and idempotent to apply before upgrading reachai-control-service.

CREATE TABLE IF NOT EXISTS `control_employee_portal_session` (
  `token_digest` VARCHAR(64) NOT NULL COMMENT 'SHA-256 十六进制摘要，不存明文票据或令牌',
  `entry_kind` VARCHAR(16) NOT NULL DEFAULT 'SESSION' COMMENT 'TICKET 单次换票凭据 / SESSION 员工门户会话',
  `tenant_id` VARCHAR(64) DEFAULT NULL,
  `project_code` VARCHAR(96) DEFAULT NULL,
  `external_user_id` VARCHAR(128) DEFAULT NULL,
  `business_user_id` BIGINT DEFAULT NULL,
  `session_json` MEDIUMTEXT NOT NULL COMMENT '已验签员工身份与嵌入会话授权元数据 JSON',
  `expires_at` DATETIME(6) NOT NULL,
  `revoked_at` DATETIME(6) DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL,
  `last_accessed_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`token_digest`),
  KEY `idx_ceps_kind_expires` (`entry_kind`, `expires_at`),
  KEY `idx_ceps_tenant_user` (`tenant_id`, `project_code`, `external_user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Control-owned multi-instance employee portal tickets and sessions keyed by SHA-256 digest';

CREATE TABLE IF NOT EXISTS `control_mcp_platform_upload` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `upload_id` VARCHAR(64) NOT NULL COMMENT 'upl_<32hex> 临时上传标识',
  `connection_id` BIGINT NOT NULL COMMENT '所属平台 AI 连接 ID',
  `user_id` BIGINT DEFAULT NULL COMMENT '所属平台用户 ID',
  `file_name` VARCHAR(255) NOT NULL,
  `size_bytes` BIGINT NOT NULL,
  `sha256` VARCHAR(64) NOT NULL,
  `content_bytes` LONGBLOB NOT NULL,
  `expires_at` DATETIME(6) NOT NULL,
  `created_at` DATETIME(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_cmpu_upload_id` (`upload_id`),
  KEY `idx_cmpu_conn_expires` (`connection_id`, `expires_at`),
  KEY `idx_cmpu_expires` (`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Control-owned multi-instance temporary file uploads for /mcp/platform/uploads';
