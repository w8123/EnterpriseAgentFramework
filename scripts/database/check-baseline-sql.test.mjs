import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'

const baseline = readFileSync(new URL('../../sql/initV2.sql', import.meta.url), 'utf8')

function run(t, sql, extraFile) {
  const directory = mkdtempSync(path.join(os.tmpdir(), 'reachai-sql-check-'))
  assert.equal(path.dirname(directory), path.resolve(os.tmpdir()))
  t.after(() => rmSync(directory, { recursive: true, force: true }))
  const script = path.join(directory, 'scripts/database/check-baseline-sql.mjs')
  mkdirSync(path.dirname(script), { recursive: true })
  copyFileSync(new URL('./check-baseline-sql.mjs', import.meta.url), script)
  mkdirSync(path.join(directory, 'sql'))
  writeFileSync(path.join(directory, 'sql/initV2.sql'), sql)
  if (extraFile) writeFileSync(path.join(directory, 'sql', extraFile), 'SELECT 1;\n')
  return spawnSync(process.execPath, [script], { cwd: directory, encoding: 'utf8', windowsHide: true })
}

test('the baseline works without manual upgrade files and accepts CRLF', t => {
  const result = run(t, baseline.replace(/\r?\n/g, '\r\n'))
  assert.equal(result.status, 0, result.stderr)
})

test('workflow deletion notifications require the workflow key and ordered delivery index', t => {
  const result = run(t, baseline.replace(/CREATE TABLE IF NOT EXISTS `runtime_workflow_deletion_outbox`[^;]+;/, ddl => ddl
    .replace('VARCHAR(96)', 'VARCHAR(32)')
    .replace('DEFAULT CURRENT_TIMESTAMP(6)', '')
    .replace('PRIMARY KEY (`workflow_id`)', 'PRIMARY KEY (`created_at`)')
    .replace('(`created_at`, `workflow_id`)', '(`workflow_id`, `created_at`)')))
  assert.notEqual(result.status, 0)
  for (const fragment of ['`workflow_id` VARCHAR(96)', 'DEFAULT CURRENT_TIMESTAMP(6)', 'PRIMARY KEY', 'idx_workflow_deletion_created']) {
    assert.ok(result.stderr.includes(fragment), result.stderr)
  }
})

test('automation drift, missing columns and missing indexes are rejected', t => {
  const result = run(t, baseline
    .replace('`draft_description` VARCHAR(1000) DEFAULT NULL,', '')
    .replace('`idx_runtime_automation_next_fire`', '`renamed_index`')
    .replace('`identity_reason` VARCHAR(96) DEFAULT NULL,', '`identity_reason` VARCHAR(96) NOT NULL,')
    .replaceAll('`override_active`', '`removed_override`'))
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /runtime_automation requires `draft_description`/)
  assert.match(result.stderr, /baseline is missing runtime_automation.idx_runtime_automation_next_fire/)
  assert.match(result.stderr, /runtime_automation_attempt requires `identity_reason`/)
  assert.match(result.stderr, /baseline is missing runtime_http_api_connection.override_active/)
})

test('retired scripts and fields must stay absent', t => {
  const result = run(t, baseline
    .replace('`knowledge_business_index` (', '`knowledge_business_index` (`agent_reference_enabled` INT,')
    .replace("DEFAULT 'ACTIVE' COMMENT 'ACTIVE'", "DEFAULT 'INACTIVE' COMMENT 'ACTIVE'"), 'upgrade-old.sql')
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /unexpected manual upgrade/)
  assert.match(result.stderr, /unexpected business index column agent_reference_enabled/)
  assert.match(result.stderr, /model_provider_account requires `status`/)
})

test('only live column and index definitions in the correct table satisfy the baseline', t => {
  const result = run(t, baseline
    .replace('`analyzer_model_instance_id`', '`removed_model_id`')
    .replace('`idx_runtime_run_session_time`', '`removed_index`')
    .replace('`sdk_partitioned`', '`removed_mode` /* `sdk_partitioned` TINYINT(1) */')
    + "\n-- add_col_if_absent('model_catalog_setting', 'analyzer_model_instance_id',\n"
    + "-- add_idx_if_absent('runtime_run', 'idx_runtime_run_session_time',\n")
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /missing model_catalog_setting.analyzer_model_instance_id/)
  assert.match(result.stderr, /missing runtime_run.idx_runtime_run_session_time/)
  assert.match(result.stderr, /missing capability_scan_project.sdk_partitioned/)
})
