import { describe, expect, it } from 'vitest'
import type { WorkflowCanvasSource, WorkflowGraphSpec } from '@/types/agent'
import type { CanvasNodeData, CanvasNodeKind } from '@/types/studio'
import { canvasToDefinition, createDefaultNodeData, definitionToCanvas } from './studio'
import { generateJavaReachGraphCode } from './workflowJavaCodegen'
import { generatePythonReachGraphCode, generateTypeScriptReachGraphCode } from './workflowPolyglotCodegen'
import { diffWorkflowGraphSpecs } from './workflowGraphDiff'
import { graphConfigToNodeData } from './studio/fromGraphNode'
import { sopLockReason } from './studio/sopRequirement'
import { workflowCanvasToSaveRequest, workflowStudioToCanvas } from './workflowStudio'
import { schemaValue } from './studio/values'
import { canvasNodeToGraphNode } from './studio/toGraphNode'

const base: WorkflowCanvasSource = { keySlug: 'help' }

function roundTrip(kind: CanvasNodeKind, config: Record<string, unknown>) {
  const data: CanvasNodeData = graphConfigToNodeData(kind, kind, config, base)
  const node = canvasNodeToGraphNode({ id: 'step', type: kind, position: { x: 0, y: 0 }, data }, base)
  return node.config!
}

describe('Studio saves one authoritative GraphSpec configuration', () => {
  it.each([
    ['KNOWLEDGE_WRITE', { knowledgeBaseCode: 'kb', mode: 'draft' }, 'mode'],
    ['KNOWLEDGE_WRITE', { knowledgeBaseCode: 'kb', tags: [] }, 'tags'],
    ['HUMAN_APPROVAL', { approverUsers: [], approvers: [] }, 'approvers'],
    ['SUB_WORKFLOW', { workflowId: 'child', versionId: 7, inputs: {}, inputMapping: {} }, 'inputMapping'],
    ['SUB_WORKFLOW', { workflowId: 'child', versionId: 7, workflowCode: 'old' }, 'workflowCode'],
    ['SUB_WORKFLOW', { workflowId: 'child', versionId: 7, subWorkflowConfig: {} }, 'subWorkflowConfig'],
    ['SUB_WORKFLOW', { workflowId: 'child', versionId: 7, inputs: [] }, 'inputs'],
    ['HUMAN_APPROVAL', { assignees: ['finance'] }, 'assignees'],
    ['LIST_OPERATOR', { source: 'orders', input: 'other' }, 'input'],
    ['FILE_INPUT', { sourceExpression: 'orders', fileRef: 'other' }, 'fileRef'],
    ['DOCUMENT_EXTRACT', { source: 'other' }, 'source'],
    ['FILE_OUTPUT', { sourceExpression: 'orders', contentExpression: 'other' }, 'contentExpression'],
    ['FILE_OUTPUT', { fileNameExpression: 'other' }, 'fileNameExpression'],
    ['MCP_CALL', { inputMapping: {}, arguments: { x: 1 } }, 'arguments'],
    ['MCP_CALL', { args: {} }, 'args'],
    ['ANSWER', { template: 'yes', answer: 'no' }, 'answer'],
    ['TEMPLATE', { template: 'yes', content: 'no' }, 'content'],
    ['VARIABLE_AGGREGATOR', { aggregateMode: 'object', mode: 'list' }, 'mode'],
    ['IF_ELSE', { conditionGroups: [], groups: [] }, 'groups'],
    ['IF_ELSE', { cases: [] }, 'cases'],
    ['PARAMETER_EXTRACT', { fields: [], parameters: [], extractMode: 'llm' }, 'parameters'],
    ['PARAMETER_EXTRACT', { extractMode: 'expression', mode: 'llm' }, 'mode'],
    ['PARAMETER_EXTRACT', { extractMode: 'llm', inputExpression: 'input', input: 'secret' }, 'input'],
    ['PARAMETER_EXTRACT', { modelInstanceId: 'fake', instruction: 'do not infer' }, 'extractMode'],
    ['PARAMETER_EXTRACT', { extractMode: 'LLM' }, 'extractMode'],
    ['PARAMETER_EXTRACT', {}, 'extractMode'],
    ['INTENT_CLASSIFIER', { classes: [], categories: [] }, 'categories'],
    ['INTENT_CLASSIFIER', { classes: [], input: 'params.old' }, 'input'],
    ['INTENT_CLASSIFIER', { classes: [], inputExpression: 'params.intent', input: 'params.old' }, 'input'],
  ] as const)('blocks %s invalid config %j on open, unedited save, and export', (type, config, key) => {
    const graphSpec = {
      schemaVersion: 2 as const, entryNodeId: 'n', exitNodeIds: ['n'], edges: [],
      nodes: [{ id: 'n', type, config }],
    }
    const state = { workflowId: 'w', status: 'DRAFT', graphSpecJson: JSON.stringify(graphSpec) }
    const error = 'config.' + key
    expect(() => definitionToCanvas({ graphSpec })).toThrow(error)
    expect(() => workflowStudioToCanvas(state)).toThrow(error)
    expect(() => workflowCanvasToSaveRequest(state, { version: 2, nodes: [], edges: [] })).toThrow(error)
    for (const generate of [generateJavaReachGraphCode, generatePythonReachGraphCode, generateTypeScriptReachGraphCode]) {
      expect(() => generate({ graphSpec })).toThrow(error)
    }
  })

  it('preserves the classifier inputExpression across saves and all SDK exports', () => {
    const fields = { inputExpression: 'params.intent', strategy: 'KEYWORD',
      classes: [{ id: 'orders', label: '订单', keywords: ['查询'] }] }
    const config = roundTrip('classifier', fields)
    expect(config).toMatchObject(fields)
    expect(config).not.toHaveProperty('input')
    const graphSpec = { nodes: [{ id: 'intent', type: 'INTENT_CLASSIFIER', config }] }
    expect(generateJavaReachGraphCode({ graphSpec }).javaSource).toContain('.intentClassifier("intent", "KEYWORD", "params.intent")')
    expect(generatePythonReachGraphCode({ graphSpec }).definitionSource).toContain('input_expression="params.intent"')
    expect(generateTypeScriptReachGraphCode({ graphSpec }).definitionSource).toContain('"inputExpression":"params.intent"')
    const data: CanvasNodeData = graphConfigToNodeData('classifier', 'intent', fields, base)
    Object.assign(data.classifierConfig!, { input: 'params.old' })
    expect(() => canvasNodeToGraphNode({ id: 'intent', type: 'classifier', position: { x: 0, y: 0 }, data }, base))
      .toThrow('config.input')
    expect(roundTrip('subWorkflow', { workflowId: 'child', versionId: 2, inputs: { input: 'params.value' } }).inputs)
      .toEqual({ input: 'params.value' })
  })

  it.each([true, false])('does not infer LLM for retired slot strategies (enabled=%s)', enabled => {
    const fields = (strategies: string[]) => schemaValue([{ name: 'x', type: 'string', slotFilling: { enabled, strategies } }])
    expect(() => fields(['USER_INPUT'])).toThrow('slotFilling.strategies')
    expect(fields([])[0]?.slotFilling?.strategies).toEqual([])
    expect(fields(['RULE'])[0]?.slotFilling?.strategies).toEqual(['RULE'])
  })

  it('respects explicit expression mode and allows unrelated node modes', () => {
    expect(roundTrip('parameter', { extractMode: 'expression', modelInstanceId: 'abc', fields: [] }))
      .toMatchObject({ extractMode: 'expression' })
    expect(roundTrip('answer', { template: '' })).toMatchObject({ template: '', writeToAnswer: true })
    expect(roundTrip('parallel', { mode: 'STATIC', itemsExpression: 'input' }).mode).not.toBe('DYNAMIC_MAP')
    expect(roundTrip('approval', {})).not.toHaveProperty('approvers')
    expect(roundTrip('knowledgeWrite', { knowledgeBaseCode: 'kb' }))
      .toMatchObject({ knowledgeBaseCode: 'kb' })
  })

  it('rejects conflicting variable fields in either direction and preserves ordered operations', () => {
    const operations = [
      { target: 'var.n', operator: 'set', value: 0 },
      { target: 'var.n', operator: 'increment', value: 2 },
      { target: 'conversation.items', operator: 'append', value: false },
      { target: 'var.old', operator: 'clear' },
    ]
    const graphSpec: WorkflowGraphSpec = {
      schemaVersion: 2, entryNodeId: 'step', exitNodeIds: ['step'], edges: [],
      nodes: [{ id: 'step', type: 'VARIABLE_ASSIGN', config: { assignments: {}, operations } }],
    }
    const invalid = { ...graphSpec.nodes[0], config: { assignments: { 'var.n': 9 }, operations } }
    expect(() => definitionToCanvas({ graphSpec: { ...graphSpec, nodes: [invalid] } })).toThrow(/assignments.*operations/)
    const canvas = definitionToCanvas({ graphSpec })
    const data = canvas.nodes.find(n => n.id === 'step')!.data
    expect(data.variableOperations).toEqual(operations)
    expect(data).not.toHaveProperty('assignments')
    data.assignments = { 'var.n': 10 }
    expect(() => canvasToDefinition(base, canvas)).toThrow(/assignments.*operations/)
    delete data.assignments
    const saved = canvasToDefinition(base, canvas).graphSpec!.nodes[0]!.config!
    expect(saved.operations).toEqual(operations)
    expect(saved).not.toHaveProperty('assignments')
    const reopened = roundTrip('variable', saved)
    expect(reopened.operations).toEqual(operations)
    expect(reopened).not.toHaveProperty('assignments')
  })

  it('refuses to serialize damaged editor rows instead of dropping them or coercing their fields', () => {
    const data = createDefaultNodeData('variable', '赋值')
    delete data.assignments
    const node = { id: 'step', type: 'variable' as const, position: { x: 0, y: 0 }, data }
    for (const step of [null, [], {}, { target: 3 }, { target: '' }, { target: 'n', operator: false },
      { target: 'n', operator: ' ' }, { target: 'n', operator: 'bad' }]) {
      Object.assign(data, { variableOperations: [{ target: 'n', operator: 'set', value: 1 }, step] })
      expect(() => canvasNodeToGraphNode(node, base)).toThrow('operations[1]')
    }
  })

  it('writes only assignments without active operations, including typed values', () => {
    const assignments = { 'var.n': 0, 'var.enabled': false, 'conversation.tags': ['a'], 'var.label': '' }
    for (const config of [{ assignments }, { assignments, operations: [] }]) {
      const saved = roundTrip('variable', config)
      expect(saved.assignments).toEqual(assignments)
      expect(saved).not.toHaveProperty('operations')
    }
  })

  it('round-trips LOOP and dynamic PARALLEL with stable output ports', () => {
    const graphSpec: WorkflowGraphSpec = {
      schemaVersion: 2, entryNodeId: 'loop1', exitNodeIds: ['join'],
      nodes: [
        { id: 'loop1', type: 'LOOP', config: {
          collection: 'params.orders', outputAlias: 'ordersOut', bodyEntry: 'process',
          bodyNodeIds: [], maxIterations: 12, itemAlias: 'order', indexAlias: 'idx', bodyOutput: 'var.price',
        } },
        { id: 'process', type: 'TEMPLATE', config: { template: 'item' } },
        { id: 'fork', type: 'PARALLEL', config: {
          mode: 'DYNAMIC_MAP', itemsExpression: 'var.ordersOut', maxConcurrency: 7, maxItems: 40,
          failureMode: 'continue', outputAlias: 'reports', joinNodeId: 'join',
        } },
        { id: 'worker', type: 'TEMPLATE', config: { template: 'work' } },
        { id: 'join', type: 'ANSWER', config: { template: 'done' } },
      ],
      edges: [{ from: 'loop1', to: 'fork' }, { from: 'fork', to: 'worker' }, { from: 'worker', to: 'join' }],
    }
    const canvas = definitionToCanvas({ graphSpec })
    const loop = canvas.nodes.find(n => n.id === 'loop1')!.data
    expect(loop.outputAlias).toBe('ordersOut')
    expect(loop.outputs?.[0]).toMatchObject({ id: 'output', type: 'array' })
    const saved = canvasToDefinition(base, canvas).graphSpec!
    const loopFields = saved.nodes.find(n => n.id === 'loop1')!.config!
    const parallelFields = saved.nodes.find(n => n.id === 'fork')!.config!
    expect(loopFields).toMatchObject({ collection: 'params.orders', outputAlias: 'ordersOut', bodyEntry: 'process',
      bodyExit: 'process', bodyNodeIds: ['process'], maxIterations: 12 })
    expect(loopFields).not.toHaveProperty('loopConfig')
    expect(parallelFields).toMatchObject({ mode: 'DYNAMIC_MAP', maxConcurrency: 7, maxItems: 40,
      itemsExpression: 'var.ordersOut', failureMode: 'CONTINUE', outputAlias: 'reports', joinNodeId: 'join' })
    expect(parallelFields).not.toHaveProperty('parallelConfig')
    const second = canvasToDefinition(base, definitionToCanvas({ graphSpec: saved })).graphSpec!
    expect(second.nodes.filter(n => ['loop1', 'fork'].includes(n.id)).map(n => n.config)).toEqual([loopFields, parallelFields])
    const input = { code: 'loop', graphSpec: JSON.stringify(graphSpec) }
    for (const source of [
      generateJavaReachGraphCode(input).javaSource,
      generatePythonReachGraphCode(input).definitionSource,
      generateTypeScriptReachGraphCode(input).definitionSource,
    ]) {
      expect(source).toMatch(/\.revision\(1L?\)/)
      for (const token of ['params.orders', 'ordersOut', 'process', 'order', 'idx', 'var.price', 'var.ordersOut', 'reports']) {
        expect(source).toContain(token)
      }
    }
  })

  it('preserves typed WHILE variables', () => {
    const config = { collection: 'orders', outputAlias: 'items', bodyEntry: 'step' }
    const saved = roundTrip('loop', config)
    expect(saved).toMatchObject({ collection: 'orders', outputAlias: 'items', maxIterations: 100 })
    expect(saved).not.toHaveProperty('itemExpression')
    expect(saved).not.toHaveProperty('loopKey')
    expect(() => roundTrip('loop', { ...config, itemExpression: 'params.old' })).toThrow('config.itemExpression')
    expect(() => roundTrip('loop', { ...config, loopKey: 'old' })).toThrow('config.loopKey')
    const repeated = roundTrip('loop', { mode: 'while', breakLogic: 'or',
      loopVariables: { page: 1, done: false }, breakConditions: [{ left: 'var.done', operator: 'equals', right: true }] })
    expect(repeated).toMatchObject({ mode: 'WHILE', maxIterations: 50, parallelism: 1, breakLogic: 'OR',
      loopVariables: [{ name: 'page', value: 1 }, { name: 'done', value: false }],
      breakConditions: [{ left: 'var.done', operator: 'equals', right: true }] })
    expect(roundTrip('loop', repeated)).toEqual(repeated)
    const graph = (config: Record<string, unknown>) => ({ nodes: [{ id: 'loop', type: 'LOOP', config }] })
    expect(diffWorkflowGraphSpecs(graph(config), graph({ ...config, maxIterations: 100 })).hasChanges).toBe(false)
  })

  it('saves new loops and dynamic parallel nodes once', () => {
    const loop = createDefaultNodeData('loop', 'loop')
    expect(loop.outputAlias).toBe(loop.loopConfig!.outputAlias)
    const parallel = createDefaultNodeData('parallel', 'parallel')
    Object.assign(parallel.parallelConfig!, { mode: 'DYNAMIC_MAP', itemsExpression: 'params.rows' })
    for (const data of [loop, parallel]) {
      const saved = canvasNodeToGraphNode({ id: 'a', type: data.kind, position: { x: 0, y: 0 }, data }, base)
      expect(saved.config).not.toHaveProperty(data.kind + 'Config')
    }
    const config = roundTrip('parallel', { mode: 'DYNAMIC_MAP', itemsExpression: 'params.rows' })
    expect(config).toMatchObject({ mode: 'DYNAMIC_MAP', maxItems: 32, maxConcurrency: 4 })
    expect(config.outputAlias).toBeFalsy()
  })

  it('preserves required knowledge routes and the SOP lock', () => {
    const canvas = definitionToCanvas({
      graphSpec: {
        schemaVersion: 2, entryNodeId: 'kb', exitNodeIds: ['found', 'none'],
        nodes: [
          { id: 'kb', type: 'KNOWLEDGE_RETRIEVAL', config: {
            evidencePolicy: 'REQUIRED', query: 'input', knowledgeBaseCodes: ['policy'], expectedBaseId: 9,
            rerankEnabled: false, topK: 4, queryRewriteEnabled: true, maxRewriteQueries: 2,
          } },
          { id: 'found', type: 'ANSWER', config: { template: '有依据' } },
          { id: 'none', type: 'ANSWER', config: { template: '未检索到依据' } },
        ],
        edges: [
          { from: 'kb', to: 'found', condition: 'route:evidence' },
          { from: 'kb', to: 'none', condition: 'route:no_evidence' },
        ],
      },
    })
    const data = canvas.nodes.find(node => node.id === 'kb')!.data
    expect(sopLockReason(data, [])).toBeTruthy()
    const saved = canvasToDefinition(base, canvas)
    const config = saved.graphSpec!.nodes.find(node => node.id === 'kb')!.config!
    expect(config).toMatchObject({ evidencePolicy: 'REQUIRED', expectedBaseId: 9, topK: 4, rerankEnabled: false,
      knowledgeBaseCodes: ['policy'], queryRewriteEnabled: true, maxRewriteQueries: 2 })
    expect(config).not.toHaveProperty('knowledgeConfig')
    expect(config).not.toHaveProperty('knowledgeBaseGroupId')
    expect(saved.graphSpec!.edges.map(edge => edge.condition)).toEqual(['route:evidence', 'route:no_evidence'])
    expect(saved.canvasJson).not.toContain('evidencePolicy')
    expect(roundTrip('knowledge', config).evidencePolicy).toBe('REQUIRED')
    expect(roundTrip('knowledge', { ...config, evidencePolicy: 'OPTIONAL' }).evidencePolicy).toBe('OPTIONAL')
  })

  it('respects a public LLM output flag', () => {
    const data: CanvasNodeData = graphConfigToNodeData('llm', '回复', {
      publicUserOutput: true, agentTools: [],
    }, base)
    expect(data.llmConfig).toMatchObject({ publicUserOutput: true, agentTools: [] })
    expect(sopLockReason(data, [])).toBeTruthy()
  })

  it('keeps the configured LLM limits while memory and tool calls are disabled', () => {
    const saved = roundTrip('llm', {
      memoryEnabled: false, agentTools: [],
      memoryWindowSize: 17, maxToolIterations: 5,
    })
    expect(saved).toMatchObject({ memoryWindowSize: 17, maxToolIterations: 5 })
    expect(saved).not.toHaveProperty('llmConfig')
    const reopened: CanvasNodeData = graphConfigToNodeData('llm', '咨询', saved, base)
    expect(reopened.llmConfig).toMatchObject({
      memoryEnabled: false, memoryWindowSize: 17, agentTools: [], maxToolIterations: 5,
    })
  })

  it('emits ordered messages once, preserves deliberate repeats and supplies a Java source revision', () => {
    const messages = [{ role: 'system', content: 'S' }, { role: 'system', content: 'S' }, { role: 'user', content: 'U' }]
    const config = roundTrip('llm', { messages })
    expect(config.messages).toMatchObject(messages)
    expect(config).not.toHaveProperty('systemPrompt')
    expect(config).not.toHaveProperty('userPrompt')
    const graphSpec = { schemaVersion: 2, nodes: [{ id: 'n', type: 'LLM', config }] }
    const code = generateJavaReachGraphCode({ code: 'help', graphSpec }).javaSource
    expect(code).toContain('.revision(1L)')
    expect(code).toContain('.messages(')
    expect(code).not.toMatch(/\.(systemPrompt|userPrompt)\(/)
  })

  it.each([0, -1, 1.5, Number.MAX_SAFE_INTEGER + 1, '2', null, undefined])(
    'never coerces sub-workflow version %j to a valid pin', versionId => {
      expect(() => roundTrip('subWorkflow', { workflowId: 'child', versionId, inputs: {} })).toThrow('config.versionId')
    },
  )

  it('keeps only native child inputs and the pinned version on creation, edit and reopen', () => {
    const inputs = { flag: false, n: 2, ids: [1, 2], data: { x: 1 }, nothing: null, expr: 'params.sku' }
    const child = { workflowId: 'child', versionId: 7, inputs, allowPause: true, versionLabel: 'r7' }
    const data: CanvasNodeData = graphConfigToNodeData('subWorkflow', 'child', child, base)
    expect(data.subWorkflowConfig).toEqual(child)
    data.inputMapping = { stale: 'ignored' }
    const node = { id: 'call', type: 'subWorkflow' as const, position: { x: 20, y: 30 }, data }
    const fresh = canvasNodeToGraphNode(node, base)
    expect(fresh.config).toMatchObject(child)
    expect(fresh.config).not.toHaveProperty('inputMapping')
    expect(roundTrip('listOperator', { source: 'var.items', operations: [] })).toHaveProperty('inputMapping')
    const graphSpec = { schemaVersion: 2, entryNodeId: 'call', exitNodeIds: ['call'], edges: [],
      nodes: [{ ...fresh, config: { ...fresh.config, extension: true } }] }
    const state = { workflowId: 'parent', status: 'DRAFT', graphSpecJson: JSON.stringify(graphSpec) }
    const canvas = workflowStudioToCanvas(state)
    const sub = canvas.nodes.find(n => n.id === 'call')!.data.subWorkflowConfig!
    expect(sub.inputs).toEqual(inputs)
    const unchanged = workflowCanvasToSaveRequest(state, canvas)
    expect(JSON.parse(unchanged.graphSpecJson).nodes[0].config).not.toHaveProperty('inputMapping')
    sub.inputs = { ...sub.inputs, expr: 'params.other' }
    sub.versionId = 8
    const saved = workflowCanvasToSaveRequest(state, canvas)
    const config = JSON.parse(saved.graphSpecJson).nodes[0].config
    expect(config).toMatchObject({ ...child, versionId: 8, inputs: { ...inputs, expr: 'params.other' }, extension: true })
    expect(config).not.toHaveProperty('inputMapping')
    const reopened = workflowStudioToCanvas({ ...state, graphSpecJson: saved.graphSpecJson, canvasJson: saved.canvasJson })
    expect(reopened.nodes.find(n => n.id === 'call')?.data.subWorkflowConfig).toEqual(sub)
    data.subWorkflowConfig!.versionId = 1.5
    expect(() => canvasNodeToGraphNode(node, base)).toThrow('config.versionId')
  })

  it('keeps structured MCP input mappings and string headers separate', () => {
    const inputMapping = { payload: { labels: ['x', 'y'], enabled: false, quantity: 0 }, query: 'params.q' }
    const headers = { 'X-Env': 'dev' }
    const config = { toolName: 'lookup', serverRef: 'erp', inputMapping, headers }
    expect(roundTrip('mcp', config)).toMatchObject(config)
  })

  it('keeps the Skill output alias used downstream when saving the graph', () => {
    const skillConfig = { skillId: 6, skillVersionId: 8, scriptPath: 'scripts/example.py', outputAlias: 'receipt' }
    const data = graphConfigToNodeData('skill', '回执', skillConfig, base)
    expect(data.outputs).toContainEqual(expect.objectContaining({ id: 'receipt' }))
    const saved = roundTrip('skill', skillConfig)
    expect(saved.outputAlias).toBe('receipt')
    expect(saved).not.toHaveProperty('skillConfig')
    expect(roundTrip('skill', saved).outputAlias).toBe('receipt')
    expect(roundTrip('skill', { ...skillConfig, outputAlias: 'current' }).outputAlias).toBe('current')
  })

  const cases: [CanvasNodeKind, string, Record<string, unknown>][] = [
    ['llm', 'llmConfig', { modelInstanceId: 'm1', publicUserOutput: true, memoryEnabled: true, memoryWindowSize: 5 }],
    ['answer', 'answerConfig', { template: '回复', continueAfterAnswer: true }],
    ['classifier', 'classifierConfig', { inputExpression: 'params.intent', strategy: 'KEYWORD' }],
    ['condition', 'conditionConfig', { defaultRoute: 'other' }],
    ['aggregate', 'aggregateConfig', { template: '内容' }],
    ['parameter', 'parameterConfig', { extractMode: 'expression', inputExpression: 'params.text' }],
    ['code', 'codeConfig', { language: 'javascript', code: 'function main() { return {} }' }],
    ['skill', 'skillConfig', { skillId: 6, skillVersionId: 8, scriptPath: 'scripts/example.py' }],
    ['mcp', 'mcpConfig', { serverRef: 'erp', toolName: 'stock', retryAllowNonIdempotent: true }],
    ['subWorkflow', 'subWorkflowConfig', { workflowId: '99', workflowName: '子流程', versionId: 4, versionLabel: 'v4' }],
    ['fileInput', 'fileConfig', { sourceExpression: 'params.file' }],
    ['fileOutput', 'fileConfig', { sourceExpression: 'var.orders', fileName: 'orders.xlsx' }],
    ['documentExtract', 'documentExtractConfig', { sourceExpression: 'params.file', maxChars: 120 }],
    ['knowledge', 'knowledgeConfig', { knowledgeBaseCodes: ['kb'], evidencePolicy: 'REQUIRED' }],
    ['loop', 'loopConfig', { collection: 'params.rows', outputAlias: 'orders' }],
    ['parallel', 'parallelConfig', { mode: 'DYNAMIC_MAP', itemsExpression: 'params.rows' }],
    ['listOperator', 'listConfig', { source: 'params.rows', operations: [] }],
    ['knowledgeWrite', 'knowledgeWriteConfig', { knowledgeBaseCode: 'reports', titleExpression: 'title',
      contentExpression: 'params.content' }],
    ['tool', 'toolConfig', { inputMapping: { toolConfig: 'params.value', enabled: false }, maxRequestTimeMs: 4000 }],
    ['userInput', 'userInputConfig', { outputAlias: 'params', fields: [] }],
    ['interaction', 'interactionConfig', { interactionType: 'PRESENT_OUTPUT', behavior: { blocking: false },
      renderSchema: { type: 'table' }, dataSources: { table: { rows: 'params.rows' } } }],
    ['pageAction', 'pageActionConfig', { actionKey: 'view', inputMapping: { id: 'params.id' }, confirm: true,
      metadata: { pageActionConfig: 'domain field' } }],
    ['approval', 'approvalConfig', { approverMode: 'ASSIGNED', approverRoles: ['manager'],
      allowRunnerApprove: false, onTimeout: 'route_timeout', timeoutSeconds: 300 }],
    ['http', 'httpConfig', { url: 'https://example.org/list', method: 'POST', retryAllowNonIdempotent: true }],
  ]
  it.each(cases)('writes only top-level %s fields and rejects an obsolete copy', (kind, key, fields) => {
    expect(() => roundTrip(kind, { ...fields, [key]: fields })).toThrow('config.' + key)
    const saved = roundTrip(kind, fields)
    if (kind === 'approval') {
      for (const field of ['assigneeMode', 'approverUserIds', 'approverRoleCodes', 'timeoutAction']) {
        expect(() => roundTrip(kind, { ...fields, [field]: 'old' })).toThrow('config.' + field)
      }
    }
    if (kind === 'knowledgeWrite') {
      for (const field of ['title', 'content', 'writeMode']) {
        expect(saved).not.toHaveProperty(field)
        expect(() => roundTrip(kind, { ...fields, [field]: 'old' })).toThrow('config.' + field)
      }
    }
    expect(saved).toMatchObject(fields)
    expect(saved).not.toHaveProperty(key)
    expect(roundTrip(kind, saved)).toMatchObject(fields)
  })

  it('keeps the market binding contract in Studio and exported code without generating a plain HTTP request', () => {
    const marketBinding = { connectionId: 3, connectionRevision: 4, operationId: 8, sourceRevision: 'a'.repeat(64) }
    const config = { httpConfig: { marketBinding, pathParams: { city: 'params.city' }, queryParams: {} } }
    expect(roundTrip('http', config)).toMatchObject(config)
    expect(() => roundTrip('http', { marketBinding })).toThrow('市场')
    expect(() => roundTrip('http', { httpConfig: { marketBinding, pathParams: [] } })).toThrow('市场')
    expect(() => roundTrip('http', { ...config, url: 'https://example.org' })).toThrow('市场')
    const graphSpec = JSON.stringify({ schemaVersion: 2, nodes: [{ id: 'market', type: 'HTTP_REQUEST', config }] })
    const input = { code: 'test', graphSpec }
    for (const source of [generateJavaReachGraphCode(input).javaSource,
      generatePythonReachGraphCode(input).definitionSource, generateTypeScriptReachGraphCode(input).definitionSource]) {
      expect(source).toContain('marketBinding')
      expect(source).toContain('params.city')
      expect(source).toContain(marketBinding.sourceRevision)
      expect(source).not.toMatch(/\.httpRequest\(|\.http_request\(/)
    }
  })

  it.each([
    ...['systemPrompt', 'userPrompt', 'prompt', 'options', 'temperature', 'topP', 'maxTokens'].map(field => ['LLM', 'llm', field]),
    ['PAGE_ACTION', 'pageAction', 'route'], ['PAGE_ACTION', 'pageAction', 'confirmRequired'],
    ['INTERACTION', 'interaction', 'mode'], ['INTERACTION', 'interaction', 'type'],
    ['INTERACTION', 'interaction', 'actionKey'], ['INTERACTION', 'interaction', 'renderer'],
    ...['ref', 'qualifiedName', 'toolName', 'arguments'].map(field => ['TOOL', 'tool', field]),
  ])('rejects retired %s / %s config.%s without changing execution semantics', (type, kind, field) => {
    const config = { [field]: field === 'confirmRequired' ? true : 'CONFIRM_ACTION' }
    const graphSpec = JSON.stringify({ schemaVersion: 2, nodes: [{ id: 'step', type, config }] })
    expect(() => roundTrip(kind as CanvasNodeKind, config)).toThrow(field)
    for (const generate of [generateJavaReachGraphCode, generatePythonReachGraphCode, generateTypeScriptReachGraphCode]) {
      expect(() => generate({ code: 'test', graphSpec })).toThrow(field)
    }
  })

  it('keeps page confirmation and preserves trusted input mappings independently of args', () => {
    const inputMapping = { amount: 'params.amount' }
    const page = roundTrip('pageAction', { confirm: true, routePattern: '/orders', inputMapping })
    expect(page).toMatchObject({ confirm: true, routePattern: '/orders', inputMapping })
    expect(page).not.toHaveProperty('args')
    expect(roundTrip('interaction', {})).toMatchObject({ interactionType: 'COLLECT_INPUT' })
    const input = { code: 'test', graphSpec: JSON.stringify({ schemaVersion: 2, nodes: [
      { id: 'read', type: 'INTERACTION', config: {} },
      { id: 'page', type: 'PAGE_ACTION', config: { ...page, pageKey: 'orders', actionKey: 'prepare' } },
    ] }) }
    for (const source of [generateJavaReachGraphCode(input).javaSource,
      generatePythonReachGraphCode(input).definitionSource, generateTypeScriptReachGraphCode(input).definitionSource]) {
      expect(source).toContain('COLLECT_INPUT')
      expect(source).toMatch(/inputMapping|input_mapping/)
      expect(source).toContain('params.amount')
    }
  })

  it.each(['TOOL', 'PAGE_ACTION'])('exports only the active typed arguments for %s', type => {
    const config = { actionKey: 'open', inputMapping: {}, args: { active: false, values: [0] } }
    const generate = (values: Record<string, unknown>) => {
      const input = { code: 'test', graphSpec: JSON.stringify({ schemaVersion: 2, nodes: [
        { id: 'action', type, config: values },
      ] }) }
      return [generateJavaReachGraphCode(input).javaSource, generatePythonReachGraphCode(input).definitionSource,
        generateTypeScriptReachGraphCode(input).definitionSource]
    }
    const [java, python, node] = generate(config)
    expect(java).toContain('Boolean.FALSE')
    expect(java).toContain('import java.util.Arrays')
    expect(java).toContain('private static Map<String, Object> mapOf')
    expect(python).toContain('"active": False')
    expect(node).toMatch(/"active":\s*false/)
    for (const source of generate({ ...config, inputMapping: { customer: 'params.customer' } })) {
      expect(source).toContain('params.customer')
      expect(source).not.toContain('"active"')
    }
  })

  it('rejects obsolete approvals before exporting code', () => {
    const graphSpec = JSON.stringify({ schemaVersion: 2, nodes: [{ id: 'gate', type: 'HUMAN_APPROVAL',
      config: { approvalConfig: { approverMode: 'ASSIGNED', approverRoles: ['finance'] } } }] })
    const input = { code: 'test', graphSpec }
    expect(() => generateJavaReachGraphCode(input)).toThrow('approvalConfig')
    expect(() => generatePythonReachGraphCode(input)).toThrow('approvalConfig')
    expect(() => generateTypeScriptReachGraphCode(input)).toThrow('approvalConfig')
  })
})
