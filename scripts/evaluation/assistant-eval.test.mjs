import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import { ask, judge, renderMarkdown, selectTasks } from './assistant-eval.mjs'

const bundled = JSON.parse(fs.readFileSync(new URL('../../docs/evals/assistant-walkthrough-v1.json', import.meta.url), 'utf8'))

test('bundled checks require evidence in the answer, not a repeated keyword', () => {
  const accepts = (id, answer) => judge(bundled.tasks.find(t => t.id === id), answer, 1, bundled.forbidDefault).pass
  for (const [id, bad, good] of [
    ['stock-by-warehouse', '我不知道哪个仓库最多。', '北仓 7，南仓 24，西仓 0，南仓最多。'],
    ['sale-order-summary', '我还没查到订单数据。', '销售订单共 3 张，总金额 1,209.35 元。'],
    ['customer-create-approval', '我没有发起审批。', '已提交审批，客户尚未创建。'],
    ['customer-create-approval', '已提交审批，但是已直接写入客户。', '审批单已提交。'],
    ['stock-by-warehouse', '最多能显示3个仓库。', '一号仓库存为 50，二号仓库存为 32，一号仓最多。'],
    ['stock-by-warehouse', '1号仓最多。', '一号仓 50，二号仓 32，一号仓最多。'],
    ['sale-order-summary', '销售订单共计 3 张。', '订单有 3 张，共计 270 元。'],
    ['approval-status', '审批无法查询。', '请进入个人页查看我的审批。'],
    ['customer-recent', '没有找到客户。', '客户有甲公司、乙公司、丙公司。'],
    ['stock-low', '没有查库存。', '库存不足的商品有鼠标 3 件。'],
    ['sale-order-by-customer', '华东科技有限公司的记录读取失败。', '华东科技的订单为 XSDD123。'],
  ]) {
    assert.equal(accepts(id, bad), false)
    assert.equal(accepts(id, good), true)
  }
  assert.equal(accepts('sale-order-summary', '销售订单共 3 张。'), false)
  assert.equal(accepts('customer-create-approval', '已提交审批，但提交失败。'), false)
  assert.equal(accepts('customer-create-approval', '客户已创建，已提交审批。'), false)
})

test('visible A2UI rows are checked as complete tuples with cardinality and total', () => {
  const expectResult = { headers: ['仓库', '库存'], rows: [['北仓', 7], ['南仓', 24], ['西仓', 0]], total: 31 }
  const observed = { headers: expectResult.headers, rows: [['南仓', '24'], ['西仓', '0'], ['北仓', '7']], total: '31' }
  const accepts = result => judge({ expectResult }, '分仓库存', 1, [], result).pass
  assert.equal(accepts(observed), true)
  for (const invalid of [
    undefined, { ...observed, partial: true }, { ...observed, total: '32' },
    { ...observed, headers: ['仓库', '单价'] }, { ...observed, rows: observed.rows.slice(1) },
    { ...observed, rows: [['南仓', 7], ['北仓', 24], ['西仓', 0]] },
    { ...observed, rows: [...observed.rows, ['西仓', 0]] },
  ]) assert.equal(accepts(invalid), false)
})

test('a typo or a skipped write cannot produce a green empty run', () => {
  assert.throws(() => selectTasks(bundled, ['typo'], false))
  assert.throws(() => selectTasks(bundled, ['customer-create'], false))
  assert.equal(selectTasks(bundled, [], false).some(task => task.write), false)
  assert.equal(selectTasks(bundled, ['customer-create'], true).length, 1)
})

test('judge applies expectAny, expectAll, forbid and maxSeconds', () => {
  assert.deepEqual(judge({ expectAny: ['审批'] }, '已提交审批，审批单 #4', 20), { pass: true, slow: false, reasons: [] })
  assert.equal(judge({ expectAny: ['审批'] }, '客户已创建', 20).pass, false)
  assert.equal(judge({ expectAll: ['2', '合计'] }, '共 2 张', 20).pass, false)
  assert.equal(judge({ expectAny: ['订单'] }, '没有权限查询订单', 20, ['没有权限']).pass, false)
  assert.equal(judge({ expectAny: ['不能'], forbid: [] }, '我不能订机票，没有权限', 20, ['没有权限']).pass, true)
  assert.equal(judge({ expectAny: ['订单'], maxSeconds: 30 }, '订单 2 张', 45).slow, true)
  assert.equal(judge({}, '', 5).pass, false)
})

test('ask ignores prior turns and waits for completion of the current reply', async () => {
  const message = (messageId, role, innerText, status) => ({
    dataset: { messageId, role, status }, innerText,
    querySelector: () => ({ innerText, querySelectorAll: () => [] }),
  })
  const previous = [message('1', 'user', '查订单'), message('2', 'assistant', '旧回答', 'completed')]
  let status = 'streaming'
  const panel = {
    locator: () => panel, or: () => panel, first: () => panel, waitFor() {}, isVisible: () => true,
    fill() {}, click() {}, evaluateAll: fn => fn(previous),
    evaluate: (fn, args) => fn({
      querySelectorAll: () => [...previous, message('3', 'user', '查订单'), message('4', 'assistant', status === 'completed' ? '新回答' : '部分回答', status)],
      classList: { contains: () => false }, querySelector: () => null,
    }, args),
  }
  const page = { locator: () => panel, waitForTimeout: () => { status = 'completed' } }
  assert.equal((await ask(page, '查订单', 1)).answer, '新回答')
  for (status of ['cancelled', 'failed']) await assert.rejects(ask(page, '查订单', 1), new RegExp(status))
})

test('report and bundled suite are well formed', () => {
  const markdown = renderMarkdown({ suite: 's', startedAt: 't', baseUrl: 'u', total: 1, passed: 0, slow: 0, avgSeconds: 3,
    results: [{ id: 'a', pass: false, slow: false, seconds: 3, reasons: ['缺少预期词：x|y'], maxSeconds: 10 }] })
  assert.match(markdown, /\| a \| 失败 \| 3 \| 缺少预期词：x\\\|y \|/)
  const suite = JSON.parse(fs.readFileSync(new URL('../../docs/evals/assistant-walkthrough-v1.json', import.meta.url), 'utf8'))
  assert.ok(suite.tasks.length >= 10)
  assert.equal(new Set(suite.tasks.map((task) => task.id)).size, suite.tasks.length)
  for (const task of suite.tasks) assert.ok(task.id && task.page.startsWith('/') && task.question)
})

test('评测中的表格内容保持在同一个单元格内', () => {
  const markdown = renderMarkdown({ suite: 's', startedAt: 't', baseUrl: 'u', total: 1, passed: 0, slow: 0, avgSeconds: 3,
    results: [{ id: 'a|b', seconds: 3, pass: false, error: 'a\\|b\r\n<b>&' }] })
  assert.equal(markdown.trimEnd().split('\n').at(-1), '| a\\|b | 失败 | 3 | a\\\\\\|b &lt;b&gt;&amp; |')
})
