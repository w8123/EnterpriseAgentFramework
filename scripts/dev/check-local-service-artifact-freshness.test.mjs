import assert from 'node:assert'
import { spawn } from 'node:child_process'
import { mkdir, mkdtemp, rm, utimes, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { checkListenerJar } from './check-listener-jar.mjs'

const scriptPath = path.resolve('scripts/dev/check-local-service-artifact-freshness.mjs')
const baseTime = 1_700_000_000_000
const schemaFiles = [
  'sql/initV2.sql', 'sql/dm/init.sql', 'sql/database/upgrade.sql',
  'sql/database/dm/upgrade.sql', 'sql/database/upgrade.schema'
]

await withFixture(async ({ root, serviceName, jarPath, createSourceAndJar }) => {
  await createSourceAndJar({ sourceTime: baseTime, jarTime: baseTime + 1000 })
  const staged = path.join(root, '.reachai', 'run', 'control.jar')
  const verify = (command, started = baseTime + 2000) =>
    checkListenerJar(root, serviceName, jarPath, command, started)
  const command = `java -jar "${staged}"`
  assert.equal(await verify(`java -jar "${jarPath}" --port 18603`), null)
  assert.match(await verify(`java -jar other.jar --file "${jarPath}"`), /expected -jar/)
  assert.match(await verify(`java -jar "${jarPath}.old"`), /expected -jar/)
  assert.match(await verify(command), /could not verify staged JAR/)
  await createTimedFile(staged, 'synthetic jar', baseTime + 1000)
  assert.equal(await verify(command), null)
  await createTimedFile(jarPath, 'synthetic new', baseTime + 1500)
  assert.match(await verify(command), /differs from target/)
  await createTimedFile(staged, 'synthetic new', baseTime + 3000)
  assert.match(await verify(command), /changed after listener startup/)
  assert.equal(await verify(command, baseTime + 4000), null)
})

await withFixture(async fixture => {
  await fixture.createSourceAndJar({ sourceTime: baseTime, jarTime: baseTime + 1_000 })
  const result = await fixture.run()
  assert.strictEqual(result.status, 0, result.stderr || result.stdout)
  assert.match(result.stdout, /\[fresh\] reachai-control-service/)
  assert.match(result.stdout, /freshness check passed/)
})

await withFixture(async fixture => {
  await fixture.createSourceAndJar({ sourceTime: baseTime + 2_000, jarTime: baseTime + 1_000 })
  const result = await fixture.run()
  assert.notStrictEqual(result.status, 0, result.stdout)
  assert.match(result.stderr, /\[stale\] reachai-control-service/)
  assert.match(result.stderr, /artifact is older than source/)
})

await withFixture(async fixture => {
  await fixture.createSourceAndJar({ sourceTime: baseTime, jarTime: baseTime + 1_000 })
  await createTimedFile(path.join(fixture.root, 'sql/README.md'), 'documentation', baseTime + 2_000)
  assert.equal((await fixture.run()).status, 0)
  for (const file of schemaFiles) {
    const resource = path.join(fixture.root, file)
    await createTimedFile(resource, 'changed SQL', baseTime + 2_000)
    const result = await fixture.run()
    assert.notEqual(result.status, 0, file)
    assert.ok(result.stderr.includes(path.normalize(file)), result.stderr)
    await createTimedFile(resource, 'previous SQL', baseTime)
  }
  await rm(path.join(fixture.root, 'sql/database/upgrade.schema'))
  const missing = await fixture.run()
  assert.notEqual(missing.status, 0)
  assert.match(missing.stderr, /missing schema resource.*upgrade\.schema/)
})

await withFixture(async fixture => {
  await fixture.createSource({ sourceTime: baseTime })
  const result = await fixture.run()
  assert.notStrictEqual(result.status, 0, result.stdout)
  assert.match(result.stderr, /no deployable JAR found/)
})

await withFixture(async fixture => {
  await fixture.createSourceAndJar({ sourceTime: baseTime, jarTime: baseTime + 1_000 })
  await fixture.createPlainJar({ jarTime: baseTime + 2_000 })
  const result = await fixture.run()
  assert.strictEqual(result.status, 0, result.stderr || result.stdout)
  assert.doesNotMatch(result.stdout, /-plain\.jar/)
})

await withFixture(async fixture => {
  await fixture.createSource({ sourceTime: baseTime })
  await fixture.createPlainJar({ jarTime: baseTime + 1_000 })
  const result = await fixture.run()
  assert.notStrictEqual(result.status, 0, result.stdout)
  assert.match(result.stderr, /no deployable JAR found/)
})

await withFixture(async fixture => {
  for (const name of ['reachai-document-service', 'reachai-runtime-service']) {
    const module = path.join(fixture.root, 'services', name)
    await createTimedFile(path.join(module, 'src/main/java/Example.java'), 'source', baseTime)
    await createTimedFile(path.join(module, 'target', `${name}-1.jar`), 'synthetic', baseTime + 1_000)
    assert.equal((await runScript(fixture.root, name)).status, 0)
  }
  const shared = module => path.join(fixture.root, 'shared', module, 'src/main/java/Contract.java')
  await createTimedFile(shared('ai-runtime-contract'), 'runtime', baseTime + 2_000)
  assert.match((await runScript(fixture.root, 'reachai-runtime-service')).stderr, /ai-runtime-contract/)
  assert.equal((await runScript(fixture.root, 'reachai-document-service')).status, 0)
  for (const module of ['ai-common', 'reachai-database']) {
    await createTimedFile(shared(module), 'changed', baseTime + 2_000)
    const stale = await runScript(fixture.root, 'reachai-document-service')
    assert.notEqual(stale.status, 0)
    assert.ok(stale.stderr.includes(module), stale.stderr)
    await createTimedFile(shared(module), 'previous', baseTime)
  }
})

async function withFixture(run) {
  const root = await mkdtemp(path.join(os.tmpdir(), 'reachai 制品-'))
  const serviceName = 'reachai-control-service'
  const sourcePath = path.join(root, 'services', serviceName, 'src', 'main', 'java', 'Example.java')
  const jarPath = path.join(root, 'services', serviceName, 'target', `${serviceName}-1.0.0-SNAPSHOT.jar`)
  const fixture = {
    root, serviceName, jarPath,
    async createSource({ sourceTime }) {
      await createTimedFile(sourcePath, 'final class Example {}\n', sourceTime)
    },
    async createSourceAndJar({ sourceTime, jarTime }) {
      await createTimedFile(sourcePath, 'final class Example {}\n', sourceTime)
      await createTimedFile(jarPath, 'synthetic jar', jarTime)
    },
    async createPlainJar({ jarTime }) {
      const plainPath = jarPath.replace(/\.jar$/, '-plain.jar')
      await createTimedFile(plainPath, 'synthetic plain jar', jarTime)
    },
    run() {
      return runScript(root, serviceName)
    }
  }
  try {
    for (const file of schemaFiles) await createTimedFile(path.join(root, file), 'SQL', baseTime)
    await run(fixture)
  } finally {
    await rm(root, { recursive: true, force: true })
  }
}

async function createTimedFile(filePath, content, mtimeMs) {
  await mkdir(path.dirname(filePath), { recursive: true })
  await writeFile(filePath, content, 'utf8')
  const timestamp = new Date(mtimeMs)
  await utimes(filePath, timestamp, timestamp)
}

function runScript(root, serviceName) {
  return new Promise(resolve => {
    const child = spawn(process.execPath, [
      scriptPath,
      '--root', root,
      '--services', serviceName
    ], {
      cwd: path.resolve('.'),
      env: process.env
    })
    let stdout = ''
    let stderr = ''
    child.stdout.on('data', chunk => {
      stdout += chunk.toString()
    })
    child.stderr.on('data', chunk => {
      stderr += chunk.toString()
    })
    child.on('close', status => {
      resolve({ status, stdout, stderr })
    })
  })
}
