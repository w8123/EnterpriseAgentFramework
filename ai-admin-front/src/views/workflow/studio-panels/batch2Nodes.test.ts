import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createDefaultNodeData } from '@/utils/studio/defaultNode'
import { canvasNodeToGraphNode } from '@/utils/studio/toGraphNode'
import { graphConfigToNodeData } from '@/utils/studio/fromGraphNode'
import type { WorkflowCanvasSource } from '@/types/agent'
import type { CanvasNode, CanvasNodeData } from '@/types/studio'
import ListOperatorConfigPanel from './ListOperatorConfigPanel.vue'
import CodeConfigPanel from './CodeConfigPanel.vue'
import PageActionConfigPanel from './PageActionConfigPanel.vue'
import { defaultOutputAlias } from '@/utils/studio/defaults'
import { CONDITION_OPERATORS, isUnaryOperator } from './conditionOperators'
import { reactive } from 'vue'
import { listPageRegistry, listPageActionCatalog } from '@/api/embedOps'
import { createPinia } from 'pinia'
import { useProjectStore } from '@/store/project'
import { flushPromises } from '@vue/test-utils'

vi.mock('@/api/embedOps', () => ({ listPageRegistry: vi.fn(), listPageActionCatalog: vi.fn() }))

const base = {} satisfies WorkflowCanvasSource

function node(kind: CanvasNode['data']['kind']): CanvasNode {
  return { id: `${kind}_1`, type: kind, position: { x: 0, y: 0 }, data: createDefaultNodeData(kind, kind) } as CanvasNode
}

describe('batch 2 workflow nodes', () => {
  it('preserves file references and report destinations through GraphSpec', () => {
    for (const kind of ['fileInput', 'fileOutput'] as const) {
      const item = node(kind)
      const config = kind === 'fileInput'
        ? { sourceExpression: 'params.sourceFile' }
        : { sourceExpression: 'var.orders', fileName: 'orders.xlsx' }
      item.data.fileConfig = config
      const graph = canvasNodeToGraphNode(item, base)
      expect(graph.type).toBe(kind === 'fileInput' ? 'FILE_INPUT' : 'FILE_OUTPUT')
      expect(graph.config).toMatchObject(config)
      const restored: CanvasNodeData = graphConfigToNodeData(kind, 'x', graph.config as Record<string, unknown>, {} as never)
      expect(restored.fileConfig).toEqual(config)
    }
  })

  it('round-trips list operator and sub-workflow configs through GraphSpec', () => {
    const list = node('listOperator')
    list.data.listConfig = { source: 'var.orders', operations: [{ type: 'limit', count: 3 }] }
    const graphList = canvasNodeToGraphNode(list, base)
    expect(graphList.type).toBe('LIST_OPERATOR')
    expect(graphList.config).toMatchObject({ source: 'var.orders', operations: [{ type: 'limit', count: 3 }] })
    const restored: CanvasNodeData = graphConfigToNodeData('listOperator', 'x', graphList.config as Record<string, unknown>, {} as never)
    expect(restored.listConfig).toEqual({ source: 'var.orders', operations: [{ type: 'limit', count: 3 }] })

    const sub = node('subWorkflow')
    sub.data.subWorkflowConfig = { workflowId: 'wf-2', workflowName: '查库存', versionId: 7, inputs: { sku: 'params.sku' } }
    const graphSub = canvasNodeToGraphNode(sub, base)
    expect(graphSub.type).toBe('SUB_WORKFLOW')
    expect(graphSub.config).toMatchObject({ workflowId: 'wf-2', versionId: 7, inputs: { sku: 'params.sku' } })
    const restoredSub: CanvasNodeData = graphConfigToNodeData('subWorkflow', 'x', graphSub.config as Record<string, unknown>, {} as never)
    expect(restoredSub.subWorkflowConfig).toMatchObject({ workflowId: 'wf-2', versionId: 7, workflowName: '查库存' })
  })

  it('defaults new code nodes to sandboxed JavaScript and keeps legacy expression nodes', () => {
    const code = node('code')
    const graph = canvasNodeToGraphNode(code, base)
    expect(graph.config).toMatchObject({ language: 'javascript', inputs: { text: 'lastOutput' } })
    expect(String(graph.config?.code)).toContain('function main(inputs)')
    const legacy: CanvasNodeData = graphConfigToNodeData('code', 'x', { language: 'expression', outputs: { a: 'lastOutput' } }, {} as never)
    expect(legacy.codeConfig).toEqual({ language: 'expression', code: '', outputs: { a: 'lastOutput' } })

    const py = node('code')
    py.data.codeConfig = {
      language: 'python',
      inputs: { amount: 'params.amount' },
      outputs: {},
      code: 'def main(inputs):\n    return {"doubled": inputs["amount"] * 2}',
      timeoutMs: 4000,
    }
    const graphPy = canvasNodeToGraphNode(py, base)
    expect(graphPy.config).toMatchObject({ language: 'python', timeoutMs: 4000 })
    const restoredPy: CanvasNodeData = graphConfigToNodeData('code', 'py', graphPy.config as Record<string, unknown>, {} as never)
    expect(restoredPy.codeConfig?.language).toBe('python')
    expect(restoredPy.codeConfig?.code).toContain('def main(inputs):')
  })

  it('opening the panels does not write into the node', () => {
    const listData = createDefaultNodeData('listOperator', 'x')
    const listBefore = JSON.stringify(listData)
    mount(ListOperatorConfigPanel, { props: { data: listData }, global: { plugins: [ElementPlus] } })
    expect(JSON.stringify(listData)).toBe(listBefore)

    const codeData = graphConfigToNodeData('code', 'x', { language: 'expression', outputs: { a: 'lastOutput' } }, {} as never)
    const codeBefore = JSON.stringify(codeData)
    mount(CodeConfigPanel, { props: { data: codeData as never }, global: { plugins: [ElementPlus] } })
    expect(JSON.stringify(codeData)).toBe(codeBefore)
  })

  it('keeps the independent plugin process when a workflow is reopened and saved', () => {
    const item = node('code')
    const config = { language: 'javascript', code: 'function main(x){return {result:x.n}}',
      executionMode: 'LIGHT', pluginProcess: true, timeoutMs: 500, inputs: { n: '{{ params.n }}' }, outputs: { result: 'number' } }
    item.data = graphConfigToNodeData('code', '运费', config, base)
    const wrapper = mount(CodeConfigPanel, { props: { data: item.data }, global: { plugins: [ElementPlus] } })
    expect(wrapper.text()).toContain('最多 1 秒')
    expect(wrapper.text()).not.toContain('默认限时 3 秒')
    expect(wrapper.find('[data-testid="code-execution-mode"]').exists()).toBe(false)
    const saved = canvasNodeToGraphNode(item, base)
    expect(saved.config).toMatchObject(config)
    expect(saved.config).not.toHaveProperty('codeConfig')
    expect(canvasNodeToGraphNode(node('code'), base).config).not.toHaveProperty('pluginProcess')
    wrapper.unmount()
  })

  it('lists the new comparison operators', () => {
    const values = CONDITION_OPERATORS.map((item) => item.value)
    expect(values).toEqual(expect.arrayContaining(['starts_with', 'ends_with', 'in', 'not_in', 'regex', 'is_number', 'is_list']))
    expect(isUnaryOperator('is_number')).toBe(true)
    expect(isUnaryOperator('regex')).toBe(false)
  })

  it('round-trips HTTP form types, Knowledge metadataFilters, and external MCP_CALL config', () => {
    const http = node('http')
    http.data.httpConfig = {
      method: 'POST',
      url: 'https://api.example.com/upload',
      queryParams: {},
      headers: {},
      bodyType: 'form-data',
      body: '{"file":"{{ params.contract }}","tag":"audit"}',
      timeoutMs: 15000,
      credentialRef: 'cred-1',
    }
    const graphHttp = canvasNodeToGraphNode(http, base)
    const restoredHttp: CanvasNodeData = graphConfigToNodeData('http', 'x', graphHttp.config as Record<string, unknown>, {} as never)
    expect(restoredHttp.httpConfig?.bodyType).toBe('form-data')

    const kb = node('knowledge')
    kb.data.knowledgeConfig = {
      knowledgeBaseCodes: ['kb_legal'],
      query: '{{ params.q }}',
      topK: 5,
      similarityThreshold: 0.6,
      searchMode: 'hybrid',
      rerankEnabled: true,
      evidencePolicy: 'REQUIRED',
      metadataFilterLogic: 'OR',
      metadataFilters: [{ field: 'fileType', operator: 'in', value: 'pdf,docx' }],
    }
    const graphKb = canvasNodeToGraphNode(kb, base)
    const restoredKb: CanvasNodeData = graphConfigToNodeData('knowledge', 'x', graphKb.config as Record<string, unknown>, {} as never)
    expect(restoredKb.knowledgeConfig?.metadataFilterLogic).toBe('OR')
    expect(restoredKb.knowledgeConfig?.metadataFilters).toEqual([
      { field: 'fileType', operator: 'in', value: 'pdf,docx' },
    ])

    const mcp = node('mcp')
    mcp.data.mcpConfig = {
      serverUrl: 'https://mcp.example.com/v1',
      serverRef: 'erp-mcp',
      toolName: 'inventory.query',
      credentialRef: 'cred-mcp',
      timeoutMs: 12000,
      headers: { 'X-Tenant': 't1' },
      inputMapping: { sku: '{{ params.sku }}' },
    }
    const graphMcp = canvasNodeToGraphNode(mcp, base)
    expect(graphMcp.type).toBe('MCP_CALL')
    const restoredMcp: CanvasNodeData = graphConfigToNodeData('mcp', 'x', graphMcp.config as Record<string, unknown>, {} as never)
    expect(restoredMcp.mcpConfig).toMatchObject({
      serverUrl: 'https://mcp.example.com/v1',
      serverRef: 'erp-mcp',
      toolName: 'inventory.query',
      credentialRef: 'cred-mcp',
      timeoutMs: 12000,
      headers: { 'X-Tenant': 't1' },
      inputMapping: { sku: '{{ params.sku }}' },
    })
  })

  it('round-trips interaction message/options/actions/protectedAction, pageAction/documentExtract, subWorkflow labels, and approval_result default alias', () => {
    expect(defaultOutputAlias('approval')).toBe('approval_result')
    const approvalNode = node('approval')
    expect(approvalNode.data.outputAlias).toBe('approval_result')
    const graphApproval = canvasNodeToGraphNode(approvalNode, base)
    expect(graphApproval.config?.outputAlias).toBe('approval_result')
    const restoredApproval: CanvasNodeData = graphConfigToNodeData('approval', '审批', {}, {} as never)
    expect(restoredApproval.outputAlias).toBe('approval_result')

    const interactionNode = node('interaction')
    interactionNode.data.interactionConfig = {
      ...interactionNode.data.interactionConfig!,
      interactionType: 'USER_CHOICE',
      title: '选择操作',
      message: '请选择下一步处理方案',
      options: [
        { value: 'expedite', label: '加急处理', description: '2 小时内响应', route: 'fast' },
      ],
      actions: [{ id: 'confirm', label: '确定', style: 'primary' }],
      protectedAction: 'orders.forceApprove',
    }
    const graphInteraction = canvasNodeToGraphNode(interactionNode, base)
    expect(graphInteraction.config).toMatchObject({
      message: '请选择下一步处理方案',
      options: [{ value: 'expedite', label: '加急处理', description: '2 小时内响应', route: 'fast' }],
      actions: [{ id: 'confirm', label: '确定', style: 'primary' }],
      protectedAction: 'orders.forceApprove',
    })
    expect(graphInteraction.config).not.toHaveProperty('interactionConfig')

    const restoredInteraction: CanvasNodeData = graphConfigToNodeData('interaction', '选择', {
      interactionType: 'USER_CHOICE',
      title: '选择操作',
      message: '请选择下一步',
      options: ['approve', { value: 'reject', label: '驳回', route: 'rej' }],
      actions: [{ id: 'submit', label: '提交' }],
      protectedAction: 'orders.delete',
    }, {} as never)
    expect(restoredInteraction.interactionConfig).toMatchObject({
      title: '选择操作',
      message: '请选择下一步',
      options: [
        { value: 'approve', label: 'approve' },
        { value: 'reject', label: '驳回', route: 'rej' },
      ],
      actions: [{ id: 'submit', label: '提交' }],
      protectedAction: 'orders.delete',
    })

    const restoredPageAction: CanvasNodeData = graphConfigToNodeData('pageAction', '动作', {
      projectCode: 'crm',
      pageKey: 'customers.detail',
      actionKey: 'customers.openDrawer',
      confirm: true,
      args: { id: 'params.customerId' },
    }, {} as never)
    expect(restoredPageAction.pageActionConfig).toMatchObject({
      projectCode: 'crm',
      pageKey: 'customers.detail',
      actionKey: 'customers.openDrawer',
      confirm: true,
      args: { id: 'params.customerId' },
    })

    const restoredDocExtract: CanvasNodeData = graphConfigToNodeData('documentExtract', '抽取', {
      sourceExpression: 'params.pdf',
      format: 'markdown',
      fields: [{ name: 'amount', type: 'number' }],
      maxChars: 20000,
    }, {} as never)
    expect(restoredDocExtract.documentExtractConfig).toMatchObject({
      sourceExpression: 'params.pdf',
      format: 'markdown',
      maxChars: 20000,
    })
    expect(restoredDocExtract.documentExtractConfig?.fields[0]?.name).toBe('amount')

    const restoredSubTopLevel: CanvasNodeData = graphConfigToNodeData('subWorkflow', '子流程', {
      workflowId: 'wf-99',
      workflowName: '顶层子流程名',
      versionId: 3,
      versionLabel: 'v3.0',
      inputs: { q: 'input' },
    }, {} as never)
    expect(restoredSubTopLevel.subWorkflowConfig).toMatchObject({
      workflowId: 'wf-99',
      workflowName: '顶层子流程名',
      versionId: 3,
      versionLabel: 'v3.0',
    })
  })

  it('supports variableOptions insertion and emits validation-change on invalid JSON in PageActionConfigPanel', async () => {
    const pinia = createPinia()
    const projectStore = useProjectStore(pinia)
    projectStore.projects = [{ id: 1, projectCode: 'orders', name: '订单项目' } as never]
    const pageActionData = createDefaultNodeData('pageAction', '打开详情')
    pageActionData.pageActionConfig!.projectCode = ''
    pageActionData.pageActionConfig!.args = { teamId: 'lastOutput.id' }
    const wrapper = mount(PageActionConfigPanel, {
      props: {
        data: pageActionData,
        nodeId: 'pa_1',
        variableOptions: ['params.orderId', 'conversation.turnCount'],
      },
      global: { plugins: [ElementPlus, pinia] },
    })
    await flushPromises()

    expect(wrapper.findComponent({ name: 'StudioVariableSelect' }).exists()).toBe(true)
    expect(wrapper.findComponent({ name: 'StudioVariableInsertButton' }).exists()).toBe(true)

    const textarea = wrapper.get('textarea')
    await textarea.setValue('{broken json')
    await textarea.trigger('change')
    await flushPromises()
    const emittedInvalid = wrapper.emitted('validation-change')
    expect(emittedInvalid?.[emittedInvalid.length - 1]?.[0]).toMatchObject({
      nodeId: 'pa_1',
      valid: false,
    })

    await textarea.setValue('{"teamId": "params.orderId"}')
    await textarea.trigger('change')
    await flushPromises()
    const emittedValid = wrapper.emitted('validation-change')
    expect(emittedValid?.[emittedValid.length - 1]?.[0]).toEqual({
      nodeId: 'pa_1',
      valid: true,
    })
    expect(pageActionData.pageActionConfig?.args).toEqual({ teamId: 'params.orderId' })
    wrapper.unmount()
  })
})

it('isolates project and page action requests and drops arguments of the previous action', async () => {
  const pinia = createPinia()
  const store = useProjectStore(pinia)
  store.projects = [{ id: 1, projectCode: 'orders', name: 'orders' } as never]
  const data = reactive(createDefaultNodeData('pageAction', '动作'))
  const config = data.pageActionConfig!
  config.projectCode = ''
  const wrapper = mount(PageActionConfigPanel, { props: { data, requestScopeKey: 'first' },
    global: { plugins: [ElementPlus, pinia] } })
  const state = (wrapper.vm as unknown as { $: { setupState: {
    handleProjectCodeChange: () => void
    selectCatalogPage: (key: string) => void
    applyCatalogAction: (key: string) => void
    catalogPages: { pageKey: string }[]
  } } }).$.setupState
  try {
    expect(config.projectCode).toBe('')
    expect(listPageRegistry).not.toHaveBeenCalled()
    let release!: () => void
    vi.mocked(listPageRegistry).mockImplementationOnce(() => new Promise(resolve => {
      release = () => resolve({ data: [{ projectCode: 'orders', pageKey: 'expired' }] } as never)
    })).mockResolvedValueOnce({ data: [
      { projectCode: 'orders', pageKey: 'first', routePattern: '/one' },
      { projectCode: 'orders', pageKey: 'second' },
      { projectCode: 'other', pageKey: 'outside' },
    ] } as never)
    vi.mocked(listPageActionCatalog).mockResolvedValueOnce({ data: [] } as never).mockResolvedValueOnce({ data: [
      { projectCode: 'orders', pageKey: 'first', actionKey: 'open', id: 4, sampleArgsJson: '{"a":1}' },
      { projectCode: 'orders', pageKey: 'second', actionKey: 'open', id: 5 },
    ] } as never)
    config.projectCode = 'orders'
    state.handleProjectCodeChange()
    await wrapper.setProps({ requestScopeKey: 'second' })
    await flushPromises()
    release()
    await flushPromises()
    expect(state.catalogPages.map(item => item.pageKey)).toEqual(['first', 'second'])
    state.selectCatalogPage('first')
    state.applyCatalogAction('open')
    expect(config).toMatchObject({ routePattern: '/one', args: { a: 1 }, metadata: { catalogActionId: 4 } })
    state.selectCatalogPage('second')
    expect(config.routePattern).toBeUndefined()
    expect(config).toMatchObject({ actionKey: '', args: {}, metadata: {} })
    state.applyCatalogAction('open')
    expect(config.args).toEqual({})
    expect(config.metadata?.catalogActionId).toBe(5)
    config.projectCode = ''
    state.handleProjectCodeChange()
    expect(config.metadata).toEqual({})
    expect(config.actionKey).toBe('')
  } finally {
    wrapper.unmount()
  }
})
