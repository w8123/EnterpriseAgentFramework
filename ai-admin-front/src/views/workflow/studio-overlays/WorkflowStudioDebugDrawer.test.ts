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
      status: 'COMPLETED',
      elapsedMs: 120,
      input: { prompt: 'hello' },
      output: { answer: 'world' },
    },
  ]

  return mount(WorkflowStudioDebugDrawer, {
    props: {
      open: true,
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
