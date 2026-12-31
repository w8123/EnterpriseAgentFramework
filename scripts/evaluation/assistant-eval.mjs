#!/usr/bin/env node
// 内嵌助手自动评测：在业务系统页面里向助手提问，检查回答并记录耗时。
//
//   node scripts/evaluation/assistant-eval.mjs                        # 默认跳过标记为写入的任务
//   node scripts/evaluation/assistant-eval.mjs --include-writes       # 仅在可写的隔离环境使用
//   node scripts/evaluation/assistant-eval.mjs --only sale-order,stock # 只跑 id 里包含 sale-order 或 stock 的任务（逗号分隔）
//   node scripts/evaluation/assistant-eval.mjs --suite path/to.json --out report-dir
//
// 环境变量：
//   EVAL_BASE_URL   业务系统地址，默认 http://localhost:48080（一键体验里的芋道）
//   EVAL_USERNAME / EVAL_PASSWORD   登录账号；不填则直接点登录页的「登录」（演示环境已预填）
//   EVAL_TIMEOUT    单个问题最长等待秒数，默认 180
//
// 判定规则（任务里可写）：
//   expectAny  回答里至少出现其中一个词
//   expectAll  回答里必须全部出现
//   forbid     回答里不能出现（不写则用套件的 forbidDefault）
//   expectPatterns / rejectPatterns 逐项要求或拒绝正则表达式
//   expectResult 核对单个完整的 A2UI 表格或图表，按行匹配，保留重复项
//   maxSeconds 超过算「慢」，但不算失败
// 结果写到 <out>/report.json 和 <out>/report.md，每个任务一张截图。全部通过退出码 0，否则 1。
//
// 需要 Node.js 和 Playwright（require('playwright') 可用）。每个任务会真实调用模型，注意 token 消耗。

import fs from 'node:fs'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..')

function option(name, fallback) {
  const index = process.argv.indexOf(name)
  return index > 0 && process.argv[index + 1] ? process.argv[index + 1] : fallback
}

/** 纯函数，便于单测：按任务规则判定一条回答。 */
export function judge(task, answer, seconds, forbidDefault = [], result) {
  const text = String(answer || '')
  const reasons = []
  if (!text.trim()) reasons.push('没有回答')
  const any = task.expectAny || []
  if (any.length && !any.some((word) => text.includes(word))) reasons.push(`没有出现任何一个预期词：${any.join(' / ')}`)
  for (const word of task.expectAll || []) if (!text.includes(word)) reasons.push(`缺少预期词：${word}`)
  for (const word of task.forbid || forbidDefault) if (text.includes(word)) reasons.push(`出现了不应出现的词：${word}`)
  for (const pattern of task.expectPatterns || []) {
    if (!new RegExp(pattern, 'u').test(text)) reasons.push('缺少必要的回答内容：' + pattern)
  }
  for (const pattern of task.rejectPatterns || []) {
    if (new RegExp(pattern, 'u').test(text)) reasons.push('回答包含冲突信息：' + pattern)
  }
  const expected = task.expectResult
  if (expected) {
    const rows = values => JSON.stringify(values.map(row => JSON.stringify(row.map(String))).sort())
    if (!result || result.partial) reasons.push('未取得唯一且完整的 A2UI 结果')
    else {
      if (expected.title != null && expected.title !== result.title) reasons.push('结果标题或查询条件不符')
      if (JSON.stringify(expected.headers) !== JSON.stringify(result.headers)) reasons.push('结果列或顺序不符')
      if (rows(expected.rows) !== rows(result.rows)) reasons.push('结果行、数量或对应关系不符')
      if (expected.total != null && String(expected.total) !== result.total) reasons.push('合计不符')
    }
  }
  return { pass: reasons.length === 0, slow: !!task.maxSeconds && seconds > task.maxSeconds, reasons }
}

function markdownCell(value) {
  return String(value).replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;')
    .replaceAll('\\', '\\\\').replaceAll('|', '\\|').replace(/[\r\n]+/g, ' ')
}

export function renderMarkdown(report) {
  const lines = [`# 助手评测报告：${report.suite}`, '',
    `- 时间：${report.startedAt}`, `- 地址：${report.baseUrl}`,
    `- 通过：${report.passed} / ${report.total}（${report.total ? Math.round(report.passed * 100 / report.total) : 0}%）`,
    `- 平均耗时：${report.avgSeconds} 秒，超过预期时间的有 ${report.slow} 个`, '',
    '| 任务 | 结果 | 耗时（秒） | 说明 |', '|---|---|---|---|']
  for (const row of report.results) {
    const note = row.error || row.reasons.join('；') || (row.slow ? `超过预期的 ${row.maxSeconds} 秒` : '')
    lines.push(`| ${markdownCell(row.id)} | ${row.pass ? '通过' : '失败'}${row.slow && row.pass ? '（慢）' : ''} | ${row.seconds} | ${markdownCell(note)} |`)
  }
  return lines.join('\n') + '\n'
}

async function login(page, baseUrl) {
  await page.goto(baseUrl + '/login', { waitUntil: 'networkidle', timeout: 60000 })
  if (process.env.EVAL_USERNAME) {
    await page.getByPlaceholder(/用户名|账号/).first().fill(process.env.EVAL_USERNAME)
    await page.getByPlaceholder(/密码/).first().fill(process.env.EVAL_PASSWORD || '')
  }
  await page.click('button:has-text("登录")')
  await page.waitForURL((url) => !url.toString().includes('/login'), { timeout: 30000 })
}

export async function ask(page, question, timeoutSeconds) {
  // Playwright locators also traverse the SDK's open shadow root. An ancestor's
  // innerText includes old turns, status labels and buttons, none of which are answers.
  const panel = page.locator('[data-reachai-part="conversation"]:visible')
  const launcher = page.locator('[data-reachai-part="launcher"]:visible')
  await panel.or(launcher).first().waitFor()
  if (!await panel.isVisible()) await launcher.click()
  const composer = panel.locator('[data-reachai-part="composer"]')
  const box = composer.locator('textarea')
  await box.fill(question)
  const previous = await panel.locator('[data-message-id]').evaluateAll(items => items.map(item => item.dataset.messageId))
  const started = Date.now()
  await composer.locator('button[type="submit"]').click()
  while (Date.now() - started < timeoutSeconds * 1000) {
    const turn = await panel.evaluate((root, { previous, question }) => {
      const messages = Array.from(root.querySelectorAll('[data-message-id]'))
      const user = messages.findLastIndex(el => el.dataset.role === 'user' && !previous.includes(el.dataset.messageId))
      if (user < 0 || messages[user].innerText.trim() !== question.trim()) return
      const reply = messages.slice(user + 1).findLast(el => el.dataset.role === 'assistant' && !previous.includes(el.dataset.messageId))
      if (reply && ['failed', 'cancelled'].includes(reply.dataset.status)) return { error: reply.dataset.status }
      if (root.querySelector('.reachai-conversation__error')) return { error: '会话异常' }
      if (!reply || reply.dataset.status !== 'completed' || root.classList.contains('is-busy')) return
      const body = reply.querySelector('.reachai-message__body')
      if (!body) return { error: '缺少回答正文' }
      const tables = body.querySelectorAll('[data-reachai-part="result-table"]')
      const answer = body.innerText.trim()
      if (tables.length !== 1) return { answer }
      const table = tables[0]
      const chart = table.querySelector('figure')
      const contents = (element, selector) => Array.from(element.querySelectorAll(selector), el => el.innerText.trim())
      const headers = chart ? contents(chart, 'figcaption > span').reverse()
        : Array.from(table.querySelectorAll('thead th'), th => th.getAttribute('aria-label'))
      if (chart) headers[0] = headers[0].replace(/ · \d+ 条.*$/u, '')
      const rows = chart
        ? Array.from(chart.querySelectorAll('button'), el => contents(el, 'span, strong'))
        : Array.from(table.querySelectorAll('tbody tr'), el => contents(el, 'td'))
      const title = table.closest('[data-reachai-part="a2ui-card"]')?.getAttribute('aria-label')
      return { answer, result: { title, view: chart ? 'chart' : 'table', headers, rows, total: table.querySelector('.reachai-results__value')?.innerText.trim(),
        partial: Boolean(table.querySelector('.reachai-results__pager, .reachai-results__matches')) } }
    }, { previous, question })
    if (turn?.error) throw new Error('本轮未完成：' + turn.error)
    if (turn) return { ...turn, seconds: Math.round((Date.now() - started) / 1000) }
    await page.waitForTimeout(250)
  }
  throw new Error('等待本轮回答完成超时')
}

async function main() {
  const require = createRequire(import.meta.url)
  const startedAt = new Date().toISOString()
  const suitePath = path.resolve(option('--suite', path.join(repoRoot, 'docs/evals/assistant-walkthrough-v1.json')))
  const suite = JSON.parse(fs.readFileSync(suitePath, 'utf8'))
  const outDir = path.resolve(option('--out', path.join(repoRoot, 'eval-reports', new Date().toISOString().replace(/[:.]/g, '-'))))
  const baseUrl = (process.env.EVAL_BASE_URL || 'http://localhost:48080').replace(/\/+$/, '')
  const timeoutSeconds = Number(process.env.EVAL_TIMEOUT || 180)
  const stamp = new Date().toISOString().slice(5, 16).replace(/[-T:]/g, '')
  const only = option('--only', '')
  const wanted = only ? only.split(',').map((item) => item.trim()).filter(Boolean) : []
  const tasks = selectTasks(suite, wanted, process.argv.includes('--include-writes'))
  const { chromium } = require('playwright')
  fs.mkdirSync(outDir, { recursive: true })

  const browser = await chromium.launch({ channel: process.env.EVAL_BROWSER || undefined })
  const results = []
  try {
    for (const task of tasks) {
      const question = task.question.replaceAll('{{stamp}}', stamp)
      // 每个任务用新的浏览器上下文，等于一次新会话，任务之间互不影响
      const context = await browser.newContext({ viewport: { width: 1440, height: 900 } })
      const page = await context.newPage()
      const row = { id: task.id, question, maxSeconds: task.maxSeconds || null, seconds: 0, pass: false, slow: false, reasons: [], answer: '' }
      try {
        await login(page, baseUrl)
        await page.goto(baseUrl + task.page, { waitUntil: 'networkidle', timeout: 60000 })
        await page.waitForTimeout(2500)
        const turn = await ask(page, question, timeoutSeconds)
        Object.assign(row, turn, judge(task, turn.answer, turn.seconds, suite.forbidDefault || [], turn.result))
        await page.screenshot({ path: path.join(outDir, `${task.id}.png`) })
      } catch (error) {
        row.pass = false
        row.error = error instanceof Error ? error.message.split('\n')[0] : String(error)
        row.reasons = ['执行出错']
      } finally {
        await context.close()
      }
      results.push(row)
      // 每跑完一个任务就落盘，进程中途被停也能保留已完成的结果
      fs.writeFileSync(path.join(outDir, 'partial.jsonl'), results.map((item) => JSON.stringify(item)).join('\n') + '\n')
      console.log(`${row.pass ? 'PASS' : 'FAIL'} ${row.id} ${row.seconds}s ${row.error || row.reasons.join('；')}`)
    }
  } finally {
    await browser.close()
  }
  const passed = results.filter((row) => row.pass).length
  const report = {
    suite: suite.name, startedAt, baseUrl, total: results.length, passed,
    slow: results.filter((row) => row.slow).length,
    avgSeconds: results.length ? Math.round(results.reduce((sum, row) => sum + row.seconds, 0) / results.length) : 0,
    results,
  }
  fs.writeFileSync(path.join(outDir, 'report.json'), JSON.stringify(report, null, 2))
  fs.writeFileSync(path.join(outDir, 'report.md'), renderMarkdown(report))
  console.log(`\n通过 ${passed} / ${results.length}，平均 ${report.avgSeconds} 秒。报告：${path.join(outDir, 'report.md')}`)
  process.exit(passed === results.length ? 0 : 1)
}

export function selectTasks(suite, wanted, includeWrites) {
  const matches = suite.tasks.filter(task => !wanted.length || wanted.some(item => task.id.includes(item)))
  const tasks = matches.filter(task => includeWrites || !task.write)
  if (!tasks.length) throw new Error('没有匹配的可执行任务。标记为写入的任务需显式添加 --include-writes')
  return tasks
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch((error) => { console.error(error); process.exit(2) })
}
