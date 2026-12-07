-- Existing ReachAI databases. Creates the Control-owned per-workflow named multi-API-Key table.
-- Safe to apply before upgrading reachai-control-service; stores only SHA-256 secret digests (never plaintext).
CREATE TABLE IF NOT EXISTS `control_workflow_api_key` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `key_id` VARCHAR(32) NOT NULL COMMENT '稳定对外标识 wfk_<24hex>',
  `workflow_id` VARCHAR(96) NOT NULL,
  `name` VARCHAR(64) NOT NULL,
  `secret_hash` VARCHAR(64) NOT NULL COMMENT 'SHA-256 摘要，不存明文',
  `secret_hint` VARCHAR(24) NOT NULL,
  `rate_limit_per_minute` INT DEFAULT NULL COMMENT '可选单 Key 每分钟限流覆盖，NULL 表示沿用默认',
  `expires_at` DATETIME(6) DEFAULT NULL COMMENT '可选过期时刻，NULL 表示永不过期',
  `revoked_at` DATETIME(6) DEFAULT NULL,
  `last_used_at` DATETIME(6) DEFAULT NULL,
  `created_by_user_id` BIGINT DEFAULT NULL,
  `revoked_by_user_id` BIGINT DEFAULT NULL,
  `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `updated_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_cwak_key_id` (`key_id`),
  UNIQUE KEY `uk_cwak_wf_hash` (`workflow_id`, `secret_hash`),
  KEY `idx_cwak_wf_created` (`workflow_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Control-owned per-workflow named API keys with expiry, per-key rate limit, and individual revocation';
