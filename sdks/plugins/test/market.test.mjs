import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createPublicKey, verify, createHash } from 'node:crypto'
import { mkdtemp, readFile, readdir, rm } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { buildMarket, generatePublisherKey } from '../market.mjs'
import { adaptDsh } from '../dsh.mjs'
import { packPlugin } from '../index.mjs'

const sample = new URL('../../../ai-admin-front/public/examples/packing.plugin.json', import.meta.url)

test('validates local references, message triggers and static page fields', async () => {
  const pkg = JSON.parse(await readFile(new URL('../../../ai-admin-front/public/examples/dispatch.plugin.json', import.meta.url)))
  assert.deepEqual(JSON.parse(packPlugin(pkg).json), pkg)
  for (const [kind, change] of [['agentTool', { tool: 'gone' }], ['agentTool', { name: 'reserved' }],
    ['page', { fields: {} }], ['page', { html: '<a>' }], ['messageEvent', { on: 'message.sent' }],
    ['messageEvent', { url: 'https://example.com' }], ['messageEvent', { containsAny: [] }]]) {
    const changed = structuredClone(pkg)
    Object.assign(changed.contributes.find(c => c.kind === kind).content, change)
    assert.throws(() => packPlugin(changed))
  }
})

test('publishes immutable bytes and a verifiable, time-limited directory without key material', async t => {
  const temp = await mkdtemp(join(tmpdir(), 'reachai-market-'))
  t.after(() => rm(temp, { recursive: true, force: true }))
  const pem = join(temp, 'publisher.pem')
  const output = join(temp, 'market')
  const pub = await generatePublisherKey(pem)
  await assert.rejects(generatePublisherKey(pem))
  assert.equal(await buildMarket(pem, output, [sample]), 1)
  const key = createPublicKey({ type: 'spki', format: 'der', key: Buffer.from(pub, 'base64') })
  const envelope = JSON.parse(await readFile(join(output, 'catalog.json')))
  const bytes = Buffer.from(envelope.payload, 'base64')
  assert.equal(verify(null, bytes, key, Buffer.from(envelope.signature, 'base64')), true)
  const { items, expiresAt } = JSON.parse(bytes)
  assert.ok(Date.parse(expiresAt) > Date.now())
  const source = await readFile(sample)
  const hash = createHash('sha256').update(source).digest('hex')
  assert.equal(items[0].sha256, hash)
  assert.deepEqual(await readFile(join(output, hash + '.json')), source)
  assert.deepEqual((await readdir(output)).sort(), ['catalog.json', hash + '.json'].sort())
  await assert.rejects(buildMarket(pem, output, [sample]))
  await assert.rejects(buildMarket(pem, join(temp, 'duplicate'), [sample, sample]), /Duplicate/)
})

test('DSH extension adaptation reuses the calculation, keeps labels and never invents subscriptions', async () => {
  const ts = await readFile(new URL('../examples/cartons.ts', import.meta.url), 'utf8')
  for (const name of ['cartons', 'agent-tool', 'tool-page']) {
    const source = ts.replace("'cartons'", "'" + name + "'").replace('boxes: {', "boxes: { description: '整箱数量',")
    const adapt = target => JSON.parse(adaptDsh(source, 'example.cartons', '1.3.0', target).json).contributes
    const items = adapt('extensions')
    assert.deepEqual(items.map(x => x.kind), ['tool', 'agentTool', 'page'])
    assert.deepEqual(adapt('tool'), [items[0]])
    assert.equal(items[1].content.tool, name)
    assert.equal(items[1].content.name, 'plugin_' + name.replaceAll('-', '_'))
    assert.equal(items[2].content.tool, name)
    assert.deepEqual(items[2].content.fields, { boxes: '整箱数量', units: 'units', loose: 'loose' })
  }
  assert.throws(() => adaptDsh(ts.replace('args.boxes', 'fetch("test")'), 'example.cartons', '1.3.0', 'extensions'))
})

test('DSH tool compilation generates a pure main function and validates the tool contract', async () => {
  const ts = await readFile(new URL('../examples/cartons.ts', import.meta.url), 'utf8')
  const out = JSON.parse(adaptDsh(ts, 'example.cartons', '1.1.0', 'tool').json)
  const tool = out.contributes[0]
  assert.equal(tool.kind, 'tool')
  assert.deepEqual(tool.content.example, { boxes: 1, units: 1, loose: 1 })
  assert.doesNotMatch(tool.content.code, /require|process|import|eval/)
  assert.match(tool.content.code, /function main\(args\)/)
  assert.throws(() => adaptDsh(ts.replace('args.boxes', 'fetch("test")'), 'example.cartons', '1.1.0', 'tool'))
  for (const change of [{ runtime: 'node' }, { example: { secret: 'a' } }, { code: ' ' }, { env: {} }]) {
    assert.throws(() => packPlugin({ ...out, contributes: [{ ...tool, content: { ...tool.content, ...change } }] }))
  }
})
