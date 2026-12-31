import { describe, expect, it } from 'vitest'
import { buildWorkflowFile, parseWorkflowFile, stripEnvironmentBindings } from './workflowExchange'

const graph = {
  schemaVersion: 2,
  entryNodeId: 'llm',
  exitNodeIds: ['tool'],
  nodes: [
    { id: 'llm', type: 'LLM', config: { modelInstanceId: 'm-9' } },
    { id: 'tool', type: 'TOOL', ref: { kind: 'TOOL', qualifiedName: 'erp.createCustomer' }, config: {} },
    { id: 'kb', type: 'KNOWLEDGE_RETRIEVAL', config: { knowledgeBaseCodes: ['faq'] } },
  ],
  edges: [],
}

describe('workflow file exchange', () => {
  it('exports with a dependency list and imports it back', () => {
    const file = buildWorkflowFile({ name: '建客户', keySlug: 'create', graphSpecJson: JSON.stringify(graph), canvasJson: '{"schemaVersion":1,"layoutVersion":1}' })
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

  it('独立工作流导入先建空绑定草稿，保留待配置节点但不复用其他应用的授权或输入映射', () => {
    const graph = { schemaVersion: 2, nodes: [
      { id: 'erpQuery', type: 'TOOL', ref: { assetType: 'INTERNAL_READ', qualifiedName: 'internal-read:erp:CAPABILITY:query' },
        inputs: [{ id: 'sku', source: 'params.sku' }], config: { inputMapping: { sku: 'params.sku' },
          businessBinding: { projectId: 81, projectCode: 'erp', key: 'CAPABILITY:query', version: 'a'.repeat(64) } } },
      { id: 'forecast', type: 'HTTP_REQUEST', config: { httpConfig: { marketBinding: { connectionId: 3, connectionRevision: 1, operationId: 4, sourceRevision: 'a'.repeat(64) }, queryParams: { q: 'params.city' } } } },
    ] }
    const file = buildWorkflowFile({ name: '独立查询', keySlug: 'lookup', graphSpecJson: JSON.stringify(graph) })
    expect(file.dependencies.tools.join()).toContain('业务系统只读操作 · 节点 erpQuery')
    expect(file.dependencies.tools.join()).toContain('市场 API 连接 · 节点 forecast')
    const next = stripEnvironmentBindings(file.graphSpec)
    expect(next.nodes).toEqual(graph.nodes.map(({ id, type }) => ({
      id, type, inputs: [], config: { needsConfiguration: true, placeholderReason: expect.stringContaining('请向新流程授权') },
    })))
    expect(file.graphSpec.nodes).toEqual(graph.nodes)
  })

  it('does not import or export retired node copies', () => {
    const old = { ...graph, nodes: [{ id: 'a', type: 'HUMAN_APPROVAL', config: { approvalConfig: {} } }] }
    expect(() => parseWorkflowFile(JSON.stringify({ format: 'reachai-workflow', version: 1, graphSpec: old }))).toThrow('approvalConfig')
    expect(() => buildWorkflowFile({ name: '审批', keySlug: 'test', graphSpecJson: JSON.stringify(old) })).toThrow('approvalConfig')
  })

  it('checks the exact file version and both layout versions on import and export', () => {
    const input = { name: '检查', keySlug: 'check', graphSpecJson: JSON.stringify(graph) }
    const canvas = { schemaVersion: 1, layoutVersion: 1, viewport: { x: 10, y: 20 } }
    const file = buildWorkflowFile({ ...input, canvasJson: JSON.stringify(canvas) })
    expect(parseWorkflowFile(JSON.stringify(file)).canvas).toEqual(canvas)
    for (const version of [0, -1, 0.5, '1', null]) {
      expect(() => parseWorkflowFile(JSON.stringify({ ...file, version }))).toThrow('版本')
    }
    for (const bad of [{ schemaVersion: 1 }, { ...canvas, layoutVersion: 2 }, [], 'bad']) {
      expect(() => buildWorkflowFile({ ...input, canvasJson: JSON.stringify(bad) })).toThrow('Canvas')
      expect(() => parseWorkflowFile(JSON.stringify({ ...file, canvas: bad }))).toThrow('Canvas')
    }
    expect(() => buildWorkflowFile({ ...input, canvasJson: '{' })).toThrow()
    expect(() => stripEnvironmentBindings({ nodes: [{ type: 'PARAMETER_EXTRACT' }] })).toThrow('extractMode')
  })

  it('lists and strips rewrite and nested slot models without touching business payloads', () => {
    const slotFilling = { strategies: ['LLM'], modelInstanceId: '001' }
    const payload = { modelInstanceId: 'business' }
    const spec = { schemaVersion: 2, nodes: [
      { type: 'KNOWLEDGE_RETRIEVAL', config: { knowledgeBaseCodes: ['faq'], queryRewriteModelInstanceId: 'rewrite' } },
      { type: 'INTERACTION', config: { fields: [{ properties: [{ itemProperties: [{ slotFilling }] }] }], payload } },
    ] }
    const file = buildWorkflowFile({ name: '模型', keySlug: 'models', graphSpecJson: JSON.stringify(spec) })
    expect(parseWorkflowFile(JSON.stringify(file)).dependencies.models).toEqual(['rewrite', '001'])
    expect(stripEnvironmentBindings(spec).nodes).toEqual([
      { type: 'KNOWLEDGE_RETRIEVAL', config: { knowledgeBaseCodes: ['faq'] } },
      { type: 'INTERACTION', config: { fields: [{ properties: [{ itemProperties: [{ slotFilling: { strategies: ['LLM'] } }] }] }], payload } },
    ])
    expect(slotFilling.modelInstanceId).toBe('001')
  })

  it('drops model choices from another server', () => {
    const stripped = stripEnvironmentBindings(graph) as typeof graph
    expect(stripped.nodes[0].config).toEqual({})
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
          },
        },
        {
          id: 'http_1',
          type: 'HTTP_REQUEST',
          config: {
            url: 'https://erp.example.com/orders',
            credentialRef: 'erp-api-cred',
          },
        },
        {
          id: 'mcp_1',
          type: 'MCP_CALL',
          config: {
            serverUrl: 'https://mcp.example.com/v1',
            toolName: 'orders.list',
            credentialRef: 'mcp-bearer-cred',
          },
        },
      ],
      edges: [],
    }

    const exported = buildWorkflowFile({
      name: '带密钥工作流',
      keySlug: 'secret-flow',
      graphSpecJson: JSON.stringify(graphWithSecrets),
      canvasJson: JSON.stringify({ schemaVersion: 1, layoutVersion: 1, notifyWebhookSecret: 'canvas-secret-leak' }),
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
