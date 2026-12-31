import { describe, expect, it } from 'vitest'
import type { ConversationMessage } from '@/conversation'
import type { WorkflowDebugStepResult } from '@/types/workflow'
import {
  buildVariableGroups,
  computeRunSummaryMeta,
  computeStepOccurrence,
  debugSessionVisualClass,
  extractStepLogs,
  extractStructuredOutput,
  formatDebugNodeType,
  resolveWorkflowStatusHint,
  resolveWorkflowThinkingPresentation,
  stepMetricsInfo,
  workflowThinkingStepState,
} from './workflowDebugPresentation'

describe('workflowDebugPresentation', () => {
  it.each(['CANCELLED', 'EXPIRED', 'TIMED_OUT'])('does not present %s as complete', status => {
    expect(workflowThinkingStepState(status)).toBe('error')
    expect(debugSessionVisualClass(status)).toBe('is-error')
  })
  it('formats node types, occurrences, structured outputs, and console logs', () => {
    expect(formatDebugNodeType('llm')).toBe('大模型')
    expect(formatDebugNodeType('CUSTOM_X')).toBe('CUSTOM_X')

    const steps: WorkflowDebugStepResult[] = [
      {
        index: 0,
        nodeId: 'loop_body',
        nodeName: '循环体',
        nodeType: 'CODE',
        status: 'SUCCESS',
        elapsedMs: 120,
        output: { logs: ['line-1', 42], nodeOutput: { ok: true } },
      },
      {
        index: 1,
        nodeId: 'loop_body',
        nodeName: '循环体',
        nodeType: 'LLM',
        status: 'ERROR',
        elapsedMs: 80,
        rawOutput: { usage: { promptTokens: 10, completionTokens: 20, totalTokens: 30 }, model: 'gpt-4o' },
      },
    ]

    expect(computeStepOccurrence(steps)).toEqual([1, 2])
    expect(extractStructuredOutput(steps[0])).toEqual({ ok: true })
    expect(extractStepLogs(steps[0])).toEqual(['line-1', '42'])
    expect(extractStepLogs(steps[1])).toEqual([])

    const summary = computeRunSummaryMeta(steps, null, null, 'trace-123')
    expect(summary).toEqual({
      statusClass: 'is-error',
      statusText: '失败',
      stepCount: 2,
      totalElapsedMs: 200,
      promptTokens: 10,
      completionTokens: 20,
      totalTokens: 30,
      traceId: 'trace-123',
    })
    expect(stepMetricsInfo(steps[1], 200)).toEqual({
      model: 'gpt-4o',
      tokens: { prompt: 10, completion: 20, total: 30, model: 'gpt-4o', provider: undefined },
      sharePct: 40,
    })
  })

  it('builds grouped variable inspector entries and skips internal keys', () => {
    const groups = buildVariableGroups({
      params: { question: '你好', __internal: 'hidden' },
      var: { answer: 'ok' },
      env: {},
      lastOutput: { done: true },
    })

    expect(groups.map((g) => g.key)).toEqual(['params', 'var', 'last'])
    expect(groups[0].items).toEqual([{ name: 'question', path: 'params.question', value: '你好' }])
    expect(groups[2].items[0]).toEqual({ name: 'lastOutput', path: 'lastOutput', value: { done: true } })
  })

  it('resolves session visual classes, status hints, and thinking presentation', () => {
    expect(debugSessionVisualClass('RUNNING')).toBe('is-running')
    expect(debugSessionVisualClass('')).toBe('is-idle')
    expect(debugSessionVisualClass('WAITING')).toBe('is-waiting')

    const streamingMsg: ConversationMessage = {
      id: 'm1',
      role: 'assistant',
      status: 'streaming',
      blocks: [],
      createdAt: '2026-01-01T00:00:00Z',
    }
    const steps: WorkflowDebugStepResult[] = [
      { index: 0, nodeId: 'n1', nodeName: '检索', nodeType: 'KNOWLEDGE_RETRIEVAL', status: 'COMPLETED' },
      { index: 1, nodeId: 'n2', nodeName: '总结', nodeType: 'LLM', status: 'RUNNING', route: 'next', nextNodeId: 'n3' },
    ]

    expect(resolveWorkflowStatusHint(streamingMsg, steps)).toBe('当前节点：总结')
    expect(resolveWorkflowStatusHint(streamingMsg, [])).toBe('Workflow 运行中')

    const thinking = resolveWorkflowThinkingPresentation(streamingMsg, steps)
    expect(thinking).toEqual({
      label: '节点执行 2 步',
      count: 2,
      steps: [
        {
          id: 'wf-step-0-n1',
          title: '检索',
          detail: '类型 KNOWLEDGE_RETRIEVAL · 状态 COMPLETED',
          state: 'complete',
        },
        {
          id: 'wf-step-1-n2',
          title: '总结',
          detail: '类型 LLM · 状态 RUNNING · 路由 next · 下一节点 n3',
          state: 'active',
        },
      ],
    })
  })
})
