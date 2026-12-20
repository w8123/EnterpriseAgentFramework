import { test } from 'node:test'
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { packPlugin } from '../index.mjs'
import { adaptDsh } from '../dsh.mjs'

const source = readFileSync(new URL('../examples/cartons.ts', import.meta.url), 'utf8')
const fixture = JSON.parse(readFileSync(new URL('../../../ai-admin-front/public/examples/inventory.plugin.json', import.meta.url)))
function adapt(text) { return adaptDsh(text, 'example.cartons', '1.0.0') }
function run(pkg, input) {
  const runner = JSON.parse(pkg.json).contributes[0].content['scripts/tool.cjs']
  return spawnSync(process.execPath, ['-e', runner], { encoding: 'utf8', input: JSON.stringify(input), timeout: 3000 })
}

test('native extension pack is deterministic and validates identity, paths and extension types', () => {
  const pkg = packPlugin(fixture)
  assert.deepEqual(JSON.parse(pkg.json), fixture)
  assert.deepEqual(packPlugin(fixture), pkg)
  assert.throws(() => packPlugin({ ...fixture, id: 'unsafe/../path' }))
  assert.throws(() => packPlugin({ ...fixture, contributes: [...fixture.contributes, fixture.contributes[0]] }))
  assert.throws(() => packPlugin({ ...fixture, contributes: [{ ...fixture.contributes[0], kind: 'javascript' }] }))
  assert.throws(() => packPlugin({ ...fixture, contributes: [{ ...fixture.contributes[0],
    content: { 'SKILL.md': 'Guide', '../test': 'test' } }] }))
})

test('adapted tools compute from stdin and reject unexpected or mistyped arguments', () => {
  const pkg = adapt(source)
  assert.deepEqual(JSON.parse(run(pkg, { boxes: 4, units: 12, loose: 3 }).stdout), { result: 51 })
  assert.notEqual(run(pkg, { boxes: 4, units: '12', loose: 3 }).status, 0)
  assert.notEqual(run(pkg, { boxes: 4, units: 12, loose: 3, extra: true }).status, 0)
  assert.notEqual(run(pkg, { boxes: 4, units: 12 }).status, 0)
})

test('DSH text tools support templates and literal output rendering', () => {
  const pkg = adapt(source.replace("schema: { type: 'number' }", "schema: { type: 'string' }, render: (_, value) => [{type: 'text', text: value}]")
    .replace('args.boxes * args.units + args.loose', '`整箱 ${args.boxes}，散件 ${args.loose}`'))
  assert.deepEqual(JSON.parse(run(pkg, { boxes: 2, units: 6, loose: 3 }).stdout), { result: '整箱 2，散件 3' })
})

test('unknown DSH dependencies and effects never execute or silently disappear', () => {
  for (const text of [
    source.replace("['tools']", "['tools', 'sessions']"),
    source.replace("['tools']", "['tools', 'llm']"),
    source.replace('args.boxes', 'fetch("https://example.com")'),
    source.replace('args.units', 'ctx.secrets'),
    source.replace('return args', 'console.log(42); return args'),
    source.replace('args.loose', 'args.missing'),
    source.replace('tools.register', 'client.mount'),
    source.replace('required: true', 'required: false'),
    'globalThis.didRun = true; ' + source,
  ]) assert.throws(() => adapt(text), /需要人工适配/)
  assert.equal(globalThis.didRun, undefined)
})
