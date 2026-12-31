import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { type Ref } from 'vue'
import ElementPlus from 'element-plus'
import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
import { platformSessionUser } from '@/auth/platformSession'
import type { PlatformUserProfile } from '@/utils/platformAuth'
import SdkAgentReadinessPanel from './SdkAgentReadinessPanel.vue'

const api = vi.hoisted(() => ({ agents: vi.fn(), detail: vi.fn(), scan: vi.fn() }))
const registrations = vi.hoisted(() => vi.fn())
vi.mock('@/api/sdkAgentRegistration', () => ({ getPendingAgentRegistrations: registrations }))
vi.mock('@/api/workflow', () => ({ listAgents: api.agents }))
vi.mock('@/api/agent', () => ({ getSdkAgentReadiness: api.detail }))
vi.mock('@/api/scanProject', () => ({ triggerSdkCapabilityScan: api.scan }))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  return { platformSessionId: ref('account-a'), platformSessionUser: ref(null) }
})
const agent = { projectId: 1, projectCode: 'mall', id: 'a1', name: '订单助手', sourceCode: 'orders', definitionAuthority: 'SDK' }
function details(status = 'NOT_SYNCED') {
  return { data: { projectId: 1, projectCode: 'mall', agentId: 'a1', enabled: true, configStatus: 'DRAFT', sourceRevision: 2,
    model: { alias: 'customer-service', status: 'AVAILABLE' }, workflows: [{ id: 'w1', code: 'order-status', status: 'DRAFT',
      methods: [{ nodeId: 'lookup', reference: 'mall:myOrder', status }] }] } }
}
function grants(permissions: string[]) {
  ;(platformSessionUser as Ref<PlatformUserProfile | null>).value = { userId: 1, username: 'tester',
    permissionGrants: permissions.map(permissionCode => ({ permissionCode, scopeType: 'PROJECT', scopeValue: 'mall' })) }
}
function deferred<T>() {
  let resolve!: (result: T) => void
  const promise = new Promise<T>(done => { resolve = done })
  return { resolve, promise }
}
let view: ReturnType<typeof mount>
function start() {
  view = mount(SdkAgentReadinessPanel, { props: { projectId: 1, projectCode: 'mall' }, global: {
    plugins: [ElementPlus], stubs: { RouterLink: RouterLinkStub },
  } })
}
beforeEach(() => {
  vi.resetAllMocks()
  grants(['*'])
  registrations.mockResolvedValue({ data: { projectId: 1, projectCode: 'mall', items: [] } })
  api.agents.mockResolvedValue({ data: [agent] })
  api.detail.mockResolvedValue(details())
})
afterEach(() => view?.unmount())
describe('SDK Agent readiness in the project workbench', () => {
  it('shows the rejected revision before an Agent exists and rechecks its model grant', async () => {
    api.agents.mockResolvedValue({ data: [] })
    const item = { code: 'stock', revision: 7, diagnostic: 'SDK_AGENT_MODEL_GRANT_REQUIRED',
      modelAlias: 'catalog', currentModelStatus: 'NOT_GRANTED' }
    registrations.mockResolvedValue({ data: { projectId: 1, projectCode: 'mall', items: [item] } })
    start(); await flushPromises()
    expect(view.text()).toContain('待完成的 Agent 登记')
    expect(view.text()).toContain('模型 catalog')
    expect(view.text()).toContain('为该模型别名启用「代码定义的 Agent / Workflow」')
    item.currentModelStatus = 'AVAILABLE'
    await view.find('button').trigger('click'); await flushPromises()
    expect(view.text()).toContain('等待业务服务在成功心跳后重新登记')
  })
  it('scans the current project once, reloads owner facts and links both release steps', async () => {
    const scan = deferred<unknown>()
    api.scan.mockReturnValue(scan.promise)
    start(); await flushPromises()
    expect(view.text()).toContain('mall:myOrder')
    expect(view.text()).toContain('尚未同步')
    expect(view.text()).not.toContain('查看并发布 Workflow')
    expect(view.text()).not.toContain('查看并发布 Agent')
    const button = view.findAll('button').find(item => item.text().includes('扫描并同步业务方法'))!
    await button.trigger('click'); await button.trigger('click')
    expect(api.scan).toHaveBeenCalledOnce()
    expect(api.scan).toHaveBeenCalledWith(1)
    api.detail.mockResolvedValue(details('PENDING_REVIEW'))
    scan.resolve({ data: { projectId: 1, projectCode: 'mall', capabilityCount: 4 } })
    await flushPromises()
    expect(view.text()).toContain('已扫描 4 个业务方法')
    expect(view.text()).toContain('契约待接纳')
    expect(view.text()).not.toContain('扫描并同步业务方法')
    expect(view.findAllComponents(RouterLinkStub).map(link => link.props('to'))).toContainEqual({
      name: 'WorkflowStudio', params: { workflowId: 'w1' }, query: { projectId: '1', projectCode: 'mall' },
    })
  })
  it('guides publication in dependency order', async () => {
    const result = details('ACCEPTED')
    api.detail.mockResolvedValue(result)
    start(); await flushPromises()
    expect(view.text()).toContain('查看并发布 Workflow')
    expect(view.text()).not.toContain('查看并发布 Agent')
    result.data.workflows[0].status = 'PUBLISHED'
    await view.find('button').trigger('click'); await flushPromises()
    expect(view.text()).toContain('查看并发布 Agent')
    expect(view.text()).not.toContain('查看并发布 Workflow')
  })
  it('shows load errors and retries without presenting an unsynced or empty state', async () => {
    api.detail.mockRejectedValueOnce(new Error('owner unavailable'))
    start(); await flushPromises()
    expect(view.get('[role=alert]').text()).toContain('暂时无法核对')
    expect(view.text()).not.toContain('尚未同步')
    await view.find('button').trigger('click'); await flushPromises()
    expect(view.text()).toContain('尚未同步')
  })
  it('hides scan for read-only users and discards responses after switching project scope', async () => {
    grants(['agent:read', 'workflow:read', 'platform:read'])
    start(); await flushPromises()
    expect(view.text()).toContain('请有本项目写权限的管理员')
    expect(view.text()).not.toContain('查看并发布 Agent')
    const stale = deferred<unknown>()
    api.detail.mockReturnValue(stale.promise)
    await view.find('button').trigger('click'); await flushPromises()
    await view.setProps({ projectId: 2, projectCode: 'private' })
    stale.resolve(details()); await flushPromises()
    expect(view.text()).not.toContain('mall:myOrder')
    expect(api.agents).toHaveBeenCalledTimes(2)
  })
  it('shows the effective Agent pin and clears the old-version claim when that evidence disappears', async () => {
    const { data } = details('ACCEPTED')
    const flow = { ...data.workflows[0], activeVersion: 'release-2', pinnedByActiveAgent: false, pinnedVersions: ['release-1'] }
    api.detail.mockResolvedValue({ data: { ...data, configStatus: 'ACTIVE', workflows: [flow] } })
    start(); await flushPromises()
    expect(view.text()).toContain('当前 Agent 固定版本 release-1')
    expect(view.text()).toContain('仍绑定先前发布的版本')
    flow.pinnedVersions = []
    await view.find('button').trigger('click'); await flushPromises()
    expect(view.text()).not.toContain('仍绑定先前发布的版本')
  })
  it('rejects a response for another project', async () => {
    const wrong = details()
    wrong.data.projectCode = 'other'
    api.detail.mockResolvedValue(wrong)
    start(); await flushPromises()
    expect(view.get('[role=alert]').text()).toContain('暂时无法核对')
    expect(view.text()).not.toContain('mall:myOrder')
  })
  it('hides completely when hideWhenEmpty is enabled and project uses hybrid mode with zero code agents', async () => {
    api.agents.mockResolvedValue({ data: [] })
    registrations.mockResolvedValue({ data: { projectId: 1, projectCode: 'mall', items: [] } })
    view = mount(SdkAgentReadinessPanel, {
      props: { projectId: 1, projectCode: 'mall', hideWhenEmpty: true },
      global: { plugins: [ElementPlus], stubs: { RouterLink: RouterLinkStub } },
    })
    await flushPromises()
    expect(view.find('.sdk-readiness').exists()).toBe(false)
  })
  it('emits open-resource-grants with missing model alias when clicking grant shortcut', async () => {
    api.agents.mockResolvedValue({ data: [] })
    registrations.mockResolvedValue({
      data: {
        projectId: 1,
        projectCode: 'mall',
        items: [{ code: 'stock', revision: 7, diagnostic: 'SDK_AGENT_MODEL_GRANT_REQUIRED', modelAlias: 'catalog', currentModelStatus: 'NOT_GRANTED' }],
      },
    })
    view = mount(SdkAgentReadinessPanel, {
      props: { projectId: 1, projectCode: 'mall', hideWhenEmpty: true, showResourceGrantsAction: true },
      global: { plugins: [ElementPlus], stubs: { RouterLink: RouterLinkStub } },
    })
    await flushPromises()
    const grantBtn = view.findAll('button').find((b) => b.text().includes('立即授权此模型别名'))!
    await grantBtn.trigger('click')
    expect(view.emitted('open-resource-grants')).toEqual([[{ modelAlias: 'catalog' }]])
    grants(['platform:read', 'agent:read', 'workflow:read'])
    await flushPromises()
    expect(view.text()).toContain('模型 catalog')
    expect(view.text()).not.toContain('立即授权此模型别名')
  })
})
