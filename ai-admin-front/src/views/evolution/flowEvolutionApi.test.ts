import { describe, expect, it, vi } from 'vitest'
import { crystallizeFlowEvolution, getFlowEvolutionOverview, updateFlowEvolutionAutoDraft } from '@/api/flowEvolution'

const transport = vi.hoisted(() => ({ get: vi.fn(), put: vi.fn(), post: vi.fn() }))
vi.mock('@/api/request', () => ({ controlRequest: transport }))

describe('流程改进工作台请求', () => {
  it('按项目更新自动起草策略', () => {
    updateFlowEvolutionAutoDraft('业务/订单', false)
    expect(transport.put).toHaveBeenCalledWith(
      '/api/flow-evolution/projects/' + encodeURIComponent('业务/订单') + '/auto-draft',
      { autoDraftReadonlyFlows: false },
      { errorFeedback: 'local' },
    )
  })

  it('从同一工作台读取总览并按样本证据起草', () => {
    const scope = { projectCode: 'erp', days: 30 }
    getFlowEvolutionOverview(scope)
    expect(transport.get).toHaveBeenCalledWith('/api/flow-evolution/overview', expect.objectContaining({ params: scope }))
    const draft = { ...scope, agentId: 'orders', sourceRefs: ['erp:createOrder'], evidenceId: 'a'.repeat(64) }
    crystallizeFlowEvolution(draft)
    expect(transport.post).toHaveBeenCalledWith('/api/flow-evolution/crystallize', draft, expect.anything())
  })
})
