// Exercise the actual UMD bundle in Chrome with an isolated, versioned command fixture.
// Run after verify.ps1 and npm run build:documents in ai-admin-front.
import { chromium } from 'playwright'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { createRequire } from 'node:module'
const { unzipSync, strFromU8 } = createRequire(new URL('../../ai-admin-front/package.json', import.meta.url))(
  'fflate',
)
const root = import.meta.dirname
const dist = resolve(root, '../../ai-admin-front/dist-sdk/documents')
const input = readFileSync(resolve(root, '.work/input/mix.docx'))
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const page = await browser.newPage({ viewport: { width: 1480, height: 940 }, serviceWorkers: 'block' })
const errors = []
page.on('pageerror', (e) => {
  errors.push(e.message)
  console.error(e.message.slice(0, 240))
})
page.on('console', (v) => {
  if (v.type() === 'error' && !v.text().includes('409 (Conflict)'))
    console.log('browser', v.text().slice(0, 220))
})
let stored
const origin = 'https://reachai.test'
await page.route('**/*', async (r) => {
  const u = new URL(r.request().url())
  if (u.origin !== origin) return r.abort()
  if (u.pathname === '/')
    return r.fulfill({
      contentType: 'text/html',
      body: '<!doctype html><meta charset=utf-8><link rel=stylesheet href="/style.css"><div style="height:910px" id="host"></div><script src="/reachai-documents.umd.js"></script>',
    })
  if (['/style.css', '/reachai-documents.umd.js'].includes(u.pathname))
    return r.fulfill({ path: resolve(dist, u.pathname.slice(1)) })
  if (u.pathname.endsWith('/documents/commands')) {
    const req = r.request().postDataJSON()
    if (req.action === 'CREATE') stored = { id: 'qa', revision: 1, title: req.title, content: req.content }
    else if (req.action === 'SAVE') {
      if (req.baseRevision !== stored.revision) return r.fulfill({ status: 409, json: { message: '冲突' } })
      stored = { ...stored, content: req.content, revision: stored.revision + 1 }
    } else assert.equal(req.action, 'GET')
    return r.fulfill({ json: { code: 0, data: stored } })
  }
  errors.push('unexpected request ' + u.pathname)
  return r.abort()
})
async function open(file, readOnly = false) {
  await page.evaluate(
    ({ file, readOnly }) => {
      window.api?.destroy()
      window.events = []
      window.api = window.ReachAIDocuments.createDocumentWorkspace({
        container: document.getElementById('host'),
        baseUrl: location.origin,
        session: () => ({ token: 'fixture', sessionId: 'offline' }),
        readOnly,
        ...(file
          ? { file: new File([Uint8Array.from(atob(file), (x) => x.charCodeAt(0))], 'test.docx') }
          : { documentId: 'qa' }),
        onEvent: (key, d) => window.events.push([key, d.message]),
      })
    },
    { file, readOnly },
  )
  await page.waitForFunction(() => events.some(([k]) => ['opened', 'error'].includes(k)), null, {
    timeout: 30000,
  })
  const events = await page.evaluate(() => window.events)
  assert.ok(
    events.some(([k]) => k === 'opened'),
    JSON.stringify(events),
  )
}
const snapshot = () => page.evaluate(() => api.snapshot())
const exportFile = (review) =>
  page.evaluate(async (review) => {
    const b = await api.exportFileAsync(review)
    return await new Promise((resolve) => {
      const reader = new FileReader()
      reader.onload = () => resolve(reader.result.split(',')[1])
      reader.readAsDataURL(b)
    })
  }, review)
try {
  await page.goto(origin)
  await open(input.toString('base64'))
  const s = await snapshot()
  console.log('opened', s.layout.pages, s.layout.blocks.length, s.blocks.length)
  assert.equal(stored.content.format, 'word-v1')
  assert.ok(s.layout.pages > 0 && s.layout.blocks.length > 0)
  assert.equal(await exportFile(false), input.toString('base64'))
  const b = s.blocks.find((p) => p.text.includes('40%'))
  assert.ok(b)
  const start = b.text.indexOf('40%')
  const at = { blockId: b.id, start, end: start + 3, quote: '40%' }
  await page.evaluate((a) => api.select(a), at)
  assert.deepEqual((await snapshot()).selection, at)
  const result = {
    type: 'document',
    documentId: s.documentId,
    revision: s.revision,
    draftRevision: s.draftRevision,
    suggestions: [{ ...at, replacement: '30%', reason: '测试替换' }],
    comments: [{ ...at, text: '核对台账' }],
  }
  await page.evaluate((r) => api.present(r), result)
  await assert.rejects(page.evaluate((r) => api.present(r), result))
  const review = await exportFile(true)
  const reviewed = unzipSync(Buffer.from(review, 'base64'))
  const body = strFromU8(reviewed['word/document.xml'])
  assert.ok(body.includes('30%') && body.includes('40%') && /<w:ins\b/.test(body) && /<w:del\b/.test(body))
  const notes = strFromU8(reviewed['word/comments.xml'])
  assert.ok(notes.includes('核对台账') && notes.includes('测试替换'))
  assert.equal(await exportFile(false), input.toString('base64'))
  await page.locator('.word-tabs').getByText('审阅').click()
  await page.locator('.rd-review-tools').getByText('修订').click()
  await page
    .locator('.rd-side')
    .getByRole('button', { name: '采纳', exact: true })
    .first()
    .click({ timeout: 4000 })
  assert.ok((await snapshot()).blocks.some((b) => b.text.includes('30%')))
  await page.evaluate(() => api.save())
  assert.equal(stored.revision, 2)
  assert.notEqual(stored.content.originalDocx, input.toString('base64'))
  await open(null)
  const next = await snapshot()
  assert.ok(next.blocks.some((b) => b.text.includes('30%')))
  console.log('saved', next.revision, 'reopened', next.blocks.length)
  const anchor = { ...at, quote: '30%' }
  await page.evaluate((a) => api.select(a), anchor)
  await page.keyboard.insertText('25%')
  await page.evaluate(() => api.save())
  assert.equal(stored.revision, 3)
  assert.ok((await snapshot()).blocks.some((b) => b.text.includes('25%')))
  assert.equal(await exportFile(false), stored.content.originalDocx)
  await open(null, true)
  await page.evaluate((a) => api.select(a), { ...at, quote: '25%' })
  await page.keyboard.insertText('15%')
  assert.ok((await snapshot()).blocks.some((b) => b.text.includes('25%')))
  assert.equal(await page.evaluate(() => api.isDirty()), false)
  await open(null)
  await page.getByRole('button', { name: '查找', exact: true }).click()
  await page.getByPlaceholder('查找文字').fill('25%')
  await page.getByRole('button', { name: '下一处' }).click()
  await page.getByPlaceholder('替换为').fill('35%')
  await page.getByRole('button', { name: '替换此处' }).click()
  assert.ok((await snapshot()).blocks.some((b) => b.text.includes('35%')))
  stored.revision++
  await assert.rejects(page.evaluate(() => api.save()))
  assert.equal(await page.evaluate(() => api.isDirty()), true)
  assert.notEqual(await exportFile(false), stored.content.originalDocx)
  await open(input.toString('base64'))
  const choose = async () => page.evaluate((a) => api.select(a), at)
  await choose()
  await page.getByTitle('斜体', { exact: true }).click()
  await page.getByLabel('字体', { exact: true }).selectOption({ label: '宋体' })
  await page.getByLabel('字号', { exact: true }).selectOption({ label: '16' })
  await page.getByLabel('行距', { exact: true }).selectOption({ label: '1.5 倍' })
  await page.evaluate(() => api.save())
  let xml = strFromU8(unzipSync(Buffer.from(stored.content.originalDocx, 'base64'))['word/document.xml'])
  assert.equal(stored.revision, 2)
  assert.ok(xml.includes('宋体') && xml.includes('w:val="32"') && xml.includes('w:line="360"'))
  await choose()
  await page.getByRole('button', { name: '插入', exact: true }).click()
  const before = (xml.match(/<w:tbl>/g) || []).length
  await page.getByRole('button', { name: '插入表格', exact: true }).click()
  await page.evaluate(() => api.save())
  xml = strFromU8(unzipSync(Buffer.from(stored.content.originalDocx, 'base64'))['word/document.xml'])
  assert.equal((xml.match(/<w:tbl>/g) || []).length, before + 1)
  await open(null)
  const mediaBefore = Object.keys(unzipSync(Buffer.from(stored.content.originalDocx, 'base64'))).filter((k) =>
    k.startsWith('word/media/'),
  ).length
  const image = await page.evaluate(() => {
    const canvas = document.createElement('canvas')
    canvas.width = 60
    canvas.height = 32
    canvas.getContext('2d').fillRect(0, 0, 60, 32)
    return canvas.toDataURL().split(',')[1]
  })
  await page.getByRole('button', { name: '插入', exact: true }).click()
  await page
    .locator('.word-shell input[type=file]')
    .setInputFiles({ name: 'image.png', mimeType: 'image/png', buffer: Buffer.from(image, 'base64') })
  await page.waitForFunction(() => api.isDirty(), null, { timeout: 4500 })
  await page.evaluate(() => api.save())
  const count = Object.keys(unzipSync(Buffer.from(stored.content.originalDocx, 'base64'))).filter((k) =>
    k.startsWith('word/media/'),
  ).length
  assert.equal(count, mediaBefore + 1)
  await open(null)
  await page.getByRole('button', { name: '插入', exact: true }).click()
  await page.getByRole('button', { name: '分页符', exact: true }).click()
  assert.equal(await page.evaluate(() => api.isDirty()), true)
  await page.evaluate(() => api.save())
  await open(null)
  assert.equal(stored.revision, 5)
  assert.ok((await snapshot()).layout.pages >= 3)
  console.log('PASS formatting, table, image, page break and reload')
  assert.deepEqual(errors, [])
  console.log('PASS review, accepted edit, keyboard, read-only, find/replace, version conflict')
} catch (e) {
  console.error(
    await page.evaluate(() => [
      window.events?.slice(-4),
      document.querySelector('.rd-alert')?.textContent?.slice(0, 180),
    ]),
  )
  throw e
} finally {
  await browser.close()
}
