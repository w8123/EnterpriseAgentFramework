import { describe, expect, it } from 'vitest'
import { buildWorkflowFile, parseWorkflowFile, stripEnvironmentBindings } from './workflowExchange'

const graph = {
  schemaVersion: 2,
  entryNodeId: 'llm',
  exitNodeIds: ['tool'],
  nodes: [
    { id: 'llm', type: 'LLM', config: { modelInstanceId: 'm-9', llmConfig: { modelInstanceId: 'm-9' } } },
    { id: 'tool', type: 'TOOL', ref: { kind: 'TOOL', qualifiedName: 'erp.createCustomer' }, config: {} },
    { id: 'kb', type: 'KNOWLEDGE_RETRIEVAL', config: { knowledgeBaseCodes: ['faq'] } },
  ],
  edges: [],
}

describe('workflow file exchange', () => {
  it('exports with a dependency list and imports it back', () => {
    const file = buildWorkflowFile({ name: '建客户', keySlug: 'create', graphSpecJson: JSON.stringify(graph), canvasJson: '{"schemaVersion":1}' })
    expect(file.dependencies.tools).toEqual(['erp.createCustomer'])
    expect(file.dependencies.knowledgeBases).toEqual(['faq'])
    const parsed = parseWorkflowFile(JSON.stringify({ ...file, dependencies: { tools: [], knowledgeBases: [], subWorkflows: [], models: [] } }))
    expect(parsed.workflow.name).toBe('建客户')
    expect(parsed.dependencies.tools).toEqual(['erp.createCustomer'])
  })

  it('rejects files that are not ReachAI workflows', () => {
    expect(() => parseWorkflowFile('not json')).toThrow('JSON')
    expect(() => parseWorkflowFile('{"format":"other"}')).toThrow('ReachAI')
    expect(() => parseWorkflowFile(JSON.stringify({ format: 'reachai-workflow', version: 99, graphSpec: graph }))).toThrow('版本')
    expect(() => parseWorkflowFile(JSON.stringify({ format: 'reachai-workflow', version: 1, graphSpec: { nodes: [] } }))).toThrow('GraphSpec')
  })

  it('drops model choices from another server', () => {
    const stripped = stripEnvironmentBindings(graph) as typeof graph
    expect(stripped.nodes[0].config).toEqual({ llmConfig: {} })
    expect(graph.nodes[0].config.modelInstanceId).toBe('m-9')
  })

  it('scrubs notifyWebhookSecret and credentialRef on export while recording credentialRefs and mcpServers in dependencies', () => {
    const graphWithSecrets = {
      schemaVersion: 2,
      entryNodeId: 'approval_1',
      exitNodeIds: ['mcp_1'],
      nodes: [
        {
          id: 'approval_1',
          type: 'HUMAN_APPROVAL',
          config: {
            title: '审批',
            prompt: '确认？',
            notifyWebhookUrl: 'https://open.feishu.cn/hook/abc',
            notifyWebhookSecret: 'feishu-hmac-secret-123',
            approvalConfig: {
              title: '审批',
              prompt: '确认？',
              notifyWebhookUrl: 'https://open.feishu.cn/hook/abc',
              notifyWebhookSecret: 'feishu-hmac-secret-123',
            },
          },
        },
        {
          id: 'http_1',
          type: 'HTTP_REQUEST',
          config: {
            url: 'https://erp.example.com/orders',
            credentialRef: 'erp-api-cred',
            httpConfig: { url: 'https://erp.example.com/orders', credentialRef: 'erp-api-cred' },
          },
        },
        {
          id: 'mcp_1',
          type: 'MCP_CALL',
          config: {
            serverUrl: 'https://mcp.example.com/v1',
            toolName: 'orders.list',
            credentialRef: 'mcp-bearer-cred',
            mcpConfig: { serverUrl: 'https://mcp.example.com/v1', toolName: 'orders.list', credentialRef: 'mcp-bearer-cred' },
          },
        },
      ],
      edges: [],
    }

    const exported = buildWorkflowFile({
      name: '带密钥工作流',
      keySlug: 'secret-flow',
      graphSpecJson: JSON.stringify(graphWithSecrets),
      canvasJson: JSON.stringify({ schemaVersion: 1, notifyWebhookSecret: 'canvas-secret-leak' }),
    })

    const serialized = JSON.stringify(exported)
    expect(serialized).not.toContain('feishu-hmac-secret-123')
    expect(serialized).not.toContain('canvas-secret-leak')
    expect(JSON.stringify(exported.graphSpec)).not.toContain('erp-api-cred')
    expect(JSON.stringify(exported.graphSpec)).not.toContain('mcp-bearer-cred')
    expect(exported.dependencies.credentialRefs).toEqual(['erp-api-cred', 'mcp-bearer-cred'])
    expect(exported.dependencies.mcpServers).toEqual(['https://mcp.example.com/v1'])

    const reimported = parseWorkflowFile(serialized)
    expect(reimported.dependencies.credentialRefs).toEqual(['erp-api-cred', 'mcp-bearer-cred'])
    expect(reimported.dependencies.mcpServers).toEqual(['https://mcp.example.com/v1'])

    const stripped = stripEnvironmentBindings(graphWithSecrets)
    expect(JSON.stringify(stripped)).not.toContain('feishu-hmac-secret-123')
    expect(JSON.stringify(stripped)).not.toContain('erp-api-cred')
    expect(JSON.stringify(stripped)).not.toContain('mcp-bearer-cred')
  })
})
