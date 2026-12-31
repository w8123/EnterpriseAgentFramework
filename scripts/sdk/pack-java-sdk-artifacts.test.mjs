import assert from 'node:assert/strict'
import { execFileSync, spawnSync } from 'node:child_process'
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, unlinkSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
import test from 'node:test'

test('Java SDK preflight checks a separate build without rewriting downloads or digests', t => {
  const root = mkdtempSync(join(tmpdir(), 'reachai-java-pack-'))
  assert.equal(dirname(root), resolve(tmpdir()))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const script = join(root, 'scripts/sdk/pack-java-sdk-artifacts.mjs')
  const output = join(root, 'services/reachai-control-service/src/main/resources/ai-assist/artifacts/java-sdk')
  mkdirSync(dirname(script), { recursive: true })
  copyFileSync(new URL('./pack-java-sdk-artifacts.mjs', import.meta.url), script)
  copyFileSync(new URL('./canonicalize-java-sdk.py', import.meta.url), join(dirname(script), 'canonicalize-java-sdk.py'))
  mkdirSync(output, { recursive: true })
  const build = join(root, 'fresh')
  for (const dir of [root, build]) {
    mkdirSync(dir, { recursive: true })
    writeFileSync(join(dir, 'pom.xml'), '<project><reachai.sdk.version>2.1.3</reachai.sdk.version></project>')
  }
  const jar = (id, eol, payload = 'example', version = '2.1.3') => execFileSync(
    process.platform === 'win32' ? 'python' : 'python3', ['-c', [
      'import io, sys, zipfile',
      'buf = io.BytesIO()',
      'with zipfile.ZipFile(buf, "w") as z:',
      '    z.writestr(zipfile.ZipInfo("Example.class"), sys.argv[3])',
      '    path = "META-INF/maven/com.enterprise.ai/" + sys.argv[1] + "/pom.properties"',
      '    z.writestr(zipfile.ZipInfo(path), "version=" + sys.argv[4] + ("\\r\\n" if sys.argv[2] == "CRLF" else "\\n"))',
      'sys.stdout.buffer.write(buf.getvalue())',
    ].join('\n'), id, eol, payload, version], { windowsHide: true })
  for (const id of ['reachai-capability-sdk', 'reachai-workflow-jvm', 'reachai-spring-boot2-starter']) {
    const name = id + '-2.1.3'
    writeFileSync(join(output, name + '.pom'), '<project/>')
    for (const dir of [root, build]) {
      mkdirSync(join(dir, 'sdks/java', id, 'target'), { recursive: true })
      writeFileSync(join(dir, 'sdks/java', id, 'target', name + '.jar'), jar(id, dir === root ? 'CRLF' : 'LF'))
    }
  }
  const run = (...args) => spawnSync(process.execPath, [script, ...args], { encoding: 'utf8', windowsHide: true })
  const check = () => run('--check', build)
  const pack = run()
  assert.equal(pack.status, 0, pack.stderr)
  const base = join(output, 'reachai-capability-sdk-2.1.3')
  const clean = check()
  assert.equal(clean.status, 0, clean.stderr)
  const published = readFileSync(base + '.jar')
  writeFileSync(join(root, 'sdks/java/reachai-capability-sdk/target/reachai-capability-sdk-2.1.3.jar'),
    jar('reachai-capability-sdk', 'LF', 'example', '2.0.0'))
  assert.match(run().stderr, /Expected Maven coordinates com.enterprise.ai:reachai-capability-sdk:2\.1\.3/)
  assert.deepEqual(readFileSync(base + '.jar'), published)
  const changed = jar('reachai-capability-sdk', 'LF', 'changed')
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
  writeFileSync(join(build, 'sdks/java/reachai-capability-sdk/target/reachai-capability-sdk-2.1.3.jar'), changed)
  assert.match(check().stderr, /digest is stale: .*\.jar/)
})
