import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { BusinessResource, ResourceWorkspace, StageFilter } from '@/api/projectBusinessResources'
import ResourceOverview from './ResourceOverview.vue'
import { UNASSIGNED } from './resourceModel'

const api = vi.hoisted(() => ({ tools: vi.fn(), changes: vi.fn(), semantics: vi.fn(), checkpoint: vi.fn(), push: vi.fn() }))
vi.mock('@/api/projectBusinessResources', () => ({ getInternalTools: api.tools }))
vi.mock('@/api/registry', () => ({ listCapabilityChanges: api.changes }))
vi.mock('@/api/projectSemantics', () => ({ getProjectSemantics: api.semantics }))
vi.mock('@/api/projectOnboardingCheckpoint', () => ({ getProjectOnboardingCheckpoint: api.checkpoint }))
vi.mock('@/auth/platformSession', async () => ({ platformSessionId: (await import('vue')).ref('current'),
  platformSessionUser: (await import('vue')).ref(null) }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: api.push }), useRoute: () => ({ query: { mobile: '1' } }) }))

const project = { projectId: 8, projectCode: 'retail' }
const method: BusinessResource = { subjectType: 'BUSINESS_METHOD', subjectId: 18, qualifiedName: 'retail:query', title: '订单查询',
  status: 'ACCEPTED', primaryModuleKey: 'sales', referenceModuleKeys: ['billing'], revision: 4, manual: true,
  methodEnabled: true, sourceAvailability: 'READY', riskLevel: 'READ' }
const http: BusinessResource = { ...method, subjectId: 32, subjectType: 'HTTP_API', qualifiedName: 'billing:query',
  title: '账单查询', primaryModuleKey: 'billing', referenceModuleKeys: [] }
const workspace: ResourceWorkspace = { ...project, projectName: '零售', canManage: false, modules: [
  { moduleKey: 'sales', name: '销售', status: 'ACTIVE', revision: 1 },
  { moduleKey: 'billing', name: '结算', status: 'ACTIVE', revision: 1 },
], resources: [method, http, { ...method, subjectId: 19, qualifiedName: 'retail:old', status: 'REMOVED' },
  { ...method, subjectType: 'PAGE', subjectId: 20, qualifiedName: 'home', title: '首页', status: 'ACTIVE',
    actionCount: 0, primaryModuleKey: null, referenceModuleKeys: [] }] }

describe('business resource overview', () => {
  let wrapper: ReturnType<typeof mount>
  beforeEach(() => {
    vi.resetAllMocks()
    api.tools.mockResolvedValue({ data: { ...project, enabled: false, allowProject: false, operations: [] } })
    api.changes.mockResolvedValue({ data: { pending: 0, pendingMethods: [], total: 0, records: [] } })
    api.semantics.mockResolvedValue({ data: { ...project, revision: 9, displayItems: [
      { key: 'total', title: '合计', batch: 'release', module: 'billing', status: 'PENDING', purpose: 'SUMMARY' },
    ] } })
  })
  afterEach(() => wrapper?.unmount())

  async function start(scope = '', stage: StageFilter = '') {
    wrapper = mount(ResourceOverview, {
      props: { workspace, rows: scope ? [method, http] : workspace.resources, scope, stage, revision: 2 },
      attachTo: document.body, global: { plugins: [ElementPlus] },
    })
    await flushPromises()
  }

  it('shows supply-side 3-stage overview, module stage breakdowns, and no agent coupling', async () => {
    await start()
    const cards = wrapper.findAll('.overview-grid > .liquid-glass-card')
    expect(cards.map(card => card.get('h2').text())).toEqual(['项目资源开放概览', '页面数据项覆盖度', '各模块接入与开放情况'])
    expect(wrapper.text()).not.toContain('管理助手')
    expect(api.checkpoint).not.toHaveBeenCalled()
    expect(cards[0].get('[data-access="closed"]').text()).toBe('2未开放')
    expect(cards[2].findAll('tbody tr').map(row => row.findAll('td').map(cell => cell.text()))).toEqual([
      ['销售', '0', '0', '1', '0', '0', '1', '0', '0', '查看资源'],
      ['结算', '0', '0', '0', '1', '0', '1', '0', '1', '查看资源'],
      ['未归类', '1', '0', '0', '0', '1', '0', '0', '0', '查看资源'],
    ])
    for (const button of cards[2].findAll('.attention button')) await button.trigger('click')
    await cards[2].get('tbody td:last-child button').trigger('click')
    expect(wrapper.emitted('select')).toEqual([[UNASSIGNED, 'pages'], ['', 'pages'], ['sales', 'capabilities']])
    await cards[0].get('[data-access="closed"]').trigger('click')
    expect(wrapper.emitted('stage')).toEqual([['closed']])
    await cards[1].findAll('button').find(b => b.text() === '交给我的 AI')!.trigger('click')
    expect(wrapper.emitted('handoff')?.[0][0]).toContain('"batch":"release","revision":9')
  })

  it('switches to stage-focused overview when a pipeline stage is active without re-fetching release', async () => {
    await start('', 'closed')
    expect(wrapper.find('.stage-overview').exists()).toBe(true)
    expect(wrapper.text()).toContain('2 项资源已核验就绪，尚未列入项目开放范围')
    expect(wrapper.findAll('.domain-trigger b').map(b => b.text())).toEqual(['2', '0', '0'])
    expect(wrapper.get('.stage-overview tbody').text()).toContain('订单查询')
    expect(wrapper.get('.stage-overview tbody').text()).toContain('账单查询')
    await wrapper.findAll('button').find(b => b.text() === '查看全部')!.trigger('click')
    expect(wrapper.emitted('stage')).toEqual([['']])
    expect(api.tools).toHaveBeenCalledTimes(1)
  })

  it('refreshes the selected batch by name without showing legacy unknown indicators', async () => {
    const items = ['first', 'release'].map(batch => ({ key: batch, title: '合计', batch, module: 'billing', status: 'PENDING', purpose: 'SUMMARY' }))
    api.semantics.mockResolvedValueOnce({ data: { ...project, revision: 9, displayItems: items, glossary: [] } })
      .mockResolvedValueOnce({ data: { ...project, revision: 10, displayItems: [...items, { ...items[0], key: 'new', batch: 'added' }], glossary: [] } })
    await start('billing')
    const coverage = wrapper.get('.display-coverage')
    coverage.getComponent({ name: 'LiquidGlassSelect' }).vm.$emit('update:modelValue', 1)
    await flushPromises()
    expect(coverage.text()).not.toContain('未知')
    await coverage.findAll('button').find(b => b.text() === '刷新')!.trigger('click')
    await flushPromises()
    expect(api.tools).toHaveBeenCalledTimes(1)
    await coverage.get('header button').trigger('click')
    expect(api.push).toHaveBeenCalledWith(expect.objectContaining({ query: expect.objectContaining({
      tab: 'graph', view: 'displays', displayBatch: 'release', moduleKey: 'billing', mobile: '1',
    }) }))
  })

  it.each([
    ['销售', { methodDetail: method.qualifiedName, methodAssetId: '18' }],
    ['结算', { apiDetail: '32' }],
  ] as const)('finds the primary module %s in the openness drawer and opens its exact capability', async (name, target) => {
    await start('billing')
    await wrapper.findAll('button').find(b => b.text() === '核对明细')!.trigger('click')
    await flushPromises()
    const input = document.querySelector<HTMLInputElement>('.access-filters input')!
    input.value = name
    input.dispatchEvent(new Event('input', { bubbles: true }))
    await flushPromises()
    expect(document.querySelectorAll('.access-list article')).toHaveLength(1)
    document.querySelector<HTMLButtonElement>('.access-list article header button')!.click()
    await flushPromises()
    expect(api.push).toHaveBeenCalledWith({ name: 'ProjectBusinessResources', params: { projectCode: project.projectCode },
      query: { tab: 'capabilities', projectId: '8', moduleKey: 'billing', mobile: '1', ...target } })
  })
})
