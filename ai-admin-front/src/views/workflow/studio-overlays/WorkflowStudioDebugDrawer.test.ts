import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { describe, expect, it, vi } from 'vitest'
import WorkflowStudioDebugDrawer from './WorkflowStudioDebugDrawer.vue'
import type { ConversationSnapshot } from '@/conversation'
import type { WorkflowDebugStepResult } from '@/types/workflow'

function emptySnapshot(): ConversationSnapshot {
  return {
    messages: [],
    turnStatus: 'idle',
    waitingInteraction: null,
  } as unknown as ConversationSnapshot
}

function mountDrawer(overrides: Record<string, unknown> = {}) {
  const steps: WorkflowDebugStepResult[] = [
    {
      index: 0,
      nodeId: 'llm_1',
      nodeName: '回答生成',
      nodeType: 'LLM',
      status: 'SUCCESS',
      elapsedMs: 120,
      input: { prompt: 'hello' },
      output: { nodeOutput: { answer: 'world' }, answer: 'summary', logs: ['debug'] },
    },
  ]

  return mount(WorkflowStudioDebugDrawer, {
    props: {
      open: true,
      workflowId: 'wf-demo',
      replayTraceInput: '',
      selectedRecentTraceId: '',
      debugMessage: '',
      variablePreview: { params: { question: 'test' } },
      runResult: {
        status: 'COMPLETED',
        traceId: 'trace-abc',
        stateSnapshot: {
          params: { question: 'test' },
          var: { reply: 'world' },
        },
      } as any,
      result: null,
      session: { status: 'COMPLETED', traceId: 'trace-abc' } as any,
      conversationSnapshot: emptySnapshot(),
      initialChatField: null,
      initialUiRequest: null,
      debugInputParams: {},
      steps,
      selectedStepIndex: 0,
      currentTraceId: 'trace-abc',
      traceNodes: [],
      recentRuns: [
        { traceId: 'trace-abc', status: 'COMPLETED' } as any,
      ],
      recentRunsPlaceholder: '选择最近运行',
      replaySummary: [],
      nodeTraceList: [],
      opsItems: [],
      debugLoading: false,
      traceReplayLoading: false,
      recentRunsLoading: false,
      conversationBusy: false,
      recentRunLabel: (run: any) => run.traceId,
      isStepRunning: () => false,
      waitingOutput: () => null,
      pinnedOutputs: {},
      variableOverrides: {},
      pinnableNodes: [{ id: 'llm_1', label: '回答生成' }],
      canReadOnlyTrial: true,
      runBatchRow: vi.fn().mockResolvedValue({ success: true, answer: 'batch-ok' }),
      ...overrides,
    },
    global: {
      plugins: [ElementPlus],
      stubs: {
        AppDrawer: {
          props: ['modelValue', 'title'],
          template: '<div class="app-drawer-stub"><slot name="header" /><slot /></div>',
        },
        ConversationView: {
          template: '<div class="conversation-view-stub"><slot name="empty" /><slot name="composer" /></div>',
        },
        UnifiedInteractionRenderer: true,
        WorkflowTraceWaterfall: true,
        StudioJsonTree: true,
        TraceTimeline: true,
      },
    },
  })
}

describe('WorkflowStudioDebugDrawer', () => {
  it('requires an exact workflow and trace for time travel and disables pinning truncated output', async () => {
    const run = { traceId: 'trace-abc', workflowId: 'other', metadata: { executionId: 'exec' } }
    const wrapper = mountDrawer({
      recentRuns: [run], steps: [{ index: 0, nodeId: 'llm_1', status: 'SUCCESS',
        output: { nodeOutput: '输出较大（18000 字符），请在「变量」里查看 nodeOutput.llm_1' } }],
    })
    await flushPromises()
    const travel = () => wrapper.get('[data-testid="studio-open-time-travel-btn"]')
    expect(travel().attributes('disabled')).toBeDefined()
    expect(wrapper.findAll('button').find(b => b.text().includes('Pin 此步输出'))!.attributes('disabled')).toBeDefined()
    await wrapper.setProps({ workflowId: 'other', selectedRecentTraceId: 'no-match' })
    expect(travel().attributes('disabled')).toBeDefined()
    await wrapper.setProps({ selectedRecentTraceId: 'trace-abc' })
    expect(travel().attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('renders steps, supports pinning step output, and switches to variables/runs tabs', async () => {
    const wrapper = mountDrawer()
    await flushPromises()

    expect(wrapper.find('.debug-chat-composer').exists()).toBe(true)
    expect(wrapper.text()).toContain('回答生成')
    expect(wrapper.text()).toContain('切换只读试运行')

    const pinBtn = wrapper.findAll('button').find((b) => b.text().includes('Pin 此步输出'))!
    await pinBtn.trigger('click')
    expect(wrapper.emitted('pin-node-output')).toEqual([['llm_1', { answer: 'world' }]])

    const rerunBtn = wrapper.findAll('button').find((b) => b.text().includes('从这里重新运行'))!
    await rerunBtn.trigger('click')
    expect(wrapper.emitted('rerun-from')).toEqual([['llm_1']])

    const varTab = wrapper.findAll('[role="tab"]').find((b) => b.text().includes('变量'))!
    await varTab.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('params.question')
    expect(wrapper.text()).toContain('var.reply')

    const runsTab = wrapper.findAll('[role="tab"]').find((b) => b.text().includes('最近运行'))!
    await runsTab.trigger('click')
    await flushPromises()
    await wrapper.get('.debug-run-row').trigger('click')
    expect(wrapper.emitted('recent-trace-change')).toEqual([['trace-abc']])
  })

  it('emits run-working-copy and switch-trial actions', async () => {
    const wrapper = mountDrawer()
    await flushPromises()

    const switchBtn = wrapper.findAll('button').find((b) => b.text().includes('切换只读试运行'))!
    await switchBtn.trigger('click')
    expect(wrapper.emitted('switch-trial')).toHaveLength(1)

    const runBtn = wrapper.get('button[aria-label="运行当前工作副本"]')
    await runBtn.trigger('click')
    expect(wrapper.emitted('run-working-copy')).toHaveLength(1)
  })
})
