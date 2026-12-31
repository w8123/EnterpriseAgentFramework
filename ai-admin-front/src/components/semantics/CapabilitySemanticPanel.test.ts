import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import type { SemanticCard } from '@/api/projectSemantics'
import CapabilitySemanticPanel from './CapabilitySemanticPanel.vue'

const api = vi.hoisted(() => ({ getSemanticCards: vi.fn(), saveSemanticCard: vi.fn() }))
vi.mock('@/api/projectSemantics', () => api)
vi.mock('@/auth/platformSession', async () => ({ platformSessionId: (await import('vue')).ref('session') }))

const owner = { qualifiedName: 'shop:orders', assetKind: 'BUSINESS_METHOD' as const }
const card: SemanticCard = {
  ...owner, domainKey: 'orders', summary: '净订单量', revision: 7,
  coveredMetrics: ['订单数', '单量'],
  argHints: [{ name: 'status', required: false, fixedValue: 0, codeMap: { '0': '正常' } }],
  fieldSemantics: [{ path: 'items.net', unit: '笔', note: '不含取消' }],
  pageLocations: [{ pageKey: 'list', breadcrumb: ['交易', '订单'], routePath: '/orders', cardTitle: '趋势' }],
  evidence: [{ repo: 'erp', path: 'Order.java', lines: [7, 9] }, '订单页'], caveats: ['只返回前十项'],
}
function response(cards: SemanticCard[], projectCode = 'shop') {
  return { data: { cards, projectCode, domains: [{ key: 'orders', name: '交易', status: 'CONNECTED' }] } }
}
let wrapper: ReturnType<typeof mount>
async function start(canWrite = true) {
  wrapper = mount(CapabilitySemanticPanel, { props: { projectCode: 'shop', ...owner, canWrite },
    global: { plugins: [ElementPlus] } })
  await flushPromises()
}
async function click(text: string) {
  const button = wrapper.findAll('button').find(item => item.text() === text)!
  await button.trigger('click')
  await flushPromises()
}
beforeEach(() => {
  vi.resetAllMocks()
  api.getSemanticCards.mockResolvedValue(response([card]))
  api.saveSemanticCard.mockResolvedValue({ data: { updatedCards: 1 } })
})
afterEach(() => wrapper?.unmount())

describe('capability semantic editor', () => {
  const reference = { object: 'product', identifier: 'id' }
  const linked: SemanticCard = {
    ...owner, accepts: [{ ...reference, parameter: 'ids', multiple: true, evidence: ['Stock.java'] },
      { ...reference, parameter: 'query.name', evidence: ['Item.java'] }],
    provides: [{ ...reference, path: 'items[].bizId', whenField: 'bizType', whenValue: 0, labelPath: 'name', evidence: ['Order.ts'] }],
    ioContractHash: 'a'.repeat(64), usages: [{
      key: 'open', title: '待处理订单', aliases: ['未完成'], fixedArgs: { state: 0, closed: false }, requiredArgs: ['query.name'],
      accepts: [{ ...reference, identifier: 'name', parameter: 'query.name', relation: 'SCOPED_LINK', condition: '仅当前门店' }],
      provides: [{ ...reference, path: 'data.id', whenField: 'cancelled', whenValue: false }], evidence: ['Page.vue'],
    }],
  }
  it('shows verified input, output, usage and field meanings and preserves their scope on summary edits', async () => {
    const fieldSemantics = [{ path: 'stock.total', object: 'product', granularity: '每个仓库', note: '不含冻结数量' }]
    const data = { ...response([{ ...linked, fieldSemantics }]).data,
      objects: [{ key: 'product', name: '商品', identifiers: [{ key: 'id', name: '内码' }, { key: 'name', name: '商品名称' }] }],
      disputes: [{ status: 'OPEN', qualifiedNames: [owner.qualifiedName] }] }
    api.getSemanticCards.mockResolvedValue({ data })
    await start()
    for (const label of ['输入参数', 'ids', '数组', '商品 · 内码', 'items[].bizId', 'bizType=0', '候选名称取自 name',
      '每个仓库', '不含冻结数量', '暂停自动绑定']) expect(wrapper.text()).toContain(label)
    const usage = wrapper.get('.usage').text()
    for (const label of ['待处理订单', '未完成', '固定条件', 'state=0', 'closed=false', '待补参数', 'query.name',
      '局部关联', '覆盖同名输入', '仅当前门店', '商品 · 商品名称', 'data.id', 'cancelled=false']) expect(usage).toContain(label)
    expect(usage).not.toContain('items[].bizId')
    await click('编辑语义')
    await wrapper.get('textarea[aria-label="业务摘要"]').setValue('按仓库查询')
    await click('保存并锁定')
    const saved = api.saveSemanticCard.mock.calls[0][1]
    expect(saved).toMatchObject({ ...owner, fieldSemantics, summary: '按仓库查询', humanLocked: true })
    for (const key of ['usages', 'accepts', 'provides', 'ioContractHash', 'objects']) expect(saved).not.toHaveProperty(key)
    expect(wrapper.text()).toContain('待处理订单')
  })

  it('shows metric links even without card termKeys and retains all field paths and evidence on edits', async () => {
    const fields: SemanticCard['fieldSemantics'] = [{
      path: 'data.items[].rate', termKey: 'rate', timeGrain: 'MONTH', timeScope: 'PERIOD',
      timePath: 'month', timeArg: 'body.yearMonth', labelPath: 'shop.name', scopePath: 'shop.id', reasonPath: 'analysis.reason',
      evidence: [{ path: 'Fulfillment.java', symbol: 'byStore', lines: [8, 17] }],
    }, { path: 'data.total', label: '合计' }]
    api.getSemanticCards.mockResolvedValue({ data: { ...response([{ ...owner, fieldSemantics: fields }]).data,
      glossary: [{ key: 'rate', term: '履约率', category: 'METRIC', changeMode: 'PERCENTAGE_POINT', measureKind: 'RATIO' }],
    } })
    await start()
    for (const text of ['指标 履约率', '百分点差', '比率', '按月', '当期', '时间入参 body.yearMonth', '同行时间 month',
      '同行名称 shop.name', '同行标识 shop.id', '同行原因 analysis.reason', 'Fulfillment.java · byStore · 8,17']) expect(wrapper.text()).toContain(text)
    await click('编辑语义')
    expect(wrapper.text()).toContain('时间入参 body.yearMonth')
    await wrapper.get('textarea[aria-label="业务摘要"]').setValue('门店履约统计')
    await click('保存并锁定')
    const saved = api.saveSemanticCard.mock.calls[0][1]
    expect(saved.fieldSemantics).toEqual(fields)
    expect(saved.termKeys).toEqual([])
  })

  it.each(['usages', 'accepts', 'provides'] as const)('locks a card with only %s without resubmitting bindings', async key => {
    api.getSemanticCards.mockResolvedValue(response([{ ...owner, [key]: linked[key] }]))
    await start()
    await click('编辑语义')
    await click('保存并锁定')
    expect(api.saveSemanticCard).toHaveBeenCalledWith('shop', expect.objectContaining({ ...owner, humanLocked: true }))
    expect(api.saveSemanticCard.mock.calls[0][1]).not.toHaveProperty(key)
    expect(wrapper.text()).not.toContain('请至少填写')
  })

  it('keeps typed evidence and zero codes on a human edit and unlocks without overwriting the data', async () => {
    await start()
    for (const value of ['交易 → 订单', '净订单量', '单量', '正常 = 0', '不含取消', '只返回前十项', 'Order.java']) {
      expect(wrapper.text()).toContain(value)
    }
    await click('在页面管理中查看')
    expect(wrapper.emitted('navigate')?.[0]).toEqual([{ name: 'ProjectBusinessResources', params: { projectCode: 'shop' }, query: { tab: 'pages', pageKey: 'list' } }])
    await click('编辑语义')
    await wrapper.get('textarea[aria-label="业务摘要"]').setValue('成交口径')
    await wrapper.get('input[aria-label="业务含义 1"]').setValue('已支付')
    api.getSemanticCards.mockResolvedValueOnce(response([{ ...card, summary: '成交口径', humanLocked: true }]))
    await click('保存并锁定')
    expect(api.saveSemanticCard).toHaveBeenCalledWith('shop', expect.objectContaining({
      ...owner, summary: '成交口径', humanLocked: true, domainKey: 'orders', domainName: '交易',
      argHints: [{ name: 'status', required: false, fixedValue: 0, codeMap: { '0': '已支付' } }],
      coveredMetrics: card.coveredMetrics, fieldSemantics: card.fieldSemantics, evidence: card.evidence,
      pageLocations: card.pageLocations, caveats: card.caveats,
    }))
    expect(wrapper.text()).toContain('人工已锁定（AI 重扫不覆盖）')
    expect(wrapper.emitted('dirty-change')?.slice(-1)[0]).toEqual([false])
    await click('解锁')
    expect(api.saveSemanticCard).toHaveBeenLastCalledWith('shop', { ...owner, humanLocked: false })
    expect(wrapper.text()).toContain('AI 可更新')
  })

  it('uses registered page and glossary metadata without copying them into the saved card', async () => {
    const linked = { ...card, termKeys: ['paid'], argHints: [{ name: 'state', termKey: 'paid' }],
      pageLocations: [...card.pageLocations!, { routePath: '/outside', operationGuide: '打开报表' }] }
    api.getSemanticCards.mockResolvedValueOnce({ data: {
      ...response([linked]).data, registeredPages: [{ pageKey: 'list', title: '订单管理', routePattern: '/v2' }],
      glossary: [{ key: 'paid', term: '已付款', aliases: ['支付完成'], codeMapping: { PAID: '付款成功' } }],
    } })
    await start()
    for (const value of ['订单管理', '/v2', '页面路由已变化', '付款成功 = PAID', '支付完成', '打开报表']) {
      expect(wrapper.text()).toContain(value)
    }
    await click('编辑语义')
    await click('保存并锁定')
    expect(api.saveSemanticCard).toHaveBeenCalledWith('shop', expect.objectContaining({
      termKeys: ['paid'], argHints: [{ name: 'state', termKey: 'paid' }],
      pageLocations: [{ pageKey: 'list', breadcrumb: ['交易', '订单'], cardTitle: '趋势' },
        { routePath: '/outside', operationGuide: '打开报表' }],
    }))
  })

  it('creates a card, keeps the draft on incomplete fields and on a rejected write', async () => {
    api.getSemanticCards.mockResolvedValueOnce(response([]))
    await start()
    await click('添加语义')
    await click('添加字段')
    await click('保存并锁定')
    expect(wrapper.text()).toContain('请填写返回字段路径')
    expect(api.saveSemanticCard).not.toHaveBeenCalled()
    await wrapper.get('input[aria-label="字段路径"]').setValue('totals.amount')
    await wrapper.get('textarea[aria-label="覆盖指标与俗称"]').setValue('订单额\n支付额')
    api.saveSemanticCard.mockRejectedValueOnce({ response: { status: 403 } })
    await click('保存并锁定')
    expect(wrapper.text()).toContain('无权')
    expect(api.saveSemanticCard).toHaveBeenCalledWith('shop', expect.objectContaining({
      ...owner, humanLocked: true, fieldSemantics: [{ path: 'totals.amount' }], coveredMetrics: ['订单额', '支付额'],
    }))
    expect((wrapper.get('input[aria-label="字段路径"]').element as HTMLInputElement).value).toBe('totals.amount')
    await wrapper.setProps({ canWrite: false })
    await click('保存并锁定')
    expect(api.saveSemanticCard).toHaveBeenCalledTimes(1)
  })

  it('hides editing for readers and recovers from a failed read', async () => {
    api.getSemanticCards.mockRejectedValueOnce(new Error('unavailable'))
    await start(false)
    expect(wrapper.text()).toContain('读取失败')
    await click('重试')
    expect(wrapper.text()).toContain('净订单量')
    expect(wrapper.text()).not.toContain('编辑语义')
    expect(wrapper.text()).toContain('只读')
  })

  it('discards stale results when switching projects and kinds', async () => {
    let finish!: (data: unknown) => void
    api.getSemanticCards.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
    await start()
    const next = { qualifiedName: 'other:count', assetKind: 'HTTP_API' as const }
    api.getSemanticCards.mockResolvedValueOnce(response([{ ...next, summary: '库存统计' }], 'other'))
    await wrapper.setProps({ projectCode: 'other', ...next })
    await flushPromises()
    expect(api.getSemanticCards).toHaveBeenCalledTimes(2)
    finish(response([card]))
    await flushPromises()
    expect(wrapper.text()).toContain('库存统计')
    expect(wrapper.text()).not.toContain('净订单量')
  })
})
