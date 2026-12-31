-- MySQL 8 | First section identifies the fresh install. Append future upgrades below it.
-- @version 20261230.01
CREATE TABLE `control_schema_history` (
    version_id VARCHAR(32) NOT NULL PRIMARY KEY,
    script_hash VARCHAR(64) NOT NULL,
    change_kind VARCHAR(16) NOT NULL,
    applied_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3) NOT NULL
);
