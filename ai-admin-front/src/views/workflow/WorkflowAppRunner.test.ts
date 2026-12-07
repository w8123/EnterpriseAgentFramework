import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

const pushMock = vi.fn()
const getWorkingCopyMock = vi.fn()
const listVersionsMock = vi.fn()
const debugRunMock = vi.fn()

vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { workflowId: 'wf_demo_1' } }),
  useRouter: () => ({ push: pushMock }),
}))

vi.mock('@/api/workflow', () => ({
  getWorkflowWorkingCopy: (...args: unknown[]) => getWorkingCopyMock(...args),
  listWorkflowVersions: (...args: unknown[]) => listVersionsMock(...args),
  debugWorkflowRun: (...args: unknown[]) => debugRunMock(...args),
  getWorkflowExternalApiAccess: vi.fn(),
  updateWorkflowExternalApiEnabled: vi.fn(),
  rotateWorkflowExternalApiSecret: vi.fn(),
}))

import WorkflowAppRunner from './WorkflowAppRunner.vue'

describe('WorkflowAppRunner', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    const graphSpecJson = JSON.stringify({
      schemaVersion: 2,
      entryNodeId: 'start',
      exitNodeIds: ['end'],
      nodes: [
        {
          id: 'start',
          type: 'USER_INPUT',
          config: {
            outputAlias: 'params',
            fields: [
              { name: 'question', type: 'string', required: true, description: '用户问题' },
              { name: 'contract', type: 'file', required: false, description: '合同附件' },
            ],
          },
        },
        { id: 'end', type: 'ANSWER', config: { template: 'ok' } },
      ],
      edges: [{ from: 'start', to: 'end' }],
    })
    getWorkingCopyMock.mockResolvedValue({
      data: {
        workflowId: 'wf_demo_1',
        name: '合同审阅助手',
        keySlug: 'contract_review',
        projectCode: 'erp',
        description: '上传合同并给出风险评估',
        graphSpecJson,
        status: 'PUBLISHED',
      },
    })
    listVersionsMock.mockResolvedValue({
      data: [
        {
          id: 9,
          version: 'v1.0.0',
          status: 'ACTIVE',
          graphSpecSnapshotJson: graphSpecJson,
        },
      ],
    })
    debugRunMock.mockResolvedValue({
      data: {
        runId: 'run_1',
        traceId: 'trace_abcdef123456',
        success: true,
        status: 'COMPLETED',
        answer: '审阅完成：无高风险条款',
        steps: [
          { nodeId: 'start', nodeName: '开始', nodeType: 'USER_INPUT', status: 'COMPLETED', elapsedMs: 5 },
          { nodeId: 'end', nodeName: '回答', nodeType: 'ANSWER', status: 'COMPLETED', elapsedMs: 12 },
        ],
        stateSnapshot: { params: { question: '审阅这份合同' } },
      },
    })
  })

  it('renders typed input form including file upload and executes single run', async () => {
    const wrapper = mount(WorkflowAppRunner, {
      global: { plugins: [ElementPlus] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('合同审阅助手')
    expect(wrapper.text()).toContain('已发布 v1.0.0')
    expect(wrapper.find('.wf-file-field').exists()).toBe(true)

    const textarea = wrapper.find('textarea')
    await textarea.setValue('请检查违约金条款')
    await wrapper.find('form').trigger('submit.prevent')
    await flushPromises()

    expect(debugRunMock).toHaveBeenCalledTimes(1)
    expect(debugRunMock.mock.calls[0][0]).toMatchObject({
      workflowId: 'wf_demo_1',
      inputParams: { question: '请检查违约金条款' },
      message: '请检查违约金条款',
    })
    expect(wrapper.text()).toContain('审阅完成：无高风险条款')
    expect(wrapper.text()).toContain('节点执行步骤（2）')
  })

  it('runs CSV batch dataset and renders results', async () => {
    const wrapper = mount(WorkflowAppRunner, {
      global: { plugins: [ElementPlus] },
    })
    await flushPromises()

    const vm = wrapper.vm as unknown as {
      activeTab: 'single' | 'batch'
      batchDatasetText: string
      fillBatchTemplate: () => void
      handleStartBatch: () => Promise<void>
    }
    vm.activeTab = 'batch'
    vm.fillBatchTemplate()
    await flushPromises()
    expect(vm.batchDatasetText).toContain('question,contract')

    await vm.handleStartBatch()
    await flushPromises()

    expect(debugRunMock).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('成功：2')
  })
})
