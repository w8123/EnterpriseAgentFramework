import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import WorkflowTimeTravelDrawer from './WorkflowTimeTravelDrawer.vue'

const govApi = vi.hoisted(() => ({
  getConsoleWorkflowExecution: vi.fn(),
  getConsoleWorkflowExecutionTrace: vi.fn(),
  listConsoleWorkflowCheckpoints: vi.fn(),
  getConsoleWorkflowCheckpoint: vi.fn(),
  updateConsoleWorkflowExecutionState: vi.fn(),
  recoverConsoleWorkflowExecution: vi.fn(),
  listConsoleWorkflowFeedback: vi.fn(),
  submitConsoleWorkflowFeedback: vi.fn(),
}))

const evalApi = vi.hoisted(() => ({
  listEvalOpsDatasets: vi.fn(),
  createEvalOpsDataset: vi.fn(),
  createEvalOpsDatasetVersionFromFeedback: vi.fn(),
}))

vi.mock('@/api/workflowExecutionGovernance', () => govApi)
vi.mock('@/api/agentEval', () => evalApi)
vi.mock('vue-router', () => ({
  useRouter: () => ({ push: vi.fn() }),
}))

describe('WorkflowTimeTravelDrawer', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    govApi.getConsoleWorkflowExecution.mockResolvedValue({
      data: {
        executionId: 'wfexec_1001',
        traceId: 'trace_1001',
        projectCode: 'orders',
        workflowCode: 'refund-review',
        workflowId: 'wf-refund',
        versionId: 88,
        status: 'WAITING_INPUT',
        code: 'WORKFLOW_BREAKPOINT_PAUSED',
      },
    })
    govApi.listConsoleWorkflowCheckpoints.mockResolvedValue({
      data: {
        projectCode: 'orders',
        executionId: 'wfexec_1001',
        items: [
          {
            checkpointId: 'cp_01',
            executionId: 'wfexec_1001',
            stepIndex: 1,
            phase: 'AFTER_NODE',
            nodeId: 'calc_quote',
            nodeType: 'CODE',
            nextNodeId: 'final_answer',
            status: 'COMPLETED',
            sideEffectCommitted: false,
            variables: { refundAmount: 120 },
            nodeOutput: { refundAmount: 120 },
          },
        ],
      },
    })
    govApi.getConsoleWorkflowCheckpoint.mockResolvedValue({
      data: {
        checkpointId: 'cp_01',
        executionId: 'wfexec_1001',
        stepIndex: 1,
        params: { query: '核对退款' },
        phase: 'AFTER_NODE',
        nodeId: 'calc_quote',
        nodeType: 'CODE',
        nextNodeId: 'final_answer',
        status: 'COMPLETED',
        sideEffectCommitted: false,
        variables: { refundAmount: 120 },
        nodeOutput: { refundAmount: 120 },
      },
    })
    govApi.listConsoleWorkflowFeedback.mockResolvedValue({
      data: {
        projectCode: 'orders',
        executionId: 'wfexec_1001',
        count: 1,
        averageScores: { correctness: 0.9 },
        items: [
          {
            feedbackId: 'wffb_1',
            executionId: 'wfexec_1001',
            projectCode: 'orders',
            key: 'correctness',
            score: 0.9,
            comment: '报价合理',
            correction: { expectedAnswer: '标准退款 88 元' },
            source: 'HUMAN_REVIEW',
            actorId: 'platform:1:admin',
          },
        ],
      },
    })
    evalApi.listEvalOpsDatasets.mockResolvedValue({
      data: [
        {
          id: 42,
          targetType: 'WORKFLOW',
          targetId: 'wf-refund',
          name: '退款回归评测集',
          status: 'ACTIVE',
          versionCount: 2,
        },
      ],
    })
    evalApi.createEvalOpsDatasetVersionFromFeedback.mockResolvedValue({
      data: { id: 43, datasetId: 42, versionNo: 3, status: 'PUBLISHED', itemCount: 5 },
    })
    govApi.getConsoleWorkflowExecutionTrace.mockResolvedValue({
      data: {
        resourceSpans: [{ scopeSpans: [] }],
        clientSpans: [{ spanId: 'sp_client_1', name: 'erp.refund.quote', status: 'OK' }],
      },
    })
  })

  function mountDrawer() {
    return mount(WorkflowTimeTravelDrawer, {
      props: {
        modelValue: true,
        projectCode: 'orders',
        initialExecutionId: 'wfexec_1001',
        canOperate: true,
      },
      global: {
        plugins: [ElementPlus],
        stubs: {
          AppDrawer: {
            props: ['modelValue'],
            template: '<div v-if="modelValue" class="drawer-stub"><slot /></div>',
          },
          AppDialog: {
            props: ['modelValue'],
            template: '<div v-if="modelValue" class="dialog-stub"><slot /><slot name="footer" /></div>',
          },
        },
      },
    })

  }

  it.each(['AFTER_NODE', 'STATE_PATCH'])('blocks terminal recovery at %s without a successor', async (phase) => {
    govApi.getConsoleWorkflowCheckpoint.mockResolvedValueOnce({
      data: { checkpointId: 'cp_01', executionId: 'wfexec_1001', stepIndex: 1, phase, nodeId: 'write', nextNodeId: null },
    })
    const wrapper = mountDrawer()
    await flushPromises()
    const recover = wrapper.get('[data-testid="tt-recover-btn"]')
    expect(recover.attributes('disabled')).toBeDefined()
    expect(recover.text()).toContain('已到终点')
    await recover.trigger('click')
    expect(govApi.recoverConsoleWorkflowExecution).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('uses first checkpoint input for a new dataset without changing the selected last checkpoint', async () => {
    const checkpoint = (id: string, stepIndex: number) => ({
      checkpointId: id, stepIndex, executionId: 'wfexec_1001', phase: 'AFTER_NODE', nodeId: id,
      status: 'COMPLETED', sideEffectCommitted: false,
    })
    const first = checkpoint('first', 1)
    const latest = checkpoint('last', 2)
    govApi.listConsoleWorkflowCheckpoints.mockResolvedValueOnce({ data: { items: [first, latest] } })
    govApi.getConsoleWorkflowCheckpoint.mockResolvedValueOnce({ data: { ...latest, params: { query: '最后一步' } } })
      .mockResolvedValueOnce({ data: { ...first, params: { query: '首步问题' } } })
    evalApi.listEvalOpsDatasets.mockResolvedValueOnce({ data: [] })
    evalApi.createEvalOpsDataset.mockResolvedValueOnce({ data: { id: 50 } })
    const wrapper = mountDrawer()
    await flushPromises()
    await wrapper.get('[data-testid="tt-import-feedback-eval-btn"]').trigger('click')
    await flushPromises()
    expect(govApi.getConsoleWorkflowCheckpoint).toHaveBeenLastCalledWith('wfexec_1001', 'first', 'orders')
    expect((wrapper.vm as unknown as { selectedCheckpointId: string }).selectedCheckpointId).toBe('last')
    await wrapper.get('[data-testid="fb-eval-confirm-btn"]').trigger('click')
    await flushPromises()
    expect(evalApi.createEvalOpsDataset).toHaveBeenCalledWith(expect.objectContaining({
      targetType: 'WORKFLOW', targetId: 'wf-refund', items: [expect.objectContaining({
        input: { query: '首步问题' }, expected: { success: true, answerEquals: '标准退款 88 元' },
      })],
    }))
    wrapper.unmount()
  })

  it('auto-loads checkpoints on open, forks with patched state, recovers execution, and submits human feedback', async () => {
    govApi.updateConsoleWorkflowExecutionState.mockResolvedValue({
      data: {
        checkpoint: {
          checkpointId: 'cp_02',
          executionId: 'wfexec_1001',
          stepIndex: 2,
          phase: 'STATE_PATCH',
          nodeId: 'calc_quote',
          status: 'PATCHED',
          sideEffectCommitted: false,
          variables: { refundAmount: 88 },
        },
        forkedExecution: {
          executionId: 'wfexec_fork_2002',
          traceId: 'trace_fork_2002',
          status: 'COMPLETED',
          answer: '退款 88 元已完成',
        },
      },
    })
    govApi.recoverConsoleWorkflowExecution.mockResolvedValue({
      data: {
        executionId: 'wfexec_1001',
        status: 'COMPLETED',
      },
    })
    govApi.submitConsoleWorkflowFeedback.mockResolvedValue({
      data: {
        feedbackId: 'wffb_2',
        executionId: 'wfexec_1001',
        projectCode: 'orders',
        key: 'correctness',
        score: 1,
        source: 'HUMAN_REVIEW',
      },
    })

    const wrapper = mountDrawer()
    await flushPromises()
    expect(govApi.getConsoleWorkflowExecution).toHaveBeenCalledWith('wfexec_1001', 'orders')
    expect(govApi.listConsoleWorkflowCheckpoints).toHaveBeenCalledWith('wfexec_1001', 'orders')
    expect(wrapper.text()).toContain('calc_quote')
    expect(wrapper.text()).toContain('120')

    // Patch state & forkAndRun
    await wrapper.get('[data-testid="tt-values-patch-input"]').setValue('{"refundAmount": 88}')
    await wrapper.get('[data-testid="tt-fork-run-btn"]').trigger('click')
    await flushPromises()

    expect(govApi.updateConsoleWorkflowExecutionState).toHaveBeenCalledWith('wfexec_1001', {
      projectCode: 'orders',
      checkpointId: 'cp_01',
      values: { refundAmount: 88 },
      forkAndRun: true,
    })
    expect(wrapper.text()).toContain('wfexec_fork_2002')

    // Recover from checkpoint
    await wrapper.get('[data-testid="tt-recover-btn"]').trigger('click')
    await flushPromises()
    expect(govApi.recoverConsoleWorkflowExecution).toHaveBeenCalledWith('wfexec_1001', {
      projectCode: 'orders',
      checkpointId: 'cp_01',
    })

    // Submit human feedback
    await wrapper.get('[data-testid="tt-feedback-comment"]').setValue('复核通过')
    await wrapper.get('[data-testid="tt-submit-feedback-btn"]').trigger('click')
    await flushPromises()
    expect(govApi.submitConsoleWorkflowFeedback).toHaveBeenCalledWith('wfexec_1001', {
      projectCode: 'orders',
      key: 'correctness',
      score: 1,
      comment: '复核通过',
    })

    // Import feedback item into EvalOps v2 dataset version
    await wrapper.get('[data-testid="tt-import-feedback-eval-btn"]').trigger('click')
    await flushPromises()
    expect(evalApi.listEvalOpsDatasets).toHaveBeenCalledWith({
      targetId: 'wf-refund',
      targetType: 'WORKFLOW',
    })
    await wrapper.get('[data-testid="fb-eval-confirm-btn"]').trigger('click')
    await flushPromises()
    expect(evalApi.createEvalOpsDatasetVersionFromFeedback).toHaveBeenCalledWith(
      42,
      expect.objectContaining({
        projectCode: 'orders',
        executionId: 'wfexec_1001',
        feedbackId: 'wffb_1',
        input: { query: '核对退款' },
      }),
    )

    expect(evalApi.createEvalOpsDatasetVersionFromFeedback.mock.calls[0][1]).not.toHaveProperty('expected')
    wrapper.unmount()
  })
})
