import { afterEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, shallowMount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { markPlatformSessionAnonymous, markPlatformSessionAuthenticated } from '@/auth/platformSession'
import type { PlatformPermissionGrant } from '@/utils/platformAuth'
import type { WorkflowWorkingCopyState } from '@/types/workflow'
import WorkflowStudio from './WorkflowStudio.vue'

const http = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn() }))
vi.mock('@/api/request', () => ({ controlRequest: http, modelRequest: http }))
vi.mock('@vue-flow/core', async importOriginal => {
  const flow = await importOriginal<typeof import('@vue-flow/core')>()
  return {
    ...flow,
    VueFlow: { name: 'VueFlow', render: () => null },
    useVueFlow: () => ({ ...flow.useVueFlow(), fitView: vi.fn() }),
  }
})
vi.mock('./studio-panels/NodeConfigPanel.vue', () => ({ default: { name: 'NodeConfigPanel' } }))
vi.mock('vue-router', async importOriginal => ({
  ...await importOriginal<typeof import('vue-router')>(),
  useRoute: () => ({ params: { workflowId: 'wf-1' }, query: {} }),
  useRouter: () => ({ push: vi.fn(), resolve: () => ({ href: '#eval' }) }),
}))

enableAutoUnmount(afterEach)
afterEach(() => {
  markPlatformSessionAnonymous(false)
  vi.unstubAllGlobals()
})

const evaluate = 'agent:evaluate'
function signIn(permissionGrants?: PlatformPermissionGrant[], permissions = [evaluate]) {
  markPlatformSessionAuthenticated({
    sessionId: 'studio-session', expiresAt: '2099-01-01T00:00:00Z',
    principal: { userId: 1, username: 'tester', permissions, permissionGrants },
  })
}

async function mountStudio(scope: Pick<WorkflowWorkingCopyState, 'projectId' | 'projectCode' | 'resourceActions'>) {
  const state: WorkflowWorkingCopyState = {
    workflowId: 'wf-1', status: 'DRAFT', revision: 'r1', ...scope,
    graphSpecJson: '{"schemaVersion":2,"nodes":[],"edges":[],"entryNodeId":"","exitNodeIds":[]}',
    improvementReview: {
      kind: 'FLOW_NEW', evidenceId: 'receipt', revision: 'r1', sourceRevision: 'source', edited: false,
      evaluation: { state: 'NOT_EVALUATED', message: '待评测', passed: false },
    },
  }
  http.get.mockImplementation(async (path: string) => ({
    data: path === '/api/workflows/wf-1/working-copy' ? state : [],
  }))
  http.post.mockResolvedValue({ data: { valid: true, errors: [], warnings: [] } })
  vi.stubGlobal('open', vi.fn())
  const view = shallowMount(WorkflowStudio, { global: { plugins: [ElementPlus] } })
  await flushPromises()
  const dialog = view.getComponent({ name: 'WorkflowStudioPublishDialog' })
  expect(dialog.props('improvementReview')).toMatchObject({ evidenceId: 'receipt' })
  return { dialog, header: view.getComponent({ name: 'StudioHeader' }) }
}

describe('WorkflowStudio review access', () => {
  it('checks project scope on display and again on evaluation, including grant revocation', async () => {
    signIn([{ permissionCode: evaluate, scopeType: 'PROJECT', scopeValue: 'other' }])
    const { dialog } = await mountStudio({ projectId: 1, projectCode: 'erp' })
    expect(dialog.props('canEvaluateReview')).toBe(false)
    dialog.vm.$emit('evaluate-review')
    expect(window.open).not.toHaveBeenCalled()

    for (const [scopeType, scopeValue] of [['PROJECT', 'erp'], ['GLOBAL', '*']]) {
      signIn([{ permissionCode: evaluate, scopeType, scopeValue }])
      await flushPromises()
      expect(dialog.props('canEvaluateReview')).toBe(true)
      dialog.vm.$emit('evaluate-review')
    }
    expect(window.open).toHaveBeenCalledTimes(2)
    for (const grants of [[], undefined]) {
      signIn(grants, ['*'])
      dialog.vm.$emit('evaluate-review')
      await flushPromises()
      expect(dialog.props('canEvaluateReview')).toBe(false)
      expect(window.open).toHaveBeenCalledTimes(2)
    }
  })

  it.each([
    { resourceActions: ['READ', 'WRITE', 'DEBUG', 'PUBLISH'], editable: true },
    { resourceActions: ['READ'], editable: false },
  ])('preserves independent workflow actions without granting project evaluation %#', async ({ resourceActions, editable }) => {
    signIn([], ['*'])
    const { header, dialog } = await mountStudio({ projectId: null, projectCode: null, resourceActions })
    expect(header.props('independent')).toBe(true)
    expect(header.props('viewOnly')).toBe(!editable)
    expect(header.props('hideRun')).toBe(!editable)
    expect(header.props('canPublish')).toBe(editable)
    expect(dialog.props('canEvaluateReview')).toBe(false)
  })
})
