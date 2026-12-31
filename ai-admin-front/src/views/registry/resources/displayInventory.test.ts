import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { describe, it, expect, vi } from 'vitest'
import type { DisplayItem, ProjectSemantics } from '@/api/projectSemantics'
import type { ResourceWorkspace } from '@/api/projectBusinessResources'
import { bindingKey, currentInventory, displayRelations, inventoryScope, inventoryStats, searchInventory, validInventory } from './displayInventory'
import DisplayCoverage from './DisplayCoverage.vue'
import DisplayExplorer from './DisplayExplorer.vue'
import DisplayImpact from './DisplayImpact.vue'
import { indexDisplayPaths } from './displayPath'
import DisplayReview from './DisplayReview.vue'

const api = vi.hoisted(() => ({ fetch: vi.fn(), update: vi.fn(), route: vi.fn(), references: vi.fn(), query: {} as Record<string, string> }))
vi.mock('@/api/projectSemantics', () => ({ getProjectSemantics: api.fetch, updateDisplayItems: api.update }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: api.route }), useRoute: () => ({ query: api.query }) }))
vi.mock('@/api/businessMethod', () => ({}))
vi.mock('@/api/httpApi', () => ({ getHttpApiReferences: api.references }))

const item: DisplayItem = { key: 'amount', title: '本月销售额', purpose: 'VALUE', pageKey: 'home', routePath: '/home',
  status: 'MAPPED', batch: 'release', sourceRevision: 'tag', module: 'sales', termKey: 'total', aggregation: '本期合计',
  bindings: [{ qualifiedName: 'demo:list', assetKind: 'BUSINESS_METHOD', path: 'data.amount', contractHash: 'a'.repeat(64),
    basisHash: 'b'.repeat(64), parameters: [{ name: 'period', source: 'TIME' }] }] }
const rows: DisplayItem[] = [item, { ...item, key: 'summary', title: '汇总', status: 'STALE' },
  { ...item, key: 'target', title: '目标', purpose: 'TARGET', status: 'CONFLICT', bindings: [{ ...item.bindings![0], path: 'data.goal' }] },
  { ...item, key: 'cost', title: '成本', termKey: 'cost', status: 'PENDING', bindings: [{ ...item.bindings![0], qualifiedName: 'demo:other' }] },
  { ...item, key: 'rate', title: '完成率', status: 'UNMAPPED', bindings: [] }]
const metadata = { projectId: 7, projectCode: 'demo', revision: 4 }
const overview: ProjectSemantics = { ...metadata, domains: [], objects: [], disputes: [], glossary: [{ term: '销售额', key: 'total', category: 'METRIC', aliases: ['到账金额'] }],
  cardCount: 1, lockedCardCount: 0, openDisputeCount: 0, displayItems: rows, registeredPages: [{ title: '首页', pageKey: 'home', routePattern: '/home' }] }
const workspace: ResourceWorkspace = { ...metadata, projectName: '示例', canManage: false, modules: [], resources: [] }

describe('display inventory', () => {
  it('keeps page targets and downgrades stale bindings when bound capability is removed', () => {
    const qualifiedName = 'demo:list'
    const scope: ResourceWorkspace = { ...workspace, resources: [{ subjectType: 'BUSINESS_METHOD', subjectId: 21,
      qualifiedName, title: '旧接口', status: 'REMOVED', manual: false, revision: 1, primaryModuleKey: null, referenceModuleKeys: [] }] }
    const dispute = { id: '1', title: '销售额', question: '统计范围', options: [], status: 'OPEN' as const, qualifiedNames: [qualifiedName] }
    const current = currentInventory({ ...overview, disputes: [dispute, { ...dispute, id: '2', qualifiedNames: [qualifiedName, 'demo:other'] }] }, scope)
    expect(current.disputes.map(d => d.qualifiedNames)).toEqual([['demo:other']])
    expect(inventoryStats(current.displayItems!, [])).toMatchObject({ total: 5, mapped: 0, percent: 0 })
    expect(searchInventory(current.displayItems!, qualifiedName, '', current)).toEqual([])
    expect(currentInventory(overview, workspace)).toBe(overview)
  })

  it('keeps batch, module, pending gaps and field identity separate for shared endpoints', () => {
    const all = [...rows, { ...item, key: 'old', batch: 'older' }, { ...item, key: 'other', module: 'customer' }]
    const selected = inventoryScope(all, 'sales', 'release')
    expect(selected).toHaveLength(5)
    expect(inventoryStats(selected, [{ moduleKey: 'a', name: '空模块' }])).toMatchObject({ percent: 20, total: 5,
      pending: 4, metrics: 2, conflicts: 1, stale: 1, unassessed: ['空模块'] })
    expect(inventoryStats([], []).percent).toBeNull()
    expect([...displayRelations(selected, []).byField.get(bindingKey(item.bindings![0]))!].map(i => i.key)).toEqual(['amount', 'summary'])
    expect(searchInventory(selected, '到账金额', 'GAP', overview).map(i => i.key)).toEqual(['summary', 'target', 'rate'])
    expect(searchInventory(selected, 'data.goal', '', overview)).toEqual([rows[2]])
  })

  it('rejects partial inventories, stale reverse indexes, and duplicate keys', () => {
    expect(validInventory(overview, 'demo', 7)).toBe(true)
    expect(validInventory({ ...overview, displayItems: [item, item] }, 'demo', 7)).toBe(false)
    expect(validInventory({ ...overview, displayIndex: { projectId: 7, revision: 2, byField: {}, byTerm: {}, byCapability: {} } }, 'demo', 7)).toBe(false)
    expect(validInventory({ ...overview, displayCoverage: { total: 10, mapped: 1, conflicts: 1, stale: 1, distinctMetrics: 2 } }, 'demo', 7)).toBe(false)
  })

  it('keeps the reverse index precise at the maximum inventory size', () => {
    const large = Array.from({ length: 5000 }, (_, index) => ({ ...item, key: 'item-' + index,
      bindings: [{ ...item.bindings![0], path: 'data.values.' + index % 1000 }] }))
    const relations = displayRelations(large, [])
    expect(relations.byField.size).toBe(1000)
    expect(relations.byField.get(bindingKey(large[150].bindings[0]))?.size).toBe(5)
    expect(inventoryStats(large, []).mapped).toBe(5000)
  })

  it('shows exact field links, changes direction, keeps zoom across focus and preserves read-only controls', async () => {
    const wrapper = mount(DisplayExplorer, { props: { overview, workspace, scope: 'sales', keyword: '' }, global: { plugins: [ElementPlus] } })
    const click = (label: string) => wrapper.findAll('button').find(b => b.text() === label)!.trigger('click')
    expect(wrapper.findAll('.node')).toHaveLength(5)
    await wrapper.get('.node.field').trigger('click')
    expect(wrapper.text()).toContain('时间条件')
    expect(wrapper.text()).not.toContain('核对与修订')
    await wrapper.get('[aria-label="放大关系图"]').trigger('click')
    await wrapper.setProps({ focus: true })
    expect(wrapper.get('[aria-label="重置缩放"]').text()).toBe('110%')
    expect(wrapper.get('.detail').text()).toContain('返回字段详情')
    const event = new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true })
    document.dispatchEvent(event)
    await flushPromises()
    expect(event.defaultPrevented).toBe(true)
    expect(wrapper.find('.detail').exists()).toBe(false)
    await click('影响分析')
    expect(wrapper.findAll('.affected')).toHaveLength(2)
    await click('同能力')
    expect(wrapper.findAll('.affected')).toHaveLength(3)
    await click('同词条')
    expect(wrapper.findAll('.affected')).toHaveLength(4)
    await click('同页面')
    expect(wrapper.findAll('.affected')).toHaveLength(5)
    await wrapper.findAll('.affected')[1].trigger('click')
    expect(wrapper.get('.pending').text()).toContain('已失效')
    await wrapper.setProps({ keyword: 'data.goal' })
    await click('页面数据项列表')
    expect(wrapper.findAll('tbody tr')).toHaveLength(1)
    await click('查看关系图')
    expect(wrapper.get('.pending').text()).toContain('证据冲突')
    wrapper.unmount()
  })

  it('filters display items by active top stage and emits clearStage', async () => {
    const openResource = {
      subjectType: 'BUSINESS_METHOD' as const, subjectId: 21, qualifiedName: 'demo:list', title: '销售统计',
      status: 'ACCEPTED', manual: false, revision: 1, primaryModuleKey: 'sales', referenceModuleKeys: [],
      stage: 'OPEN' as const, stageLabel: '已开放',
    }
    const wrapper = mount(DisplayExplorer, {
      props: { overview, workspace: { ...workspace, resources: [openResource] }, scope: 'sales', stage: 'open' },
      global: { plugins: [ElementPlus] },
    })
    expect(wrapper.text()).toContain('阶段筛选：已开放（1 个页面数据项）')
    expect(wrapper.get('.node.item').text()).toContain('本月销售额')
    await wrapper.get('.stage-filter-bar button').trigger('click')
    expect(wrapper.emitted('clearStage')).toHaveLength(1)
    wrapper.unmount()
  })

  it('uses the selected module and batch for all graph hops, preserves term and display keys, and never silently replaces a missing target', async () => {
    api.query = { displayKey: 'target', termKey: 'total', displayBatch: 'release', displayStatus: 'GAP', view: 'displays' }
    const wrapper = mount(DisplayExplorer, { props: { overview, workspace, scope: 'sales' }, global: { plugins: [ElementPlus] } })
    api.query = {}
    expect(wrapper.get('tr.highlight').text()).toContain('目标')
    expect(wrapper.findAll('tbody tr')).toHaveLength(3)
    await wrapper.get('tr.highlight button').trigger('click')
    await wrapper.get('.node.term').trigger('click')
    await wrapper.get('.detail-btns button').trigger('click')
    expect(wrapper.emitted('term')).toEqual([['total']])
    await wrapper.setProps({ scope: 'other' })
    expect(wrapper.find('.node').exists()).toBe(false)
    wrapper.unmount()
    api.query = { displayKey: 'missing' }
    const missing = mount(DisplayExplorer, { props: { overview, workspace, scope: 'sales' }, global: { plugins: [ElementPlus] } })
    api.query = {}
    expect(missing.text()).toContain('找不到指定')
    expect(missing.find('.node').exists()).toBe(false)
    await missing.get('.zero button').trigger('click')
    expect(missing.get('.node.item').text()).toContain('本月销售额')
    missing.unmount()
  })

  it('distinguishes glossary units from change values and does not infer a term from a matching title', async () => {
    const displays: DisplayItem[] = [
      { ...item, purpose: 'MOM', unit: '个百分点' },
      { ...item, key: 'without', title: '销售额', termKey: undefined, bindings: [], status: 'STATIC', pageKey: undefined, routePath: undefined },
    ]
    const wrapper = mount(DisplayExplorer, { props: { overview: { ...overview, displayItems: displays,
      glossary: [{ ...overview.glossary[0], unit: '%' }] }, workspace: { ...workspace, canManage: true }, scope: 'sales' },
      global: { plugins: [ElementPlus] } })
    expect(wrapper.get('.node.term small').text()).toBe('单位 · %')
    expect(wrapper.get('.node.item small').text()).toBe('单位 · 个百分点')
    await wrapper.get('.bottom button').trigger('click')
    expect(wrapper.emitted('edit')?.[0]).toEqual([displays[0]])
    await wrapper.get('[aria-label="下一个页面数据项"]').trigger('click')
    expect(wrapper.findAll('.node')).toHaveLength(1)
    expect(wrapper.find('.node.term').exists()).toBe(false)
    await wrapper.get('.node.item').trigger('click')
    expect(wrapper.get('.detail').text()).toContain('未关联')
    wrapper.unmount()
  })

  it('keeps multiple fields distinct from same-name API bindings and treats ambiguous page routes as unresolved', () => {
    const binding = item.bindings![0]
    const second = { ...binding, path: 'data.goal' }
    const both = { ...item, bindings: [binding, second] }
    const apiRow = { ...item, key: 'api', bindings: [{ ...binding, assetKind: 'HTTP_API' as const }] }
    const ambiguous = { ...item, key: 'unknown', pageKey: undefined }
    const paths = indexDisplayPaths([both, apiRow, ambiguous, rows[2]], { ...overview, registeredPages: [
      ...overview.registeredPages!, { pageKey: 'other', routePattern: '/home', title: '其他页面' }] }, [])
    expect(paths.related(both, second).field?.size).toBe(2)
    expect(paths.related(both, binding).field?.has(apiRow)).toBe(false)
    expect(paths.related(both, binding).cap?.has(apiRow)).toBe(false)
    expect(paths.related(ambiguous, binding).page).toBeUndefined()
    expect(paths.path(ambiguous).pageWarning).toContain('多个页面')
  })

  it('selects a different field and navigates only to the exact capability from the current directory', async () => {
    const row = { ...item, bindings: [item.bindings![0], rows[2].bindings![0]] }
    const resource = { subjectType: 'BUSINESS_METHOD' as const, subjectId: 21, qualifiedName: 'demo:list',
      title: '销售统计', status: 'ACCEPTED', manual: false, revision: 1, primaryModuleKey: 'sales', referenceModuleKeys: [] }
    const wrapper = mount(DisplayExplorer, { props: { overview: { ...overview, displayItems: [row, rows[2]] },
      workspace: { ...workspace, resources: [resource] }, scope: 'sales' }, global: { plugins: [ElementPlus] } })
    expect(wrapper.get('.node.field').text()).toContain('data.amount')
    wrapper.get('.field-picker').getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 1)
    await flushPromises()
    expect(wrapper.get('.node.field').text()).toContain('data.goal')
    await wrapper.get('.node.cap').trigger('click')
    expect(wrapper.get('.detail').text()).toContain('销售统计')
    await wrapper.get('.detail-btns button').trigger('click')
    expect(wrapper.emitted('jump')).toEqual([[resource]])
    wrapper.unmount()
  })

  it('discards late usage evidence when the inspected capability changes', async () => {
    let release!: (response: unknown) => void
    api.references.mockReturnValueOnce(new Promise(resolve => { release = resolve }))
    const resource = { subjectType: 'HTTP_API' as const, subjectId: 17, qualifiedName: 'demo:stock',
      title: '库存', status: 'ACCEPTED', manual: false, revision: 1, primaryModuleKey: null, referenceModuleKeys: [] }
    const wrapper = mount(DisplayImpact, { props: { ...metadata, resource }, global: { plugins: [ElementPlus] } })
    await wrapper.get('button').trigger('click')
    expect(api.references).toHaveBeenCalledWith(17)
    await wrapper.setProps({ resource: { ...resource, subjectId: 18, qualifiedName: 'demo:order' } })
    release({ data: { references: [{ name: '库存助手', kind: 'AGENT', id: 1 }] } })
    await flushPromises()
    expect(wrapper.text()).not.toContain('库存助手')
    expect(wrapper.text()).toContain('查看可能受影响')
    wrapper.unmount()
  })

  it('drops stale responses on project switch and computes live three-stage coverage without offline file uploads', async () => {
    let release!: (data: unknown) => void
    api.fetch.mockReturnValueOnce(new Promise(resolve => { release = resolve })).mockResolvedValueOnce({ data: overview })
    const openResource = {
      subjectType: 'BUSINESS_METHOD' as const, subjectId: 21, qualifiedName: 'demo:list', title: '销售统计',
      status: 'ACCEPTED', manual: false, revision: 1, primaryModuleKey: 'sales', referenceModuleKeys: [],
      stage: 'OPEN' as const, stageLabel: '已开放',
    }
    const wrapper = mount(DisplayCoverage, {
      props: { ...metadata, projectId: 11, projectCode: 'other', modules: [], scope: 'sales', workspace: { ...workspace, resources: [openResource] } },
      global: { plugins: [ElementPlus] },
    })
    await wrapper.setProps(metadata)
    await flushPromises()
    release({ data: { projectId: 11, projectCode: 'other', revision: 99 } })
    await flushPromises()
    expect(wrapper.get('.pending b').text()).toBe('4 / 5')
    expect(wrapper.get('.mapped b').text()).toBe('1 / 5')
    expect(wrapper.get('.open b').text()).toBe('1 / 5')
    expect(wrapper.text()).toContain('已盘点 5 项 · 关联 1 个词条')
    expect(wrapper.find('input[type=file]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('未知')
    await wrapper.findAll('button').find(button => button.text().includes('缺口'))!.trigger('click')
    expect(api.route).toHaveBeenCalledWith(expect.objectContaining({ query: expect.objectContaining({
      tab: 'graph', view: 'displays', moduleKey: 'sales', displayStatus: 'GAP', displayBatch: 'release' }) }))
    wrapper.unmount()
  })

  it('keeps the onboarding batch pinned and links to only that inventory', async () => {
    api.fetch.mockResolvedValueOnce({ data: { ...overview, displayItems: [...rows, { ...item, key: 'older', batch: 'old' }] } })
    const wrapper = mount(DisplayCoverage, { props: { ...metadata, modules: [], batch: 'release' }, global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(wrapper.text()).toContain('本批页面数据项')
    expect(wrapper.get('.mapped b').text()).toBe('1 / 5')
    expect(wrapper.get('.terms b').text()).toBe('1')
    expect(wrapper.find('input[type=file]').exists()).toBe(false)
    await wrapper.get('header button').trigger('click')
    expect(api.route).toHaveBeenLastCalledWith(expect.objectContaining({ query: expect.objectContaining({
      tab: 'graph', view: 'displays', displayBatch: 'release', displayStatus: undefined }) }))
    wrapper.unmount()
  })

  it('previews changes under the current revision, discards obsolete confirmation and never auto-saves', async () => {
    api.update.mockReset()
    api.update.mockResolvedValue({ data: { revision: 4, changed: true, updatedDisplayKeys: ['amount'],
      displayItems: [{ ...item, humanLocked: true }] } })
    const wrapper = mount(DisplayReview, { props: { overview, item, scope: 'sales', blocked: false },
      global: { plugins: [ElementPlus], stubs: { AppDrawer: { template: '<main><slot /><slot name="footer" /></main>' } } } })
    await wrapper.findAll('button').find(button => button.text() === '预览人工锁定')!.trigger('click')
    await flushPromises()
    expect(api.update).toHaveBeenCalledWith('demo', 4, [{ key: 'amount', humanLocked: true }], true)
    expect(wrapper.text()).toContain('确认保存')
    await wrapper.setProps({ overview: { ...overview, revision: 5 } })
    expect(wrapper.text()).not.toContain('确认保存')
    expect(api.update).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('submits the exact preview once and offers a fresh reverse preview against the read-back revision', async () => {
    api.update.mockReset()
    const locked = { ...item, humanLocked: true }
    api.update.mockResolvedValueOnce({ data: { revision: 4, changed: true, updatedDisplayKeys: ['amount'], displayItems: [locked] } })
      .mockResolvedValueOnce({ data: { revision: 5, changed: true, updatedDisplayKeys: ['amount'] } })
      .mockResolvedValueOnce({ data: { revision: 5, changed: true, updatedDisplayKeys: ['amount'], displayItems: [item] } })
    const wrapper = mount(DisplayReview, { props: { overview, item, scope: 'sales', blocked: false },
      global: { plugins: [ElementPlus], stubs: { AppDrawer: { template: '<main><slot /><slot name="footer" /></main>' } } } })
    const click = async (label: string) => {
      await wrapper.findAll('button').find(button => button.text() === label)!.trigger('click')
      await flushPromises()
    }
    await click('预览人工锁定')
    await click('确认保存')
    expect(api.update).toHaveBeenNthCalledWith(2, 'demo', 4, [{ key: 'amount', humanLocked: true }], false)
    expect(wrapper.emitted('refresh')).toHaveLength(1)
    await wrapper.setProps({ overview: { ...overview, revision: 5, displayItems: [locked] } })
    await click('预览撤销上次变更')
    expect(api.update).toHaveBeenNthCalledWith(3, 'demo', 5, [{ key: 'amount', humanLocked: false }], true)
    expect(wrapper.text()).toContain('确认保存')
    wrapper.unmount()
  })
})
