import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessage } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import type { ResourceWorkspace } from '@/api/projectBusinessResources'
import type { ScanProject } from '@/types/scanProject'
import HttpApiAddDialog from '@/views/api/components/HttpApiAddDialog.vue'
import ResourceHttpTools from './ResourceHttpTools.vue'

const api = vi.hoisted(() => ({
  getScanProjectOperationBlockers: vi.fn(), triggerRescan: vi.fn(), getHttpApiProjectDefaultConnection: vi.fn(),
  saveHttpApiProjectDefaultConnection: vi.fn(), listWorkflowCredentials: vi.fn(), saveManualHttpApi: vi.fn(),
  permissions: [] as { permissionCode: string; scopeType: string; scopeValue: string }[],
}))
vi.mock('@/api/scanProject', () => api)
vi.mock('@/api/httpApi', () => api)
vi.mock('@/api/workflowCredential', () => api)
vi.mock('@/components/ai-access/PlatformAiAccessDialog.vue', () => ({ default: { render: () => null } }))
vi.mock('@/components/credential/CredentialCreateDialog.vue', () => ({ default: { render: () => null } }))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  return { platformSessionId: ref('owner'), platformSessionUser: { value: { permissionGrants: api.permissions } } }
})

const workspace: ResourceWorkspace = { projectId: 7, projectCode: 'mall', projectName: '商城',
  canManage: true, modules: [], resources: [] }
const project: ScanProject = { id: 7, projectCode: 'mall', name: '商城', projectKind: 'SCAN', openapiDocumentUploaded: true,
  baseUrl: 'https://example.com', status: 'scanned', contextPath: '/admin', apiCount: 0 }
const projects = [project, { ...project, id: 8, projectCode: 'inventory', name: '库存' }]
const grant = (permissionCode: string, scopeValue = 'mall') => ({ permissionCode, scopeType: 'PROJECT', scopeValue })
const buttons = () => Array.from(document.querySelectorAll('button'))
async function click(label: string) {
  buttons().find(b => b.textContent?.trim() === label)!.click()
  await flushPromises()
}
let wrapper: ReturnType<typeof mount>
async function open(tool: string, target = workspace) {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/', component: { template: '<div />' } }] })
  await router.push('/')
  wrapper = mount(ResourceHttpTools, { attachTo: document.body, props: { workspace: target, projects, tool },
    global: { plugins: [router, ElementPlus] } })
  await flushPromises()
}
beforeEach(() => {
  vi.resetAllMocks()
  api.permissions.splice(0, api.permissions.length, grant('platform:read'), grant('platform:write'), grant('platform:read', 'inventory'))
  api.listWorkflowCredentials.mockResolvedValue({ data: [] })
  api.getHttpApiProjectDefaultConnection.mockResolvedValue({ data: {
    projectId: 7, projectCode: 'mall', environment: 'DEV', configurationAllowed: true, authMode: 'NONE', revision: 4,
  } })
})
afterEach(() => { wrapper?.unmount(); document.body.innerHTML = '' })

describe('项目能力内的 HTTP 操作', () => {
  it.each([['batch', '批量导入文档'], ['agent', '让智能体扫描'], ['curl', '粘贴 curl'], ['platform', 'Dify / n8n 工作流']])(
    '%s 直接进入对应页签，导入目标只包含有写权限的项目', async (tool, label) => {
      await open(tool)
      expect(document.querySelector('.el-tabs__item.is-active')?.textContent).toContain(label)
      expect(wrapper.getComponent(HttpApiAddDialog).props('importTargets')?.map(item => item.id)).toEqual([7])
    })
  it('手工新增时保留所属项目与路径，通知上层在本页打开新接口', async () => {
    api.saveManualHttpApi.mockResolvedValue({ data: { apiId: 35, created: true } })
    await open('manual')
    const input = document.querySelector<HTMLInputElement>('input[aria-label="接口路径"]')!
    input.value = '/products'
    input.dispatchEvent(new Event('input'))
    await flushPromises()
    await click('保存 API')
    expect(api.saveManualHttpApi).toHaveBeenCalledWith(7, expect.objectContaining({ path: '/products' }))
    expect(wrapper.emitted('detail')).toEqual([[35]])
    expect(wrapper.emitted('close')).toBeUndefined()
    expect(wrapper.emitted('changed')).toBeUndefined()
  })
  it('首个 API 导入后可立即配置鉴权，只刷新一次', async () => {
    await open('batch')
    const add = wrapper.getComponent(HttpApiAddDialog)
    add.vm.$emit('imported', { projectId: 7, sampleApiId: 35 })
    add.vm.$emit('saved', { projectId: 7, imported: true })
    add.vm.$emit('configure-auth', 7)
    add.vm.$emit('update:modelValue', false)
    await flushPromises()
    expect(api.getHttpApiProjectDefaultConnection).toHaveBeenCalledWith(35)
    expect(wrapper.emitted('close')).toBeUndefined()
    await click('保存')
    expect(api.saveHttpApiProjectDefaultConnection).toHaveBeenCalledWith(35,
      { origin: 'https://example.com', authMode: 'NONE', credentialRef: null, expectedRevision: 4 })
    expect(wrapper.emitted('close')).toHaveLength(1)
    expect(wrapper.emitted('changed')).toHaveLength(1)
  })
  it('其他系统的新增接口不可用于当前项目鉴权', async () => {
    api.permissions.push(grant('platform:write', 'inventory'))
    await open('batch')
    const add = wrapper.getComponent(HttpApiAddDialog)
    add.vm.$emit('imported', { projectId: 8, sampleApiId: 88 })
    add.vm.$emit('saved', { projectId: 8, imported: true })
    add.vm.$emit('configure-auth', 8)
    add.vm.$emit('update:modelValue', false)
    await flushPromises()
    expect(api.getHttpApiProjectDefaultConnection).not.toHaveBeenCalled()
    expect(wrapper.emitted('changed')).toBeUndefined()
    expect(wrapper.emitted('close')).toHaveLength(1)
  })
  it('浏览器后退退出导入结果时也刷新目录，跨项目检索不显示 HTTP 提示', async () => {
    await open('batch')
    wrapper.getComponent(HttpApiAddDialog).vm.$emit('imported', { projectId: 7, sampleApiId: 42 })
    await wrapper.setProps({ tool: '' })
    await wrapper.setProps({ tool: 'search' })
    expect(wrapper.emitted('changed')).toHaveLength(1)
    expect(document.body.textContent).not.toContain('当前项目或账号无法使用此操作')
  })
  it('无项目写权限时禁止导入和重扫，连接只读且校验所属项目', async () => {
    api.permissions.splice(1, 1)
    await open('manual', { ...workspace, resources: [{ subjectId: 21, subjectType: 'HTTP_API' } as ResourceWorkspace['resources'][number]] })
    expect(wrapper.findComponent(HttpApiAddDialog).exists()).toBe(false)
    await wrapper.setProps({ tool: 'rescan' })
    expect(document.body.textContent).not.toContain('确认扫描')
    api.getHttpApiProjectDefaultConnection.mockResolvedValueOnce({ data: { projectId: 8, projectCode: 'inventory' } })
    await wrapper.setProps({ tool: 'auth' })
    await flushPromises()
    expect(document.body.textContent).toContain('读取鉴权配置失败')
    expect(api.listWorkflowCredentials).not.toHaveBeenCalled()
    await click('重新读取')
    expect(document.querySelector<HTMLInputElement>('input[aria-label="服务地址"]')?.disabled).toBe(true)
    expect(buttons().find(b => b.textContent?.trim() === '保存')?.disabled).toBe(true)
  })
  it('打开重扫仅展示项目范围，确认后先检查引用，成功后更新当前资源', async () => {
    api.getScanProjectOperationBlockers.mockResolvedValueOnce({ data: { blocked: true, agents: [{ agentName: '订单助手' }] } })
      .mockResolvedValueOnce({ data: { blocked: false } })
    api.triggerRescan.mockResolvedValue({ data: { projectId: 7, apiCount: 12, inventoryComplete: true, removedCount: 0 } })
    await open('rescan')
    expect(api.getScanProjectOperationBlockers).not.toHaveBeenCalled()
    await click('确认扫描')
    expect(api.getScanProjectOperationBlockers).toHaveBeenCalledWith(7, 'RESCAN')
    expect(document.body.textContent).toContain('订单助手')
    expect(api.triggerRescan).not.toHaveBeenCalled()
    await click('确认扫描')
    expect(api.triggerRescan).toHaveBeenCalledWith(7)
    expect(wrapper.emitted('changed')).toHaveLength(1)
    expect(wrapper.emitted('close')).toHaveLength(1)
  })
  it('清单不完整时保留来源、提示 Swagger 2 入口并刷新已识别的接口', async () => {
    const warning = vi.spyOn(ElMessage, 'warning')
    try {
      api.getScanProjectOperationBlockers.mockResolvedValueOnce({ data: { blocked: false } })
      api.triggerRescan.mockResolvedValueOnce({ data: { projectId: 7, apiCount: 1, inventoryComplete: false, removedCount: 0 } })
      await open('rescan')
      await click('确认扫描')
      expect(warning).toHaveBeenCalledWith(expect.stringMatching(/清单不完整.*来源已保留.*Swagger 2.*添加能力/))
      expect(wrapper.emitted('changed')).toHaveLength(1)
    } finally {
      warning.mockRestore()
    }
  })
  it.each([
    { projectId: 7, toolCount: 12 },
    { projectId: 7, apiCount: 3, inventoryComplete: false, removedCount: 1 },
  ])('拒绝旧清单或互相矛盾的扫描结果 %j', async data => {
    api.getScanProjectOperationBlockers.mockResolvedValueOnce({ data: { blocked: false } })
    api.triggerRescan.mockResolvedValueOnce({ data })
    await open('rescan')
    await click('确认扫描')
    expect(document.body.textContent).toContain('无法核实扫描结果')
    expect(wrapper.emitted('changed')).toBeUndefined()
    expect(wrapper.emitted('close')).toBeUndefined()
  })
  it('离开时忽略旧项目的引用检查结果', async () => {
    let finish!: (result: unknown) => void
    api.getScanProjectOperationBlockers.mockReturnValue(new Promise(resolve => { finish = resolve }))
    await open('rescan')
    await click('确认扫描')
    await wrapper.setProps({ tool: '' })
    finish({ data: { blocked: false } })
    await flushPromises()
    expect(api.triggerRescan).not.toHaveBeenCalled()
  })
})
