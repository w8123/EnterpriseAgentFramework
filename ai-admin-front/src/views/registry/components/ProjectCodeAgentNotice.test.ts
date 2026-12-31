import { flushPromises, mount } from '@vue/test-utils'
import { type Ref } from 'vue'
import ElementPlus from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { platformSessionUser } from '@/auth/platformSession'
import type { PlatformUserProfile } from '@/utils/platformAuth'
import ProjectCodeAgentNotice from './ProjectCodeAgentNotice.vue'

const api = vi.hoisted(() => ({ agents: vi.fn(), registrations: vi.fn() }))
vi.mock('@/api/workflow', () => ({ listAgents: api.agents }))
vi.mock('@/api/sdkAgentRegistration', () => ({ getPendingAgentRegistrations: api.registrations }))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  return { platformSessionId: ref('account-a'), platformSessionUser: ref(null) }
})

function grants(permissions: string[]) {
  ;(platformSessionUser as Ref<PlatformUserProfile | null>).value = {
    userId: 1,
    username: 'tester',
    permissionGrants: permissions.map(permissionCode => ({
      permissionCode,
      scopeType: 'PROJECT',
      scopeValue: 'mall',
    })),
  }
}

function deferred<T>() {
  let resolve!: (result: T) => void
  const promise = new Promise<T>(done => { resolve = done })
  return { resolve, promise }
}

let view: ReturnType<typeof mount> | null = null

function start(props: { projectId?: number; projectCode?: string; refreshTrigger?: number } = {}) {
  view = mount(ProjectCodeAgentNotice, {
    props: { projectId: 1, projectCode: 'mall', ...props },
    global: { plugins: [ElementPlus] },
  })
}

beforeEach(() => {
  vi.resetAllMocks()
  grants(['*'])
  api.registrations.mockResolvedValue({ data: { projectId: 1, projectCode: 'mall', items: [] } })
  api.agents.mockResolvedValue({ data: [] })
})

afterEach(() => {
  view?.unmount()
  view = null
})

describe('ProjectCodeAgentNotice', () => {
  it('stays completely invisible for projects with zero code agents and zero pending attempts', async () => {
    start()
    await flushPromises()
    expect(view!.find('.project-code-agent-notice').exists()).toBe(false)
    expect(view!.text()).toBe('')
  })

  it('surfaces a missing model grant warning with direct grant and detail actions', async () => {
    api.registrations.mockResolvedValue({
      data: {
        projectId: 1,
        projectCode: 'mall',
        items: [{
          code: 'after-sales',
          revision: 3,
          diagnostic: 'SDK_AGENT_MODEL_GRANT_REQUIRED',
          modelAlias: 'customer-service',
          currentModelStatus: 'NOT_GRANTED',
        }],
      },
    })
    start()
    await flushPromises()
    expect(view!.text()).toContain('代码 Agent「after-sales」登记受阻：缺少模型别名 customer-service 授权')
    expect(view!.text()).toContain('代码定义的 Agent / Workflow')
    const grantBtn = view!.findAll('button').find(btn => btn.text().includes('立即授权模型别名'))!
    const detailBtn = view!.findAll('button').find(btn => btn.text().includes('查看接入详情'))!
    await grantBtn.trigger('click')
    await detailBtn.trigger('click')
    expect(view!.emitted('open-resource-grants')).toEqual([[{ modelAlias: 'customer-service' }]])
    expect(view!.emitted('open-detail')).toHaveLength(1)
  })

  it('hides the grant shortcut for read-only users while keeping detail inspection available', async () => {
    grants(['platform:read', 'agent:read', 'workflow:read'])
    api.registrations.mockResolvedValue({
      data: {
        projectId: 1,
        projectCode: 'mall',
        items: [{
          code: 'after-sales',
          revision: 3,
          diagnostic: 'SDK_AGENT_EXECUTOR_GRANT_REQUIRED',
        }],
      },
    })
    start()
    await flushPromises()
    expect(view!.text()).toContain('缺少只读执行器授权')
    expect(view!.text()).not.toContain('配置执行器授权')
    expect(view!.text()).toContain('查看接入详情')
  })

  it('summarizes draft or stale code agents with a compact warning notice', async () => {
    api.agents.mockResolvedValue({
      data: [
        { id: 'a1', projectId: 1, projectCode: 'mall', name: '售后助手', definitionAuthority: 'SDK', configStatus: 'DRAFT' },
        { id: 'a2', projectId: 1, projectCode: 'mall', name: '订单助手', definitionAuthority: 'SDK', configStatus: 'ACTIVE', staleWorkflowToolCount: 1 },
        { id: 'a3', projectId: 1, projectCode: 'mall', name: '可视化助手', definitionAuthority: 'STUDIO', configStatus: 'DRAFT' },
      ],
    })
    start()
    await flushPromises()
    expect(view!.text()).toContain('本项目已通过代码声明 2 个 Agent（1 个待发布，1 个仍绑定旧版 Workflow）')
    const detailBtn = view!.findAll('button').find(btn => btn.text().includes('查看依赖与发布状态'))!
    await detailBtn.trigger('click')
    expect(view!.emitted('open-detail')).toHaveLength(1)
  })

  it('shows a minimal info summary when all code agents are published and up to date', async () => {
    api.agents.mockResolvedValue({
      data: [
        { id: 'a1', projectId: 1, projectCode: 'mall', name: '订单助手', definitionAuthority: 'SDK', configStatus: 'ACTIVE', staleWorkflowToolCount: 0 },
      ],
    })
    start()
    await flushPromises()
    expect(view!.text()).toContain('本项目已通过代码声明 1 个 Agent')
    expect(view!.text()).toContain('查看依赖状态')
  })

  it('shows a retryable warning on load error and discards stale responses on project switch', async () => {
    api.registrations.mockRejectedValueOnce(new Error('network error'))
    start()
    await flushPromises()
    expect(view!.text()).toContain('暂时无法核对本项目的代码 Agent 接入状态')

    const stale = deferred<unknown>()
    api.registrations.mockReturnValueOnce(stale.promise)
    api.agents.mockResolvedValueOnce({ data: [] })
    const retryBtn = view!.findAll('button').find(btn => btn.text().includes('重试'))!
    await retryBtn.trigger('click')

    await view!.setProps({ projectId: 2, projectCode: 'other' })
    stale.resolve({
      data: {
        projectId: 1,
        projectCode: 'mall',
        items: [{ code: 'old', revision: 1, diagnostic: 'SDK_AGENT_MODEL_GRANT_REQUIRED', modelAlias: 'old-m', currentModelStatus: 'NOT_GRANTED' }],
      },
    })
    await flushPromises()
    expect(view!.find('.project-code-agent-notice').exists()).toBe(false)
  })
})
