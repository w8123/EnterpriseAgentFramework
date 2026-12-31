import { describe, expect, it } from 'vitest'
import { parseWorkflowGraphSpec } from './workflowStudio'
import { createDefaultNodeData } from '@/utils/studio'
import { graphConfigToNodeData } from './studio/fromGraphNode'
import { canvasNodeToGraphNode } from './studio/toGraphNode'

describe('独立知识库 GraphSpec', () => {
  it.each([
    { knowledgeBaseCode: 'private' },
    { minScore: 0.83 },
    { knowledgeBaseCodes: 'private' },
    { knowledgeBaseCodes: ['ok', null] },
    { similarityThreshold: 'bad' },
  ])('拒绝可能扩大检索范围的非标准字段 %j', config => {
    expect(() => parseWorkflowGraphSpec(JSON.stringify({
      schemaVersion: 2, entryNodeId: 'kb', exitNodeIds: ['kb'], edges: [],
      nodes: [{ id: 'kb', type: 'KNOWLEDGE_RETRIEVAL', config }],
    }))).toThrow(/KNOWLEDGE_RETRIEVAL/)
    expect(() => graphConfigToNodeData('knowledge', '检索', config, {})).toThrow(/KNOWLEDGE_RETRIEVAL/)
    const data = createDefaultNodeData('knowledge', '检索')
    Object.assign(data.knowledgeConfig!, config)
    expect(() => canvasNodeToGraphNode({ id: 'kb', type: 'knowledge', position: { x: 0, y: 0 }, data }, {})).toThrow(/KNOWLEDGE_RETRIEVAL/)
  })

  it('检索节点按数字 ID 和编码共同绑定，重新打开后仍是同一资源', () => {
    const base = { name: '查询流程', keySlug: 'faq' }
    const data = createDefaultNodeData('knowledge', '检索')
    data.knowledgeConfig = { ...data.knowledgeConfig!, expectedBaseId: 73, knowledgeBaseCodes: ['company'], similarityThreshold: 0.83 }
    const node = canvasNodeToGraphNode({ id: 'kb', type: 'knowledge', position: { x: 0, y: 0 }, data }, base)
    expect(node.config).toMatchObject({ expectedBaseId: 73, knowledgeBaseCodes: ['company'], similarityThreshold: 0.83 })
    const loaded = graphConfigToNodeData('knowledge', '检索', node.config!, base)
    expect(loaded).toMatchObject({ knowledgeConfig: { expectedBaseId: 73, knowledgeBaseCodes: ['company'], similarityThreshold: 0.83 } })
  })
})
