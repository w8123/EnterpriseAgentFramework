CREATE TABLE IF NOT EXISTS control_schema_history (
    version_id VARCHAR(32) NOT NULL PRIMARY KEY,
    script_hash VARCHAR(64) NOT NULL,
    change_kind VARCHAR(16) NOT NULL,
    applied_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3) NOT NULL
);
