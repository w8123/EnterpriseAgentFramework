import { effectScope, ref, type Ref } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import type { PlatformUserProfile } from '@/utils/platformAuth'
import { useProjectDetailSummary } from './useProjectDetailSummary'

const api = vi.hoisted(() => ({ resources: vi.fn(), changes: vi.fn(), agents: vi.fn(), workflows: vi.fn() }))
vi.mock('@/api/projectBusinessResources', () => ({ getBusinessResources: api.resources }))
vi.mock('@/api/registry', () => ({ listCapabilityChanges: api.changes }))
vi.mock('@/api/workflow', () => ({ getAgentStatistics: api.agents, searchWorkflows: api.workflows }))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  return { platformSessionId: ref(''), platformSessionUser: ref(null) }
})

const session = platformSessionId as Ref<string>
const user = platformSessionUser as Ref<PlatformUserProfile | null>
const mall = { projectId: 3, projectCode: 'mall' }
let scope: ReturnType<typeof effectScope>

function grant(permissions: string[], code = 'mall') {
  user.value = {
    userId: 9,
    username: 'tester',
    permissionGrants: permissions.map(permissionCode => ({
      permissionCode, scopeType: 'PROJECT', scopeValue: code,
    })),
  }
}

function start(notice = ref<number | null | undefined>(null)) {
  const project = ref({ id: 3, projectCode: 'mall' })
  const trigger = ref(0)
  const summary = scope.run(() => useProjectDetailSummary(project, trigger, notice))!
  return { ...summary, project, trigger }
}

beforeEach(() => {
  scope = effectScope()
  vi.resetAllMocks()
  session.value = 'session-1'
  grant(['*'])
  api.resources.mockResolvedValue({ data: { ...mall, modules: [], resources: [] } })
  api.changes.mockResolvedValue({ data: { records: [], total: 4, pending: 4 } })
  api.agents.mockResolvedValue({ data: { totalAgents: 3 } })
  api.workflows.mockResolvedValue({ data: { records: [mall], total: 5 } })
})

afterEach(() => scope.stop())

describe('useProjectDetailSummary', () => {
  it('按业务资源管理口径统计非归档模块和去重的业务方法、HTTP API，只读一条工作流取总数', async () => {
    const resource = { subjectId: 1, qualifiedName: 'items', referenceModuleKeys: ['a', 'b'] }
    api.resources.mockResolvedValue({ data: {
      ...mall,
      modules: [{ status: 'ACTIVE' }, { status: 'ARCHIVING' }, { status: 'ARCHIVED' }],
      resources: [
        { ...resource, subjectType: 'PAGE', actionCount: 7 },
        { ...resource, subjectType: 'BUSINESS_METHOD' },
        { ...resource, subjectType: 'BUSINESS_METHOD', subjectId: 2, status: 'REMOVED' },
        { ...resource, subjectType: 'HTTP_API' },
      ],
    } })
    const summary = start()
    await flushPromises()
    expect(summary.moduleCount.value).toBe(2)
    expect(summary.capabilityCount.value).toBe(2)
    expect(summary.pendingChanges.value).toBe(4)
    expect(summary.agentCount.value).toBe(3)
    expect(summary.workflowCount.value).toBe(5)
    expect(api.resources).toHaveBeenCalledWith('mall')
    expect(api.changes).toHaveBeenCalledWith('mall', { state: 'PENDING', current: 1, size: 0 })
    expect(api.agents).toHaveBeenCalledWith(mall, { errorFeedback: 'local' })
    expect(api.workflows).toHaveBeenCalledWith({ ...mall, current: 1, size: 1 }, { errorFeedback: 'local' })
    summary.project.value = { id: 3, projectCode: 'mall' }
    await flushPromises()
    expect(api.resources).toHaveBeenCalledTimes(1)
  })

  it('无目标项目读权限、无会话或项目编码缺失时不请求', async () => {
    grant(['*'], 'other')
    const summary = start()
    await flushPromises()
    session.value = ''
    grant(['*'])
    await flushPromises()
    session.value = 'session-2'
    summary.project.value.projectCode = ' '
    await flushPromises()
    expect(api.resources).not.toHaveBeenCalled()
    expect(api.changes).not.toHaveBeenCalled()
    expect(api.agents).not.toHaveBeenCalled()
    expect(api.workflows).not.toHaveBeenCalled()
    expect(summary.loading.value).toBe(false)
  })

  it('按项目独立控制 Agent 和 Workflow 统计，撤权时清除原有数字', async () => {
    grant(['platform:read', 'agent:read'])
    const summary = start(ref(10))
    await flushPromises()
    expect(summary.agentCount.value).toBe(3)
    expect(api.workflows).not.toHaveBeenCalled()
    expect(summary.workflowCount.value).toBeUndefined()
    grant(['platform:read', 'workflow:read'])
    await flushPromises()
    expect(api.agents).toHaveBeenCalledTimes(1)
    expect(summary.agentCount.value).toBeUndefined()
    expect(summary.workflowCount.value).toBe(5)
    grant([])
    await flushPromises()
    expect(summary.workflowCount.value).toBeUndefined()
    expect(summary.moduleCount.value).toBeUndefined()
    expect(summary.pendingChanges.value).toBeUndefined()
  })

  it('待确认数请求失败、项目不匹配或数据无效时仅隐藏待确认数，刷新后恢复', async () => {
    api.changes.mockRejectedValueOnce(new Error('unavailable'))
      .mockResolvedValueOnce({ data: { records: [{ projectCode: 'other' }], pending: 1, total: 1 } })
      .mockResolvedValueOnce({ data: { records: [], pending: -1, total: 0 } })
      .mockResolvedValueOnce({ data: { records: [], pending: 0, total: 0 } })
    const summary = start()
    await flushPromises()
    expect(summary.pendingChanges.value).toBeUndefined()
    expect(summary.moduleCount.value).toBe(0)
    await summary.refresh()
    expect(summary.pendingChanges.value).toBeUndefined()
    await summary.refresh()
    expect(summary.pendingChanges.value).toBeUndefined()
    await summary.refresh()
    expect(summary.pendingChanges.value).toBe(0)
    summary.trigger.value++
    await flushPromises()
    expect(summary.pendingChanges.value).toBe(4)
  })

  it('提示已挂载且可读取 Agent 列表时复用全量计数，提示未取得数据时不补发请求', async () => {
    const notice = ref<number | null | undefined>()
    const summary = start(notice)
    await flushPromises()
    expect(summary.agentCount.value).toBeUndefined()
    notice.value = 7
    await flushPromises()
    expect(summary.agentCount.value).toBe(7)
    expect(api.agents).not.toHaveBeenCalled()
    expect(api.resources).toHaveBeenCalledTimes(1)
    notice.value = null
    await flushPromises()
    expect(summary.agentCount.value).toBe(3)
  })

  it('错项目和失败响应独立降级，刷新后保留真实零值', async () => {
    api.resources.mockResolvedValueOnce({ data: { ...mall, projectId: 4, modules: [], resources: [] } })
    api.workflows.mockResolvedValueOnce({ data: { records: [{ ...mall, projectCode: 'other' }], total: 5 } })
    const summary = start()
    await flushPromises()
    expect(summary.moduleCount.value).toBeUndefined()
    expect(summary.capabilityCount.value).toBeUndefined()
    expect(summary.workflowCount.value).toBeUndefined()
    expect(summary.agentCount.value).toBe(3)
    api.resources.mockRejectedValueOnce(new Error('unavailable'))
    api.agents.mockResolvedValueOnce({ data: { totalAgents: -1 } })
    await summary.refresh()
    expect(summary.capabilityCount.value).toBeUndefined()
    expect(summary.agentCount.value).toBeUndefined()
    expect(summary.workflowCount.value).toBe(5)
    api.agents.mockResolvedValueOnce({ data: { totalAgents: 0 } })
    api.workflows.mockResolvedValueOnce({ data: { records: [], total: 0 } })
    summary.trigger.value++
    await flushPromises()
    expect(summary.moduleCount.value).toBe(0)
    expect(summary.capabilityCount.value).toBe(0)
    expect(summary.agentCount.value).toBe(0)
    expect(summary.workflowCount.value).toBe(0)
  })

  it.each(['project', 'session', 'refresh', 'dispose'])('%s 变化后忽略旧请求的迟到结果', async change => {
    let resolve!: (response: unknown) => void
    let resolveChanges!: (response: unknown) => void
    api.agents.mockReturnValueOnce(new Promise(done => { resolve = done }))
    api.changes.mockReturnValueOnce(new Promise(done => { resolveChanges = done }))
    const summary = start()
    await flushPromises()
    expect(summary.loading.value).toBe(true)
    if (change === 'project') {
      grant(['*'], 'erp')
      summary.project.value = { id: 4, projectCode: 'erp' }
    } else if (change === 'session') {
      session.value = 'session-2'
    } else if (change === 'refresh') {
      summary.trigger.value++
    } else {
      scope.stop()
    }
    await flushPromises()
    resolve({ data: { totalAgents: 99 } })
    resolveChanges({ data: { records: [{ projectCode: 'mall' }], total: 99, pending: 99 } })
    await flushPromises()
    expect(summary.agentCount.value).toBe(change === 'dispose' ? undefined : 3)
    expect(summary.pendingChanges.value).toBe(change === 'dispose' ? undefined : 4)
  })
})
