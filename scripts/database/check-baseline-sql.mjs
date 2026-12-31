#!/usr/bin/env node

import { readFileSync, readdirSync } from 'node:fs'

const directory = new URL('../../sql/', import.meta.url)
const init = readFileSync(new URL('initV2.sql', directory), 'utf8')
// Match live declarations only. Keep comments inside SQL string literals intact.
const ddl = init.replace(/'(?:''|\\.|[^'\\])*'|\/\*[\s\S]*?\*\/|(?:--[ \t]|#)[^\r\n]*/g,
  token => token.startsWith("'") ? token : ' ')
const tables = new Map([...ddl.matchAll(/CREATE\s+TABLE\s+IF\s+NOT\s+EXISTS\s+`(\w+)`\s*\([\s\S]*?\)\s*ENGINE=InnoDB[^;]*;/gi)]
  .map(match => [match[1], match[0].replace(/\s+/g, ' ').trim()]))

function fail(message) {
  console.error(`[baseline-sql] FAIL: ${message}`)
  process.exitCode = 1
}

for (const name of readdirSync(directory)) {
  if (/^upgrade-.*\.sql$/i.test(name)) fail(`unexpected manual upgrade: ${name}`)
}

for (const table of [
  'runtime_http_api_project_connection', 'control_personal_memory', 'control_personal_memory_outbox',
  'control_runtime_user_mapping', 'runtime_automation_event', 'runtime_automation_engine_command',
  'knowledge_business_index',
]) {
  if (!tables.has(table)) fail(`baseline is missing ${table}`)
}
for (const table of [
  'control_context_namespace', 'control_context_item', 'control_context_binding', 'control_context_evidence',
  'control_context_audit_event', 'control_context_memory_candidate', 'control_context_memory_outbox',
  'control_context_runtime_user_mapping', 'runtime_agent_eval_dataset', 'runtime_agent_eval_case',
  'runtime_agent_eval_run', 'runtime_agent_eval_case_result', 'knowledge_tag', 'knowledge_question',
  'knowledge_user_file_permission', 'knowledge_business_index_attachment',
]) {
  if (tables.has(table)) fail(`retired table must not be recreated: ${table}`)
}
for (const column of ['agent_reference_enabled', 'resolver_capability_key']) {
  if (tables.get('knowledge_business_index')?.includes('`' + column + '`')) {
    fail(`unexpected business index column ${column}`)
  }
}

const columns = {
  capability_scan_project: ['sdk_partitioned'],
  runtime_http_api_connection: ['override_active'],
  model_catalog_setting: ['analyzer_model_instance_id'],
  model_instance: ['provider_account_id'],
  runtime_agent_config_version: ['session_memory_enabled', 'session_memory_window', 'personal_memory_read', 'personal_memory_write'],
  control_embed_session: ['external_user_name'],
  knowledge_hit_log: ['source'],
}
for (const [table, names] of Object.entries(columns)) {
  for (const column of names) {
    if (!new RegExp('(?:\\(|,)\\s*`' + column + '`\\s+[A-Z]', 'i').test(tables.get(table) ?? '')) {
      fail(`baseline is missing ${table}.${column}`)
    }
  }
}
for (const [table, index] of [
  ['model_instance', 'idx_model_instance_account'],
  ['runtime_run', 'idx_runtime_run_session_time'],
  ['knowledge_hit_log', 'idx_kb_source_time'],
  ['runtime_automation', 'idx_runtime_automation_next_fire'],
]) {
  if (!new RegExp('(?:\\(|,)\\s*(?:UNIQUE\\s+)?(?:KEY|INDEX)\\s+`' + index + '`\\s*\\(', 'i').test(tables.get(table) ?? '')) {
    fail(`baseline is missing ${table}.${index}`)
  }
}
for (const [table, definition] of [
  ['runtime_workflow_deletion_outbox', '`workflow_id` VARCHAR(96) NOT NULL'],
  ['runtime_workflow_deletion_outbox', '`created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)'],
  ['runtime_workflow_deletion_outbox', 'PRIMARY KEY (`workflow_id`)'],
  ['runtime_workflow_deletion_outbox', 'KEY `idx_workflow_deletion_created` (`created_at`, `workflow_id`)'],
  ['runtime_automation', '`draft_version_id` BIGINT DEFAULT NULL'],
  ['runtime_automation', '`draft_name` VARCHAR(128) DEFAULT NULL'],
  ['runtime_automation', '`draft_description` VARCHAR(1000) DEFAULT NULL'],
  ['runtime_automation_attempt', '`identity_mode` VARCHAR(32) DEFAULT NULL'],
  ['runtime_automation_attempt', '`identity_reason` VARCHAR(96) DEFAULT NULL'],
  ['model_provider_account', "`status` VARCHAR(32) NOT NULL DEFAULT 'ACTIVE'"],
]) {
  if (!tables.get(table)?.includes(definition)) fail(`${table} requires ${definition}`)
}
if (!process.exitCode) console.log('[baseline-sql] PASS: baseline tables, columns and indexes')
