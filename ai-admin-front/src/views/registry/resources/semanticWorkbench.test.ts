import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus from 'element-plus'
import type { BusinessResource, ResourceWorkspace } from '@/api/projectBusinessResources'
import type { ProjectSemantics } from '@/api/projectSemantics'
import { indexDirectory } from './semanticDirectory'
import { semanticWorkbench } from './semanticWorkbench'
import ResourceSemantics from './ResourceSemantics.vue'

const getProjectSemantics = vi.hoisted(() => vi.fn())
vi.mock('@/api/projectSemantics', () => ({ getProjectSemantics }))
vi.mock('./DisplayExplorer.vue', () => ({ default: { name: 'DisplayExplorer', emits: ['term', 'all'],
  template: '<div class="explorer" />' } }))

const source: BusinessResource = { subjectId: 1, subjectType: 'BUSINESS_METHOD', qualifiedName: 'shop:stock',
  primaryModuleKey: 'goods', referenceModuleKeys: [], revision: 1, status: 'ACCEPTED', manual: true, title: '货品查询' }
const workspace: ResourceWorkspace = { projectCode: 'shop', projectId: 1, canManage: false, projectName: '商品',
  resources: [source], modules: [] }
const overview: ProjectSemantics = {
  projectCode: 'shop', projectId: 1, revision: 3, domains: [], disputes: [], cardCount: 0, lockedCardCount: 0, openDisputeCount: 0,
  glossary: [
    { key: 'stock', term: '库存', category: 'METRIC', unit: '箱' },
    { key: 'stockStatus', term: '库存状态', category: 'STATUS' },
    { key: 'adjust', term: '换算', category: 'RULE', objectKeys: ['item'] },
    { key: 'size', term: '尺寸', category: 'DIMENSION' },
  ],
  objects: [{ key: 'item', name: '商品', identifiers: [] }],
  displayItems: [
    { key: 'available', title: '可用量', purpose: 'VALUE', module: 'goods', termKey: 'stock', status: 'PENDING',
      bindings: [{ path: 'data.count', assetKind: 'BUSINESS_METHOD', qualifiedName: source.qualifiedName }] },
    { key: 'stock', title: '库存', purpose: 'VALUE', status: 'STATIC', module: 'goods' },
    { key: 'other', title: '其他模块存量', purpose: 'VALUE', status: 'PENDING', module: 'other', termKey: 'stock' },
  ],
}

describe('业务语义工作区', () => {
  it('项目共享词条按实际类型分类，口径规则可以按单位或适用范围查找', () => {
    const { rows } = semanticWorkbench(overview, workspace.resources, 'goods')
    expect(rows('dictionary', '').map(row => row.kind)).toEqual(['指标', '状态', '规则', '维度'])
    expect(rows('rules', '箱').map(row => row.key)).toEqual(['stock'])
    expect(rows('rules', '商品').map(row => row.key)).toEqual(['adjust'])
  })
  it('没有能力语义卡也能查找来源；词条只关联当前范围显式登记的页面数据项', () => {
    const { rows } = semanticWorkbench(overview, workspace.resources, 'goods', undefined, true)
    expect(rows('dictionary', '')[0].displays?.map(item => item.key)).toEqual(['available'])
    expect(rows('topics', '货品查询')[0].sources).toEqual([source])
    expect(rows('topics', '').map(row => row.key)).toEqual(['display:available', 'display:stock'])
  })
  it('目录修订不一致时保留项目词典并停止展示关联', () => {
    const directory = indexDirectory(workspace.resources, { revision: 2, cards: new Map() })
    const { rows } = semanticWorkbench(overview, workspace.resources, 'goods', directory, true)
    expect(rows('dictionary', '')[0].displays).toEqual([])
    expect(rows('topics', '')).toEqual([])
  })
  it('待处理和已裁决的分歧分开显示，支持按裁决结果查找历史记录', () => {
    const dispute = { id: '1', title: '库存口径', question: '扣减冻结数量吗？', options: [{ key: 'yes', label: '扣减' }] }
    const { rows } = semanticWorkbench({ ...overview, disputes: [
      { ...dispute, status: 'OPEN' },
      { ...dispute, id: '2', status: 'RESOLVED', selectedOption: 'yes', resolutionNote: '仅计算可用数量' },
    ] }, workspace.resources, '')
    expect(rows('issues', '').map(row => row.key)).toEqual(['dispute:1'])
    expect(rows('issues', '可用数量', true)).toMatchObject([{ key: 'dispute:2', summary: '扣减 · 仅计算可用数量' }])
  })
  it('从图谱按精确词条键定位，在词典和数据项可分别返回相应图谱', async () => {
    getProjectSemantics.mockResolvedValue({ data: overview })
    const router = createRouter({ history: createMemoryHistory(), routes: [
      { name: 'ProjectBusinessResources', path: '/:projectCode', component: ResourceSemantics },
    ] })
    await router.push('/shop?tab=graph&moduleKey=goods')
    const wrapper = mount(ResourceSemantics, { props: { workspace, graph: true, scope: 'goods', loading: false, directoryError: '' },
      global: { plugins: [router, ElementPlus] } })
    try {
      await flushPromises()
      expect(wrapper.emitted('shared')).toEqual([[false]])
      expect(wrapper.find('.knowledge').exists()).toBe(false)
      wrapper.getComponent({ name: 'DisplayExplorer' }).vm.$emit('term', 'stock')
      await flushPromises()
      expect(router.currentRoute.value.query).toEqual({ tab: 'semantics', termKey: 'stock', moduleKey: 'goods' })
      await wrapper.setProps({ graph: false })
      await flushPromises()
      expect(wrapper.emitted('shared')).toEqual([[false], [true]])
      expect(wrapper.findAll('tbody tr')).toHaveLength(1)
      expect(wrapper.get('.semantic-side').text()).toContain('可用量')
      await wrapper.get('.row-actions button').trigger('click')
      await flushPromises()
      expect(router.currentRoute.value.query).toEqual({ tab: 'graph', termKey: 'stock', moduleKey: 'goods' })
      await wrapper.get('.semantic-side dd.topic-links button').trigger('click')
      await flushPromises()
      expect(router.currentRoute.value.query).toEqual({ tab: 'graph', displayKey: 'available', moduleKey: 'goods' })
    } finally { wrapper.unmount() }
  })
})
