import { chromium } from 'playwright'
import { createHash } from 'node:crypto'
import { join } from 'node:path'
import { readFileSync, writeFileSync, mkdirSync, appendFileSync } from 'node:fs'

const work = join(import.meta.dirname, '.work')
const manifest = JSON.parse(readFileSync(join(work, 'manifest.json'), 'utf8'))
const deps = join(import.meta.dirname, 'node_modules')
const fontDir = process.env.WORD_TEST_FONTS || 'C:/Windows/Fonts'
const files = { 宋体: 'simsun.ttc', 华文宋体: 'stsong.ttf', 仿宋: 'simfang.ttf', 微软雅黑: 'msyh.ttc' }
const variant = process.argv[2]
if (!['patched', 'upstream'].includes(variant)) throw Error('Expected upstream or patched')
const folder = join(work, variant)
mkdirSync(folder, { recursive: true })
const log = join(work, variant + '.jsonl')
writeFileSync(log, '')
const sha = (bytes) => createHash('sha256').update(bytes).digest('hex')
const bundle = join(work, variant + '.js')
if (sha(readFileSync(bundle)) !== JSON.parse(readFileSync(join(work, 'build.json')))[variant])
  throw Error('Rebuild required')
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const origin = 'https://local.word.test'
async function setup(family, theme) {
  const page = await browser.newPage({ viewport: { width: 1400, height: 980 }, serviceWorkers: 'block' })
  const errors = []
  page.on('pageerror', (e) => errors.push(String(e).slice(0, 150)))
  const fonts = [
    [family, files[family], 400],
    ['Times New Roman', 'times.ttf', 400],
    ['Times New Roman', 'timesbd.ttf', 700],
  ]
  if (theme)
    fonts.push(
      ['ＭＳ ゴシック', 'msgothic.ttc', 400],
      ['Calibri', 'calibri.ttf', 400],
      ['Cambria', 'cambria.ttc', 400],
    )
  const resources = new Map([
    ['/editor.js', [bundle, 'text/javascript']],
    ['/editor.css', [join(deps, '@docx-editor.dev/core/dist/editor.css'), 'text/css']],
    ['/harfbuzz.wasm', [join(deps, 'harfbuzzjs/dist/harfbuzz.wasm'), 'application/wasm']],
    ...fonts.map(([, f]) => ['/' + f, [join(fontDir, f), 'application/octet-stream']]),
  ])
  await page.route('**/*', async (route) => {
    const url = new URL(route.request().url())
    if (url.origin !== origin) return route.abort()
    if (url.pathname === '/')
      return route.fulfill({
        contentType: 'text/html',
        body: '<!doctype html><meta charset="utf-8"><style>*{box-sizing:border-box}</style><link rel="stylesheet" href="/editor.css"><div id="root" style="width:1380px;height:950px"></div><script type="module" src="/editor.js"></script>',
      })
    const entry = resources.get(url.pathname)
    if (!entry) return route.abort()
    return route.fulfill({ path: entry[0], contentType: entry[1] })
  })
  await page.goto(origin)
  await page.waitForFunction(() => !!window.make, null, { timeout: 15000 })
  const hashes = await page.evaluate(async (fonts) => {
    window.sources = []
    for (const [family, file, weight] of fonts) {
      const bytes = new Uint8Array(await (await fetch('/' + file)).arrayBuffer())
      const hash =
        'sha256:' +
        Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), (x) =>
          x.toString(16).padStart(2, '0'),
        ).join('')
      window.sources.push({
        id: file,
        hash,
        request: { family, weight, style: 'normal' },
        bytes,
        faceIndex: 0,
      })
    }
    return window.sources.map((f) => [f.id, f.hash])
  }, fonts)
  return { page, errors, hashes }
}
async function measure({ base64, includeLayers }) {
  window.editor?.destroy()
  const container = document.getElementById('root')
  container.replaceChildren()
  const data = Uint8Array.from(atob(base64), (s) => s.charCodeAt(0)).buffer
  const errors = []
  const start = performance.now()
  // Both gates matter. Leave the engine hard caps and the rest of the execution policy intact.
  const maxFontBytes = 32 * 1024 * 1024
  const ed = (window.editor = window.make({
    container,
    document: data,
    fonts: { maxFontBytes, sources: window.sources, substitutions: [] },
    fontShaping: { maxFontBytes },
    onFontError: (e) => errors.push(String(e).slice(0, 180)),
  }))
  for (;;) {
    await new Promise((res) => setTimeout(res, 60))
    const s = ed.snapshot()
    if (s.parseError) throw Error(s.parseError)
    if (!s.isOpening && !s.isLoading && ed.surface) break
    if (performance.now() - start > 90000) throw Error('Open timed out')
  }
  // A snapshot during progressive layout can report only the first few pages.
  window.finish(ed.surface)
  const firstPages = ed.surface.layout().pages.length
  await document.fonts.ready
  const openMs = Math.round(performance.now() - start)
  const blob = new Blob([await ed.save()])
  const saved = await new Promise((resolve) => {
    const r = new FileReader()
    r.onload = () => resolve(r.result.split(',')[1])
    r.readAsDataURL(blob)
  })
  // Font substitution can repaginate even after progressive open has finished.
  // Read the model and page DOM together. Never report an unstable sample as a pass.
  let previous, stable = 0
  for (let i = 0; i < 50 && stable < 5; ++i) {
    await new Promise((res) => setTimeout(res, 100))
    window.finish(ed.surface)
    const count = ed.surface.layout().pages.length
    const views = [...container.querySelectorAll('.docx-page')]
    const ready = count > 0 && views.length === count &&
      views.every((p) => p.dataset.materialized !== 'false') && document.fonts.status === 'loaded'
    const key = ready ? JSON.stringify(views.map((p) => p.textContent)) : null
    stable = key && key === previous ? stable + 1 : 0
    previous = key
  }
  if (stable < 5) throw Error('Layout did not settle')
  const pages = ed.surface.layout().pages.length
  const nodes = [...container.querySelectorAll('.docx-page')]
  const decoratedText = (l) =>
    l.classList.contains('docx-list-marker')
      ? (l.querySelector('[data-docx-marker-text]')?.dataset.docxMarkerText ?? l.textContent)
      : l.textContent
  const decorations = includeLayers ? nodes.map((p) => ({
    markers: [...p.querySelectorAll('.docx-page-content .docx-list-marker')].map(decoratedText),
    labelled: [
      ...p.querySelectorAll('.docx-page-content .docx-line,.docx-page-content .docx-list-marker'),
    ].map(decoratedText),
    furniture: [...p.querySelectorAll('.docx-hf')].map((l) => l.textContent),
  })) : undefined
  const lines = nodes.map((p) =>
    [...p.querySelectorAll('.docx-page-content .docx-line')].map((l) => l.textContent),
  )
  if (pages !== ed.surface.layout().pages.length || nodes.length !== pages)
    throw Error('Incomplete page layout ' + [pages, ed.surface.layout().pages.length, nodes.length])
  const missing = nodes.filter((p) => p.dataset.materialized === 'false').length
  const line = container.querySelector('.docx-page-content .docx-line')
  return {
    saved,
    lines,
    decorations,
    info: {
      pages,
      firstPages,
      openMs,
      missing,
      firstHeightPt: line ? parseFloat(line.style.height) * 0.75 : null,
      lines: lines.map((a) => a.length),
      errors,
    },
  }
}
let session
try {
  let face,
    loads = 0
  for (const [name, family] of Object.entries(manifest)) {
    if (!/^[a-z0-9-]+$/.test(name) || !Object.hasOwn(files, family)) throw Error('Invalid synthetic fixture')
    // Heading 1 / Title styles select majorEastAsia and majorHAnsi via the DOCX theme.
    const theme = name === 'mix' || name === 'case-heading'
    const fontSet = family + String(theme)
    if (face !== fontSet || loads >= 8) {
      await session?.page.close()
      session = await setup(family, theme)
      loads = 0
      face = fontSet
    }
    const { page, errors, hashes } = session
    const bytes = readFileSync(join(work, 'input', name + '.docx'))
    const row = { name, variant, sha256: sha(bytes), fonts: hashes, chrome: browser.version() }
    try {
      ++loads
      const includeLayers = name === 'mix' || name === 'case-numbering'
      const { saved, lines, decorations, info } = await page.evaluate(measure, {
        base64: bytes.toString('base64'), includeLayers,
      })
      const out = Buffer.from(saved, 'base64')
      writeFileSync(join(folder, name + '.docx'), out)
      writeFileSync(join(folder, name + '.json'), JSON.stringify(lines))
      if (includeLayers)
        writeFileSync(join(folder, name + '-layers.json'), JSON.stringify(decorations))
      if (['long600cn', 'rows100cn', 'mix', 'case-punctuation'].includes(name)) {
        await page.screenshot({ path: join(folder, name + '.png') })
      }
      Object.assign(row, info, { outHash: sha(out) })
      row.errors.push(...errors.splice(0))
      if (row.errors.length || row.missing) process.exitCode = 1
    } catch (e) {
      row.errors = [String(e).slice(0, 280), ...errors.splice(0)]
      face = null
      process.exitCode = 1
    }
    appendFileSync(log, JSON.stringify(row) + '\n')
    console.log(variant, name, row.pages, row.missing, row.errors)
  }
} finally {
  await browser.close()
}
