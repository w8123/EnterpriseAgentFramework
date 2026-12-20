CREATE TABLE IF NOT EXISTS model_invocation (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    request_id VARCHAR(64) NOT NULL,
    instance_id VARCHAR(64) NOT NULL,
    project_code VARCHAR(96),
    model_alias VARCHAR(64),
    call_source VARCHAR(32) NOT NULL,
    operation_name VARCHAR(32) NOT NULL,
    started_ms BIGINT NOT NULL,
    latency_ms BIGINT,
    call_state VARCHAR(16) NOT NULL,
    input_units BIGINT,
    output_units BIGINT,
    unit_kind VARCHAR(24) NOT NULL,
    currency VARCHAR(8),
    estimated_cost DECIMAL(24,10),
    config_revision VARCHAR(64)
);
CREATE INDEX idx_model_call_instance ON model_invocation (instance_id, started_ms);
CREATE INDEX idx_model_call_project ON model_invocation (project_code, started_ms);
CREATE INDEX idx_model_call_request ON model_invocation (request_id);
CREATE TABLE IF NOT EXISTS model_project_limit (
    project_code VARCHAR(96) NOT NULL PRIMARY KEY,
    per_minute INT NOT NULL,
    tokens_per_minute BIGINT NOT NULL,
    concurrent_calls INT NOT NULL,
    daily_calls BIGINT NOT NULL,
    monthly_budget DECIMAL(20,6) NOT NULL,
    currency VARCHAR(8) NOT NULL,
    action_mode VARCHAR(12) NOT NULL,
    updated_ms BIGINT NOT NULL
);
