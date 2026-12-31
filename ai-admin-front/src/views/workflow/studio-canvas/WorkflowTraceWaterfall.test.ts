import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import WorkflowTraceWaterfall from './WorkflowTraceWaterfall.vue'
import { buildTraceWaterfall } from './workflowTraceMetrics'
import type { WorkflowDebugStepResult } from '@/types/workflow'

const sampleSteps: WorkflowDebugStepResult[] = [
  {
    index: 0,
    nodeId: 'input_1',
    nodeName: '输入参数',
    nodeType: 'USER_INPUT',
    status: 'SUCCESS',
    elapsedMs: 100,
  },
  {
    index: 1,
    nodeId: 'llm_1',
    nodeName: '合同审查大模型',
    nodeType: 'LLM',
    status: 'SUCCESS',
    elapsedMs: 700,
    output: { nodeOutput: { usage: { totalTokens: 99999 } } },
    artifact: {
      model: 'gpt-4o-mini',
      usage: { promptTokens: 420, completionTokens: 180, totalTokens: 600 },
    },
  },
  {
    index: 2,
    nodeId: 'ans_1',
    nodeName: '输出回复',
    nodeType: 'ANSWER',
    status: 'SUCCESS',
    elapsedMs: 200,
  },
]

describe('WorkflowTraceWaterfall', () => {
  it('does not bill a business output or classify an unknown status as successful', () => {
    const summary = buildTraceWaterfall([{ ...sampleSteps[1], artifact: {}, status: 'UNRECOGNIZED' }])
    expect(summary.totalTokens).toBe(0)
    expect(summary.rows[0].status).toBe('unknown')
    expect(buildTraceWaterfall([{ ...sampleSteps[1], nodeType: 'TOOL' }]).totalTokens).toBe(0)
  })

  it('computes waterfall offsets, bottleneck index, and prompt/completion token breakdown', () => {
    const summary = buildTraceWaterfall(sampleSteps)
    expect(summary.totalElapsedMs).toBe(1000)
    expect(summary.slowestIndex).toBe(1)
    expect(summary.promptTokens).toBe(420)
    expect(summary.completionTokens).toBe(180)
    expect(summary.totalTokens).toBe(600)
    expect(summary.promptRatioPct).toBe(70)
    expect(summary.rows[0].offsetPct).toBe(0)
    expect(summary.rows[1].offsetPct).toBe(10)
    expect(summary.rows[1].widthPct).toBe(70)
    expect(summary.rows[1].isSlowest).toBe(true)
    expect(summary.rows[2].offsetPct).toBe(80)
  })

  it('renders waterfall Gantt rows with token breakdown and emits select-step on click', async () => {
    const wrapper = mount(WorkflowTraceWaterfall, {
      props: { steps: sampleSteps, selectedIndex: 1 },
    })
    expect(wrapper.text()).toContain('步骤累计耗时')
    expect(wrapper.text()).toContain('输入 420')
    expect(wrapper.text()).toContain('输出 180')
    expect(wrapper.text()).toContain('合计 600')
    expect(wrapper.text()).toContain('瓶颈')
    expect(wrapper.text()).toContain('入 420 / 出 180')

    const rows = wrapper.findAll('.wf-waterfall-row')
    expect(rows).toHaveLength(3)
    await rows[2].trigger('click')
    expect(wrapper.emitted('select-step')).toEqual([[2]])
  })
})
