import { describe, expect, it } from 'vitest'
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
          systemPrompt: 'v1 prompt',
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
            systemPrompt: 'v2 prompt',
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
