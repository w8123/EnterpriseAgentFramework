CREATE TABLE control_personal_memory_group (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, revision_key VARCHAR(36), tenant_id VARCHAR(96) NOT NULL,
  owner_id VARCHAR(128) NOT NULL, owner_domain VARCHAR(128) NOT NULL,
  scope_key VARCHAR(128) NOT NULL, project_code VARCHAR(96), project_name VARCHAR(128),
  name VARCHAR(64), kind VARCHAR(16), group_origin VARCHAR(16) NOT NULL, sort_order INT, created_at TIMESTAMP, updated_at TIMESTAMP,
  UNIQUE (tenant_id, owner_domain, owner_id, scope_key, name));

CREATE TABLE control_personal_memory (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, revision_key VARCHAR(36), memory_key VARCHAR(128) UNIQUE,
  tenant_id VARCHAR(96) NOT NULL, owner_id VARCHAR(128) NOT NULL,
  owner_domain VARCHAR(128) NOT NULL, scope_key VARCHAR(128), project_code VARCHAR(96),
  group_id BIGINT, memory_type VARCHAR(16), title VARCHAR(256), content CLOB,
  content_sha256 CHAR(64), semantic_key VARCHAR(80), tags_json VARCHAR(2000), source_type VARCHAR(24),
  source_agent_id VARCHAR(128), source_session_id VARCHAR(128), expires_at TIMESTAMP,
  created_at TIMESTAMP, updated_at TIMESTAMP,
  UNIQUE (tenant_id, owner_domain, owner_id, scope_key, content_sha256),
  UNIQUE (tenant_id, owner_domain, owner_id, scope_key, semantic_key));

CREATE TABLE control_memory_write_guard(
    guard_key VARCHAR(80) PRIMARY KEY, generation BIGINT NOT NULL DEFAULT 0,
    request_digest CHAR(64), memory_id BIGINT, expires_at TIMESTAMP, created_at TIMESTAMP NOT NULL);

CREATE TABLE control_memory_proposal(
    proposal_key VARCHAR(64) PRIMARY KEY, payload_json CLOB, tenant_id VARCHAR(96), owner_domain VARCHAR(128),
    owner_id VARCHAR(128), state VARCHAR(16), generation BIGINT, connection_id BIGINT, expires_at TIMESTAMP, created_at TIMESTAMP);

CREATE TABLE control_memory_settings(
    tenant_id VARCHAR(96), owner_domain VARCHAR(128), owner_id VARCHAR(128), read_enabled BOOLEAN,
    write_enabled BOOLEAN, sharing_enabled BOOLEAN,updated_at TIMESTAMP,PRIMARY KEY(tenant_id,owner_domain,owner_id));

CREATE TABLE control_business_user (id BIGINT PRIMARY KEY, tenant_id VARCHAR_IGNORECASE(96), status VARCHAR(24));

CREATE TABLE control_external_user_binding (id BIGINT PRIMARY KEY, tenant_id VARCHAR_IGNORECASE(96), business_user_id BIGINT, app_id VARCHAR_IGNORECASE(96), external_user_id VARCHAR_IGNORECASE(128), status VARCHAR(24));

CREATE TABLE control_personal_memory_identity_link (id BIGINT PRIMARY KEY, tenant_id VARCHAR_IGNORECASE(96), left_binding_id BIGINT, right_binding_id BIGINT, left_business_user_id BIGINT, right_business_user_id BIGINT, left_app_id VARCHAR(96), left_external_user_id VARCHAR(128), right_app_id VARCHAR(96), right_external_user_id VARCHAR(128), state VARCHAR_IGNORECASE(16), active_marker TINYINT, UNIQUE(left_binding_id,right_binding_id,active_marker));

CREATE TABLE control_platform_user (id BIGINT PRIMARY KEY, username VARCHAR(96), status VARCHAR(24), source_provider VARCHAR(32));

CREATE TABLE control_runtime_user_mapping(tenant_id VARCHAR(96), platform_user_id BIGINT, runtime_user_id VARCHAR(128), status VARCHAR(24), active_marker TINYINT);

CREATE TABLE control_personnel_identity (business_user_id BIGINT PRIMARY KEY, user_id BIGINT);

CREATE INDEX ix_memory_owner ON control_personal_memory(tenant_id, owner_domain, owner_id, scope_key, updated_at);
