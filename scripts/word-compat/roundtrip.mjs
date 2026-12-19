// Run a built ReachAI Documents SDK offline. All document bytes stay in an isolated
// browser context or a user-selected private run directory. Use fresh outputs per run.
import { chromium } from 'playwright'
import { createHash } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { join, resolve } from 'node:path'

if (!process.argv[2]) throw Error('Usage: node roundtrip.mjs <private run directory> [case IDs...]')
const root = resolve(process.argv[2])
const dist = resolve(import.meta.dirname, '../../ai-admin-front/dist-sdk/documents')
const origin = 'https://reachai.test'
const manifest = JSON.parse(readFileSync(join(root, 'manifest.json'), 'utf8'))
const subset = process.argv.slice(3)
const names = subset.length ? subset : Object.keys(manifest)
if (!names.length || names.some((id) => !/^[a-z0-9-]+$/.test(id) || !Object.hasOwn(manifest, id)))
  throw Error('Expected generated case IDs')
const sha = (b) => createHash('sha256').update(b).digest('hex')
const sdk = sha(readFileSync(join(dist, 'reachai-documents.umd.js')))
const fonts = [
  ['宋体', 'simsun.ttc'],
  ['仿宋', 'simfang.ttf'],
  ['黑体', 'simhei.ttf'],
  ['华文中宋', 'STZHONGS.TTF'],
  ['华文仿宋', 'STFANGSO.TTF'],
  ['微软雅黑', 'msyh.ttc'],
  ['仿宋_GB2312', '仿宋_GB2312.ttf'],
  ['方正小标宋_GBK', '方正小标宋_GBK.TTF'],
  ['Times New Roman', 'times.ttf'],
  ['Times New Roman', 'timesbd.ttf', 700],
  ['Calibri', 'calibri.ttf'],
  ['Calibri', 'calibrib.ttf', 700],
  ['Arial', 'arial.ttf'],
  ['Arial', 'arialbd.ttf', 700],
  ['Cambria', 'cambria.ttc'],
]
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const out = join(root, 'edit')
mkdirSync(out, { recursive: true })
async function run(id, stats) {
  const input = readFileSync(join(root, 'input', id + '.docx'))
  stats.sha256 = sha(input)
  if (manifest[id].sha256 && manifest[id].sha256 !== stats.sha256) throw Error('Input changed')
  const used = manifest[id].fonts
  const resources = new Map()
  const supplied = []
  for (const [family, file, weight = 400] of fonts) {
    if (/[^\x00-\x7F]/.test(family) && !(family in used)) continue
    const path = [
      join(process.env.SystemRoot, 'Fonts', file),
      join(process.env.LOCALAPPDATA, 'Microsoft/Windows/Fonts', file),
    ].find(existsSync)
    if (!path) throw Error('Missing test font ' + family)
    const url = '/f' + supplied.length
    resources.set(url, path)
    supplied.push({ family, weight, url })
  }
  stats.fonts = supplied.map(({ family, weight, url }) => [
    family,
    weight,
    sha(readFileSync(resources.get(url))),
  ])
  const page = await browser.newPage({ viewport: { width: 1480, height: 940 }, serviceWorkers: 'block' })
  let stored,
    errors = 0,
    unexpected = 0
  page.on('pageerror', () => errors++)
  try {
    await page.route('**/*', async (route) => {
      const req = route.request(),
        u = new URL(req.url())
      if (u.origin === origin) {
        if (u.pathname === '/')
          return route.fulfill({
            contentType: 'text/html',
            body: '<!doctype html><meta charset=utf-8><link rel=stylesheet href="/style.css"><div id=host style="height:910px"></div><script src="/reachai-documents.umd.js"></script>',
          })
        if (['/style.css', '/reachai-documents.umd.js'].includes(u.pathname))
          return route.fulfill({ path: join(dist, u.pathname.slice(1)) })
        if (resources.has(u.pathname))
          return route.fulfill({ path: resources.get(u.pathname), contentType: 'application/octet-stream' })
        if (u.pathname.endsWith('/documents/commands')) {
          const r = req.postDataJSON()
          if (r.action === 'CREATE' && !stored) stored = { id, title: id, content: r.content, revision: 1 }
          else if (r.action === 'SAVE' && r.baseRevision === stored?.revision)
            stored = { ...stored, content: r.content, revision: stored.revision + 1 }
          else if (r.action !== 'GET' || !stored) {
            unexpected++
            return route.abort()
          }
          return route.fulfill({ json: { code: 0, data: stored } })
        }
      }
      unexpected++
      return route.abort()
    })
    await page.goto(origin)
    const open = async (file) => {
      const t = performance.now()
      await page.evaluate(
        ({ file, supplied }) => {
          window.api?.destroy()
          window.statusEvents = []
          window.api = window.ReachAIDocuments.createDocumentWorkspace({
            container: document.getElementById('host'),
            baseUrl: location.origin,
            session: () => ({ token: 'test', sessionId: 'offline' }),
            wordFonts: () =>
              Promise.all(
                supplied.map(async ({ url, ...f }) => ({
                  ...f,
                  bytes: new Uint8Array(await (await fetch(url)).arrayBuffer()),
                })),
              ),
            ...(file
              ? { file: new File([Uint8Array.from(atob(file), (c) => c.charCodeAt(0))], 'sample.docx') }
              : { documentId: window.savedId }),
            onEvent: (key) => window.statusEvents.push(key),
          })
        },
        { file, supplied },
      )
      await page.waitForFunction(() => statusEvents.some((k) => k === 'opened' || k === 'error'), null, {
        timeout: 150000,
      })
      if (!(await page.evaluate(() => statusEvents.includes('opened') && !statusEvents.includes('error'))))
        throw Error('Open failed')
      return Math.round(performance.now() - t)
    }
    const exportDoc = () =>
      page.evaluate(async () => {
        const blob = await api.exportFileAsync(false)
        return new Promise((resolve, reject) => {
          const r = new FileReader()
          r.onload = () => resolve(r.result.split(',')[1])
          r.onerror = reject
          r.readAsDataURL(blob)
        })
      })
    stats.step = 'opening'
    stats.openMs = await open(input.toString('base64'))
    const s = await page.evaluate(() => api.snapshot())
    stats.pages = s.layout.pages
    stats.blocks = s.blocks.length
    stats.step = 'render'
    const layers = await page.evaluate(async () => {
      const count = document.querySelectorAll('.docx-page').length
      const result = []
      // Scrolling may replace the virtualized page nodes. Resolve them by index on every frame.
      for (let index = 0; index < count; index++) {
        const current = () => document.querySelectorAll('.docx-page')[index]
        let p = current()
        if (p.dataset.materialized === 'false') {
          p.scrollIntoView({ block: 'center' })
          for (let i = 0; i < 80 && p.dataset.materialized === 'false'; i++) {
            await new Promise((r) => setTimeout(r, 25))
            p = current()
          }
          if (p.dataset.materialized === 'false') throw Error('Page not materialized')
        }
        result.push(
          [...p.querySelectorAll('.docx-page-content .docx-line,.docx-page-content .docx-list-marker')]
            .map(
              (el) => el.querySelector('[data-docx-marker-text]')?.dataset.docxMarkerText ?? el.textContent,
            )
            .join(''),
        )
      }
      return result
    })
    if (!stats.pages || layers.length !== stats.pages) throw Error('Page count mismatch')
    if (
      manifest[id].pages &&
      (stats.pages !== manifest[id].pages ||
        layers.some((p, i) => !p.includes('RC-P' + String(i + 1).padStart(4, '0'))))
    )
      throw Error('Misplaced heading')
    const layerBytes = JSON.stringify(layers)
    stats.pageHash = sha(layerBytes)
    writeFileSync(join(out, id + '.pages.json'), layerBytes)
    stats.step = 'untouched'
    if ((await exportDoc()) !== input.toString('base64')) throw Error('Original export changed')
    stats.untouched = true
    stats.step = 'edit'
    const long = id.startsWith('long-')
    const block = s.blocks.find((b) => (long ? b.text.includes('7321') : /[\u4e00-\u9fff]{8}/.test(b.text)))
    if (!block) throw Error('No edit target')
    const start = long ? block.text.indexOf('7321') : block.text.search(/[\u4e00-\u9fff]{8}/) + 3
    const at = { blockId: block.id, start, end: start + 1, quote: block.text[start] }
    const replacement = long ? '8' : '测'
    if (at.quote === replacement) throw Error('Invalid target')
    const expected = block.text.slice(0, start) + replacement + block.text.slice(start + 1)
    const t = performance.now()
    await page.evaluate((a) => api.select(a), at)
    const selected = await page.evaluate(() => api.snapshot().selection)
    if (
      !selected ||
      selected.blockId !== at.blockId ||
      selected.start !== at.start ||
      selected.end !== at.end ||
      selected.quote !== at.quote
    )
      throw Error('Selection clamped')
    await page.keyboard.insertText(replacement)
    await page.waitForFunction(() => api.isDirty(), null, { timeout: 6000 })
    stats.editMs = Math.round(performance.now() - t)
    stats.step = 'save'
    await page.evaluate(() => api.save())
    const bytes = await exportDoc()
    if (stored.revision !== 2 || stored.content.originalDocx !== bytes) throw Error('Save mismatch')
    stats.saveMs = Math.round(performance.now() - t) - stats.editMs
    stats.outHash = sha(Buffer.from(bytes, 'base64'))
    writeFileSync(join(out, id + '.docx'), Buffer.from(bytes, 'base64'))
    stats.step = 'reopen'
    await page.evaluate((id) => {
      window.savedId = id
    }, id)
    stats.reopenMs = await open(null)
    const next = await page.evaluate(() => api.snapshot())
    stats.reopenedPages = next.layout.pages
    if (stats.reopenedPages !== stats.pages) throw Error('Unexpected page count after edit')
    if (
      s.blocks.length !== next.blocks.length ||
      next.blocks.some(
        (b, i) => b.id !== s.blocks[i].id || b.text !== (b.id === block.id ? expected : s.blocks[i].text),
      )
    )
      throw Error('Reopened text/ID mismatch')
    if (errors || unexpected) throw Error('Browser error or unexpected request')
    stats.step = 'done'
  } finally {
    stats.errors = errors
    stats.unexpected = unexpected
    await page.close()
  }
}
try {
  for (const id of names) {
    const stats = { id, sdk, chrome: browser.version(), step: 'setup' }
    try {
      await run(id, stats)
    } catch (e) {
      process.exitCode = 1
      console.error(
        id,
        stats.step,
        e.name,
        e.stack?.split('\n').find((l) => l.includes('roundtrip.mjs')),
      )
    }
    writeFileSync(join(out, id + '.stats.json'), JSON.stringify(stats))
    console.log(
      id,
      stats.step,
      stats.pages,
      stats.reopenedPages,
      stats.openMs,
      stats.editMs,
      stats.saveMs,
      stats.reopenMs,
      stats.errors,
      stats.unexpected,
    )
  }
} finally {
  await browser.close()
}
