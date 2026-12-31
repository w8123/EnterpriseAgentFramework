import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { listPlugins, loadContribution, updatePlugin, listPluginMarket, previewMarketPlugin, installMarketPlugin,
  runPluginTool, type Installation } from '@/api/plugins'
import PluginCenter from './PluginCenter.vue'
import PluginPicker from './PluginPicker.vue'
import AgentPluginBindings from './AgentPluginBindings.vue'
import PluginPage from './PluginPage.vue'
import { runPluginPage } from '@/api/plugins'
import { reactive } from 'vue'

vi.mock('@/api/plugins', () => ({ listPlugins: vi.fn(), loadContribution: vi.fn(), updatePlugin: vi.fn(),
  listPluginMarket: vi.fn(), previewMarketPlugin: vi.fn(), installMarketPlugin: vi.fn(), runPluginTool: vi.fn(),
  runPluginPage: vi.fn() }))
vi.mock('vue-router', () => ({ useRoute: () => route, useRouter: () => ({ push: vi.fn() }) }))
const route = reactive({ params: { pluginId: 'example.inventory', pageId: 'desk' },
  query: { revision: 'v-one' }, fullPath: '/plugins/example.inventory/pages/desk?revision=v-one' })
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  return { platformSessionId: ref('a'), platformSessionUser: ref({ permissionGrants: [
    { permissionCode: 'platform:read', scopeType: 'GLOBAL', scopeValue: '*' },
  ] }) }
})

const entry = { id: 'inventory', title: '库存查询', kind: 'openapi' as const, scripts: false }
const item: Installation = { enabled: true, revision: 'v-one',
  manifest: { name: '库存助手', id: 'example.inventory', version: '1.0.0', description: '测试', sha256: 'sha',
    extensions: [entry, { ...entry, id: 'other', kind: 'skill', title: '指南' }] } }
const global = { plugins: [ElementPlus], stubs: {
  RouterLink: { template: '<a><slot/></a>' },
  AppDialog: { props: ['modelValue'], template: '<div v-if="modelValue"><slot/><slot name="footer"/></div>' },
  PageHeader: { template: '<div><slot name="actions"/></div>' }, LiquidGlassLayer: true,
} }
let wrapper: VueWrapper
const button = (text: string) => wrapper.findAll('button').find(b => b.text().includes(text))!
const reply = (data: unknown) => ({ data }) as never
beforeEach(() => {
  vi.resetAllMocks()
  platformSessionUser.value!.permissionGrants = [{ permissionCode: 'platform:read', scopeType: 'GLOBAL', scopeValue: '*' }]
  vi.mocked(listPlugins).mockResolvedValue(reply({ canManage: true, items: [item] }))
})
afterEach(() => wrapper.unmount())

describe('plugin management and selection', () => {
  it('stores only exact Agent references and makes a stale version explicit', async () => {
    const agent = { kind: 'agentTool', title: '计算', id: 'calc', scripts: true,
      binding: { name: 'plugin_calc', description: '仓库数量' } }
    const event = { kind: 'messageEvent', title: '标签', id: 'request', scripts: false,
      binding: { on: 'message.received', containsAny: ['出库'], tag: '咨询' } }
    const entry = { ...item, manifest: { ...item.manifest, extensions: [agent, event, ...item.manifest.extensions] } }
    vi.mocked(listPlugins).mockResolvedValue(reply({ canManage: false, items: [entry] }))
    const bindings = mount(AgentPluginBindings, { props: { modelValue: '{"policy":{"permissionRoles":["p"]}}' }, global })
    wrapper = bindings
    await flushPromises()
    expect(bindings.findAll('input')).toHaveLength(2)
    expect(bindings.text()).toContain('收到提问')
    await bindings.get('input').setValue(true)
    const updated = bindings.emitted('update:modelValue')![0][0] as string
    expect(JSON.parse(updated)).toEqual({ policy: { permissionRoles: ['p'] },
      pluginBindings: [{ pluginId: 'example.inventory', version: '1.0.0', extensionId: 'calc', sha256: 'sha' }] })
    await bindings.setProps({ modelValue: updated })
    vi.mocked(listPlugins).mockResolvedValue(reply({ canManage: false, items: [
      { ...entry, manifest: { ...entry.manifest, version: '1.1.0', sha256: 'changed' } },
    ] }))
    await button('刷新目录').trigger('click')
    await flushPromises()
    expect(bindings.text()).toContain('1.0.0 已不可用')
    expect(bindings.get('input').attributes('disabled')).toBeDefined()
    await button('移除旧绑定').trigger('click')
    expect(JSON.parse(bindings.emitted('update:modelValue')![1][0] as string)).toEqual({ policy: { permissionRoles: ['p'] } })

    vi.mocked(listPlugins).mockRejectedValueOnce({ response: { status: 403 } })
    await button('刷新目录').trigger('click')
    await flushPromises()
    expect(bindings.find('[role=alert]').exists()).toBe(false)
    expect(bindings.text()).toContain('暂无插件目录读取权限')
  })
  it('inserts an editable LIGHT node directly without creating a workflow file', async () => {
    const ext = { id: 'count', title: '件数', kind: 'tool', scripts: true }
    vi.mocked(listPlugins).mockResolvedValue(reply({ canManage: false,
      items: [{ ...item, manifest: { ...item.manifest, extensions: [ext] } }] }))
    vi.mocked(loadContribution).mockResolvedValue(reply({ extension: ext, content: {
      runtime: 'javascript', code: 'function main(x){return {result:x.n}}', example: { n: 9 }, output: 'number' } }))
    const picker = mount(PluginPicker, { props: { insertNode: true, kinds: ['tool'], scope: 'wf' }, global })
    wrapper = picker
    await button('从插件选择').trigger('click')
    await flushPromises()
    await button('件数').trigger('click')
    await flushPromises()
    expect(picker.emitted('select')).toBeUndefined()
    expect(picker.emitted('node')![0][0]).toMatchObject({ title: '件数',
      codeConfig: { inputs: { n: '{{ params.n }}' }, executionMode: 'LIGHT', pluginProcess: true, timeoutMs: 1000, outputs: { result: 'number' } } })
    expect(runPluginTool).not.toHaveBeenCalled()
  })
  it('limits project readers to the catalog and clears content when the grant changes', async () => {
    const page = { id: 'desk', kind: 'page', title: '出库核对', scripts: true }
    vi.mocked(listPlugins).mockResolvedValue(reply({ canManage: false,
      items: [{ ...item, manifest: { ...item.manifest, extensions: [page] } }] }))
    wrapper = mount(PluginCenter, { global })
    await flushPromises()
    expect(wrapper.text()).toContain('打开页面')
    platformSessionUser.value!.permissionGrants = [{ permissionCode: 'platform:read', scopeType: 'PROJECT', scopeValue: 'erp' }]
    await flushPromises()
    expect(wrapper.text()).toContain('出库核对')
    for (const label of ['插件市场', '企业发布', '开发插件', '打开页面']) expect(wrapper.text()).not.toContain(label)
    wrapper.unmount()
    wrapper = mount(PluginPage, { global })
    await flushPromises()
    expect(wrapper.text()).toContain('插件页面需要全局平台读取权限')
    expect(loadContribution).not.toHaveBeenCalled()
  })

  it('renders a typed page for platform:read users without repetitive review gate, clears results on edit and refuses stale links', async () => {
    const page = { id: 'desk', kind: 'page', title: '出库核对', scripts: true }
    const tool = { id: 'count', kind: 'tool', title: '计数', scripts: true }
    const pkg = { ...item, manifest: { ...item.manifest, extensions: [page, tool] } }
    vi.mocked(listPlugins).mockResolvedValue(reply({ canManage: false, items: [pkg] }))
    vi.mocked(loadContribution).mockResolvedValueOnce(reply({ extension: page, content: {
      tool: 'count', description: '核对件数', resultLabel: '件数', fields: { n: '数量' } } }))
      .mockResolvedValueOnce(reply({ extension: tool, content: { code: 'function main(x){return {result:x.n}}',
        example: { n: 4 } } }))
    vi.mocked(runPluginPage).mockResolvedValue(reply({ result: 12 }))
    wrapper = mount(PluginPage, { global })
    await flushPromises()
    expect(wrapper.find('input[type=checkbox]').exists()).toBe(false)
    expect(button('计算结果').attributes('disabled')).toBeUndefined()
    await wrapper.get('input[type=number]').setValue('12')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(runPluginPage).toHaveBeenCalledWith(pkg, 'desk', { n: 12 })
    expect(wrapper.get('output').text()).toBe('12')
    await wrapper.get('input[type=number]').setValue('5')
    expect(wrapper.get('output').text()).toBe('—')
    route.query.revision = 'old'
    route.fullPath = '/old'
    await flushPromises()
    expect(wrapper.text()).toContain('从插件中心重新打开')
    expect(wrapper.find('form').exists()).toBe(false)
    expect(loadContribution).toHaveBeenCalledTimes(2)
  })

  it('checks a signed market update, displays the source and only installs after explicit confirmation', async () => {
    const offer = { ...item.manifest, version: '1.10.0', sha256: 'new' }
    const preview = { current: item, manifest: offer }
    vi.mocked(listPluginMarket).mockResolvedValue(reply({ configured: true, source: 'market.test',
      expiresAt: '2030-01-01T00:00:00Z', items: [offer] }))
    vi.mocked(previewMarketPlugin).mockResolvedValue(reply({ preview, source: 'sample-source' }))
    wrapper = mount(PluginCenter, { global })
    await flushPromises()
    expect(listPluginMarket).not.toHaveBeenCalled()
    await wrapper.findAll('[role=tab]').find(tab => tab.text() === '插件市场')!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('market.test')
    await button('检查更新').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('sample-source')
    expect(installMarketPlugin).not.toHaveBeenCalled()
    await button('确认安装').trigger('click')
    await flushPromises()
    expect(installMarketPlugin).toHaveBeenCalledWith(preview)
    expect(runPluginTool).not.toHaveBeenCalled()
  })

  it('keeps local management available when the market signature fails', async () => {
    vi.mocked(listPluginMarket).mockRejectedValue(new Error('签名无效'))
    wrapper = mount(PluginCenter, { global })
    await flushPromises()
    await wrapper.findAll('[role=tab]').find(tab => tab.text() === '插件市场')!.trigger('click')
    await flushPromises()
    expect(wrapper.get('[role=alert]').text()).toContain('签名无效')
    await wrapper.findAll('[role=tab]').find(tab => tab.text() === '已安装')!.trigger('click')
    await flushPromises()
    expect(wrapper.get('.detail').text()).toContain('库存助手')
    expect(wrapper.find('[role=alert]').exists()).toBe(false)
  })

  it('requires code review and keeps test input and results scoped to the active session', async () => {
    const extension = { id: 'count', title: '件数', kind: 'tool', scripts: true }
    const tool = { ...item, manifest: { ...item.manifest, extensions: [extension] } }
    vi.mocked(listPlugins).mockResolvedValue(reply({ canManage: true, items: [tool] }))
    vi.mocked(loadContribution).mockResolvedValue(reply({ extension, content: {
      example: { boxes: 4 }, code: 'function main(x){return {result:x.boxes}}' } }))
    vi.mocked(runPluginTool).mockResolvedValue(reply({ result: 4 }))
    wrapper = mount(PluginCenter, { global })
    await flushPromises()
    await button('试运行').trigger('click')
    await flushPromises()
    expect(button('运行测试').attributes('disabled')).toBeDefined()
    expect(runPluginTool).not.toHaveBeenCalled()
    await wrapper.get('input[type=checkbox]').setValue(true)
    await button('运行测试').trigger('click')
    await flushPromises()
    expect(runPluginTool).toHaveBeenCalledWith(tool, 'count', { boxes: 4 })
    expect(wrapper.get('[role=status]').text()).toContain('"result": 4')
    await wrapper.get('textarea').setValue('{}')
    expect(wrapper.find('[role=status]').exists()).toBe(false)
    ;(platformSessionId as { value: string }).value = 'other'
    await flushPromises()
    expect(wrapper.find('textarea').exists()).toBe(false)
  })

  it('asks before disabling, and pins the exact installation revision', async () => {
    wrapper = mount(PluginCenter, { global })
    await flushPromises()
    await button('停用').trigger('click')
    expect(updatePlugin).not.toHaveBeenCalled()
    vi.mocked(listPlugins).mockResolvedValue(reply({ canManage: true, items: [{ ...item, enabled: false }] }))
    await button('确认停用').trigger('click')
    await flushPromises()
    expect(updatePlugin).toHaveBeenCalledWith(item, 'DISABLE')
    expect(wrapper.text()).toContain('未启用')
  })
  it('does not show administrative actions to readers and clears stale results on session change', async () => {
    vi.mocked(listPlugins).mockResolvedValueOnce(reply({ canManage: false, items: [item] }))
    wrapper = mount(PluginCenter, { global })
    await flushPromises()
    expect(wrapper.get('.detail').text()).toContain('库存助手')
    expect(button('卸载')).toBeUndefined()
    expect(button('安装插件')).toBeUndefined()
    vi.mocked(listPlugins).mockRejectedValueOnce({ response: { data: { message: '无权查看目录' } } })
    ;(platformSessionId as { value: string }).value = 'b'
    await flushPromises()
    expect(wrapper.find('.detail').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('example.inventory')
    expect(wrapper.get('[role=alert]').text()).toContain('无权查看目录')
  })
  it('limits results to active contributions and discards an in-flight selection on project change', async () => {
    let resolve!: (value: never) => void
    vi.mocked(loadContribution).mockReturnValue(new Promise(done => { resolve = done }))
    const picker = mount(PluginPicker, { props: { kinds: ['openapi'], scope: 1 }, global })
    wrapper = picker
    await button('从插件选择').trigger('click')
    await flushPromises()
    expect(wrapper.text()).not.toContain('指南')
    await button('库存查询').trigger('click')
    await picker.setProps({ scope: 2 })
    resolve(reply({ extension: entry, content: { openapi: '3.0.3' } }))
    await flushPromises()
    expect(picker.emitted('select')).toBeUndefined()
    expect(loadContribution).toHaveBeenCalledWith(item, 'inventory')
  })
})
