import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus, { ElMessage } from 'element-plus'
import { reactive, ref } from 'vue'
import HttpConfigPanel from '@/views/workflow/studio-panels/HttpConfigPanel.vue'
import ApiMarket from './ApiMarket.vue'
import MarketBindingPicker from './MarketBindingPicker.vue'
import { marketFields, parsePreset, presetText } from './marketPreset'
import { platformSessionUser } from '@/auth/platformSession'
import { readMarketTools } from '@/utils/marketBinding'
import { graphConfigToNodeData } from '@/utils/studio/fromGraphNode'
import { canvasNodeToGraphNode } from '@/utils/studio/toGraphNode'
import { createDefaultNodeData } from '@/utils/studio'
import type { WorkflowCanvasSource } from '@/types/agent'

const api = vi.hoisted(() => ({
  getApiMarketEntry: vi.fn(), listApiMarketEntries: vi.fn(),
  listApiMarketSources: vi.fn(), marketApplications: vi.fn(),
  marketOptions: vi.fn(), marketConnections: vi.fn(), saveMarketConnection: vi.fn(),
}))
vi.mock('@/api/httpApiMarket', () => api)
vi.mock('@/auth/platformSession', () => ({ platformSessionId: ref('session'), platformSessionUser: ref(null) }))
vi.mock('@/components/ai-access/AiHandoffButton.vue', () => ({ default: { template: '<span />' } }))

const entry = { id: 10, entryKey: 'weather', title: '天气', summary: '天气接口', authType: 'NONE',
  verificationStatus: 'VERIFIED', specStatus: 'VALID', publicationStatus: 'PUBLISHED', httpsSupported: true,
  source: { status: 'ACTIVE' }, provider: { status: 'ACTIVE' } }
const op = { id: 11, operationKey: 'forecast', title: '预报', status: 'ACTIVE', httpMethod: 'GET', path: '/forecast', sideEffect: 'READ_ONLY',
  authRequired: false, requestSchema: { type: 'object', properties: {} }, responseSchema: { type: 'object' }, responseContentType: 'application/json', responseStatus: 200 }
const version = { id: 20, versionKey: 'v2', specHash: 'a'.repeat(64), publicationStatus: 'PUBLISHED', baseUrl: 'https://weather.example.org',
  operations: [op, { ...op, id: 13, operationKey: 'change', httpMethod: 'POST' }, { ...op, operationKey: 'key', id: 14, authRequired: true }] }
const detail = { entry, versions: [version, { ...version, id: 19, versionKey: 'v1', operations: [{ ...op, path: '/old' }] }], verifications: [
  { versionId: 20, verificationType: 'CONNECTIVITY', status: 'VERIFIED', httpStatus: 200, checkedAt: '2026-01-01', checkedUrl: version.baseUrl },
] }
const app = { appKind: 'AGENT' as const, appId: 'a1' }
const flow = { appKind: 'WORKFLOW' as const, appId: 'flow1' }
const pin = { connectionId: 7, connectionRevision: 3, operationId: 11, sourceRevision: 'a'.repeat(64) }
const choice = { ...pin, name: '气象查询', environment: 'DEV', purpose: '预报', title: '地图', cost: '免费', origin: version.baseUrl,
  versionId: 20, entryId: 10, parameters: [] }
const connection = { ...choice, revision: 12, enabled: true, grants: [app, flow],
  bindings: [{ ...flow, state: 'ACTIVE', versionId: 33, nodeId: 'request-1' }] }
let wrapper: VueWrapper
const stubs = {
  PageHeader: { template: '<div><slot name="actions" /></div>' },
  LiquidGlassPage: { template: '<main><slot /></main>' },
  LiquidGlassNav: { template: '<div><slot /></div>' },
  LiquidGlassButton: { template: '<button><slot /></button>' },
  LiquidGlassSelect: { name: 'LiquidGlassSelect', props: ['modelValue'], template: '<span />' },
  LiquidGlassInput: true, StatusTag: true,
}
async function start(query = '', manager = true) {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/api-market', name: 'ApiMarket', component: ApiMarket }] })
  await router.push('/api-market' + query)
  const user = { userId: 1, username: 'user', permissions: manager ? ['*'] : ['agent:read'],
    permissionGrants: [{ scopeType: manager ? 'GLOBAL' : 'INDEPENDENT', scopeValue: '*', permissionCode: manager ? '*' : 'agent:read' }] }
  Object.assign(platformSessionUser, { value: user })
  wrapper = mount(ApiMarket, { global: { plugins: [router, ElementPlus], stubs } })
  await flushPromises()
}
async function click(label: string) {
  const button = wrapper.findAll('button').find(node => node.text().startsWith(label))
  expect(button, label).toBeDefined()
  expect(button!.attributes('disabled'), label).toBeUndefined()
  await button!.trigger('click')
  await flushPromises()
}
beforeEach(() => {
  vi.resetAllMocks()
  api.listApiMarketSources.mockResolvedValue({ data: [] })
  api.listApiMarketEntries.mockResolvedValue({ data: { records: [entry], total: 1 } })
  api.getApiMarketEntry.mockResolvedValue({ data: detail })
  api.marketConnections.mockResolvedValue({ data: [connection] })
  api.marketApplications.mockResolvedValue({ data: [{ ...app, name: '智能助手' }, { ...flow, name: '工作流程' }] })
  api.marketOptions.mockResolvedValue({ data: [choice] })
})
afterEach(() => { wrapper?.unmount(); ElMessage.closeAll() })
describe('独立市场与项目治理', () => {
  it('无系统开发者可读目录和差异，伪造连接页参数不加载管理数据', async () => {
    await start('?tab=connections&projectCode=fake', false)
    expect(api.marketConnections).not.toHaveBeenCalled()
    expect(wrapper.text()).not.toContain('连接与授权')
    await click('查看版本与操作')
    expect(wrapper.text()).toContain('目录来源与验证记录')
    expect(wrapper.text()).not.toContain('新建连接')
    wrapper.findAllComponents({ name: 'LiquidGlassSelect' })[1].vm.$emit('update:modelValue', 19)
    await flushPromises()
    expect(wrapper.text()).toContain('3 项操作差异')
    expect(wrapper.text()).toContain('契约变更')
  })
  it('接口风险由服务端筛选，错误详情不展示', async () => {
    await start('?tab=changes')
    expect(api.listApiMarketEntries).toHaveBeenCalledWith(expect.objectContaining({ specStatus: 'CHANGED' }))
    api.getApiMarketEntry.mockResolvedValueOnce({ data: { ...detail, entry: { ...entry, id: 23 } } })
    await click('查看版本与操作')
    expect(wrapper.text()).not.toContain('目录来源与验证记录')
  })
  it('条目显示已验证时仍核验具体版本、主机和操作契约', async () => {
    api.getApiMarketEntry.mockResolvedValueOnce({ data: { ...detail,
      verifications: [{ ...detail.verifications[0], checkedUrl: 'https://other.invalid/' }],
      versions: [{ ...version, operations: [op, { ...op, id: 23, requestSchema: null }] }],
    } })
    await start()
    await click('查看版本与操作')
    expect(wrapper.text()).toContain('验证记录与目标主机不一致')
    expect(wrapper.text()).toContain('契约不完整')
    expect(wrapper.findAll('button').filter(row => row.text() === '新建连接').every(row => row.element.disabled)).toBe(true)
    expect(api.marketApplications).not.toHaveBeenCalled()
  })
  it('管理员仅能从只读 GET 创建连接', async () => {
    await start()
    await click('查看版本与操作')
    const buttons = wrapper.findAll('button').filter(row => row.text() === '新建连接')
    expect(buttons.map(row => row.element.disabled)).toEqual([false, true, true])
    await click('新建连接')
    expect(api.marketApplications).toHaveBeenCalledOnce()
    expect(wrapper.text()).toContain('https://weather.example.org/forecast')
    expect(api.saveMarketConnection).not.toHaveBeenCalled()
    await click('连接与授权')
    expect(api.marketConnections).toHaveBeenCalledOnce()
    expect(wrapper.text()).toContain('管理连接')
    expect(wrapper.text()).not.toContain('编辑连接')
    expect(wrapper.text()).not.toContain('核对授权与影响')
  })
  it('项目共享按连接预设参数，核对并保存的值与管理员输入一致', async () => {
    const scope = { appKind: 'PROJECT', appId: '7' }
    const shared = { ...connection, grants: [scope], parameters: [
      { name: 'currency', location: 'QUERY', required: true, schema: { type:'string' } },
    ] }
    api.marketApplications.mockResolvedValueOnce({ data: [{ ...scope, name: '项目共享 · 商城' }] })
    api.marketConnections.mockResolvedValueOnce({ data: [shared] })
    await start('?tab=connections')
    await click('管理连接')
    expect(wrapper.text()).toContain('请填写必填参数 currency')
    expect(wrapper.findAll('button').find(node => node.text() === '核对授权与影响')?.element.disabled).toBe(true)
    await wrapper.get('input[aria-label="预设 currency"]').setValue('CNY')
    await click('核对授权与影响')
    expect(wrapper.text()).toContain('CNY')
    expect(wrapper.text()).toContain('项目共享 · 商城')
    const fixedAgentParams = { queryParams: { currency: 'CNY' } }
    api.saveMarketConnection.mockResolvedValueOnce({ data: { ...shared, fixedAgentParams, revision: 13 } })
    await click('确认保存')
    expect(api.saveMarketConnection).toHaveBeenCalledWith(expect.objectContaining({ grants: [scope], fixedAgentParams }))
  })
  it('新建和更新使用相同的参数来源，验证数字类型并保留零值', () => {
    const fields = marketFields(undefined, { type: 'object', properties: {
      terms: { location: 'query', type: 'integer' }, base: { location: 'path', type: 'string' },
    } })
    const preset = { queryParams: { terms: 0 }, pathParams: { base: 'USD' } }
    const input = presetText(fields, preset)
    expect(parsePreset(fields, input)).toEqual(preset)
    expect(parsePreset(fields, { ...input, 'queryParams.terms': '0.3' })).toContain('integer')
    expect(parsePreset(fields, { ...input, 'pathParams.base': '' })).toContain('必填')
  })
  it('停用连接先核对全部授权，再提交保存版本，不扩大应用范围', async () => {
    await start('?tab=connections')
    await click('管理连接')
    await wrapper.get('input[type=checkbox]').setValue(false)
    await click('核对授权与影响')
    expect(wrapper.text()).toContain('AGENT:a1')
    expect(wrapper.text()).toContain('WORKFLOW:flow1')
    expect(wrapper.text()).toContain('当前发布版本 · #33 · 节点 request-1')
    expect(wrapper.text()).toContain('有授权但未绑定当前修订 · 智能助手 · AGENT:a1')
    expect(api.saveMarketConnection).not.toHaveBeenCalled()
    api.saveMarketConnection.mockRejectedValueOnce(new Error('冲突'))
    await click('确认保存')
    expect(api.saveMarketConnection).toHaveBeenCalledWith({ id: 7, expectedRevision: 12, enabled: false, operationId: 11,
      name: choice.name, environment: 'DEV', cost: '免费', purpose: '预报', grants: [app, flow] })
    expect(wrapper.text()).toContain('无法确认保存结果')
  })
  it('停用前必须逐项明确移除已失效的授权，保留其余对象并确认完整清单', async () => {
    api.marketApplications.mockResolvedValueOnce({ data: [{ ...app, name: '智能助手' }] })
    await start('?tab=connections')
    await click('管理连接')
    await wrapper.get('input[type=checkbox]').setValue(false)
    expect(wrapper.text()).toContain('WORKFLOW:flow1 已删除或不在当前可授权目录')
    expect(wrapper.findAll('button').find(node => node.text() === '核对授权与影响')?.element.disabled).toBe(true)
    await click('移除授权 WORKFLOW:flow1')
    await click('核对授权与影响')
    expect(wrapper.text()).toContain('将撤销 · 原授权对象，当前目录不可见 · WORKFLOW:flow1')
    expect(wrapper.text()).toContain('完整授权清单 · 智能助手 · AGENT:a1')
    expect(api.saveMarketConnection).not.toHaveBeenCalled()
    api.saveMarketConnection.mockResolvedValueOnce({ data: { ...connection, enabled: false, revision: 13, grants: [app] } })
    await click('确认保存')
    expect(api.saveMarketConnection).toHaveBeenCalledWith(expect.objectContaining({ expectedRevision: 12, grants: [app], enabled: false }))
  })
  it.each(['bindings', 'parameters'])('连接缺少 %s 时中止编辑，不能当作空清单', async field => {
    api.marketConnections.mockResolvedValueOnce({ data: [{ ...connection, [field]: undefined }] })
    await start('?tab=connections')
    expect(wrapper.text()).toContain('无法读取连接或授权目录')
    expect(wrapper.text()).not.toContain('管理连接')
    expect(api.saveMarketConnection).not.toHaveBeenCalled()
  })
})
describe('应用绑定', () => {
  it('受控 Agent 显示动态参数冲突，预设值由服务端保存不写入草稿', async () => {
    const params = [{ name:'city', location:'QUERY' }]
    const controlled = { ...choice, connectionId: 8, parameters: params, fixedAgentParams: { queryParams: { city: '苏州' } } }
    api.marketOptions.mockResolvedValueOnce({ data: [{ ...choice, parameters: params }, controlled] })
    wrapper = mount(MarketBindingPicker, { props: { ...app, bindings: [], controlled: true }, global: { plugins: [ElementPlus] } })
    await flushPromises()
    const select = wrapper.getComponent({ name: 'ElSelect' })
    select.vm.$emit('update:modelValue', 7)
    await flushPromises()
    expect(wrapper.text()).toContain('该连接允许动态参数')
    expect(wrapper.findAll('button').find(node => node.text() === '加入当前草稿')?.element.disabled).toBe(true)
    select.vm.$emit('update:modelValue', 8)
    await flushPromises()
    expect(wrapper.text()).toContain('苏州')
    await click('加入当前草稿')
    expect(wrapper.emitted('update')).toEqual([[[{ ...pin, connectionId: 8 }]]])
  })
  it('只提交目标应用，选中后仅向草稿写入四个固定字段', async () => {
    wrapper = mount(MarketBindingPicker, { props: { ...app, bindings: [] }, global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(api.marketOptions).toHaveBeenCalledWith(app)
    wrapper.getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 7)
    await flushPromises()
    await click('加入当前草稿')
    expect(wrapper.emitted('update')).toEqual([[[pin]]])
    expect(readMarketTools([choice])).toEqual([pin])
    expect(() => readMarketTools([pin, pin])).toThrow('重复')
    expect(() => readMarketTools(Array(17).fill(pin))).toThrow('16')
  })
  it('应用切换期间忽略晚到的授权查询，未保存的应用不加载连接', async () => {
    let finish!: (data: unknown) => void
    api.marketOptions.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
    wrapper = mount(MarketBindingPicker, { props: { ...app, bindings: [] }, global: { plugins: [ElementPlus] } })
    await wrapper.setProps({ appId: '' })
    finish({ data: [choice] })
    await flushPromises()
    expect(api.marketOptions).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('先保存应用')
    expect(wrapper.text()).not.toContain(choice.name)
  })
  it('独立工作流的 HTTP 节点只选该应用获准的连接，移除时清空原参数', async () => {
    const data = reactive(createDefaultNodeData('http', '预报'))
    wrapper = mount(HttpConfigPanel, { props: { data, workflowId: flow.appId, credentialOptions: [] },
      global: { plugins: [ElementPlus], stubs: { StudioVariableInsertButton: true, CredentialSelect: true } } })
    await flushPromises()
    expect(api.marketOptions).toHaveBeenCalledWith(flow)
    expect(wrapper.text()).not.toContain('请求地址')
    wrapper.getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 7)
    await flushPromises()
    await click('加入当前草稿')
    const params = wrapper.findAll('textarea')
    expect(params).toHaveLength(2)
    await params[0].setValue('city = {{ input }}')
    await params[1].setValue('day = 2')
    expect(data.httpConfig).toMatchObject({ marketBinding: pin, pathParams: { city: '{{ input }}' }, queryParams: { day: '2' } })
    await click('移除绑定')
    expect(data.httpConfig?.marketBinding).toBeUndefined()
    expect(data.httpConfig?.pathParams).toEqual({})
    expect(data.httpConfig?.queryParams).toEqual({})
    expect(data.needsConfiguration).toBe(true)
  })
  it('GraphSpec 只保留固定操作和参数，不保留 URL、请求头、认证或正文', () => {
    const base: WorkflowCanvasSource = { keySlug: 'faq' }
    const data = createDefaultNodeData('http', '预报')
    const saved = { marketBinding: pin, pathParams: { city: '{{ input }}' }, queryParams: { day: '2' } }
    data.httpConfig = { ...data.httpConfig!, ...saved, url: 'https://untrusted.invalid', headers: { unsafe: 'no' }, credentialRef: 'fake' }
    const node = canvasNodeToGraphNode({ id: 'http', type: 'http', position: { x: 0, y: 0 }, data }, base)
    expect(node.config?.httpConfig).toEqual(saved)
    expect(node.config).not.toHaveProperty('url')
    expect(node.config).not.toHaveProperty('credentialRef')
    const loaded = graphConfigToNodeData('http', '预报', node.config!, base)
    expect(loaded).toMatchObject({ httpConfig: saved })
  })
})
