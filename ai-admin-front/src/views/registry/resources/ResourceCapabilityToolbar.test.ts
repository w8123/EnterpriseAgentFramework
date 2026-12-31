import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus, { ElMessage } from 'element-plus'
import type { ResourceWorkspace } from '@/api/projectBusinessResources'
import ResourceCapabilityToolbar from './ResourceCapabilityToolbar.vue'
import ResourceHttpTools from './ResourceHttpTools.vue'
import CapabilityChangesDrawer from '@/views/capability/components/CapabilityChangesDrawer.vue'

const api = vi.hoisted(() => ({
  projects: vi.fn(), sync: vi.fn(), list: vi.fn(), review: vi.fn(),
  auth: null as any,
}))
vi.mock('@/api/scanProject', () => ({ getScanProjects: api.projects, triggerSdkCapabilityScan: api.sync }))
vi.mock('@/api/registry', () => ({
  listCapabilityChanges: api.list, reviewCapabilityDiffItem: api.review, rollbackCapabilityDiffItem: vi.fn(),
}))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  api.auth = { platformSessionId: ref('session'), platformSessionUser: ref(null) }
  return api.auth
})
vi.mock('./ResourceHttpTools.vue', () => ({
  default: { name: 'ResourceHttpTools', props: ['workspace', 'projects', 'tool'], template: '<div />' },
}))

const workspace: ResourceWorkspace = {
  projectId: 12, projectCode: 'shop', projectName: '测试商城', canManage: true, modules: [], resources: [],
}
const project = { id: 12, projectCode: 'shop', name: '测试商城', projectKind: 'REGISTERED' }
const read = { permissionCode: 'platform:read', scopeType: 'PROJECT', scopeValue: 'shop' }
const write = { ...read, permissionCode: 'platform:write' }
const item = {
  id: 31, projectCode: 'shop', qualifiedName: 'shop:find', name: 'find', changeType: 'ADDED', reviewStatus: 'PENDING',
  fieldDiffJson: '[]', impactJson: JSON.stringify({ currentCandidate: true, candidate: { title: '查询订单' } }),
}
const pending = { id: item.id, name: item.name, qualifiedName: item.qualifiedName, changeType: 'ADDED', fields: [], riskLevel: 'READ' }
const summary = { data: { pending: 1, pendingMethods: [pending], records: [item], total: 1, current: 1, size: 20 } }
let wrapper: ReturnType<typeof mount>
let router: Router
async function start(tool = '') {
  router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/:projectCode/resources', component: ResourceCapabilityToolbar },
    { path: '/:projectCode/sdk-access', name: 'SdkAccessWizard', component: { template: '<div />' } },
  ] })
  await router.push('/shop/resources?tab=capabilities&moduleKey=orders')
  wrapper = mount(ResourceCapabilityToolbar, {
    attachTo: document.body, props: { workspace, tool }, global: { plugins: [router, ElementPlus] },
  })
  await flushPromises()
}
async function click(label: string) {
  const button = Array.from(document.querySelectorAll('button')).reverse()
    .find(node => node.textContent?.trim() === label || node.getAttribute('aria-label') === label)
  expect(button, label).toBeDefined()
  button!.click()
  await flushPromises()
}
async function choose(menu: string, label: string) {
  await click(menu)
  const option = Array.from(document.querySelectorAll<HTMLElement>('.el-dropdown-menu__item')).find(node => node.textContent?.trim() === label)
  expect(option, label).toBeDefined()
  option!.click()
  await flushPromises()
}
beforeEach(() => {
  vi.resetAllMocks()
  api.auth.platformSessionId.value = 'session'
  api.auth.platformSessionUser.value = { permissionGrants: [read, write] }
  api.projects.mockResolvedValue({ data: [project, { ...project, id: 25, projectCode: 'unrelated' }] })
  api.list.mockResolvedValue(summary)
  api.sync.mockResolvedValue({ data: { projectId: 12, projectCode: 'shop', capabilityCount: 6 } })
})
afterEach(() => { wrapper?.unmount(); ElMessage.closeAll(); document.body.innerHTML = '' })

describe('项目内业务能力维护', () => {
  it('无待办时通过更多查看历史，只读成员仍可刷新目录和切换视图', async () => {
    api.auth.platformSessionUser.value = { permissionGrants: [read] }
    api.list.mockResolvedValue({ data: { pending: 0, pendingMethods: [] } })
    await start()
    expect(wrapper.find('h2').exists()).toBe(false)
    expect(wrapper.get('.actions').text()).not.toContain('变更记录')
    expect(wrapper.get('.actions').text()).not.toContain('待确认变更')
    await choose('更多', '变更记录')
    expect(wrapper.emitted('tool')).toEqual([['history']])
    await choose('更多', '刷新目录')
    expect(wrapper.emitted('changed')).toHaveLength(1)
    await choose('更多', '卡片视图')
    expect(wrapper.emitted('toggleView')).toHaveLength(1)
    expect(api.sync).not.toHaveBeenCalled()
  })

  it('项目授权直接可见，写权限撤回后仅可查看，保留原内部应用工具入口', async () => {
    await start()
    expect(wrapper.text()).not.toContain('API 市场')
    expect(wrapper.get('.actions').text()).toContain('配置开放')
    await click('配置开放')
    expect(wrapper.emitted('tool')).toEqual([['internal-tools']])
    api.auth.platformSessionUser.value = { permissionGrants: [read] }
    await flushPromises()
    expect(wrapper.text()).not.toContain('添加能力')
    expect(wrapper.get('.actions').text()).not.toContain('配置开放')
    await click('查看项目授权')
    await choose('更多', '内部应用工具')
    expect(wrapper.emitted('tool')).toEqual([['internal-tools'], ['internal-tools'], ['internal-tools']])
  })

  it('空目录也可核对整个项目的差异、接受变化并通知列表刷新', async () => {
    await start()
    expect(wrapper.text()).toContain('覆盖整个项目')
    expect(api.list).toHaveBeenCalledWith('shop', { state: 'PENDING', current: 1, size: 0, includePending: true })
    await click('待确认变更 (1)')
    expect(wrapper.emitted('tool')).toEqual([['changes']])
    await wrapper.setProps({ tool: 'changes' })
    await flushPromises()
    await click('查看详情')
    await click('接受变化')
    api.review.mockResolvedValueOnce({ data: { ...item, reviewStatus: 'APPLIED' } })
    api.list.mockResolvedValue({ data: { ...summary.data, records: [], pending: 0, pendingMethods: [], total: 0 } })
    await click('接受变化')
    expect(api.review).toHaveBeenCalledWith('shop', 31, { action: 'APPLY', note: undefined })
    expect(wrapper.emitted('changed')).toHaveLength(1)
    expect(wrapper.text()).not.toContain('待确认变更')
    wrapper.getComponent(CapabilityChangesDrawer).vm.$emit('update:modelValue', false)
    expect(wrapper.emitted('tool')?.slice(-1)[0]).toEqual([''])
  })

  it('只有主动点击才执行一次 SDK 同步，成功后刷新目录和变更数字', async () => {
    let done!: (result: unknown) => void
    api.sync.mockImplementation(() => new Promise(resolve => { done = resolve }))
    await start('sdk')
    expect(api.sync).not.toHaveBeenCalled()
    await click('同步 SDK')
    await click('同步 SDK')
    expect(api.sync).toHaveBeenCalledTimes(1)
    expect(api.sync).toHaveBeenCalledWith(12)
    api.list.mockResolvedValueOnce({ data: { pending: 4, pendingMethods: Array.from({ length: 4 }, (_, i) => ({ ...pending, id: i + 1, qualifiedName: `shop:find${i}` })) } })
    done({ data: { projectId: 12, projectCode: 'shop', capabilityCount: 6 } })
    await flushPromises()
    expect(wrapper.emitted('changed')).toHaveLength(1)
    expect(wrapper.text()).toContain('待确认变更 (4)')
  })

  it('防止项目错配、旧会话和无效响应触发刷新', async () => {
    await start()
    api.sync.mockResolvedValueOnce({ data: { projectId: 13, projectCode: 'shop', capabilityCount: 1 } })
    await click('同步 SDK')
    expect(wrapper.text()).toContain('无法核实 SDK 同步结果')
    let done!: (result: unknown) => void
    api.sync.mockImplementation(() => new Promise(resolve => { done = resolve }))
    await click('同步 SDK')
    api.auth.platformSessionId.value = 'another'
    await flushPromises()
    done({ data: { projectId: 12, projectCode: 'shop', capabilityCount: 3 } })
    await flushPromises()
    expect(wrapper.emitted('changed')).toBeUndefined()
    expect(wrapper.text()).not.toContain('无法核实 SDK 同步结果')
  })

  it('只读用户只保留可读操作，失权后卸载变更抽屉', async () => {
    api.auth.platformSessionUser.value = { permissionGrants: [read, { ...write, scopeValue: 'unrelated' }] }
    await start('changes')
    expect(wrapper.findComponent(CapabilityChangesDrawer).exists()).toBe(true)
    expect(wrapper.text()).not.toContain('同步 SDK')
    expect(wrapper.text()).not.toContain('添加能力')
    await click('查看详情')
    expect(document.body.textContent).not.toContain('接受变化')
    api.auth.platformSessionUser.value = { permissionGrants: [] }
    await flushPromises()
    expect(wrapper.findComponent(CapabilityChangesDrawer).exists()).toBe(false)
    expect(api.sync).not.toHaveBeenCalled()
  })

  it('区分来源不可用和变更摘要失败，支持各自重试', async () => {
    api.projects.mockResolvedValueOnce({ data: [{ ...project, projectCode: 'unrelated' }] })
    api.list.mockRejectedValueOnce(new Error('timeout'))
    await start()
    expect(wrapper.text()).toContain('无法确认项目来源')
    expect(wrapper.text()).toContain('待确认变更数量读取失败')
    expect(wrapper.text()).not.toContain('同步 SDK')
    await click('重试')
    await click('重新读取')
    expect(wrapper.text()).toContain('同步 SDK')
    expect(wrapper.text()).toContain('待确认变更 (1)')
    expect(wrapper.text()).not.toContain('读取失败')
  })

  it('纯文档项目显示重扫和导入，导入只传有权项目，新增详情事件不重复关闭', async () => {
    api.projects.mockResolvedValueOnce({ data: [
      { ...project, projectKind: 'SCAN', openapiDocumentUploaded: true }, { ...project, id: 25, projectCode: 'unrelated' },
    ] })
    await start()
    expect(wrapper.text()).not.toContain('同步 SDK')
    await choose('更多', '重新扫描文档')
    await choose('添加能力', '导入 OpenAPI / Postman / HAR')
    expect(wrapper.emitted('tool')).toEqual([['rescan'], ['batch']])
    const http = wrapper.getComponent(ResourceHttpTools)
    expect(http.props('projects')).toHaveLength(1)
    http.vm.$emit('detail', 78)
    expect(wrapper.emitted('detail')).toEqual([[78]])
    expect(wrapper.emitted('tool')).toHaveLength(2)
  })

  it('隐藏旧分类维护并就地提供业务方法示例，全局授权才能跨项目检索', async () => {
    await start()
    expect(document.body.textContent).not.toContain('维护原业务方法分类')
    expect(document.body.textContent).not.toContain('维护原 HTTP API 分类')
    expect(document.body.textContent).not.toContain('跨项目检索业务方法')
    api.auth.platformSessionUser.value = { permissionGrants: [write, { ...read, scopeType: 'GLOBAL', scopeValue: '*' }] }
    await flushPromises()
    await choose('更多', '跨项目检索业务方法')
    expect(wrapper.emitted('search')).toHaveLength(1)
    await choose('添加能力', '声明 SDK 业务方法')
    expect(document.body.textContent).toContain('ReachCapability')
    expect(api.sync).not.toHaveBeenCalled()
    expect(router.currentRoute.value.fullPath).not.toBe('/shop/sdk-access')
  })
})
