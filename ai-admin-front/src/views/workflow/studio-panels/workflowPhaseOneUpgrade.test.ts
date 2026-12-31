import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { reactive, ref } from 'vue'
import ElementPlus from 'element-plus'
import type { WorkflowCanvasSource } from '@/types/agent'
import type { CanvasEdge, CanvasNode, CanvasNodeData } from '@/types/studio'
import { createDefaultNodeData } from '@/utils/studio/defaultNode'
import { canvasNodeToGraphNode } from '@/utils/studio/toGraphNode'
import { graphConfigToNodeData } from '@/utils/studio/fromGraphNode'
import { useWorkflowStudioGraphAnalysis } from '@/views/workflow/composables/useWorkflowStudioGraphAnalysis'
import AnswerConfigPanel from './AnswerConfigPanel.vue'
import VariableAssignConfigPanel from './VariableAssignConfigPanel.vue'
import { createWorkflowWorkingCopyTransport } from '@/conversation/transports/createWorkflowWorkingCopyTransport'

function makeNode(id: string, kind: CanvasNode['data']['kind']): CanvasNode {
  return {
    id,
    type: kind,
    position: { x: 0, y: 0 },
    data: createDefaultNodeData(kind, id),
  } as CanvasNode
}

describe('Workflow Phase 1 frontend upgrades', () => {
  it('exposes LLM structured outputSchema fields in graphVariables and lints duplicates', () => {
    const llm = makeNode('llm_1', 'llm')
    llm.data.outputAlias = 'triage'
    llm.data.llmConfig = {
      ...llm.data.llmConfig!,
      outputFormat: 'json',
      structuredOutput: true,
      outputSchema: [
        { name: 'priority', type: 'integer', required: true, description: '工单优先级' },
        { name: 'summary', type: 'string', required: true },
        { name: 'priority', type: 'string', required: false },
      ],
    }
    const nodes = ref<CanvasNode[]>([makeNode('start', 'start'), llm, makeNode('end', 'end')])
    const edges = ref<CanvasEdge[]>([
      { id: 'e1', source: 'start', target: 'llm_1', condition: 'always' },
      { id: 'e2', source: 'llm_1', target: 'end', condition: 'always' },
    ])
    const analysis = useWorkflowStudioGraphAnalysis({
      nodes,
      edges,
      decorateWorkflowNode: (n) => n,
      markCanvasDirty: vi.fn(),
      syncJsonFromCanvas: vi.fn(),
      waitForNodeMeasurements: vi.fn(async () => undefined),
      getNodeMeasurement: () => undefined,
    })

    const varNames = analysis.graphVariables.value.map((v) => v.name)
    expect(varNames).toContain('nodeOutput.llm_1.priority')
    expect(varNames).toContain('var.triage.priority')
    expect(varNames).toContain('nodeOutput.llm_1.summary')
    expect(analysis.graphLintItems.value.some((i) => i.message.includes('重复的结构化输出字段：priority'))).toBe(true)
  })

  it('round-trips continueAfterAnswer in AnswerConfigPanel and GraphSpec conversion', async () => {
    const ans = makeNode('ans_1', 'answer')
    ans.data = reactive(ans.data)
    const wrapper = mount(AnswerConfigPanel, {
      props: { data: ans.data, variableOptions: ['lastOutput'] },
      global: { plugins: [ElementPlus] },
    })
    const switches = wrapper.findAllComponents({ name: 'ElSwitch' })
    expect(switches.length).toBe(2)
    switches[1]!.vm.$emit('update:modelValue', true)
    await flushPromises()
    expect(ans.data.answerConfig?.continueAfterAnswer).toBe(true)

    const baseForm = { modelInstanceId: 'm1', systemPrompt: '' } satisfies WorkflowCanvasSource
    const graphNode = canvasNodeToGraphNode(ans, baseForm)
    expect((graphNode.config as Record<string, unknown>).continueAfterAnswer).toBe(true)
    const restored = graphConfigToNodeData('answer', '回复', graphNode.config as Record<string, unknown>, baseForm) as CanvasNodeData
    expect(restored.answerConfig?.continueAfterAnswer).toBe(true)
    wrapper.unmount()
  })

  it('supports variableOperations (append/increment/clear) and round-trips through GraphSpec', async () => {
    const node = makeNode('var_1', 'variable')
    node.data = reactive({
      ...node.data,
      assignments: { items: 'nodeOutput.step1' },
    })
    const wrapper = mount(VariableAssignConfigPanel, {
      props: { data: node.data, variableOptions: ['nodeOutput.step1'] },
      global: { plugins: [ElementPlus] },
    })
    const selects = wrapper.findAllComponents({ name: 'ElSelect' })
    // Last select on row is operator selector
    const operatorSelect = selects[selects.length - 1]!
    operatorSelect.vm.$emit('update:modelValue', 'append')
    operatorSelect.vm.$emit('change', 'append')
    await flushPromises()

    expect(node.data.variableOperations).toEqual([
      { target: 'items', operator: 'append', value: 'nodeOutput.step1' },
    ])

    const baseForm = { modelInstanceId: 'm1', systemPrompt: '' } satisfies WorkflowCanvasSource
    const graphNode = canvasNodeToGraphNode(node, baseForm)
    expect((graphNode.config as Record<string, unknown>).operations).toEqual([
      { target: 'items', operator: 'append', value: 'nodeOutput.step1' },
    ])
    const restored = graphConfigToNodeData('variable', '变量赋值', graphNode.config as Record<string, unknown>, baseForm) as CanvasNodeData
    expect(restored.variableOperations).toEqual([
      { target: 'items', operator: 'append', value: 'nodeOutput.step1' },
    ])
    wrapper.unmount()
  })

  it('advertises tokenStreaming and abort capabilities when tryStream is enabled', () => {
    const streamTransport = createWorkflowWorkingCopyTransport({ tryStream: true })
    expect(streamTransport.capabilities.eventStreaming).toBe(true)
    expect(streamTransport.capabilities.tokenStreaming).toBe(true)
    expect(streamTransport.capabilities.abort).toBe(true)

    const restTransport = createWorkflowWorkingCopyTransport({ tryStream: false })
    expect(restTransport.capabilities.tokenStreaming).toBe(false)
  })
})
