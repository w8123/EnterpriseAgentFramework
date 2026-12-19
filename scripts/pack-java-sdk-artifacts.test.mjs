import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, unlinkSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
import test from 'node:test'

test('Java SDK preflight checks a separate build without rewriting downloads or digests', t => {
  const root = mkdtempSync(join(tmpdir(), 'reachai-java-pack-'))
  assert.equal(dirname(root), resolve(tmpdir()))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const script = join(root, 'scripts/pack-java-sdk-artifacts.mjs')
  const output = join(root, 'reachai-control-service/src/main/resources/ai-assist/artifacts/java-sdk')
  mkdirSync(dirname(script))
  copyFileSync(new URL('./pack-java-sdk-artifacts.mjs', import.meta.url), script)
  mkdirSync(output, { recursive: true })
  const build = join(root, 'fresh')
  const bytes = Buffer.from('PK' + 'x'.repeat(128))
  for (const id of ['reachai-capability-sdk', 'reachai-workflow-jvm', 'reachai-spring-boot2-starter']) {
    const name = id + '-1.0.0-SNAPSHOT'
    writeFileSync(join(output, name + '.pom'), '<project/>')
    for (const dir of [root, build]) {
      mkdirSync(join(dir, id, 'target'), { recursive: true })
      writeFileSync(join(dir, id, 'target', name + '.jar'), bytes)
    }
  }
  const run = (...args) => spawnSync(process.execPath, [script, ...args], { encoding: 'utf8', windowsHide: true })
  const check = () => run('--check', build)
  const pack = run()
  assert.equal(pack.status, 0, pack.stderr)
  const base = join(output, 'reachai-capability-sdk-1.0.0-SNAPSHOT')
  const changed = Buffer.concat([bytes, Buffer.from('changed')])
  writeFileSync(base + '.jar', changed)
  assert.match(check().stderr, /download is stale/)
  assert.deepEqual(readFileSync(base + '.jar'), changed)
  unlinkSync(base + '.jar')
  assert.equal(check().status, 0)
  assert.equal(existsSync(base + '.jar'), false)
  const digest = readFileSync(base + '.pom.sha256', 'utf8')
  writeFileSync(base + '.pom', '<changed/>')
  assert.match(check().stderr, /digest is stale: .*\.pom/)
  assert.equal(readFileSync(base + '.pom.sha256', 'utf8'), digest)
  writeFileSync(base + '.pom', '<project/>')
  writeFileSync(join(build, 'reachai-capability-sdk/target/reachai-capability-sdk-1.0.0-SNAPSHOT.jar'), changed)
  assert.match(check().stderr, /digest is stale: .*\.jar/)
})
