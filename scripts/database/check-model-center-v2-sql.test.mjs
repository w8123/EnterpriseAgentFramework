import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
import test from 'node:test'

test('fresh installs seed manual catalog sync once and retain the matching project scope', t => {
  const root = mkdtempSync(join(tmpdir(), 'reachai-model-sql-'))
  assert.equal(dirname(root), resolve(tmpdir()))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const script = join(root, 'scripts/database/check-model-center-v2-sql.mjs')
  mkdirSync(dirname(script), { recursive: true })
  mkdirSync(join(root, 'sql/dm'), { recursive: true })
  const dm = readFileSync(new URL('../../sql/dm/init.sql', import.meta.url), 'utf8')
  const saveDm = sql => writeFileSync(join(root, 'sql/dm/init.sql'), sql)
  saveDm(dm)
  copyFileSync(new URL('./check-model-center-v2-sql.mjs', import.meta.url), script)
  const init = readFileSync(new URL('../../sql/initV2.sql', import.meta.url), 'utf8')
  const save = sql => writeFileSync(join(root, 'sql/initV2.sql'), sql)
  const check = () => spawnSync(process.execPath, [script], { encoding: 'utf8', windowsHide: true })
  save(init)
  assert.equal(check().status, 0)
  const seed = init.match(/INSERT INTO `model_catalog_setting`[^;]*;/i)?.[0]
  assert.ok(seed)
  for (const invalid of [
    '',
    seed.replace(/VALUES\s*\(1,\s*0\)/i, 'VALUES (1, 1)'),
    seed.replace('INSERT INTO', 'INSERT IGNORE INTO'),
    seed.replace(';', ' ON DUPLICATE KEY UPDATE `id` = VALUES(`id`);'),
    seed + '\n' + seed,
    '/* ' + seed + ' */',
  ]) {
    save(init.replace(seed, invalid))
    const bad = check()
    assert.notEqual(bad.status, 0)
    assert.match(bad.stderr, /initV2.sql seeds automatic catalog synchronization off exactly once/)
  }
  save(init)
  const dmSeed = dm.match(/INSERT INTO "MODEL_CATALOG_SETTING"[^;]*;/i)?.[0]
  assert.ok(dmSeed)
  for (const invalid of ['', dmSeed.replace('VALUES (1, 0,', 'VALUES (1, 1,'), dmSeed + '\n' + dmSeed]) {
    saveDm(dm.replace(dmSeed, invalid))
    const bad = check()
    assert.notEqual(bad.status, 0)
    assert.match(bad.stderr, /dm\/init.sql seeds automatic catalog synchronization off exactly once/)
  }
  saveDm(dm)
  save(init.replaceAll('VARCHAR(96)', 'VARCHAR(64)'))
  const result = check()
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /initV2.sql: model_instance uses a matching STORED/)
  assert.match(result.stderr, /initV2.sql: model_instance allows a nullable 96-character/)
})
