import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { pathToFileURL } from 'node:url'
class AcceptanceError extends Error {}
const PYTHON_SCRIPT = `
import json, sys, zipfile, openpyxl
from xml.etree import ElementTree as xml_tree
if sys.argv[1] == 'fixture':
    wb = openpyxl.Workbook(); [wb.active.append(vals) for vals in [['部门', '金额'], ['研发部', 1200], ['市场部', 800], ['研发部', 450], ['市场部', 350]]]; wb.save(sys.argv[2]); sys.exit(0)
xlsx_path, docx_path, pptx_path, revised = sys.argv[2:6]
wb = openpyxl.load_workbook(xlsx_path, data_only=True)
sheet = wb.active
rows = list(sheet.values)
if rows[1:] != [('研发部', 1650), ('市场部', 1150), ('合计', 2800)]:
    raise ValueError('invalid_totals')
with zipfile.ZipFile(xlsx_path) as xz:
    if not any(name.startswith('xl/charts/chart') for name in xz.namelist()):
        raise ValueError('missing_chart')
def xml_texts(zf, member): return [nd.text.strip() for nd in xml_tree.fromstring(zf.read(member)).iter() if nd.tag.endswith('}t') and nd.text and nd.text.strip()]
for mod_name, cls_name, fpath in [('docx', 'Document', docx_path), ('pptx', 'Presentation', pptx_path)]:
    try: getattr(__import__(mod_name), cls_name)(fpath)
    except ImportError: pass
with zipfile.ZipFile(docx_path) as dz, zipfile.ZipFile(pptx_path) as pz:
    docx_blocks, slides = xml_texts(dz, 'word/document.xml'), [nm for nm in pz.namelist() if nm.startswith('ppt/slides/slide') and nm.endswith('.xml')]
    pptx_blocks = [tx for nm in slides for tx in xml_texts(pz, nm)]
for blocks in [docx_blocks, pptx_blocks]:
    text = ''.join(blocks).replace(',', '')
    if not all(item in text for item in ['研发部', '市场部', '1650.00', '1150.00', '2800.00']):
        raise ValueError('missing_department_summary')
with zipfile.ZipFile(revised) as rz:
    revised_blocks = xml_texts(rz, 'word/document.xml')
    if revised_blocks[:len(docx_blocks)] != docx_blocks or '部门汇总附录 1' not in revised_blocks:
        raise ValueError('revision_failed')
print(json.dumps({'sheets': len(wb.sheetnames), 'departments': len(rows)-2, 'total': rows[-1][1], 'docxBlocks': len(docx_blocks), 'pptxSlides': len(slides)}))
`
function readConfig() {
  if (process.env.REACHAI_OFFICE_ACCEPT_CONFIRM !== 'yes') throw new AcceptanceError('REACHAI_OFFICE_ACCEPT_CONFIRM=yes required')
  const [rawUrl, token, agent] = ['REACHAI_OFFICE_ACCEPT_URL', 'REACHAI_OFFICE_ACCEPT_TOKEN', 'REACHAI_OFFICE_ACCEPT_AGENT'].map((key) => (process.env[key] || '').trim())
  const pageInstanceId = (process.env.REACHAI_OFFICE_ACCEPT_PAGE_INSTANCE || '').trim()
  if (!rawUrl || !token || !agent || !pageInstanceId) throw new AcceptanceError('Missing required acceptance environment')
  let parsed; try { parsed = new URL(rawUrl) } catch { throw new AcceptanceError('Invalid acceptance URL') }
  const isLocal = ['localhost', '127.0.0.1', '[::1]'].includes(parsed.hostname)
  if (parsed.protocol !== 'https:' && !(isLocal && parsed.protocol === 'http:')) throw new AcceptanceError('HTTPS required except localhost')
  const cleanPath = parsed.pathname.replace(/\/+$/, '')
  if (parsed.username || parsed.password || parsed.search || parsed.hash || !cleanPath.endsWith('/api/embed')) throw new AcceptanceError('URL must end with /api/embed')
  return { baseUrl: `${parsed.origin}${cleanPath}`, token, agent, pageInstanceId }
}
async function requestJson(url, token, init, timeoutMs, stage) {
  const res = await fetch(url, { ...init, redirect: 'error', signal: AbortSignal.timeout(timeoutMs), headers: { Authorization: `Bearer ${token}`, Accept: 'application/json', ...init.headers } }).catch(() => { throw new AcceptanceError(`Network failure at ${stage}`) })
  if (!res.ok) throw new AcceptanceError(`HTTP ${res.status} at ${stage}`)
  return embedData(await res.json().catch(() => null), stage)
}
export function embedData(body, stage) {
  if (!body || typeof body !== 'object' || body.code !== 200 || body.success === false || body.data == null) throw new AcceptanceError(`Invalid API code at ${stage}`)
  return body.data
}
export function checkedSessionId(session, agent) {
  const id = typeof session?.sessionId === 'string' ? session.sessionId.trim() : ''
  if (!id || String(session.agentId || '').trim() !== agent) throw new AcceptanceError('Session or agent mismatch')
  return id
}
async function main() {
  const { baseUrl, token, agent, pageInstanceId } = readConfig()
  const pyEnv = { ...process.env, PYTHONUTF8: '1', PYTHONIOENCODING: 'utf-8' }
  delete pyEnv.REACHAI_OFFICE_ACCEPT_TOKEN
  const pyBin = (process.platform === 'win32' ? ['python', 'python3'] : ['python3', 'python']).find((bin) => { try { execFileSync(bin, ['-I', '-c', 'import openpyxl'], { stdio: 'ignore', timeout: 10_000, env: pyEnv }); return true } catch { return false } })
  if (!pyBin) throw new AcceptanceError('Python openpyxl unavailable')
  const runPy = (args) => { try { return execFileSync(pyBin, ['-I', '-', ...args], { input: PYTHON_SCRIPT, encoding: 'utf8', stdio: ['pipe', 'pipe', 'pipe'], timeout: 30_000, env: pyEnv }).trim() } catch { throw new AcceptanceError('Python office check failed') } }
  const tempDir = await mkdtemp(path.join(os.tmpdir(), 'reachai-office-accept-'))
  try {
    const fixturePath = path.join(tempDir, 'fixture.xlsx'); runPy(['fixture', fixturePath])
    const fixtureBytes = await readFile(fixturePath)
    const fixtureSha = createHash('sha256').update(fixtureBytes).digest('hex')
    const session = await requestJson(`${baseUrl}/chat/sessions`, token, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ pageKey: 'office-acceptance', pageInstanceId, route: '/office-acceptance', bridgeActions: [], sdkVersion: '1.0.0' }) }, 30_000, 'session_create')
    const sessionId = checkedSessionId(session, agent)
    const form = new FormData()
    form.append('file', new Blob([fixtureBytes], { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' }), 'fixture.xlsx')
    const uploaded = await requestJson(`${baseUrl}/chat/sessions/${encodeURIComponent(sessionId)}/files`, token, { method: 'POST', body: form }, 30_000, 'file_upload')
    if (!uploaded?.id || uploaded.kind !== 'UPLOAD' || uploaded.sha256 !== fixtureSha) {
      throw new AcceptanceError('Upload verification failed')
    }
    const chat = `${baseUrl}/chat/sessions/${encodeURIComponent(sessionId)}`
    async function turn(message, officeFileIds) {
      const result = await requestJson(chat + '/messages', token, {
        method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ message, officeFileIds }),
      }, 260_000, 'message_turn')
      if (!result.answer?.trim() || result.uiRequest || result.error) throw new AcceptanceError('Invalid turn')
      const files = await requestJson(chat + '/files', token, { method: 'GET' }, 30_000, 'file_list')
      if (!Array.isArray(files)) throw new AcceptanceError('Invalid file list')
      return files.filter(item => item.kind === 'OUTPUT' && item.id && item.id !== uploaded.id)
    }
    async function download(item, filename) {
      if (!item?.id) throw new AcceptanceError(`Missing ${filename}`)
      const res = await fetch(chat + '/files/' + encodeURIComponent(item.id), {
        redirect: 'error', signal: AbortSignal.timeout(60_000), headers: { Authorization: `Bearer ${token}` },
      })
      if (!res.ok) throw new AcceptanceError(`Download failed for ${filename}`)
      const bytes = Buffer.from(await res.arrayBuffer())
      if (!bytes.length || bytes.length !== item.size || item.sha256 === fixtureSha ||
          createHash('sha256').update(bytes).digest('hex') !== item.sha256) {
        throw new AcceptanceError(`Download integrity failure for ${filename}`)
      }
      const local = path.join(tempDir, filename)
      await writeFile(local, bytes)
      return local
    }
    const first = await turn('使用 office-summary 按部门汇总并生成 Excel、Word 和 PPT', [uploaded.id])
    const output = ext => first.find(item => item.name.endsWith('.' + ext))
    const original = output('docx')
    const xlsx = await download(output('xlsx'), 'output.xlsx')
    const docx = await download(original, 'output.docx')
    const pptx = await download(output('pptx'), 'output.pptx')
    const second = await turn('使用 office-summary，在勾选的 Word 原稿末尾追加部门汇总附录，只生成同名 Word 新版本。',
      [uploaded.id, original.id])
    const revised = second.find(item => item.name === original.name && item.version === original.version + 1)
    if (!revised || revised.id === original.id || !second.some(item => item.id === original.id && item.sha256 === original.sha256)) {
      throw new AcceptanceError('Word version history is incomplete')
    }
    const updated = await download(revised, 'revised.docx')
    const counts = JSON.parse(runPy(['verify', xlsx, docx, pptx, updated]))
    console.log(`OK files=4 sheets=${counts.sheets} departments=${counts.departments} total=${counts.total} wordVersion=${revised.version} pptxSlides=${counts.pptxSlides}`)
  } finally { await rm(tempDir, { recursive: true, force: true }).catch(() => {}) }
}
if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  main().catch((error) => {
    console.error(error instanceof AcceptanceError ? error.message : 'Office acceptance failed')
    process.exitCode = 1
  })
}
