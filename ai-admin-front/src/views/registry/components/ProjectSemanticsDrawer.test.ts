import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import type { GlossaryEntry, ProjectSemantics } from '@/api/projectSemantics'
import ProjectSemanticsDrawer from './ProjectSemanticsDrawer.vue'

const api = vi.hoisted(() => ({
  getSemanticCards: vi.fn(), saveProjectGlossary: vi.fn(), resolveSemanticDispute: vi.fn(),
}))
vi.mock('@/api/projectSemantics', () => api)
vi.mock('@/auth/platformSession', async () => ({ platformSessionId: (await import('vue')).ref('session') }))

const sample: ProjectSemantics = {
  projectCode: 'shop', projectId: 32, revision: 3, cardCount: 12, lockedCardCount: 1, openDisputeCount: 1,
  objects: [], registeredPages: [],
  domains: [{ key: 'trains', name: '运输管理', status: 'UNCONNECTED', pageRoutes: ['/trains'] }],
  glossary: [{ key: 'network', term: '线网', aliases: ['全部线路'], category: 'DIMENSION', codeMapping: { WIRING: '线网' } }],
  disputes: [{ id: 'day', title: '截止日期', question: '当天的订单也算吗？', status: 'OPEN', recommendedOption: 'no',
    options: [{ key: 'yes', label: '算当天', effect: '包含未结算订单' }, { key: 'no', label: '只算昨天以前' }] }],
}
let wrapper: ReturnType<typeof mount>
let state: ProjectSemantics
async function openSection(initialSection: 'dictionary' | 'rules' | 'disputes', initialTermKey?: string, canWrite = true) {
  state.glossary.push(
    { key: 'income', term: '营收', category: 'METRIC', definition: '不含补贴' },
    { key: 'income.calc', term: '营收计算', category: 'RULE', definition: '扣除退款' },
    { key: 'state', term: '上线状态', category: 'STATUS' },
  )
  wrapper = mount(ProjectSemanticsDrawer, { props: {
    overview: state, canWrite, refreshing: false, refreshError: '', initialSection, initialTermKey,
  }, attachTo: document.body, global: { plugins: [ElementPlus] } })
  await flushPromises()
}
function button(label: string) {
  return [...document.querySelectorAll('button')].find(item => item.textContent?.trim() === label || item.getAttribute('aria-label') === label)
}
async function click(label: string) {
  button(label)!.click()
  await flushPromises()
}
function type(label: string, value: string) {
  const field = document.querySelector<HTMLInputElement>(`[aria-label="${label}"]`)!
  field.value = value
  field.dispatchEvent(new Event('input', { bubbles: true }))
}
beforeEach(() => {
  vi.resetAllMocks()
  state = structuredClone(sample)
  api.saveProjectGlossary.mockResolvedValue({ data: { changed: true } })
})
afterEach(() => { wrapper?.unmount(); document.body.innerHTML = '' })

describe('project business semantics drawer', () => {
  it('opens metrics and rules in the same glossary and saves each new type with a lock', async () => {
    await openSection('rules')
    expect(document.querySelector('#tab-dictionary')?.getAttribute('aria-selected')).toBe('true')
    expect(document.body.textContent).toContain('业务口径与计算规则 · 2')
    expect(document.body.textContent).toContain('不含补贴')
    expect(document.body.textContent).toContain('扣除退款')
    expect(document.body.textContent).not.toContain('线网')
    expect(document.body.textContent).not.toContain('上线状态')
    expect(button('新增领域')).toBeUndefined()
    for (const [label, category] of [['指标', 'METRIC'], ['规则', 'RULE']]) {
      await click('新增' + label)
      type('名称', '新' + label)
      type('唯一标识', category)
      await click('保存并锁定词条')
      expect(api.saveProjectGlossary).toHaveBeenLastCalledWith('shop', {
        glossary: [expect.objectContaining({ term: '新' + label, key: category, category, humanLocked: true })],
      })
    }
  })

  it('locates only the requested term by key and keeps dictionary edits scoped to that entry', async () => {
    await openSection('dictionary', 'income')
    expect(document.querySelector('#tab-dictionary')?.getAttribute('aria-selected')).toBe('true')
    expect(document.body.textContent).toContain('不含补贴')
    expect(document.body.textContent).not.toContain('扣除退款')
    expect(document.body.textContent).not.toContain('运输管理')
    await click('编辑词条 营收')
    type('名称', '本月营收')
    await click('保存并锁定词条')
    expect(api.saveProjectGlossary).toHaveBeenCalledWith('shop', { glossary: [
      expect.objectContaining({ key: 'income', term: '本月营收', category: 'METRIC', definition: '不含补贴', humanLocked: true }),
    ] })
    await click('查看完整词典')
    expect(document.body.textContent).toContain('扣除退款')
    expect(document.body.textContent).toContain('运输管理')
  })

  it('keeps structured metric values, targets and sources when renaming a metric', async () => {
    state.objects = [{ key: 'order', name: '订单', identifiers: [{ key: 'id', name: '订单编号' }] }]
    const metric: GlossaryEntry = { key: 'returns', term: '退货率', category: 'METRIC', unit: '%', objectKeys: ['order'],
      measureKind: 'RATIO', changeMode: 'PERCENTAGE_POINT', polarity: 'LOWER_BETTER', targetTermKey: 'returnsGoal',
      evidence: [{ path: 'Returns.java', symbol: 'ratio', lines: [7, 15] }] }
    state.glossary.push(metric, { key: 'returnsGoal', term: '目标退货率', category: 'METRIC' })
    await openSection('rules', 'returns')
    for (const label of ['单位 %', '比率', '百分点差', '越低越好', '适用于订单', '目标指标 目标退货率', 'Returns.java']) {
      expect(document.body.textContent).toContain(label)
    }
    await click('编辑词条 退货率')
    type('名称', '订单退货率')
    await click('保存并锁定词条')
    expect(api.saveProjectGlossary).toHaveBeenCalledWith('shop', { glossary: [
      expect.objectContaining({ ...metric, term: '订单退货率', humanLocked: true }),
    ] })
  })

  it('keeps the rules view readable when a previously linked key disappears', async () => {
    await openSection('rules', 'missing', false)
    expect(document.body.textContent).toContain('未找到匹配词条')
    await click('查看全部指标与规则')
    expect(document.body.textContent).toContain('扣除退款')
    expect(button('编辑词条 营收')).toBeUndefined()
    expect(button('新增指标')).toBeUndefined()
    expect(button('新增规则')).toBeUndefined()
  })

  it('keeps an unsaved rule when the user cancels a drawer close', async () => {
    await openSection('rules', 'income.calc')
    await click('编辑词条 营收计算')
    type('名称', '净收入计算')
    await flushPromises()
    document.querySelector<HTMLButtonElement>('.app-drawer .el-drawer__close-btn')!.click()
    await flushPromises()
    await click('继续编辑')
    expect(document.querySelector<HTMLInputElement>('[aria-label="名称"]')?.value).toBe('净收入计算')
    expect(api.saveProjectGlossary).not.toHaveBeenCalled()
    expect(wrapper.emitted('close')).toBeUndefined()
  })

  it('opens resolved disputes on request even with no open questions', async () => {
    state.openDisputeCount = 0
    Object.assign(state.disputes[0], { status: 'RESOLVED', selectedOption: 'yes' })
    await openSection('disputes')
    expect(document.querySelector('#tab-disputes')?.getAttribute('aria-selected')).toBe('true')
    expect(document.body.textContent).toContain('已裁决 · 1')
  })

  it('shows the suspended scope but never preselects it for a card update when resolving', async () => {
    state.disputes[0].qualifiedNames = ['shop:list', 'shop:daily']
    await openSection('disputes')
    expect(document.body.textContent).toContain('已暂停自动绑定的能力（2）')
    expect(document.body.textContent).toContain('shop:list、shop:daily')
    expect(document.querySelector('#tab-disputes')?.getAttribute('aria-selected')).toBe('true')
    expect(document.body.textContent).toContain('包含未结算订单')
    expect(button('确认裁决')!.disabled).toBe(true)
    document.querySelector<HTMLInputElement>('input[type="radio"][value="yes"]')!.click()
    type('裁决说明', '以当天零点为准')
    await flushPromises()
    api.resolveSemanticDispute.mockResolvedValueOnce({
      data: { ...state.disputes[0], status: 'RESOLVED', selectedOption: 'yes', resolutionNote: '以当天零点为准' },
    })
    await click('确认裁决')
    expect(api.resolveSemanticDispute).toHaveBeenCalledWith('shop', 'day',
      { selectedOption: 'yes', resolutionNote: '以当天零点为准', expectedRevision: 3 })
    expect(wrapper.emitted('refresh')).toHaveLength(1)
  })

  it('previews and explicitly confirms selected changes without writing locked or unrelated items', async () => {
    api.getSemanticCards.mockResolvedValue({ data: { ...sample, total: 2, page: 1, pageSize: 12, cards: [
      { qualifiedName: 'shop:list', summary: '订单列表', humanLocked: false },
      { qualifiedName: 'shop:locked', summary: '历史', humanLocked: true },
    ] } })
    await openSection('disputes')
    document.querySelector<HTMLInputElement>('input[type="radio"][value="yes"]')!.click()
    await flushPromises()
    expect(document.body.textContent).toContain('仅记录本次裁决')
    expect(api.getSemanticCards).not.toHaveBeenCalled()
    await click('联动词典与能力（可选）')
    await vi.waitFor(() => expect(document.body.textContent).toContain('shop:list'))
    const input = document.querySelector<HTMLInputElement>('input[aria-label="联动词条"]')!
    input.closest<HTMLElement>('.el-select__wrapper')!.click()
    await flushPromises()
    const entry = [...document.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(node =>
      node.textContent?.includes('营收 · income'))!
    entry.click()
    await flushPromises()
    const checks = document.querySelectorAll<HTMLInputElement>('.el-checkbox-group input')
    expect(checks[1].disabled).toBe(true)
    checks[0].click()
    await flushPromises()
    expect(document.body.textContent).toContain('原定义　不含补贴')
    expect(document.body.textContent).toContain('写入内容　包含未结算订单')
    expect(button('确认裁决')?.disabled).toBe(true)
    document.querySelector<HTMLInputElement>('.preview input')!.click()
    await flushPromises()
    expect(button('确认裁决')?.disabled).toBe(false)
    type('裁决说明', '含今天')
    await flushPromises()
    expect(button('确认裁决')?.disabled).toBe(true)
    document.querySelector<HTMLInputElement>('.preview input')!.click()
    await flushPromises()
    api.resolveSemanticDispute.mockResolvedValue({ data: { id: 'day', status: 'RESOLVED', selectedOption: 'yes' } })
    await click('确认裁决')
    expect(api.resolveSemanticDispute).toHaveBeenCalledWith('shop', 'day', {
      selectedOption: 'yes', resolutionNote: '含今天', expectedRevision: 3, qualifiedNames: ['shop:list'],
      glossaryEntry: { key: 'income', term: '营收', definition: '含今天', category: 'METRIC', humanLocked: true },
    })
  })

  it('defaults to the dictionary when there are no open questions and only patches the edited row', async () => {
    state.disputes = []
    state.openDisputeCount = 0
    await openSection('dictionary')
    expect(document.querySelector('#tab-dictionary')?.getAttribute('aria-selected')).toBe('true')
    expect(document.body.textContent).toContain('线网 = WIRING')
    expect(document.body.textContent).toContain('未接入数据源')
    await click('编辑领域 运输管理')
    type('名称', '线路管理')
    await click('保存领域')
    expect(api.saveProjectGlossary).toHaveBeenCalledWith('shop', { domains: [{ ...state.domains[0], name: '线路管理' }] })
    await click('编辑词条 线网')
    type('业务含义 1', '整张线网')
    state.glossary[0].humanLocked = true
    await click('保存并锁定词条')
    expect(api.saveProjectGlossary).toHaveBeenLastCalledWith('shop', { glossary: [{
      ...state.glossary[0], codeMapping: { WIRING: '整张线网' }, humanLocked: true,
    }] })
    await click('解锁词条 线网')
    expect(api.saveProjectGlossary).toHaveBeenLastCalledWith('shop', { glossary: [{ ...state.glossary[0], humanLocked: false }] })
  })

  it('keeps the drawer readable without exposing writes to a reader', async () => {
    await openSection('disputes', undefined, false)
    expect(document.body.textContent).toContain('当天的订单也算吗')
    expect(button('确认裁决')).toBeUndefined()
    expect(button('新增领域')).toBeUndefined()
    expect(button('编辑词条 线网')).toBeUndefined()
  })
})
