import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { cpSync, mkdtempSync, mkdirSync, readdirSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { shots } from './manual-screenshots/shots.mjs'

test('列出手册截图无需安装浏览器依赖，且不创建截图目录', t => {
  const root = mkdtempSync(join(tmpdir(), 'reachai-shot-list-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  for (const name of ['capture-manual-screenshots.mjs', 'manual-screenshots']) {
    cpSync(new URL('./' + name, import.meta.url), join(root, name), { recursive: true })
  }
  mkdirSync(join(root, 'node_modules'))
  writeFileSync(join(root, 'node_modules/playwright.js'), 'throw Error("unexpected browser import")')
  const result = spawnSync(process.execPath, ['capture-manual-screenshots.mjs', '--list'], {
    cwd: root, encoding: 'utf8', env: { ...process.env, TMPDIR: root, TMP: root, TEMP: root },
  })
  assert.equal(result.status, 0, result.stderr)
  const names = result.stdout.trim().split(/\r?\n/).map(line => line.split(' ')[0])
  assert.ok(names.length > 0)
  assert.deepEqual(names, shots.map(shot => shot.name))
  assert.equal(readdirSync(root).some(name => name.startsWith('reachai-manual-')), false)
})
