import { describe, expect, it } from 'vitest'
import { runMatchesCurrentWorkflow } from './workflowRunOps'
import { diffWorkflowGraphSpecs, formatDiffNodeType } from './workflowGraphDiff'

describe('workflowGraphDiff', () => {
  const baseSpec = {
    schemaVersion: 2,
    entryNodeId: 'start_in',
    exitNodeIds: ['reply'],
    env: { region: 'cn-east', retryLimit: 2 },
    nodes: [
      { id: 'start_in', type: 'USER_INPUT', name: '输入', config: { fields: [{ name: 'q', type: 'string' }] } },
      {
        id: 'llm_1',
        type: 'LLM',
        name: '智能分析',
        config: {
          modelInstanceId: 'qwen-plus',
          messages: [{ role: 'system', content: 'v1 prompt' }],
          outputFormat: 'text',
        },
      },
      { id: 'old_tpl', type: 'TEMPLATE', name: '旧模板', config: { template: '{{ nodeOutput.llm_1 }}' } },
      { id: 'reply', type: 'ANSWER', name: '最终回复', config: { template: '{{ lastOutput }}' } },
    ],
    edges: [
      { from: 'start_in', to: 'llm_1', condition: 'always' },
      { from: 'llm_1', to: 'old_tpl', condition: 'always' },
      { from: 'old_tpl', to: 'reply', condition: 'always' },
    ],
  }

  it('reports zero changes for equivalent specs regardless of property order', () => {
    const reordered = {
      edges: [...baseSpec.edges],
      nodes: baseSpec.nodes.map((n) => ({ config: { ...n.config }, name: n.name, type: n.type, id: n.id })),
      env: { retryLimit: 2, region: 'cn-east' },
      exitNodeIds: ['reply'],
      entryNodeId: 'start_in',
      schemaVersion: 2,
    }
    const diff = diffWorkflowGraphSpecs(baseSpec, reordered)
    expect(diff.hasChanges).toBe(false)
    expect(diff.stats.totalChanges).toBe(0)
  })

  it('counts graph-level changes separately and ignores object key order', () => {
    const before = { ...baseSpec, conversationVariables: [{ name: 'count', type: 'integer', defaultValue: 0 }] }
    const after = { ...baseSpec, conversationVariables: [{ name: 'count', type: 'integer', defaultValue: 1 }] }
    const diff = diffWorkflowGraphSpecs(before, after)
    expect(diff.hasChanges).toBe(true)
    expect(diff.graphChanges).toEqual(['会话变量'])
    expect(diff.stats).toMatchObject({ totalChanges: 1, graphChanges: 1, envChanges: 0 })
    const schema = { type: 'object', properties: {} }
    const target = { ...after, inputSchema: schema, stateSchema: { reducers: { items: 'append' } } }
    expect(diffWorkflowGraphSpecs(after, target).graphChanges).toEqual(['输入结构', '状态结构'])
    expect(diffWorkflowGraphSpecs(target, { ...target, inputSchema: { properties: {}, type: 'object' } }).hasChanges).toBe(false)
  })

  it('never lets a matching name or slug override a conflicting workflow identifier', () => {
    const run = { traceId: 'trace', runType: 'WORKFLOW', entryType: 'DEBUG', status: 'COMPLETED',
      workflowId: '1', workflowKeySlug: 'flow', workflowName: '订单' } as const
    expect(runMatchesCurrentWorkflow(run, '2', '订单', 'flow')).toBe(false)
    expect(runMatchesCurrentWorkflow(run, undefined, '订单', 'other')).toBe(false)
    expect(runMatchesCurrentWorkflow(run, '1', '已改名', 'other')).toBe(true)
    expect(runMatchesCurrentWorkflow(run, undefined, '已改名', 'flow')).toBe(true)
  })

  it('reports an obsolete copy as a change and compares the current evidence policy directly', () => {
    const spec = (config: Record<string, unknown>) => ({
      nodes: [{ id: 'kb', type: 'KNOWLEDGE_RETRIEVAL', config }], edges: [],
    })
    const flat = { knowledgeBaseCodes: ['policy'], evidencePolicy: 'REQUIRED' }
    const old = spec({ knowledgeBaseGroupId: 'policy', evidencePolicy: null, knowledgeConfig: flat })
    expect(diffWorkflowGraphSpecs(old, spec(flat)).hasChanges).toBe(true)
    expect(diffWorkflowGraphSpecs(spec(flat), spec({ ...flat, evidencePolicy: 'OPTIONAL' })).hasChanges).toBe(true)
  })

  it('detects added, removed, and semantically modified nodes, edges, and env vars', () => {
    const targetSpec = {
      schemaVersion: 2,
      entryNodeId: 'start_in',
      exitNodeIds: ['reply'],
      env: { region: 'cn-north', apiBase: 'https://erp.internal' },
      nodes: [
        baseSpec.nodes[0],
        {
          id: 'llm_1',
          type: 'LLM',
          name: '智能分析',
          retry: { enabled: true, maxAttempts: 2, backoffMs: 500 },
          config: {
            modelInstanceId: 'qwen-max',
            messages: [{ role: 'system', content: 'v2 prompt' }],
            outputFormat: 'json',
            structuredOutput: true,
            visionEnabled: true,
            visionInputs: ['params.image'],
          },
        },
        { id: 'doc_1', type: 'DOCUMENT_EXTRACT', name: '文档解析', config: { sourceExpression: 'params.file', format: 'markdown' } },
        baseSpec.nodes[3],
      ],
      edges: [
        { from: 'start_in', to: 'doc_1', condition: 'always' },
        { from: 'doc_1', to: 'llm_1', condition: 'always' },
        { from: 'llm_1', to: 'reply', condition: 'always' },
      ],
    }

    const diff = diffWorkflowGraphSpecs(JSON.stringify(baseSpec), JSON.stringify(targetSpec))
    expect(diff.hasChanges).toBe(true)
    expect(diff.addedNodes).toEqual([{ id: 'doc_1', type: 'DOCUMENT_EXTRACT', name: '文档解析' }])
    expect(diff.removedNodes).toEqual([{ id: 'old_tpl', type: 'TEMPLATE', name: '旧模板' }])
    expect(diff.modifiedNodes).toHaveLength(1)
    expect(diff.modifiedNodes[0].changes).toEqual(expect.arrayContaining([
      '重试策略变更',
      '模型与参数变更',
      '提示词与上下文变更',
      '结构化输出变更',
      '视觉输入变更',
    ]))
    expect(diff.addedEdges).toHaveLength(3)
    expect(diff.removedEdges).toHaveLength(3)
    expect(diff.envChanges).toEqual([
      { key: 'apiBase', kind: 'added', after: 'https://erp.internal' },
      { key: 'region', kind: 'modified', before: 'cn-east', after: 'cn-north' },
      { key: 'retryLimit', kind: 'removed', before: 2 },
    ])
    expect(formatDiffNodeType('DOCUMENT_EXTRACT')).toBe('文档抽取')
  })
})
