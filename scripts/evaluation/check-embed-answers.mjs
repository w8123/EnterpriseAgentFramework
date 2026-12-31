#!/usr/bin/env node
// Exercise the packaged SDK and the browser evaluator. All requests stay inside Playwright.
import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
import path from 'node:path'
import fs from 'node:fs'
import { ask, judge } from './assistant-eval.mjs'

const { chromium } = createRequire(import.meta.url)('playwright')
const sdk = fileURLToPath(new URL('../../ai-admin-front/dist-sdk/embed-chat/', import.meta.url))
const output = process.argv[2]
if (output) fs.mkdirSync(output, { recursive: true })
const expected = {
  title: 'M-17 · 2026-12-01',
  headers: ['仓库', '可用库存'],
  rows: [['北仓', '7'], ['南仓', '24'], ['西仓', '0']],
  total: '31',
}

function display(rows, id) {
  const children = ['heading']
  const components = [
    { id: 'root', component: 'Card', child: 'body' },
    { id: 'body', component: 'Column', children },
    { id: 'heading', component: 'Text', text: 'M-17 · 2026-12-01' },
  ]
  const dataModel = {}
  for (const [i, row] of [expected.headers, ...rows].entries()) {
    const key = i ? 'row' + (i - 1) : 'tableHead'
    children.push(key)
    components.push({ id: key, component: 'Row', children: row.map((value, j) => {
      const field = key + '_' + j
      dataModel[field] = value
      components.push({ id: field, component: 'Text', text: { '@path': '/' + field } })
      return field
    }) })
  }
  children.push('tableTotal')
  components.push({ id: 'tableTotal', component: 'Text', text: '合计　31' })
  const createSurface = {
    surfaceId: id, catalogId: 'https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json',
    components, dataModel,
  }
  return {
    component: 'a2ui', type: 'AGENT_DISPLAY', title: 'M-17 · 2026-12-01', message: '分仓库存', schemaVersion: '1.0',
    interactionId: id, behavior: { blocking: false },
    extension: { resultView: ['stock1', 'stock4'].includes(id) ? { type: 'bar', labelIndex: 0, valueIndex: 1 } : undefined,
      a2ui: { messages: [{ version: '1.0', createSurface }] } },
  }
}

const browser = await chromium.launch({ channel: process.env.EVAL_BROWSER || undefined })
try {
  const page = await browser.newPage({ viewport: { width: 760, height: 880 } })
  page.setDefaultTimeout(8000)
  const question = '查询 M-17 在 2026-12-01 的分仓库存'
  const calls = []
  await page.route('**/*', async route => {
    const url = new URL(route.request().url())
    if (url.origin !== 'https://fixture.invalid') return route.abort()
    if (url.pathname === '/') return route.fulfill({ contentType: 'text/html', body:
      '<!doctype html><meta charset="utf-8"><body style="background:#f3f6fa"><div id="chat"></div></body>' })
    if (url.pathname.endsWith('/chat/sessions')) return route.fulfill({ json: { sessionId: 'isolated' } })
    if (url.pathname.endsWith('/isolated/messages')) {
      calls.push(route.request().postDataJSON().message)
      const rows = [1, 3].includes(calls.length) ? expected.rows : [['北仓', '24'], ['南仓', '7'], ['西仓', '0']]
      return route.fulfill({ json: { answer: '分仓库存合计 31', uiRequest: display(rows, 'stock' + calls.length) } })
    }
    return route.fulfill({ json: {} })
  })
  await page.goto('https://fixture.invalid/')
  await page.addStyleTag({ path: path.join(sdk, 'style.css') })
  await page.addScriptTag({ path: path.join(sdk, 'reachai-chat-embed.umd.js') })
  await page.evaluate(async () => {
    await window.ReachAI.createEafChat({
      mount: '#chat', agentId: 'inventory', apiBase: location.origin, stream: false,
      tokenProvider: async () => ({ token: 'fixture', expiresIn: 600 }),
    })
  })
  for (const [run, view, correct] of [
    ['correct', 'chart', true], ['swapped', 'table', false],
    ['correct-table', 'table', true], ['swapped-chart', 'chart', false],
  ]) {
    const turn = await ask(page, question, 8)
    const result = judge({ expectResult: expected }, turn.answer, turn.seconds, [], turn.result)
    assert.ok(turn.result, 'missing A2UI data: ' + turn.answer)
    assert.equal(turn.result.view, view)
    assert.equal(result.pass, correct, JSON.stringify({ turn, result }))
    if (!correct) assert.deepEqual(result.reasons, ['结果行、数量或对应关系不符'])
    if (output) await page.screenshot({ path: path.join(output, run + '.png') })
    console.log(JSON.stringify({ run, observed: turn.result, verdict: result }))
  }
  assert.deepEqual(calls, Array(4).fill(question))
} finally {
  await browser.close()
}
