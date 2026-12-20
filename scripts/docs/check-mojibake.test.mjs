import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { collectScanFiles, scanMojibake } from './check-mojibake.mjs'

const repoRoot = fileURLToPath(new URL('../..', import.meta.url))

function withTempWorkspace(run) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'check-mojibake-test-'))
  try {
    return run(dir)
  } finally {
    fs.rmSync(dir, { recursive: true, force: true })
  }
}

test('runs cleanly in a child process even when PATH has no rg or git', () => {
  const env = { ...process.env }
  delete env.PATH
  delete env.Path
  env.PATH = ''
  const output = execFileSync(process.execPath, ['scripts/docs/check-mojibake.mjs'], {
    cwd: repoRoot,
    env,
    encoding: 'utf8',
  })
  assert.match(output, /No likely mojibake patterns detected\./)
})

test('falls back to git ls-files when rg returns ENOENT and skips deleted tracked paths', () => {
  withTempWorkspace((dir) => {
    fs.mkdirSync(path.join(dir, 'docs'), { recursive: true })
    fs.writeFileSync(path.join(dir, 'docs', 'clean.md'), '# 标题\n正常中文\n', 'utf8')
    const enoent = Object.assign(new Error('spawnSync rg ENOENT'), { code: 'ENOENT' })
    const commands = []
    const files = collectScanFiles(dir, {
      scanRoots: ['docs'],
      execFileSyncFn(command, args) {
        commands.push([command, args])
        if (command === 'rg') throw enoent
        if (command === 'git') return 'docs/clean.md\0docs/deleted.md\0docs/image.png\0'
        throw new Error(`unexpected command: ${command}`)
      },
    })
    assert.deepEqual(files, ['docs/clean.md'])
    assert.equal(commands[0][0], 'rg')
    assert.equal(commands[1][0], 'git')
  })
})

test('falls back to pure Node fs walk when both rg and git are unavailable, skipping ignored dirs and detecting mojibake', () => {
  withTempWorkspace((dir) => {
    fs.mkdirSync(path.join(dir, 'docs', 'node_modules', 'pkg'), { recursive: true })
    fs.mkdirSync(path.join(dir, 'docs', 'target'), { recursive: true })
    fs.mkdirSync(path.join(dir, 'ai-admin-front', 'dist-sdk', 'documents'), { recursive: true })
    fs.writeFileSync(path.join(dir, 'docs', 'ok.md'), '# 正常文档\n一切正常。\n', 'utf8')
    fs.writeFileSync(path.join(dir, 'docs', 'bad.md'), '# 异常\n这里有乱码 閻 字符\n', 'utf8')
    fs.writeFileSync(path.join(dir, 'docs', 'node_modules', 'pkg', 'ignored.md'), '閻\n', 'utf8')
    fs.writeFileSync(path.join(dir, 'docs', 'target', 'ignored.java'), '閻\n', 'utf8')
    fs.writeFileSync(path.join(dir, 'ai-admin-front', 'dist-sdk', 'documents', 'index.mjs'), '閻\n', 'utf8')

    const enoent = Object.assign(new Error('ENOENT'), { code: 'ENOENT' })
    const result = scanMojibake(dir, {
      scanRoots: ['docs', 'ai-admin-front'],
      execFileSyncFn() {
        throw enoent
      },
    })
    assert.equal(result.fileCount, 2)
    assert.equal(result.failures.length, 1)
    assert.match(result.failures[0], /^docs\/bad\.md:2: /)
  })
})
