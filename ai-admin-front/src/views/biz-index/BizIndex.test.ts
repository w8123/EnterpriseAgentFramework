import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus from 'element-plus'
import { ref } from 'vue'
import * as api from '@/api/bizIndex'
import type { BizIndex, BizIndexStats } from '@/types/bizIndex'
import BizIndexList from '../BizIndexList.vue'
import BizIndexDetail from '../BizIndexDetail.vue'
import { useRegistryProjectWorkbench } from '../registry/composables/useRegistryProjectWorkbench'
import { emptyField } from './indexModel'

const grants = vi.hoisted(() => ({ write: true }))
vi.mock('@/api/bizIndex', () => ({
  getBizIndexList: vi.fn(), getBizIndexDetail: vi.fn(), getBizIndexStats: vi.fn(),
  getBizIndexFailures: vi.fn(), retryBizIndex: vi.fn(), bizIndexRebuild: vi.fn(), bizIndexSearch: vi.fn(),
  updateBizIndex: vi.fn(), deleteBizIndex: vi.fn(), createBizIndex: vi.fn(),
}))
vi.mock('@/api/scanProject', () => ({ getScanProjects: vi.fn() }))
const getModelInstances = vi.hoisted(() => vi.fn().mockResolvedValue({ data: [] }))
vi.mock('@/api/model', () => ({ getModelInstances }))
vi.mock('@/auth/platformSession', () => ({
  platformSessionId: { value: 'session' },
  platformSessionUser: { get value() {
    return {
      permissions: ['knowledge:read', 'model:read'],
      permissionGrants: [...(grants.write ? ['knowledge:write'] : []), 'knowledge:read'].map(permissionCode =>
        ({ permissionCode, scopeType: 'PROJECT', scopeValue: 'erp' })),
    }
  } },
}))

const index: BizIndex = {
  id: 1, projectCode: 'erp', tenantId: 'cn', indexCode: 'items', indexName: '物料检索', sourceSystem: 'stock',
  fieldSchema: JSON.stringify({ fields: [{ ...emptyField(), name: 'name', label: '名称', semantic: true, filterable: true }] }),
  textTemplate: '名称 {name}', status: 'ACTIVE', recordCount: 2, embeddingModelInstanceId: 'emb',
  sdkWriteEnabled: true, sdkSearchEnabled: false, updateTime: '2026-04-01', createTime: '2026-04-01',
}
const stats: BizIndexStats = {
  status: 'ACTIVE', indexCode: 'items', indexName: '物料检索', recordCount: 2, readyCount: 1, pendingCount: 0,
  failedCount: 1, totalVectorCount: 1, deletedCount: 0, lastSyncAt: null, searchCount: 0,
  avgCostMs: 0, rebuildReadyCount: 0, rebuildFailedCount: 0,
}
let wrapper: ReturnType<typeof mount>
const detail = '/biz-index/items?projectCode=erp&tenantId=cn'
async function render(url: string) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/biz-index', name: 'BizIndexList', component: BizIndexList },
      { path: '/biz-index/:code', name: 'BizIndexDetail', component: BizIndexDetail },
    ],
  })
  await router.push(url)
  await router.isReady()
  wrapper = mount({ template: '<router-view />' }, {
    global: { plugins: [router, ElementPlus], stubs: {
      LiquidGlassLayer: true, AiHandoffButton: true, ModelSelectEmptyState: true,
      AppDialog: { props: ['modelValue'], template: '<section v-if="modelValue"><slot name="header" title-id="title" title-class="title" /><slot /><slot name="footer" /></section>' },
    } },
  })
  await flushPromises()
  return router
}
async function click(label: string) {
  const button = wrapper.findAll('button').find(b => b.text() === label)
  expect(button, label).toBeDefined()
  await button!.trigger('click')
  await flushPromises()
}
async function editorStep(step: number) {
  await wrapper.findAll('.steps button')[step - 1].trigger('click')
  await flushPromises()
}
async function selectEmbeddingModel() {
  const choose = wrapper.findAllComponents({ name: 'ElSelect' }).find(c => c.attributes('aria-label') === '向量模型'
    || c.find('input[aria-label="向量模型"]').exists())
  choose!.vm.$emit('update:modelValue', 'emb')
  await flushPromises()
}
async function toggleAccess(index: number) {
  if (wrapper.find('.expand[aria-expanded="false"]').exists()) await click('高级设置')
  const box = wrapper.findAll<HTMLInputElement>('.advanced input[type=checkbox]')[index]
  await box.setValue(!box.element.checked)
  await flushPromises()
}
beforeEach(() => {
  vi.clearAllMocks()
  grants.write = true
  vi.mocked(api.getBizIndexDetail).mockResolvedValue({ data: index } as never)
  vi.mocked(api.getBizIndexStats).mockResolvedValue({ data: stats } as never)
  vi.mocked(api.getBizIndexList).mockResolvedValue({ data: [
    index, { ...index, indexName: '其他项目', indexCode: 'other', projectCode: 'other' },
    { ...index, indexName: '其他租户', indexCode: 'other_tenant', tenantId: 'us' },
  ] } as never)
  vi.mocked(api.getBizIndexFailures).mockResolvedValue({ data: [{ bizId: 'M-1', revision: 2, message: '向量服务不可用' }] } as never)
})
afterEach(() => wrapper?.unmount())

describe('项目业务数据索引工作台', () => {
  it('入口位于项目资源，撤销读取权限后移除', () => {
    const canReadIndexes = ref(true)
    const goBizIndexes = vi.fn()
    const { workbenchGroups } = useRegistryProjectWorkbench({
      isSdkBackedProject: ref(true),
      goBusinessResources: vi.fn(), goCapability: vi.fn(), goSdkAccessWizard: vi.fn(), goWorkflowList: vi.fn(),
      goBizIndexes, canReadIndexes,
    })
    const entry = () => workbenchGroups.value.find(g => g.title === '项目资源')?.items.find(i => i.title === '业务数据索引')
    entry()?.action()
    expect(goBizIndexes).toHaveBeenCalledOnce()
    canReadIndexes.value = false
    expect(entry()).toBeUndefined()
  })

  it('项目和租户范围在列表重置后保留，切换到无权项目后清空旧列表', async () => {
    const router = await render('/biz-index?projectCode=erp&tenantId=cn')
    await wrapper.get('[aria-label="重置筛选"]').trigger('click')
    expect(wrapper.text()).toContain('物料检索')
    expect(wrapper.text()).not.toMatch(/其他项目|其他租户/)
    await router.push('/biz-index?projectCode=other')
    await flushPromises()
    expect(wrapper.text()).not.toContain('物料检索')
    expect(wrapper.text()).toContain('无法查看业务数据索引')
    expect(api.getBizIndexList).toHaveBeenCalledOnce()
  })

  it('概览显示有权读取的模型名称，保留实例标识供核对', async () => {
    getModelInstances.mockResolvedValueOnce({ data: [
      { id: 'emb', name: '中文向量检索', modelType: 'EMBEDDING', status: 'ACTIVE' },
    ] })
    await render(detail)
    expect(wrapper.get('dd[title="emb"]').text()).toContain('中文向量检索')
    expect(getModelInstances).toHaveBeenCalledOnce()
  })

  it('详情归属不匹配时不加载统计、失败记录或检索数据', async () => {
    await render(detail.replace('cn', 'us') + '&tab=sync')
    expect(wrapper.text()).toContain('不匹配')
    expect(wrapper.text()).not.toContain('物料检索')
    expect(api.getBizIndexStats).not.toHaveBeenCalled()
    expect(api.getBizIndexFailures).not.toHaveBeenCalled()
  })

  it('切换项目后丢弃迟到的详情响应', async () => {
    let finish!: (reply: never) => void
    vi.mocked(api.getBizIndexDetail).mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    const router = await render(detail)
    await router.push(detail.replace('erp', 'other'))
    finish({ data: index } as never)
    await flushPromises()
    expect(wrapper.text()).not.toContain('物料检索')
    expect(wrapper.text()).toContain('无法查看索引')
    expect(api.getBizIndexStats).not.toHaveBeenCalled()
  })

  it('统计失败保留索引配置，不将服务错误显示成零条记录', async () => {
    vi.mocked(api.getBizIndexStats).mockRejectedValueOnce(new Error('统计服务超时'))
    await render(detail)
    expect(wrapper.text()).toContain('统计服务超时')
    expect(wrapper.text()).not.toContain('暂无同步记录')
    await click('重试')
    expect(wrapper.text()).toContain('可检索 1')
  })

  it('只读授权允许查看失败原因，隐藏编辑、删除与重试', async () => {
    grants.write = false
    await render(detail + '&tab=sync')
    expect(wrapper.text()).toContain('向量服务不可用')
    expect(wrapper.text()).not.toMatch(/编辑索引|删除索引|重试|重建索引/)
  })

  it('重试只发送选择的失败 ID，回执不冒充同步完成', async () => {
    vi.mocked(api.retryBizIndex).mockResolvedValueOnce({ data: { accepted: 1 } } as never)
    await render(detail + '&tab=sync')
    await click('重试')
    expect(api.retryBizIndex).toHaveBeenCalledWith('items', ['M-1'])
    expect(wrapper.text()).toContain('已接受 1 / 1 条重试请求')
    expect(api.getBizIndexFailures).toHaveBeenCalledTimes(2)
  })

  it('发送类型化过滤条件与检索模式，结果含匹配依据，修改条件清除旧结果', async () => {
    vi.mocked(api.bizIndexSearch).mockResolvedValueOnce({ data: {
      total: 1, costMs: 22, results: [{ bizId: 'M-7', score: 0.7, matchSource: 'KEYWORD', matchContent: '精密轴承' }],
    } } as never)
    await render(detail + '&tab=test')
    const input = wrapper.get('input[aria-label="检索内容"]')
    await input.setValue('轴承')
    await click('添加过滤条件')
    await wrapper.get('input[aria-label="过滤值 1"]').setValue('精密轴承')
    await click('检索')
    expect(api.bizIndexSearch).toHaveBeenCalledWith('items', expect.objectContaining({
      query: '轴承', mode: 'HYBRID', conditions: [{ field: 'name', op: 'EQ', value: '精密轴承' }],
    }))
    expect(wrapper.text()).toContain('关键词')
    expect(wrapper.text()).toContain('M-7')
    await input.setValue('电机')
    expect(wrapper.text()).not.toContain('M-7')
  })

  it('概览就绪率排除已删除记录，失败入口仅在需要时出现', async () => {
    vi.mocked(api.getBizIndexStats).mockResolvedValueOnce({ data: { ...stats, deletedCount: 4 } } as never)
    const router = await render(detail)
    expect(wrapper.get('.overview').text()).toContain('50%')
    await click('查看失败记录')
    expect(router.currentRoute.value.query.tab).toBe('sync')
    expect(wrapper.get('.sync').text()).toContain('已删除4')
    expect(wrapper.get('.sync').text()).toContain('向量服务不可用')
  })

  it('没有失败时不显示空表或批量按钮，可直接跳到检索', async () => {
    vi.mocked(api.getBizIndexStats).mockResolvedValueOnce({ data: { ...stats, readyCount: 2, failedCount: 0 } } as never)
    vi.mocked(api.getBizIndexFailures).mockResolvedValueOnce({ data: [] } as never)
    const router = await render(detail + '&tab=sync')
    expect(wrapper.get('.sync').text()).toContain('均可检索')
    expect(wrapper.find('.sync table').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('重试选中')
    await click('检索测试')
    expect(router.currentRoute.value.query.tab).toBe('test')
  })

  it('多选重试时全选后能移除一条，提交范围与选择一致', async () => {
    vi.mocked(api.getBizIndexFailures).mockResolvedValueOnce({ data: [
      { bizId: 'A', revision: 1, message: '服务超时' }, { bizId: 'B', revision: 4, message: '缺少字段' },
    ] } as never)
    vi.mocked(api.retryBizIndex).mockResolvedValueOnce({ data: { accepted: 1 } } as never)
    await render(detail + '&tab=sync')
    await wrapper.get('thead input[type=checkbox]').setValue(true)
    expect(wrapper.text()).toContain('重试选中（2）')
    await wrapper.findAll('tbody input[type=checkbox]')[1].setValue(false)
    await click('重试选中（1）')
    expect(api.retryBizIndex).toHaveBeenCalledWith('items', ['A'])
    expect(wrapper.text()).not.toContain('重试选中')
  })

  it('切换页签只保留当前索引的检索草稿，丢弃旧请求与筛选结果', async () => {
    let finish!: (reply: never) => void
    vi.mocked(api.bizIndexSearch).mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    const router = await render(detail + '&tab=test')
    const input = wrapper.get('input[aria-label="检索内容"]')
    await input.setValue('旧查询')
    await click('关键词')
    await wrapper.get('button[aria-label="按名称过滤"]').trigger('click')
    await wrapper.get('input[aria-label="过滤值 1"]').setValue('名称值')
    await input.trigger('keydown.enter', { keyCode: 229 })
    expect(api.bizIndexSearch).not.toHaveBeenCalled()
    await click('检索')
    await router.push(detail + '&tab=structure')
    await flushPromises()
    finish({ data: { total: 1, costMs: 1, results: [{ bizId: 'OLD', score: 0.5 }] } } as never)
    await flushPromises()
    await router.push(detail + '&tab=test')
    await flushPromises()
    expect(wrapper.text()).not.toContain('OLD')
    expect((wrapper.get('input[aria-label="检索内容"]').element as HTMLInputElement).value).toBe('旧查询')
    expect((wrapper.get('input[aria-label="过滤值 1"]').element as HTMLInputElement).value).toBe('名称值')
    expect(wrapper.get('.modes [aria-pressed=true]').text()).toBe('关键词')
    await click('重置')
    expect(wrapper.find('input[aria-label="过滤值 1"]').exists()).toBe(false)
    expect(wrapper.get('.modes [aria-pressed=true]').text()).toBe('混合检索')
    vi.mocked(api.getBizIndexDetail).mockResolvedValueOnce({ data: { ...index, indexCode: 'other' } } as never)
    vi.mocked(api.getBizIndexStats).mockResolvedValueOnce({ data: { ...stats, indexCode: 'other' } } as never)
    await router.push(detail.replace('items', 'other') + '&tab=test')
    await flushPromises()
    expect((wrapper.get('input[aria-label="检索内容"]').element as HTMLInputElement).value).toBe('')
  })

  it('结果高亮仅渲染文本，找相似只填入 ID，切回恢复文本与匹配方式', async () => {
    vi.mocked(api.bizIndexSearch).mockResolvedValueOnce({ data: {
      total: 1, costMs: 5, results: [{ bizId: 'M-8', score: .95, matchSource: 'KEYWORD', matchContent: '<b>精密轴承</b>' }],
    } } as never).mockResolvedValueOnce({ data: { total: 0, costMs: 5, results: [] } } as never)
    await render(detail + '&tab=test')
    const input = wrapper.get('input[aria-label="检索内容"]')
    await input.setValue('轴承')
    await click('关键词')
    await click('检索')
    expect(wrapper.get('article mark').text()).toBe('轴承')
    expect(wrapper.find('article p b').exists()).toBe(false)
    await click('找相似')
    expect(api.bizIndexSearch).toHaveBeenCalledTimes(1)
    expect((input.element as HTMLInputElement).value).toBe('M-8')
    await click('检索')
    const body = vi.mocked(api.bizIndexSearch).mock.calls[1][1]
    expect(body).toMatchObject({ mode: 'VECTOR', similarBizId: 'M-8' })
    expect(body).not.toHaveProperty('query')
    await click('文本检索')
    expect((input.element as HTMLInputElement).value).toBe('轴承')
    expect(wrapper.get('.modes [aria-pressed=true]').text()).toBe('关键词')
  })

  it('业务 ID 精确命中时只强调编号，避免误标摘要内相同数字', async () => {
    vi.mocked(api.bizIndexSearch).mockResolvedValueOnce({ data: {
      total: 1, costMs: 3, results: [{ bizId: '4', score: 1, matchSource: 'EXACT', matchContent: '支持 4K' }],
    } } as never)
    await render(detail + '&tab=test')
    await wrapper.get('input[aria-label="检索内容"]').setValue('4')
    await click('检索')
    expect(wrapper.get('article .matched').text()).toBe('4')
    expect(wrapper.find('article mark').exists()).toBe(false)
    expect(wrapper.get('article p').text()).toBe('支持 4K')
  })

  it('从同步示例进入 SDK 页时按已选语言显示同步代码', async () => {
    const router = await render(detail + '&tab=sdk')
    await click('Python')
    await click('搜索记录')
    expect(wrapper.get('.examples pre').text()).toContain('search_visible')
    await router.push(detail + '&tab=sync')
    await flushPromises()
    await click('同步示例')
    expect(wrapper.get('.examples pre').text()).toContain('await index.upsert')
  })

  it('编辑索引保留非默认租户并提交显式授权，修改模板时同步预览', async () => {
    await render(detail + '&tab=structure')
    await click('编辑索引')
    await wrapper.get('textarea').setValue('检索示例 {name}')
    expect(wrapper.text()).toContain('检索示例 示例名称')
    await editorStep(3)
    await toggleAccess(1)
    await click('保存修改')
    expect(api.updateBizIndex).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('搜索业务记录并获取候选 ID')
    expect(wrapper.text()).not.toContain('新增、更新和删除业务索引记录')
    await click('返回编辑')
    expect(api.updateBizIndex).not.toHaveBeenCalled()
    await click('保存修改')
    await click('确认开通并保存')
    expect(api.updateBizIndex).toHaveBeenCalledWith('items', expect.objectContaining({
      projectCode: 'erp', tenantId: 'cn', sdkWriteEnabled: true, sdkSearchEnabled: true, textTemplate: '检索示例 {name}',
      expectedSdkWriteEnabled: true, expectedSdkSearchEnabled: false,
    }))
  })

  it('编辑期间同步授权被撤销时阻断同时间戳的陈旧提交', async () => {
    await render(detail)
    await click('编辑索引')
    await editorStep(2)
    await wrapper.get('textarea').setValue('新模板 {name}')
    vi.mocked(api.getBizIndexDetail).mockResolvedValueOnce({ data: { ...index, sdkWriteEnabled: false } } as never)
    await click('保存修改')
    expect(api.updateBizIndex).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('索引已变更')
  })

  it('仅同步计数变化不影响显式关闭同步授权', async () => {
    await render(detail)
    await click('编辑索引')
    await editorStep(3)
    await toggleAccess(0)
    vi.mocked(api.getBizIndexDetail).mockResolvedValueOnce({ data: { ...index, recordCount: 4, updateTime: '2026-06-01' } } as never)
    await click('保存修改')
    expect(api.updateBizIndex).toHaveBeenCalledWith('items', expect.objectContaining({
      sdkWriteEnabled: false, sdkSearchEnabled: false, expectedSdkWriteEnabled: true, expectedSdkSearchEnabled: false,
    }))
  })

  it('重建中的索引仍允许撤销 SDK 权限，锁定字段与模板', async () => {
    vi.mocked(api.getBizIndexDetail).mockResolvedValue({ data: { ...index, status: 'REBUILDING' } } as never)
    vi.mocked(api.getBizIndexStats).mockResolvedValue({ data: { ...stats, status: 'REBUILDING', rebuildFailedCount: 1 } } as never)
    await render(detail)
    expect(wrapper.text()).toContain('查看失败记录')
    await click('编辑索引')
    await editorStep(2)
    expect(wrapper.find('[aria-label="检索字段"] .field-map').exists()).toBe(false)
    expect(wrapper.find('[aria-label="检索字段"] textarea[aria-label="文本模板"]').exists()).toBe(false)
    expect(wrapper.text()).toContain('重建期间仍可调整 SDK 授权')
    await editorStep(3)
    await toggleAccess(0)
    await click('保存修改')
    expect(api.updateBizIndex).toHaveBeenCalledWith('items', expect.objectContaining({ sdkWriteEnabled: false }))
  })

  it('SDK 声明等待激活时先选模型，留空不发送激活请求', async () => {
    vi.mocked(api.getBizIndexDetail).mockResolvedValueOnce({ data: {
      ...index, status: 'PENDING', recordCount: 0, embeddingModelInstanceId: null,
    } } as never)
    vi.mocked(api.getBizIndexStats).mockResolvedValueOnce({ data: { ...stats, status: 'PENDING', recordCount: 0 } } as never)
    await render(detail + '&tab=structure')
    await click('配置并激活')
    await click('下一步')
    await click('下一步')
    await click('激活并开通')
    expect(wrapper.text()).toContain('请选择向量模型')
    expect(api.updateBizIndex).not.toHaveBeenCalled()
  })

  it('人工激活默认开通同步和搜索，保留 SDK 声明的来源', async () => {
    vi.mocked(api.getBizIndexDetail).mockResolvedValue({ data: {
      ...index, status: 'PENDING', recordCount: 0, embeddingModelInstanceId: null, sdkWriteEnabled: false,
    } } as never)
    vi.mocked(api.getBizIndexStats).mockResolvedValue({ data: { ...stats, status: 'PENDING', recordCount: 0 } } as never)
    await render(detail + '&tab=structure')
    await click('配置并激活')
    expect(wrapper.get('.editor-heading').text()).toContain('所属项目 erp')
    expect(wrapper.get('.editor-heading').text()).toContain('来源系统 stock')
    await click('下一步')
    await click('下一步')
    await selectEmbeddingModel()
    expect(api.updateBizIndex).not.toHaveBeenCalled()
    await click('激活并开通')
    expect(api.updateBizIndex).toHaveBeenCalledWith('items', expect.objectContaining({
      sourceSystem: 'stock', projectCode: 'erp', tenantId: 'cn',
      sdkWriteEnabled: true, sdkSearchEnabled: true, expectedSdkWriteEnabled: false, expectedSdkSearchEnabled: false,
    }))
  })

  it('新建按入口锁定来源与租户，返回不丢字段，默认同步和搜索，确认创建前不发送', async () => {
    vi.mocked(api.createBizIndex).mockResolvedValueOnce({} as never)
    await render('/biz-index?projectCode=erp&tenantId=cn')
    await click('新建索引')
    expect(wrapper.get('.source').text()).toContain('erp')
    expect(wrapper.find('input[aria-label="来源系统"]').exists()).toBe(false)
    const tenant = wrapper.get('input[aria-label="业务租户"]').element as HTMLInputElement
    expect(tenant.value).toBe('cn')
    expect(tenant.disabled).toBe(true)
    await click('下一步')
    expect(wrapper.text()).toContain('请填写索引名称')
    await wrapper.get('input[aria-label="索引名称"]').setValue('库存')
    await wrapper.get('input[aria-label="索引编码"]').setValue('items')
    await click('下一步')
    expect(wrapper.text()).toContain('名称：示例名称')
    await wrapper.get('input[aria-label="第 1 行显示名称"]').setValue('零件名')
    await click('下一步')
    expect(wrapper.text()).toContain('同步和搜索')
    expect(wrapper.find('.advanced').exists()).toBe(false)
    await click('上一步')
    expect(wrapper.text()).toContain('零件名')
    await click('下一步')
    expect(api.createBizIndex).not.toHaveBeenCalled()
    await selectEmbeddingModel()
    await click('创建并开通')
    expect(api.createBizIndex).toHaveBeenCalledWith(expect.objectContaining({
      sourceSystem: 'erp', projectCode: 'erp', tenantId: 'cn', indexCode: 'items',
      sdkWriteEnabled: true, sdkSearchEnabled: true,
    }))
  })

  it('高级设置只管理两项 SDK 权限，改名保留原来源和授权', async () => {
    await render(detail + '&tab=sdk')
    await click('编辑索引')
    await click('高级设置')
    const settings = wrapper.get('.advanced')
    expect(settings.findAll('input').map(input => input.element.type)).toEqual(['checkbox', 'checkbox'])
    await editorStep(1)
    await wrapper.get('input[aria-label="索引名称"]').setValue('新名称')
    await click('保存修改')
    expect(api.updateBizIndex).toHaveBeenCalledWith('items', expect.objectContaining({
      sourceSystem: 'stock', indexName: '新名称', sdkWriteEnabled: true, sdkSearchEnabled: false,
    }))
  })
})
