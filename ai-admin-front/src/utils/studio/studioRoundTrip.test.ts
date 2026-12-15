import { reactive } from 'vue'
import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import type { AgentForm, WorkflowGraphSpec } from '@/types/agent'
import { canvasToDefinition, createDefaultNodeData, definitionToCanvas } from '@/utils/studio'
import { graphConfigToNodeData } from './fromGraphNode'
import { canvasNodeToGraphNode } from './toGraphNode'
import ErrorHandlingSection from '@/views/workflow/studio-panels/ErrorHandlingSection.vue'
import LlmConfigPanel from '@/views/workflow/studio-panels/LlmConfigPanel.vue'

describe('Studio S4 GraphSpec round-trip and panel bindings', () => {
  const baseForm = {
    name: 'S4 往返工作流',
    keySlug: 's4-roundtrip',
    modelInstanceId: 'qwen-max',
    systemPrompt: '',
  } as AgentForm

  it('round-trips FILE_INPUT, FILE_OUTPUT, MCP_CALL.retryAllowNonIdempotent, LLM.schemaRepairRetries + nested schema + memory + messages, HUMAN_APPROVAL.defaultRoute, and node retry/errorPolicy', () => {
    const spec: WorkflowGraphSpec = {
      schemaVersion: 2,
      entryNodeId: 'file_in',
      exitNodeIds: ['file_out'],
      env: { TENANT: 'hq' },
      conversationVariables: [{ name: 'turnCount', type: 'integer', defaultValue: 0 }],
      stateSchema: { reducers: { auditLogs: 'append' } },
      nodes: [
        {
          id: 'file_in',
          type: 'FILE_INPUT',
          name: '合同文件输入',
          description: '员工上传 PDF 合同',
          config: {
            sourceExpression: 'params.contractFile',
            outputAlias: 'raw_contract',
          },
        },
        {
          id: 'llm_audit',
          type: 'LLM',
          name: '结构化条款提取',
          description: '带嵌套 Schema 与多轮记忆',
          retry: { enabled: true, maxAttempts: 3, backoffMs: 1200 },
          errorPolicy: {
            strategy: 'CONTINUE',
            timeoutMs: 25000,
            defaultOutput: { summary: { title: 'fallback' }, items: [] },
          },
          config: {
            modelInstanceId: 'qwen-max',
            promptTemplateMode: 'messages',
            messages: [
              { id: 'm_sys', role: 'system', content: '提取合同核心条款', templateEngine: 'mustache', enabled: true },
              { id: 'm_asst', role: 'assistant', content: '请提供文本', templateEngine: 'mustache', enabled: true },
              { id: 'm_usr', role: 'user', content: '{{ nodeOutput.file_in }}', templateEngine: 'mustache', enabled: true },
            ],
            structuredOutput: true,
            outputFormat: 'json',
            strictJsonSchema: true,
            schemaRepairRetries: 2,
            memoryEnabled: true,
            memoryWindowSize: 10,
            outputSchema: [
              {
                name: 'summary',
                type: 'object',
                required: true,
                description: '合同摘要',
                properties: [
                  { name: 'partyA', type: 'string', required: true, description: '甲方' },
                  { name: 'totalAmount', type: 'number', required: true, description: '总金额' },
                ],
              },
              {
                name: 'items',
                type: 'array',
                required: true,
                itemType: 'object',
                itemProperties: [
                  { name: 'sku', type: 'string', required: true, description: '编码' },
                  { name: 'qty', type: 'integer', required: true, description: '数量' },
                ],
              },
            ],
          },
        },
        {
          id: 'mcp_verify',
          type: 'MCP_CALL',
          name: '外部客商校验',
          retry: { enabled: true, maxAttempts: 2, backoffMs: 500 },
          errorPolicy: {
            strategy: 'FALLBACK',
            fallbackNodeId: 'file_out',
            timeoutMs: 12000,
          },
          config: {
            serverUrl: 'https://mcp.example.com/v1',
            serverRef: 'vendor-mcp',
            toolName: 'vendor.verify',
            credentialRef: 'mcp-secret-ref',
            timeoutMs: 12000,
            retryAllowNonIdempotent: true,
            headers: { 'X-Source': 'reachai' },
            inputMapping: { partyA: 'nodeOutput.llm_audit.summary.partyA' },
            outputAlias: 'vendor_check',
          },
        },
        {
          id: 'human_gate',
          type: 'HUMAN_APPROVAL',
          name: '法务审批',
          config: {
            title: '法务放行确认',
            prompt: '确认归档 {{ nodeOutput.llm_audit.summary.partyA }}？',
            approverMode: 'ASSIGNED',
            approverRoles: ['MANAGER'],
            defaultRoute: 'rejected',
            timeoutSeconds: 1800,
            onTimeout: 'route_timeout',
            notifyWebhookFormat: 'feishu',
            notifyWebhookUrl: 'https://open.feishu.cn/hook/abc',
            notifyWebhookSecret: 'whsec_plain_123',
            outputAlias: 'legal_approval',
          },
        },
        {
          id: 'file_out',
          type: 'FILE_OUTPUT',
          name: '导出归档台账',
          config: {
            fileName: 'contract-audit.xlsx',
            sourceExpression: 'nodeOutput.llm_audit.items',
            outputAlias: 'archive_file',
          },
        },
      ],
      edges: [
        { id: 'e1', from: 'file_in', to: 'llm_audit', condition: 'always' },
        { id: 'e2', from: 'llm_audit', to: 'mcp_verify', condition: 'always' },
        { id: 'e3', from: 'mcp_verify', to: 'human_gate', condition: 'always' },
        { id: 'e4', from: 'human_gate', to: 'file_out', condition: 'route:approved' },
      ],
    }

    const canvas = definitionToCanvas({ ...baseForm, graphSpec: spec })
    const rebuilt = canvasToDefinition({ ...baseForm, graphSpec: spec }, canvas)
    const rebuiltSpec = rebuilt.graphSpec!

    expect(rebuiltSpec.entryNodeId).toBe('file_in')
    expect(rebuiltSpec.exitNodeIds).toEqual(['file_out'])

    const fileIn = rebuiltSpec.nodes.find((n) => n.id === 'file_in')!
    expect(fileIn.type).toBe('FILE_INPUT')
    expect(fileIn.name).toBe('合同文件输入')
    expect(fileIn.description).toBe('员工上传 PDF 合同')
    expect(fileIn.config).toMatchObject({
      sourceExpression: 'params.contractFile',
      outputAlias: 'raw_contract',
    })

    const llm = rebuiltSpec.nodes.find((n) => n.id === 'llm_audit')!
    expect(llm.retry).toEqual({ enabled: true, maxAttempts: 3, backoffMs: 1200 })
    expect(llm.errorPolicy).toEqual({
      strategy: 'CONTINUE',
      timeoutMs: 25000,
      defaultOutput: { summary: { title: 'fallback' }, items: [] },
    })
    expect(llm.config?.schemaRepairRetries).toBe(2)
    expect(llm.config?.strictJsonSchema).toBe(true)
    expect(llm.config?.memoryEnabled).toBe(true)
    expect(llm.config?.memoryWindowSize).toBe(10)
    expect(llm.config?.promptTemplateMode).toBe('messages')
    expect((llm.config?.messages as unknown[]).length).toBe(3)
    const outSchema = llm.config?.outputSchema as Array<Record<string, unknown>>
    expect((outSchema[0].properties as unknown[]).length).toBe(2)
    expect(outSchema[1].itemType).toBe('object')
    expect((outSchema[1].itemProperties as unknown[]).length).toBe(2)

    const mcp = rebuiltSpec.nodes.find((n) => n.id === 'mcp_verify')!
    expect(mcp.config?.retryAllowNonIdempotent).toBe(true)
    expect(mcp.config?.serverRef).toBe('vendor-mcp')
    expect(mcp.errorPolicy).toEqual({
      strategy: 'FALLBACK',
      fallbackNodeId: 'file_out',
      timeoutMs: 12000,
    })

    const approval = rebuiltSpec.nodes.find((n) => n.id === 'human_gate')!
    expect(approval.config?.defaultRoute).toBe('rejected')
    expect(approval.config?.notifyWebhookSecret).toBe('whsec_plain_123')

    const fileOut = rebuiltSpec.nodes.find((n) => n.id === 'file_out')!
    expect(fileOut.type).toBe('FILE_OUTPUT')
    expect(fileOut.config).toMatchObject({
      fileName: 'contract-audit.xlsx',
      sourceExpression: 'nodeOutput.llm_audit.items',
      outputAlias: 'archive_file',
    })
  })

  it('clamps LLM.schemaRepairRetries to 0..2 in both fromGraphNode and toGraphNode', () => {
    const restoredHigh = graphConfigToNodeData('llm', 'LLM', { structuredOutput: true, schemaRepairRetries: 9 }, baseForm)
    expect('llmConfig' in restoredHigh ? restoredHigh.llmConfig?.schemaRepairRetries : undefined).toBe(2)

    const restoredLow = graphConfigToNodeData('llm', 'LLM', { structuredOutput: true, schemaRepairRetries: -4 }, baseForm)
    expect('llmConfig' in restoredLow ? restoredLow.llmConfig?.schemaRepairRetries : undefined).toBe(0)

    const nodeData = createDefaultNodeData('llm', 'LLM')
    nodeData.llmConfig!.structuredOutput = true
    nodeData.llmConfig!.schemaRepairRetries = 7
    const graphNode = canvasNodeToGraphNode(
      { id: 'llm_clamp', type: 'llm', position: { x: 0, y: 0 }, data: nodeData },
      baseForm,
    )
    expect(graphNode.config?.schemaRepairRetries).toBe(2)
  })

  it('renders non-idempotent retry confirmation checkbox for MCP_CALL in ErrorHandlingSection and writes mcpConfig.retryAllowNonIdempotent', async () => {
    const mcpData = reactive(createDefaultNodeData('mcp', '外部 MCP'))
    mcpData.retry = { enabled: true, maxAttempts: 3, backoffMs: 1000 }
    mcpData.mcpConfig = {
      serverUrl: 'https://mcp.example.com/rpc',
      serverRef: 'erp-mcp',
      toolName: 'order.create',
      inputMapping: {},
    }

    const wrapper = mount(ErrorHandlingSection, {
      props: { data: mcpData, nodeId: 'mcp_1' },
      global: { plugins: [ElementPlus] },
    })

    expect(wrapper.text()).toContain('允许 MCP_CALL 失败重试')
    expect(wrapper.find('.hint.is-error').exists()).toBe(true)
    expect(mcpData.mcpConfig.retryAllowNonIdempotent).toBeUndefined()

    const checkboxInput = wrapper.get('.el-checkbox input[type="checkbox"]')
    await checkboxInput.setValue(true)

    expect(mcpData.mcpConfig?.retryAllowNonIdempotent).toBe(true)
    expect(wrapper.find('.hint.is-error').exists()).toBe(false)
    wrapper.unmount()
  })

  it('renders schemaRepairRetries input (0..2) in LlmConfigPanel when structuredOutput is enabled', async () => {
    const llmData = reactive(createDefaultNodeData('llm', '结构化模型'))
    llmData.llmConfig!.structuredOutput = true
    llmData.llmConfig!.outputFormat = 'json'
    llmData.llmConfig!.schemaRepairRetries = 1

    const wrapper = mount(LlmConfigPanel, {
      props: {
        data: llmData,
        modelOptions: [],
        modelOptionsLoading: false,
        modelOptionsLoadError: false,
        variableOptions: ['input', 'lastOutput'],
      },
      global: {
        plugins: [ElementPlus],
        stubs: { ModelSelectEmptyState: true },
      },
    })

    expect(wrapper.text()).toContain('格式修复重试')
    const repairInput = wrapper.get('input[aria-label="结构化输出修复重试次数"]')
    expect((repairInput.element as HTMLInputElement).value).toBe('1')
    wrapper.unmount()
  })
})
