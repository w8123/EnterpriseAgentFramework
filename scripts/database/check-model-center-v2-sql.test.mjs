import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
import test from 'node:test'

test('model scope widths must agree across new installs and both upgrade branches', t => {
  const root = mkdtempSync(join(tmpdir(), 'reachai-model-sql-'))
  assert.equal(dirname(root), resolve(tmpdir()))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const script = join(root, 'scripts/database/check-model-center-v2-sql.mjs')
  mkdirSync(dirname(script), { recursive: true })
  mkdirSync(join(root, 'sql'))
  copyFileSync(new URL('./check-model-center-v2-sql.mjs', import.meta.url), script)
  const init = 'initV2.sql'
  const migration = 'upgrade-20261213-schema-alignment.sql'
  const load = name => readFileSync(new URL('../../sql/' + name, import.meta.url), 'utf8')
  const save = (name, sql) => writeFileSync(join(root, 'sql', name), sql)
  const check = () => spawnSync(process.execPath, [script], { encoding: 'utf8', windowsHide: true })
  save(init, load(init))
  save(migration, load(migration))
  assert.equal(check().status, 0)
  save(init, load(init).replace(/`project_scope_key`\s+VARCHAR\(96\)/, '`project_scope_key` VARCHAR(64)'))
  save(migration, load(migration).replaceAll('VARCHAR(96)', 'VARCHAR(64)'))
  const result = check()
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /initV2.sql: model_instance uses a matching STORED/)
  assert.match(result.stderr, /schema alignment: model_instance uses a matching STORED/)
  assert.match(result.stderr, /schema alignment: model_instance allows a nullable 96-character/)
  assert.match(result.stderr, /project-only alignment: model_instance allows a nullable 96-character/)
})
