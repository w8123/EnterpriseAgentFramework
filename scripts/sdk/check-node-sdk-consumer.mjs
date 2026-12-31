/** Compile an independently installed npm consumer against Express 4 or 5 types. */
import { mkdtempSync, mkdirSync, cpSync, readFileSync, writeFileSync, rmSync } from 'node:fs'
import { createHash } from 'node:crypto'
import { tmpdir } from 'node:os'
import { dirname, join, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'
import { spawnSync } from 'node:child_process'
const root = resolve(dirname(fileURLToPath(import.meta.url)), '../..')
const version = process.argv[2]
const exerciseSdk = process.argv.length === 4 && process.argv[3] === '--test-sdk'
if (!['4', '5'].includes(version) || (!exerciseSdk && process.argv.length !== 3)) throw new Error('Expected Express major version 4 or 5')
const base = resolve(tmpdir())
const temp = mkdtempSync(join(base, 'reachai-node-consumer-'))
const app = join(temp, 'apps', 'consumer')
mkdirSync(app, { recursive: true })
function npm(args, cwd) {
  const cmd = process.platform === 'win32' ? 'cmd.exe' : 'npm'
  const argv = process.platform === 'win32' ? ['/d', '/s', '/c', 'npm.cmd', ...args] : args
  const result = spawnSync(cmd, argv, { cwd, stdio: 'inherit', env: { ...process.env, npm_config_audit: 'false', npm_config_fund: 'false' } })
  if (result.error) throw result.error
  if (result.status !== 0) throw new Error(`npm ${args.join(' ')} failed`)
}
try {
  // Install the exact distribution served by Control, including its gzip
  // normalization, instead of silently testing a newly packed archive.
  const checked = spawnSync(process.execPath, [join(root, 'scripts/sdk/pack-node-sdk-artifacts.mjs'), '--check'], { cwd: root, stdio: 'inherit' })
  if (checked.error) throw checked.error
  if (checked.status !== 0) throw new Error('Node SDK distribution is stale or invalid')
  const sdkVersion = JSON.parse(readFileSync(join(root, 'sdks/node/package.json'), 'utf8')).version
  cpSync(join(root, `services/reachai-control-service/src/main/resources/ai-assist/artifacts/node-sdk/reachai-node-sdk-${sdkVersion}.tgz`), join(app, 'sdk.tgz'))
  const fixture = join(root, 'scripts/fixtures', 'express' + version)
  cpSync(join(fixture, 'package.json'), join(app, 'package.json'))
  // Only the local SDK changes between builds. Every registry dependency keeps its committed hash.
  const lock = JSON.parse(readFileSync(join(fixture, 'package-lock.json'), 'utf8'))
  const sdkEntry = lock.packages['node_modules/@reachai/node-sdk']
  if (sdkEntry.resolved !== 'file:sdk.tgz') throw new Error('Expected the local SDK tarball')
  sdkEntry.version = sdkVersion
  sdkEntry.integrity = 'sha512-' + createHash('sha512').update(readFileSync(join(app, 'sdk.tgz'))).digest('base64')
  writeFileSync(join(app, 'package-lock.json'), JSON.stringify(lock))
  writeFileSync(join(app, 'consumer.ts'), `import express from 'express'\nimport { ReachAI, createReachRouter } from '@reachai/node-sdk'\nconst app = express()\nconst reach = new ReachAI({registryUrl: 'http://127.0.0.1:1', projectCode: 'test', baseUrl: 'http://127.0.0.1:2'})\nreach.markEmptyInventoryComplete()\napp.use(createReachRouter(reach))\n`)
  npm(['ci', '--ignore-scripts', '--no-audit', '--no-fund'], app)
  if (exerciseSdk) {
    // Run the same contract tests against what npm actually installed, even on a dirty checkout.
    const vectors = 'shared/ai-runtime-contract/src/main/resources/contracts/reachai-sdk-protocol-v1.vectors.json'
    cpSync(join(root, vectors), join(temp, vectors))
    for (const file of ['workflow-contract.json', 'workflow-evidence.json']) {
      cpSync(join(root, 'scripts/fixtures', file), join(temp, 'scripts/fixtures', file))
    }
    cpSync(join(root, 'sdks/node/test'), join(app, 'test'), { recursive: true })
    cpSync(join(app, 'node_modules/@reachai/node-sdk/dist'), join(app, 'dist'), { recursive: true })
    // Match the SDK's native test discovery without relying on shell glob expansion.
    const suite = spawnSync(process.execPath, ['--test'], {
      cwd: app, stdio: 'inherit',
    })
    if (suite.error) throw suite.error
    if (suite.status !== 0) throw new Error('Installed SDK contract tests failed')
    const snippet = spawnSync(process.execPath, [join(root, 'ai-admin-front/scripts/check-node-sdk-snippet.cjs'), app], { stdio: 'inherit' })
    if (snippet.status !== 0) throw new Error('Node wizard snippet failed')
  }
  const tsc = join(app, 'node_modules/typescript/bin/tsc')
  const result = spawnSync(process.execPath, [tsc, '--noEmit', '--strict', '--target', 'ES2022', '--module', 'commonjs', '--esModuleInterop', '--moduleResolution', 'node', 'consumer.ts'], { cwd: app, stdio: 'inherit' })
  if (result.error) throw result.error
  if (result.status !== 0) throw new Error(`Express ${version} TypeScript consumer did not compile`)
  console.log(`Express ${version} TypeScript consumer compiled against installed SDK`)
} finally {
  if (!resolve(temp).startsWith(base + sep) || !resolve(temp).slice(base.length + 1).startsWith('reachai-node-consumer-')) throw new Error('unsafe temporary path')
  rmSync(temp, { recursive: true, force: true })
}
