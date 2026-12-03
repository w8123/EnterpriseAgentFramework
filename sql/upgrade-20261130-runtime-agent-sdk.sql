-- Apply once to existing databases with runtime_agent and no code ownership fields.
-- Existing identities remain Studio-owned. MySQL DDL commits implicitly.
ALTER TABLE runtime_agent
  ADD COLUMN definition_authority VARCHAR(16) NOT NULL DEFAULT 'STUDIO',
  ADD COLUMN source_code VARCHAR(96) DEFAULT NULL,
  ADD COLUMN source_revision BIGINT DEFAULT NULL,
  ADD COLUMN source_digest CHAR(64) DEFAULT NULL,
  ADD UNIQUE KEY uk_runtime_agent_source (project_id, source_code);
