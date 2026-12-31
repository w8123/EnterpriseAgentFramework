import { ref } from 'vue'
import { describe, expect, it, vi } from 'vitest'
import type { WorkflowCanvasSource, WorkflowGraphSpec } from '@/types/agent'
import type { CanvasEdge, CanvasNode } from '@/types/studio'
import { canvasToDefinition, createDefaultNodeData, definitionToCanvas } from '@/utils/studio'
import { parseWorkflowGraphSpec } from '@/utils/workflowStudio'
import { generateJavaReachGraphCode } from '@/utils/workflowJavaCodegen'
import { generatePythonReachGraphCode, generateTypeScriptReachGraphCode } from '@/utils/workflowPolyglotCodegen'
import { useWorkflowStudioGraphAnalysis } from '@/views/workflow/composables/useWorkflowStudioGraphAnalysis'

describe('Workflow Studio P1 GraphSpec round-trip, lint, and 3-SDK codegen', () => {
  const p1GraphSpec: WorkflowGraphSpec = {
    schemaVersion: 2,
    entryNodeId: 'fanout_topics',
    exitNodeIds: ['final_answer'],
    stateSchema: {
      reducers: {
        summaries: 'append',
        messages: 'add_messages',
        totalScore: 'sum',
      },
    },
    nodes: [
      {
        id: 'fanout_topics',
        type: 'PARALLEL',
        name: '动态主题扇出',
        config: {
          mode: 'DYNAMIC_MAP',
          itemsExpression: 'params.topics',
          itemAlias: 'topic',
          indexAlias: 'idx',
          maxItems: 24,
          maxConcurrency: 6,
          failureMode: 'CONTINUE',
          joinNodeId: 'call_review_sub',
          outputAlias: 'fanoutRes',
        },
      },
      {
        id: 'worker_tpl',
        type: 'TEMPLATE',
        name: '单主题摘要',
        config: {
          template: '#{{ var.idx }}:{{ var.topic }}',
          outputAlias: 'itemSummary',
        },
      },
      {
        id: 'call_review_sub',
        type: 'SUB_WORKFLOW',
        name: '调用子流程复核',
        config: {
          workflowId: 'wf_review_child',
          versionId: 3,
          allowPause: true,
          inputs: { summaryList: '{{ var.summaries }}' },
          outputAlias: 'reviewRes',
        },
      },
      {
        id: 'quality_gate',
        type: 'IF_ELSE',
        name: '质量门禁',
        config: {
          conditionGroups: [
            {
              id: 'pass',
              label: '通过',
              logic: 'AND',
              conditions: [{ left: 'var.reviewRes.output.approved', operator: 'equals', right: 'true' }],
            },
          ],
          defaultRoute: 'else',
        },
      },
      {
        id: 'final_answer',
        type: 'ANSWER',
        name: '最终输出',
        config: {
          template: '{{ var.reviewRes.answer }}',
        },
      },
    ],
    edges: [
      { id: 'e1', from: 'fanout_topics', to: 'worker_tpl', condition: 'always' },
      { id: 'e2', from: 'worker_tpl', to: 'call_review_sub', condition: 'always' },
      { id: 'e3', from: 'call_review_sub', to: 'quality_gate', condition: 'always' },
      { id: 'e4', from: 'quality_gate', to: 'final_answer', condition: 'route:pass' },
      {
        id: 'e_loop',
        from: 'quality_gate',
        to: 'call_review_sub',
        condition: 'else',
        allowLoop: true,
        maxTraversals: 4,
      },
    ],
  }

  it('round-trips allowLoop, stateSchema.reducers, DYNAMIC_MAP, and SUB_WORKFLOW allowPause cleanly through Studio canvas and strict parser', () => {
    const baseForm: WorkflowCanvasSource = {
      keySlug: 'p1-closed-loop',
      modelInstanceId: 'llm-1',
      systemPrompt: '',
      graphSpec: p1GraphSpec,
    }

    const canvas = definitionToCanvas(baseForm)
    const loopCanvasEdge = canvas.edges.find((e) => e.id === 'e_loop')
    expect(loopCanvasEdge?.allowLoop).toBe(true)
    expect(loopCanvasEdge?.maxTraversals).toBe(4)

    const parallelCanvasNode = canvas.nodes.find((n) => n.id === 'fanout_topics')
    expect(parallelCanvasNode?.data.parallelConfig).toMatchObject({
      mode: 'DYNAMIC_MAP',
      itemsExpression: 'params.topics',
      itemAlias: 'topic',
      indexAlias: 'idx',
      maxItems: 24,
      maxConcurrency: 6,
      failureMode: 'CONTINUE',
      joinNodeId: 'call_review_sub',
    })

    const subCanvasNode = canvas.nodes.find((n) => n.id === 'call_review_sub')
    expect(subCanvasNode?.data.subWorkflowConfig?.allowPause).toBe(true)

    const rebuilt = canvasToDefinition(baseForm, canvas)
    const validated = parseWorkflowGraphSpec(JSON.stringify(rebuilt.graphSpec))

    expect(validated.stateSchema).toEqual({
      reducers: {
        summaries: 'append',
        messages: 'add_messages',
        totalScore: 'sum',
      },
    })
    const rebuiltLoopEdge = validated.edges.find((e) => e.from === 'quality_gate' && e.to === 'call_review_sub')
    expect(rebuiltLoopEdge?.allowLoop).toBe(true)
    expect(rebuiltLoopEdge?.maxTraversals).toBe(4)

    const rebuiltParallel = validated.nodes.find((n) => n.id === 'fanout_topics')
    expect(rebuiltParallel?.config?.mode).toBe('DYNAMIC_MAP')
    expect(rebuiltParallel?.config?.itemsExpression).toBe('params.topics')
    expect(rebuiltParallel?.config?.maxConcurrency).toBe(6)

    const rebuiltSub = validated.nodes.find((n) => n.id === 'call_review_sub')
    expect(rebuiltSub?.config?.allowPause).toBe(true)
    expect(rebuiltSub?.config).toMatchObject({
      workflowId: 'wf_review_child', versionId: 3, inputs: { summaryList: '{{ var.summaries }}' },
    })
    expect(rebuiltSub?.config).not.toHaveProperty('inputMapping')
  })

  it('accepts 1-branch DYNAMIC_MAP parallel fan-out and exposes var.<itemAlias> in graph analysis while catching boundary loop errors', () => {
    const start: CanvasNode = { id: 'start', type: 'start', position: { x: 0, y: 0 }, data: createDefaultNodeData('start', '开始') }
    const fanout: CanvasNode = { id: 'map_1', type: 'parallel', position: { x: 100, y: 0 }, data: createDefaultNodeData('parallel', '动态扇出') }
    fanout.data.parallelConfig = {
      mode: 'DYNAMIC_MAP',
      itemsExpression: 'params.topics',
      itemAlias: 'topicItem',
      indexAlias: 'topicIdx',
      maxItems: 16,
      maxConcurrency: 4,
      failureMode: 'FAIL_FAST',
      joinNodeId: 'ans_1',
    }
    const worker: CanvasNode = { id: 'tpl_1', type: 'template', position: { x: 200, y: 0 }, data: createDefaultNodeData('template', '模板') }
    worker.data.template = '{{ var.topicItem }}'
    const ans: CanvasNode = { id: 'ans_1', type: 'answer', position: { x: 300, y: 0 }, data: createDefaultNodeData('answer', '回复') }
    const end: CanvasNode = { id: 'end', type: 'end', position: { x: 400, y: 0 }, data: createDefaultNodeData('end', '结束') }

    const nodes = ref<CanvasNode[]>([start, fanout, worker, ans, end])
    const edges = ref<CanvasEdge[]>([
      { id: 'e1', source: 'start', target: 'map_1', condition: 'always' },
      { id: 'e2', source: 'map_1', target: 'tpl_1', condition: 'always' },
      { id: 'e3', source: 'tpl_1', target: 'ans_1', condition: 'always' },
      { id: 'e4', source: 'ans_1', target: 'end', condition: 'always' },
    ])

    const analysis = useWorkflowStudioGraphAnalysis({
      nodes,
      edges,
      decorateWorkflowNode: (n) => n,
      markCanvasDirty: vi.fn(),
      syncJsonFromCanvas: vi.fn(),
      waitForNodeMeasurements: async () => undefined,
      getNodeMeasurement: () => undefined,
    })

    expect(analysis.graphLintErrors.value).toEqual([])
    expect(analysis.graphVariables.value.map((v) => v.name)).toEqual(
      expect.arrayContaining(['var.topicItem', 'var.topicIdx']),
    )

    edges.value = [
      ...edges.value,
      { id: 'bad_loop', source: 'ans_1', target: 'end', condition: 'always', allowLoop: true, maxTraversals: 40 },
    ]
    const errMessages = analysis.graphLintErrors.value.map((e) => e.message)
    expect(errMessages.some((m) => m.includes('受控循环回边不能直接连接开始或结束边界'))).toBe(true)
    expect(errMessages.some((m) => m.includes('必须在 1–32 之间'))).toBe(true)
  })

  it('emits idiomatic P1 ReachGraph DSL across Java, Python, and TypeScript SDK codegen', () => {
    const javaOut = generateJavaReachGraphCode({
      code: 'p1-closed-loop',
      name: 'P1 闭环工作流',
      graphSpec: p1GraphSpec as unknown as Record<string, unknown>,
    })
    expect(javaOut.warnings).toEqual([])
    expect(javaOut.javaSource).toContain('.stateReducer("summaries", "append")')
    expect(javaOut.javaSource).toContain('.stateReducer("messages", "add_messages")')
    expect(javaOut.javaSource).toContain('.dynamicParallel("fanout_topics", "params.topics", "topic", "idx", 24, 6, "call_review_sub")')
    expect(javaOut.javaSource).toContain('.subWorkflowAllowPause(true)')
    expect(javaOut.javaSource).toContain('.cyclicEdge("quality_gate", "call_review_sub", "else", 4)')

    const pyOut = generatePythonReachGraphCode({
      code: 'p1-closed-loop',
      name: 'P1 闭环工作流',
      graphSpec: p1GraphSpec as unknown as Record<string, unknown>,
    })
    expect(pyOut.definitionSource).toContain('.state_reducer("summaries", "append")')
    expect(pyOut.definitionSource).toContain('.dynamic_parallel("fanout_topics", "params.topics", item_alias="topic", index_alias="idx", max_items=24, max_concurrency=6, failure_mode="CONTINUE", join_node_id="call_review_sub"')
    expect(pyOut.definitionSource).toContain('allow_pause=True')
    expect(pyOut.definitionSource).toContain('.cyclic_edge("quality_gate", "call_review_sub", "else", max_traversals=4)')

    const tsOut = generateTypeScriptReachGraphCode({
      code: 'p1-closed-loop',
      name: 'P1 闭环工作流',
      graphSpec: p1GraphSpec as unknown as Record<string, unknown>,
    })
    expect(tsOut.definitionSource).toContain('.stateReducer("summaries", "append")')
    expect(tsOut.definitionSource).toContain('.dynamicParallel("fanout_topics", "params.topics"')
    expect(tsOut.definitionSource).toContain('"allowPause":true')
    expect(tsOut.definitionSource).toContain('.cyclicEdge("quality_gate", "call_review_sub", "else", 4)')
  })
})
