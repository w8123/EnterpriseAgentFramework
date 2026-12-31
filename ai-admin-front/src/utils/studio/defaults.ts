import type { WorkflowCanvasSource } from '@/types/agent'
import { studioNodeCategory, studioNodeRetryable } from '@/utils/studioNodeRegistry'
import type {
  CanvasNodeKind,
  CodeNodeConfig,
  ConditionNodeConfig,
  DocumentExtractNodeConfig,
  HumanApprovalNodeConfig,
  HttpNodeConfig,
  InteractionNodeConfig,
  IntentClassifierNodeConfig,
  KnowledgeWriteNodeConfig,
  KnowledgeNodeConfig,
  LlmNodeConfig,
  LlmPromptMessage,
  LoopNodeConfig,
  ListOperatorNodeConfig,
  LoopVariable,
  ParallelNodeConfig,
  SubWorkflowNodeConfig,
  McpNodeConfig,
  SkillNodeConfig,
  PageActionNodeConfig,
  ParameterNodeConfig,
  StudioErrorPolicy,
  StudioRetryPolicy,
  ToolNodeConfig,
  UserInputNodeConfig,
  VariableAggregateNodeConfig,
} from '@/types/studio'
import { arrayValue, firstNonEmptyText, numberValue, objectRecordValue, stringValue } from './values'

export function defaultLlmConfig(base?: WorkflowCanvasSource): LlmNodeConfig {
  return {
    modelInstanceId: base?.modelInstanceId || '',
    contextVariables: ['input', 'lastOutput'],
    modelParams: {},
    outputFormat: 'text',
    structuredOutput: false,
    strictJsonSchema: true,
    outputSchema: [],
    messages: defaultLlmMessages(base?.systemPrompt || '', '{{ input }}'),
    visionEnabled: false,
    visionInputs: [],
    promptTemplateMode: 'messages',
  }
}

export function defaultLlmMessages(systemPrompt: string, userPrompt: string): NonNullable<LlmNodeConfig['messages']> {
  return [
    { id: 'system', role: 'system', content: systemPrompt || '', templateEngine: 'mustache', enabled: true },
    { id: 'user', role: 'user', content: userPrompt || '{{ input }}', templateEngine: 'mustache', enabled: true },
  ]
}

export function defaultKnowledgeConfig(): KnowledgeNodeConfig {
  // Retrieval knobs stay unset so the node follows the knowledge base settings.
  return {
    knowledgeBaseCodes: [],
    query: 'input',
    evidencePolicy: 'REQUIRED',
  }
}

/** Only the knobs a node explicitly overrides; everything else comes from the knowledge base. */
export function knowledgeRetrievalOverrides(config: Partial<KnowledgeNodeConfig>): Partial<KnowledgeNodeConfig> {
  const out: Partial<KnowledgeNodeConfig> = {}
  if (typeof config.topK === 'number' && Number.isFinite(config.topK)) out.topK = Math.max(1, Math.min(20, config.topK))
  if (typeof config.similarityThreshold === 'number' && Number.isFinite(config.similarityThreshold)) {
    out.similarityThreshold = config.similarityThreshold
  }
  if (config.searchMode) out.searchMode = config.searchMode
  if (typeof config.rerankEnabled === 'boolean') out.rerankEnabled = config.rerankEnabled
  return out
}

export function defaultHttpConfig(): HttpNodeConfig {
  return {
    method: 'GET',
    url: '',
    queryParams: {},
    headers: {},
    bodyType: 'none',
    body: '',
    timeoutMs: 30000,
    credentialRef: '',
  }
}

export function defaultParameterConfig(): ParameterNodeConfig {
  return {
    mode: 'expression',
    inputExpression: 'input',
    systemPrompt: '',
    userPrompt: '',
    modelParams: {},
    fields: [{ name: 'value', type: 'string', required: false, source: 'lastOutput' }],
  }
}

export function defaultUserInputConfig(): UserInputNodeConfig {
  return {
    outputAlias: 'params',
    fields: [
      { name: 'question', type: 'string', required: true, description: '用户问题', source: 'input.message' },
    ],
  }
}

export function defaultInteractionConfig(): InteractionNodeConfig {
  return {
    interactionType: 'PRESENT_OUTPUT',
    binding: { sourceKind: 'NONE' },
    title: '展示结构化结果',
    component: 'DETAIL',
    outputAlias: 'interaction_output',
    fields: [],
    dataExpression: 'lastOutput',
    dataSources: {},
    behavior: {
      blocking: false,
      readonly: true,
    },
    presentation: { mode: 'card_only' },
    renderSchema: {},
  }
}

export function defaultPageActionConfig(): PageActionNodeConfig {
  return {
    actionKey: '',
    title: '页面动作',
    confirm: true,
    args: {},
    outputAlias: 'page_action_result',
    metadata: {},
  }
}

export function defaultAnswerConfig() {
  return {
    template: '{{ lastOutput }}',
  }
}

export const DEFAULT_PYTHON_CODE_TEMPLATE = `def main(inputs):
  text = str(inputs.get("text") or "").strip()
  return {
    "result": text,
    "length": len(text),
  }`

export const DEFAULT_CODE_TEMPLATE = `function main(inputs) {
  // inputs 里是上面配置的输入变量
  const text = String(inputs.text || '')
  return {
    result: text.trim(),
    length: text.length,
  }
}`

export function defaultCodeConfig(): CodeNodeConfig {
  return {
    language: 'javascript',
    code: DEFAULT_CODE_TEMPLATE,
    inputs: { text: 'lastOutput' },
    outputs: { result: 'string', length: 'number' },
    executionMode: 'LIGHT',
    environmentId: '',
  }
}

export function defaultListOperatorConfig(): ListOperatorNodeConfig {
  return {
    source: '',
    operations: [],
  }
}

export function defaultSubWorkflowConfig(): SubWorkflowNodeConfig {
  return {
    workflowId: '',
    inputs: {},
  }
}

export function defaultClassifierConfig(): IntentClassifierNodeConfig {
  return {
    inputExpression: 'input',
    strategy: 'KEYWORD',
    classes: [
      { id: 'matched', label: 'Matched', keywords: [] },
    ],
    defaultRoute: 'else',
    modelInstanceId: '',
    confidenceThreshold: 0.7,
    llmPrompt: '',
    modelParams: {},
  }
}

export function defaultAggregateConfig(): VariableAggregateNodeConfig {
  return {
    mode: 'object' as const,
    items: [{ name: 'value', source: 'lastOutput' }],
    template: '',
  }
}

export function defaultApprovalConfig(): HumanApprovalNodeConfig {
  return {
    title: '人工确认',
    prompt: '{{ lastOutput }}',
  }
}

export function defaultLoopConfig(): LoopNodeConfig {
  return {
    mode: 'FOREACH',
    collection: '',
    itemAlias: 'item',
    indexAlias: 'index',
    outputAlias: 'loop_results',
    bodyOutput: 'lastOutput',
    maxIterations: 100,
    bodyEntry: '',
    bodyExit: '',
    bodyNodeIds: [],
  }
}

export function defaultParallelConfig(): ParallelNodeConfig {
  return { maxConcurrency: 4, failureMode: 'FAIL_FAST' }
}

export function normalizeParallelConfig(raw: Partial<ParallelNodeConfig> | undefined): ParallelNodeConfig {
  const isDynamicMap = raw?.mode === 'DYNAMIC_MAP'
  let maxConcurrency = numberValue(raw?.maxConcurrency, 4)
  if (maxConcurrency < 1) maxConcurrency = 1
  const concurrencyCap = isDynamicMap ? 8 : 4
  if (maxConcurrency > concurrencyCap) maxConcurrency = concurrencyCap
  const failureMode = raw?.failureMode === 'CONTINUE' ? 'CONTINUE' : 'FAIL_FAST'
  if (isDynamicMap) {
    let maxItems = numberValue(raw?.maxItems, 32)
    if (maxItems < 1) maxItems = 1
    if (maxItems > 64) maxItems = 64
    const joinNodeId = stringValue(raw?.joinNodeId).trim()
    return {
      mode: 'DYNAMIC_MAP',
      itemsExpression: stringValue(raw?.itemsExpression).trim(),
      itemAlias: stringValue(raw?.itemAlias).trim() || 'item',
      indexAlias: stringValue(raw?.indexAlias).trim() || 'index',
      maxItems: Math.floor(maxItems),
      ...(joinNodeId ? { joinNodeId } : {}),
      maxConcurrency: Math.floor(maxConcurrency),
      failureMode,
    }
  }
  return {
    maxConcurrency: Math.floor(maxConcurrency),
    failureMode,
  }
}

function normalizeLoopVariables(raw: unknown): LoopVariable[] {
  if (Array.isArray(raw)) {
    return raw
      .map(objectRecordValue)
      .map(item => ({ name: stringValue(item.name).trim(), value: item.value }))
      .filter((item) => item.name)
  }
  return Object.entries(objectRecordValue(raw))
    .map(([name, value]) => ({ name: name.trim(), value }))
    .filter(item => item.name)
}

export function graphLoopConfig(fields: Record<string, unknown>): LoopNodeConfig {
  // The runtime defaults to 100 iterations before applying the WHILE limit of 50.
  const mode = stringValue(fields.mode).trim().toUpperCase() === 'WHILE' ? 'WHILE' : 'FOREACH'
  return normalizeLoopConfig({
    mode,
    collection: firstNonEmptyText(fields.collection),
    outputAlias: firstNonEmptyText(fields.outputAlias, 'loop_results'),
    itemAlias: firstNonEmptyText(fields.itemAlias, 'item'),
    indexAlias: firstNonEmptyText(fields.indexAlias, 'index'),
    bodyOutput: firstNonEmptyText(fields.bodyOutput, 'lastOutput'),
    bodyEntry: stringValue(fields.bodyEntry).trim(),
    bodyExit: stringValue(fields.bodyExit).trim(),
    bodyNodeIds: Array.isArray(fields.bodyNodeIds) ? fields.bodyNodeIds.map(id => stringValue(id).trim()) : [],
    maxIterations: numberValue(firstNonEmptyText(fields.maxIterations, 100), 100),
    parallelism: numberValue(fields.parallelism, 1),
    errorMode: stringValue(fields.errorMode).trim().toUpperCase() as LoopNodeConfig['errorMode'],
    breakConditions: Array.isArray(fields.breakConditions) ? fields.breakConditions : [],
    breakLogic: stringValue(fields.breakLogic).trim().toUpperCase() === 'OR' ? 'OR' : 'AND',
    loopVariables: fields.loopVariables,
  })
}

export function graphParallelConfig(fields: Record<string, unknown>): ParallelNodeConfig {
  const mode = stringValue(fields.mode).trim().toUpperCase()
  const itemsExpression = stringValue(fields.itemsExpression).trim()
  return normalizeParallelConfig({
    mode: mode === 'DYNAMIC_MAP' ? 'DYNAMIC_MAP' : 'STATIC',
    itemsExpression,
    itemAlias: stringValue(fields.itemAlias),
    indexAlias: stringValue(fields.indexAlias),
    joinNodeId: stringValue(fields.joinNodeId),
    maxItems: numberValue(firstNonEmptyText(fields.maxItems, 32), 32),
    maxConcurrency: numberValue(firstNonEmptyText(fields.maxConcurrency, 4), 4),
    failureMode: stringValue(fields.failureMode).trim().toUpperCase() === 'CONTINUE' ? 'CONTINUE' : 'FAIL_FAST',
  })
}

export function normalizeLoopConfig(raw: (Partial<Omit<LoopNodeConfig, 'loopVariables'>> & { loopVariables?: unknown }) | undefined): LoopNodeConfig {
  const collection = stringValue(raw?.collection)
  const bodyEntry = stringValue(raw?.bodyEntry)
  const bodyExit = stringValue(raw?.bodyExit) || bodyEntry
  const bodyNodeIds = Array.from(new Set([
    ...arrayValue(raw?.bodyNodeIds),
    ...(bodyEntry ? [bodyEntry] : []),
    ...(bodyExit ? [bodyExit] : []),
  ].filter(Boolean)))
  const mode = raw?.mode === 'WHILE' ? 'WHILE' : 'FOREACH'
  let maxIterations = numberValue(raw?.maxIterations, mode === 'WHILE' ? 10 : 100)
  if (maxIterations < 1) maxIterations = mode === 'WHILE' ? 10 : 100
  if (maxIterations > (mode === 'WHILE' ? 50 : 1000)) maxIterations = mode === 'WHILE' ? 50 : 1000
  let parallelism = numberValue(raw?.parallelism, 1)
  if (parallelism < 1 || mode === 'WHILE') parallelism = 1
  if (parallelism > 4) parallelism = 4
  const errorMode = mode === 'FOREACH' && (raw?.errorMode === 'SKIP' || raw?.errorMode === 'KEEP')
    ? raw.errorMode
    : 'TERMINATE'
  return {
    mode,
    parallelism: Math.floor(parallelism),
    errorMode,
    breakConditions: Array.isArray(raw?.breakConditions) ? raw!.breakConditions!.map((item) => ({ ...item })) : [],
    breakLogic: raw?.breakLogic === 'OR' ? 'OR' : 'AND',
    loopVariables: normalizeLoopVariables(raw?.loopVariables),
    collection,
    itemAlias: stringValue(raw?.itemAlias) || 'item',
    indexAlias: stringValue(raw?.indexAlias) || 'index',
    outputAlias: stringValue(raw?.outputAlias) || 'loop_results',
    bodyOutput: stringValue(raw?.bodyOutput) || 'lastOutput',
    maxIterations,
    bodyEntry,
    bodyExit,
    bodyNodeIds,
  }
}

export function defaultKnowledgeWriteConfig(): KnowledgeWriteNodeConfig {
  return {
    knowledgeBaseCode: '',
    titleExpression: '工作流写入',
    contentExpression: 'lastOutput',
  }
}

export function defaultDocumentExtractConfig(): DocumentExtractNodeConfig {
  return {
    sourceExpression: 'lastOutput',
    format: 'text',
    fields: [],
  }
}

export function defaultMcpConfig(): McpNodeConfig {
  return {
    serverUrl: '',
    serverRef: '',
    toolName: '',
    credentialRef: '',
    timeoutMs: 30000,
    headers: {},
    inputMapping: {},
  }
}

export function defaultSkillConfig(): SkillNodeConfig {
  return {
    skillId: 0,
    skillVersionId: 0,
    mode: 'SCRIPT',
    scriptPath: '',
    environmentId: '',
    inputs: {},
    prompt: '',
    maxIterations: 4,
  }
}

export function defaultConditionConfig(): ConditionNodeConfig {
  return {
    groups: [{
      id: 'matched',
      label: 'Matched',
      logic: 'AND',
      conditions: [{ left: 'lastOutput', operator: 'not_empty' }],
    }],
    defaultRoute: 'else',
  }
}

export function defaultToolConfig(): ToolNodeConfig {
  return {
    ref: '',
    qualifiedName: null,
    projectCode: null,
    credentialRef: '',
    maxRequestTimeMs: 180000,
    inputMapping: {},
    mappingNote: '',
  }
}

export function defaultOutputAlias(kind: CanvasNodeKind) {
  if (kind === 'loop') return 'loop_results'
  if (kind === 'userInput') return 'params'
  if (kind === 'interaction') return 'interaction_output'
  if (kind === 'pageAction') return 'page_action_result'
  if (kind === 'approval') return 'approval_result'
  if (kind !== 'start' && kind !== 'end' && kind !== 'llm' && kind !== 'condition' && kind !== 'answer') return `${kind}_output`
  return ''
}

const CANVAS_NODE_KINDS = new Set<CanvasNodeKind>([
  'start', 'end', 'userInput', 'interaction', 'pageAction', 'llm', 'tool', 'knowledge',
  'condition', 'variable', 'template', 'parameter', 'http', 'answer', 'code', 'classifier',
  'aggregate', 'approval', 'loop', 'parallel', 'listOperator', 'subWorkflow', 'knowledgeWrite', 'fileInput', 'fileOutput', 'documentExtract', 'mcp', 'skill',
])

export function canvasKindValue(kind: string | undefined | null): CanvasNodeKind {
  const raw = String(kind || '').trim()
  if (!CANVAS_NODE_KINDS.has(raw as CanvasNodeKind)) {
    throw new Error(`Canvas node kind must use a canonical value: ${raw}`)
  }
  return raw as CanvasNodeKind
}

export function defaultRetryPolicy(kind?: CanvasNodeKind): StudioRetryPolicy {
  const enabled = kind != null && studioNodeRetryable(kind)
  return {
    enabled,
    maxAttempts: enabled ? 2 : 1,
    backoffMs: 800,
  }
}

export function defaultErrorPolicy(): StudioErrorPolicy {
  return {
    strategy: 'TERMINATE' as const,
  }
}

export function nodeCategory(kind: CanvasNodeKind) {
  return studioNodeCategory(kind)
}

export function editableLlmMessage(messages: LlmPromptMessage[], role: 'system' | 'user') {
  const ordered = role === 'system' ? messages : [...messages].reverse()
  return ordered.find(message => message.role === role && message.enabled !== false)
}

export function llmMessagesValue(value: unknown): NonNullable<LlmNodeConfig['messages']> {
  if (!Array.isArray(value)) {
    return defaultLlmMessages('', '{{ input }}')
  }
  const messages = value
    .filter((item): item is Record<string, unknown> => !!item && typeof item === 'object')
    .map((item, index) => {
      const rawRole = stringValue(item.role)
      const role: LlmPromptMessage['role'] = rawRole === 'assistant' || rawRole === 'system' ? rawRole : 'user'
      return {
        id: stringValue(item.id) || `message-${index + 1}`,
        role,
        content: stringValue(item.content),
        templateEngine: 'mustache' as const,
        enabled: item.enabled !== false,
      }
    })
  return messages
}
