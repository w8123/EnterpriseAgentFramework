import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import type { ProjectInstance } from '@/types/registry'
import ProjectDetailActivity from './ProjectDetailActivity.vue'

const api = vi.hoisted(() => ({
  indexes: vi.fn(), check: vi.fn(), tasks: vi.fn(), task: vi.fn(), auth: null as any,
}))
vi.mock('@/api/scanProject', () => ({ runSdkAccessCheck: api.check }))
vi.mock('@/api/aiCodingTasks', () => ({ listAiCodingTasks: api.tasks, getAiCodingTask: api.task }))
vi.mock('@/api/bizIndex', () => ({ getBizIndexList: api.indexes }))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  api.auth = { platformSessionId: ref('session'), platformSessionUser: ref(null) }
  return api.auth
})

const projectRead = { permissionCode: 'platform:read', scopeType: 'PROJECT', scopeValue: 'shop' }
const indexRead = { ...projectRead, permissionCode: 'knowledge:read' }
const instance: ProjectInstance = {
  id: 7, projectId: 1, projectCode: 'shop', instanceId: 'shop-api', host: 'shop-host', port: 8080,
  status: 'OFFLINE', appVersion: '1.2.0', sdkVersion: '1.3.0',
}
const index = { id: 1, projectId: 1, projectCode: 'shop', tenantId: 'default', indexName: '订单索引', indexCode: 'orders', recordCount: 23 }
const defaults = {
  projectId: 1, projectCode: 'shop', canReadIndexes: true, canWriteProject: true, canOpenAccess: true, instances: [instance],
  instancesObservedAt: Date.now(), instancesLoadError: '', loadingInstances: false, purgingOffline: false, offlineInstanceCount: 1,
  refreshTrigger: 0, changingInstances: new Set<string>(),
}
let wrapper: ReturnType<typeof mount<typeof ProjectDetailActivity>>
let router: Router
async function start(props: Partial<typeof defaults> = {}) {
  const page = { template: '<div />' }
  router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/:projectCode', component: page },
    { path: '/biz-index/:code', name: 'BizIndexDetail', component: page },
  ] })
  await router.push('/shop')
  wrapper = mount(ProjectDetailActivity, {
    props: { ...defaults, ...props }, attachTo: document.body, global: { plugins: [router, ElementPlus] },
  })
  await flushPromises()
}
async function click(label: string) {
  const button = Array.from(document.querySelectorAll<HTMLElement>('button,[role="tab"]')).reverse()
    .find(node => node.textContent?.trim() === label || node.getAttribute('aria-label') === label
      || (node.getAttribute('role') === 'tab' && node.textContent?.trim().startsWith(label)))
  expect(button, label).toBeDefined()
  button!.click()
  await flushPromises()
}

beforeEach(() => {
  vi.resetAllMocks()
  api.check.mockResolvedValue({ data: {
    projectId: 1, projectCode: 'shop',
    readiness: [
      { key: 'CODE_READY', label: '代码接入', status: 'PASS', message: '已配置项目' },
      { key: 'RUNTIME_READY', label: '运行就绪', status: 'PASS', message: '检查时在线' },
      { key: 'SDK_CALLBACK_READY', label: '回调', status: 'PASS', message: '已同步' },
    ],
    checks: [{ key: 'PROJECT', label: '项目识别', status: 'PASS', message: '已读取项目 shop' }],
  } })
  api.tasks.mockResolvedValue({ data: [] })
  api.auth.platformSessionId.value = 'session'
  api.auth.platformSessionUser.value = { permissionGrants: [projectRead, indexRead] }
  api.indexes.mockResolvedValue({ data: [index, { ...index, id: 2, projectCode: 'other', indexName: '其他项目' },
    { ...index, id: 3, projectId: 22, indexName: '其他项目' }] })
})
afterEach(() => {
  wrapper?.unmount()
  document.body.innerHTML = ''
})

describe('项目详情运行状态', () => {
  it('保留实例详情、刷新、清理、禁用确认和解除禁用事件', async () => {
    await start()
    expect(wrapper.text()).toContain('业务服务心跳')
    expect(document.body.textContent).not.toContain('shop-api')
    await click('实例心跳')
    expect(document.querySelector('.app-dialog')?.textContent).toContain('shop-api')
    await click('刷新实例')
    await click('清理离线实例')
    expect(wrapper.emitted('refreshInstances')).toHaveLength(1)
    expect(wrapper.emitted('purgeOffline')).toHaveLength(1)
    await click('禁用')
    expect(wrapper.emitted('setInstanceStatus')).toBeUndefined()
    await click('确认禁用')
    expect(wrapper.emitted('setInstanceStatus')).toEqual([[instance, 'DISABLED']])
    const disabled = { ...instance, status: 'DISABLED' as const }
    await wrapper.setProps({ instances: [disabled], offlineInstanceCount: 0 })
    await click('解除禁用')
    expect(wrapper.emitted('setInstanceStatus')?.[1]).toEqual([disabled, 'OFFLINE'])
    await click('shop-api')
    expect(document.querySelector('.app-drawer .activity-details')?.textContent).toContain('shop-host')
  })

  it('分页后清理到单页自动回退，心跳失败展示重试，空态保留接入入口', async () => {
    const rows = Array.from({ length: 11 }, (_, id) => ({ ...instance, id, instanceId: 'node-' + id }))
    await start({ instances: rows })
    wrapper.vm.showInstances()
    await flushPromises()
    document.querySelector<HTMLButtonElement>('.app-dialog .btn-next')!.click()
    await flushPromises()
    expect(document.body.textContent).toContain('node-10')
    await wrapper.setProps({ instances: [instance] })
    expect(document.body.textContent).toContain('shop-api')
    await wrapper.setProps({ instancesLoadError: '心跳读取失败' })
    expect(document.body.textContent).not.toContain('shop-api')
    await click('重新加载实例')
    expect(wrapper.emitted('refreshInstances')).toHaveLength(1)
    await wrapper.setProps({ instancesLoadError: '', instances: [], offlineInstanceCount: 0 })
    await click('查看接入步骤')
    expect(wrapper.emitted('openAccess')).toHaveLength(1)
  })

  it('撤回权限后关闭确认，只读用户不出现治理或未授权页签，也不再请求受限数据', async () => {
    await start()
    await click('实例心跳')
    await click('禁用')
    api.auth.platformSessionUser.value = { permissionGrants: [] }
    await wrapper.setProps({ canWriteProject: false, canReadIndexes: false, refreshTrigger: 1 })
    await flushPromises()
    expect(document.body.textContent).not.toContain('确认禁用')
    expect(wrapper.text()).not.toMatch(/治理|清理离线|业务数据索引|能力变更/)
    await click('实例心跳')
    expect(document.body.textContent).not.toMatch(/治理|清理离线|确认禁用/)
    expect(api.indexes).toHaveBeenCalledTimes(1)
    expect(wrapper.emitted('setInstanceStatus')).toBeUndefined()
  })

  it('只列当前项目的业务索引，保留管理入口，详情带项目和租户', async () => {
    await start()
    expect(wrapper.text()).not.toContain('其他项目')
    await click('管理索引')
    expect(wrapper.emitted('manageIndexes')).toHaveLength(1)
    await click('订单索引')
    expect(router.currentRoute.value).toMatchObject({
      name: 'BizIndexDetail', params: { code: 'orders' }, query: { projectCode: 'shop', tenantId: 'default', tab: 'overview' },
    })
  })

  it('索引失败可以单独重试，实例弹窗与索引列表相互独立', async () => {
    api.indexes.mockRejectedValueOnce(new Error('索引不可用'))
    await start()
    expect(wrapper.find('[role="tab"]').exists()).toBe(false)
    expect(wrapper.text()).not.toMatch(/能力变更|处理记录/)
    expect(wrapper.text()).toContain('索引不可用')
    await click('重新加载')
    expect(wrapper.text()).toContain('订单索引')
    wrapper.vm.showInstances()
    await flushPromises()
    expect(document.body.textContent).toContain('shop-api')
  })

  it('接入检查结合项目和任务结果，心跳按最新实例同步且不重复发起项目检查', async () => {
    const task = { taskId: 't', taskKind: 'PROJECT_ONBOARDING', projectCode: 'shop', projectId: 1 }
    api.tasks.mockResolvedValue({ data: [task] })
    api.task.mockResolvedValue({ data: { task, readiness: [
      { key: 'E2E_READY', status: 'PENDING', label: '登录后对话', message: '尚未验证登录' },
    ] } })
    await start()
    expect(api.check).toHaveBeenCalledWith(1)
    expect(wrapper.get('.runtime-rows').text()).toMatch(/项目注册与配置通过.*业务系统在线需确认.*登录后对话待验证/)
    expect(wrapper.get('.runtime-rows').text()).not.toMatch(/业务能力同步|回调/)
    await wrapper.setProps({ instances: [instance, { ...instance, id: 8, status: 'ONLINE', lastHeartbeatAt: '2026-12-29T09:22:09' }] })
    expect(wrapper.get('.runtime-rows').text()).toContain('业务系统在线通过')
    expect(wrapper.get('.heartbeat').text()).toContain('已在线')
    expect(wrapper.get('.heartbeat').text()).toContain('09:22:09')
    expect(api.check).toHaveBeenCalledTimes(1)
    await click('重新检查')
    expect(api.check).toHaveBeenCalledTimes(2)
    expect(wrapper.emitted('refreshInstances')).toHaveLength(1)
    await click('排查详情')
    expect(document.querySelector('.app-drawer')?.textContent).toContain('已读取项目 shop')
    expect(document.querySelector('.app-drawer')?.textContent).toContain('回调（业务资源诊断）')
    expect(document.querySelector('.app-drawer')?.textContent).toContain('尚未验证登录')
  })

  it('检查失败和心跳失败分别处理，切换账号时丢弃旧结果并关闭实例弹窗', async () => {
    let resolve!: (value: unknown) => void
    api.check.mockReturnValueOnce(new Promise(done => { resolve = done }))
    await start({ instancesLoadError: '读取超时' })
    expect(wrapper.text()).toContain('心跳读取失败')
    await click('实例心跳')
    api.auth.platformSessionId.value = 'new'
    await flushPromises()
    resolve({ data: { projectId: 1, projectCode: 'shop', readiness: [{ key: 'OTHER', label: '旧会话' }] } })
    await flushPromises()
    expect(wrapper.text()).not.toContain('旧会话')
    expect(wrapper.text()).toContain('业务系统在线待验证')
    expect(document.body.textContent).not.toContain('读取超时')
    api.check.mockResolvedValueOnce({ data: { projectId: 9, projectCode: 'shop', readiness: [{ key: 'OTHER', label: '其他项目' }] } })
    await click('重新检查')
    expect(wrapper.text()).toContain('项目检查结果暂时不可用')
    expect(wrapper.text()).not.toContain('其他项目')
    await click('重新检查')
    expect(wrapper.text()).toContain('项目注册与配置')
  })

  it('只读用户不发起写权限检查，纯扫描项目无需 SDK 检查和空心跳卡片', async () => {
    await start({ canWriteProject: false })
    expect(wrapper.text()).not.toContain('重新检查')
    await click('刷新记录')
    expect(api.check).not.toHaveBeenCalled()
    await wrapper.setProps({ canOpenAccess: false, instances: [] })
    expect(wrapper.text()).not.toMatch(/平台接入检查|业务服务心跳/)
  })

  it('切换会话时丢弃旧的索引请求', async () => {
    let resolveIndex!: (value: unknown) => void
    api.indexes.mockReturnValueOnce(new Promise(resolve => { resolveIndex = resolve }))
    await start()
    api.auth.platformSessionId.value = 'next'
    await flushPromises()
    resolveIndex({ data: [{ ...index, indexName: '旧的索引' }] })
    await flushPromises()
    expect(wrapper.text()).toContain('订单索引')
    expect(wrapper.text()).not.toContain('旧的索引')
  })
})
