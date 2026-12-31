import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { type Ref } from 'vue'
import ElementPlus from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { platformSessionUser } from '@/auth/platformSession'
import type { PlatformUserProfile } from '@/utils/platformAuth'
import SdkAgentReadinessDetail from './SdkAgentReadinessDetail.vue'

const api = vi.hoisted(() => ({ detail: vi.fn(), scan: vi.fn() }))
vi.mock('@/api/agent', () => ({ getSdkAgentReadiness: api.detail }))
vi.mock('@/api/scanProject', () => ({ triggerSdkCapabilityScan: api.scan }))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  return { platformSessionId: ref('account-a'), platformSessionUser: ref(null) }
})

function grants(permissions: string[], projectCode = 'mall') {
  ;(platformSessionUser as Ref<PlatformUserProfile | null>).value = {
    userId: 1,
    username: 'tester',
    permissionGrants: permissions.map(permissionCode => ({
      permissionCode,
      scopeType: 'PROJECT',
      scopeValue: projectCode,
    })),
  }
}

function readiness(overrides: Record<string, unknown> = {}) {
  return {
    data: {
      agentId: 'a1',
      projectId: 1,
      projectCode: 'mall',
      sourceRevision: 3,
      configStatus: 'DRAFT',
      enabled: true,
      model: { alias: 'customer-service', status: 'NOT_GRANTED' },
      workflows: [{
        id: 'w1',
        code: 'refund-quote',
        name: '退款试算',
        revision: 2,
        status: 'DRAFT',
        pinnedByActiveAgent: false,
        methods: [{ nodeId: 'calculate', reference: 'mall:order.refund.quote', status: 'NOT_SYNCED' }],
      }],
      ...overrides,
    },
  }
}

let view: ReturnType<typeof mount> | null = null

afterEach(() => {
  view?.unmount()
  view = null
})

beforeEach(() => {
  vi.resetAllMocks()
  grants(['*'])
  api.detail.mockResolvedValue(readiness())
})

describe('SdkAgentReadinessDetail', () => {
  it('opens the owning project change review from a pending workflow dependency', async () => {
    const result = readiness()
    result.data.workflows[0].methods[0].status = 'PENDING_REVIEW'
    api.detail.mockResolvedValueOnce(result)
    view = mount(SdkAgentReadinessDetail, {
      props: { agentId: 'a1', projectId: 1, projectCode: 'mall', showAgentLink: false },
      global: { plugins: [ElementPlus], stubs: { RouterLink: RouterLinkStub } },
    })
    await flushPromises()
    const review = view.findAllComponents(RouterLinkStub).find(link => link.text() === '核对契约变化')
    expect(review?.props('to')).toEqual({ name: 'ProjectBusinessResources', params: { projectCode: 'mall' },
      query: { tab: 'capabilities', projectId: '1', tool: 'changes', changes: 'open', changeMethod: 'mall:order.refund.quote' } })
  })

  it('renders embedded dependency readiness for AgentEdit without self-link and triggers model grant', async () => {
    view = mount(SdkAgentReadinessDetail, {
      props: {
        agentId: 'a1',
        projectId: 1,
        projectCode: 'mall',
        showAgentLink: false,
        showResourceGrantsAction: true,
      },
      global: { plugins: [ElementPlus], stubs: { RouterLink: RouterLinkStub } },
    })
    await flushPromises()

    expect(view.text()).toContain('Agent 修订 3 · 待发布')
    expect(view.text()).not.toContain('查看 Agent 配置')
    expect(view.text()).not.toContain('查看并发布 Agent')
    expect(view.text()).toContain('customer-service')
    expect(view.text()).toContain('项目尚未授权')

    const grantBtn = view.findAll('button').find(btn => btn.text().includes('配置模型别名授权'))!
    await grantBtn.trigger('click')
    expect(view.emitted('open-resource-grants')).toEqual([[{ modelAlias: 'customer-service' }]])
  })

  it('scans project capabilities, reloads readiness, and resets scanning state', async () => {
    api.scan.mockResolvedValue({ data: { projectId: 1, projectCode: 'mall', capabilityCount: 2 } })
    view = mount(SdkAgentReadinessDetail, {
      props: {
        agentId: 'a1',
        projectId: 1,
        projectCode: 'mall',
        showAgentLink: false,
      },
      global: { plugins: [ElementPlus], stubs: { RouterLink: RouterLinkStub } },
    })
    await flushPromises()

    api.detail.mockResolvedValueOnce(readiness({
      model: { alias: 'customer-service', status: 'AVAILABLE' },
      workflows: [{
        id: 'w1',
        code: 'refund-quote',
        name: '退款试算',
        revision: 2,
        status: 'PUBLISHED',
        activeVersion: 'v2',
        pinnedByActiveAgent: false,
        methods: [{ nodeId: 'calculate', reference: 'mall:order.refund.quote', status: 'ACCEPTED' }],
      }],
    }))

    const scanBtn = view.findAll('button').find(btn => btn.text().includes('扫描并同步业务方法'))!
    await scanBtn.trigger('click')
    await flushPromises()

    expect(api.scan).toHaveBeenCalledWith(1)
    expect(view.text()).toContain('已扫描 2 个业务方法')
    expect(view.text()).toContain('契约已就绪')
    const scanningEvents = view.emitted('scanning-change') || []
    expect(scanningEvents[scanningEvents.length - 1]).toEqual([false])
  })

  it('does not fetch readiness when project read permissions are missing', async () => {
    grants(['platform:read'])
    view = mount(SdkAgentReadinessDetail, {
      props: { agentId: 'a1', projectId: 1, projectCode: 'mall' },
      global: { plugins: [ElementPlus], stubs: { RouterLink: RouterLinkStub } },
    })
    await flushPromises()

    expect(api.detail).not.toHaveBeenCalled()
    expect(view.text()).toContain('查看依赖状态需要本项目 Agent、Workflow 和项目的读取权限')
  })
})
