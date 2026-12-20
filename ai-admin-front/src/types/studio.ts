export type CanvasNodeKind =
  | 'start'
  | 'end'
  | 'userInput'
  | 'interaction'
  | 'pageAction'
  | 'llm'
  | 'tool'
  | 'knowledge'
  | 'condition'
  | 'variable'
  | 'template'
  | 'parameter'
  | 'http'
  | 'answer'
  | 'code'
  | 'classifier'
  | 'aggregate'
  | 'approval'
  | 'loop'
  | 'parallel'
  | 'listOperator'
  | 'subWorkflow'
  | 'knowledgeWrite'
  | 'fileInput'
  | 'fileOutput'
  | 'documentExtract'
  | 'mcp'
  | 'skill'

export type FieldType = 'string' | 'number' | 'integer' | 'boolean' | 'object' | 'array' | 'file' | 'select' | 'enum' | 'multi_select'
export type ParameterExtractMode = 'expression' | 'llm'
export type ConditionLogic = 'AND' | 'OR'
export type ConditionOperator =
  | 'exists'
  | 'empty'
  | 'not_empty'
  | 'equals'
  | 'not_equals'
  | 'contains'
  | 'not_contains'
  | 'gt'
  | 'gte'
  | 'lt'
  | 'lte'
  | 'starts_with'
  | 'ends_with'
  | 'in'
  | 'not_in'
  | 'regex'
  | 'is_number'
  | 'is_text'
  | 'is_list'
  | 'is_object'
  | 'is_boolean'

export interface StudioFieldSchema {
  name: string
  key?: string
  type: FieldType
  required?: boolean
  description?: string
  defaultValue?: string
  source?: string
  targetPath?: string
  component?: string
  datasource?: string
  options?: Array<{ label: string; value: string | number | boolean }>
  /** Parameter extraction only: upstream list expression the value must come from. */
  optionsFrom?: string
  optionValueKey?: string
  optionLabelKey?: string
  slotFilling?: StudioSlotFillingConfig
  /** Nested child properties when type === 'object' (LLM structured output schema). */
  properties?: StudioFieldSchema[]
  /** Element type when type === 'array' (LLM structured output schema). */
  itemType?: FieldType
  /** Element object properties when type === 'array' and itemType === 'object'. */
  itemProperties?: StudioFieldSchema[]
}

export type StudioSlotFillingStrategy = 'USER_INPUT' | 'RULE' | 'LLM' | 'DICTIONARY'
export type StudioSlotConfirmPolicy = 'NEVER' | 'LOW_CONFIDENCE' | 'ALWAYS'

export interface StudioSlotFillingConfig {
  enabled: boolean
  strategies: StudioSlotFillingStrategy[]
  confirmPolicy: StudioSlotConfirmPolicy
  confidenceThreshold: number
  llmPrompt?: string
  modelInstanceId?: string
  patterns?: string[]
  dictionaryValues?: string[]
}

export interface StudioPort {
  id: string
  name?: string
  type?: FieldType | 'any' | 'file' | 'message'
  required?: boolean
  schema?: string
  source?: string
}

export interface StudioVariableOption {
  value: string
  label: string
  group: '用户输入' | '系统变量' | '节点输出' | '运行态变量' | '高级表达式' | string
  description?: string
  nodeId?: string
  source?: string
  valueType?: FieldType | 'any'
}

export interface StudioRetryPolicy {
  enabled: boolean
  maxAttempts: number
  backoffMs: number
}

export interface StudioErrorPolicy {
  strategy: 'TERMINATE' | 'CONTINUE' | 'FALLBACK'
  fallbackNodeId?: string
  defaultOutput?: Record<string, unknown>
  /** Per-attempt time limit in milliseconds (1000–600000). */
  timeoutMs?: number
}

export interface StudioCondition {
  left: string
  operator: ConditionOperator
  right?: string
}

export interface StudioConditionGroup {
  id: string
  label?: string
  logic: ConditionLogic
  conditions: StudioCondition[]
}

export interface LlmNodeConfig {
  modelOperation?: 'OCR' | 'TTS' | 'ASR' | ''
  mediaInput?: string
  voice?: string
  modelInstanceId?: string
  messages?: LlmPromptMessage[]
  systemPrompt?: string
  userPrompt?: string
  contextVariables?: string[]
  modelParams?: Record<string, unknown>
  outputFormat?: 'text' | 'json'
  structuredOutput?: boolean
  strictJsonSchema?: boolean
  schemaRepairRetries?: number
  outputSchema?: StudioFieldSchema[]
  visionEnabled?: boolean
  visionInputs?: string[]
  memoryEnabled?: boolean
  memoryWindowSize?: number
  agentTools?: string[]
  maxToolIterations?: number
  promptTemplateMode?: 'simple' | 'messages'
}

export interface LlmPromptMessage {
  id: string
  role: 'system' | 'user' | 'assistant'
  content: string
  templateEngine?: 'mustache'
  enabled?: boolean
}

export type KnowledgeMetadataFilterField =
  | 'fileName'
  | 'fileType'
  | 'fileId'
  | 'knowledgeBaseCode'
  | 'elementType'
  | 'sectionPath'
  | 'title'

export type KnowledgeMetadataFilterOperator =
  | 'equals'
  | 'not_equals'
  | 'contains'
  | 'not_contains'
  | 'starts_with'
  | 'in'

export interface KnowledgeMetadataFilter {
  field: KnowledgeMetadataFilterField
  operator: KnowledgeMetadataFilterOperator
  value: string
}

export interface KnowledgeNodeConfig {
  knowledgeBaseCodes: string[]
  query: string
  /** Unset retrieval knobs use the knowledge base's own settings at run time. */
  topK?: number
  similarityThreshold?: number
  searchMode?: string
  rerankEnabled?: boolean
  /** REQUIRED routes empty retrieval to no_evidence; OPTIONAL keeps legacy linear fallback. */
  evidencePolicy: 'REQUIRED' | 'OPTIONAL'
  metadataFilters?: KnowledgeMetadataFilter[]
  metadataFilterLogic?: 'AND' | 'OR'
  /** Parent-Document / neighbor section expansion window (0..3 adjacent chunks). */
  contextWindowChunks?: number
  /** Multi-Query Reciprocal Rank Fusion query rewrite toggle. */
  queryRewriteEnabled?: boolean
  maxRewriteQueries?: number
  queryRewriteModelInstanceId?: string
}

export interface HttpNodeConfig {
  method: string
  url: string
  queryParams: Record<string, string>
  headers: Record<string, string>
  bodyType: 'none' | 'json' | 'text' | 'form-urlencoded' | 'form-data'
  body: string
  timeoutMs: number
  credentialRef?: string
  retryAllowNonIdempotent?: boolean
}

export interface ParameterNodeConfig {
  mode: ParameterExtractMode
  modelInstanceId?: string
  inputExpression?: string
  systemPrompt?: string
  userPrompt?: string
  modelParams?: Record<string, unknown>
  fields: StudioFieldSchema[]
}

export interface UserInputNodeConfig {
  fields: StudioFieldSchema[]
  outputAlias: string
}

export type InteractionNodeType = 'COLLECT_INPUT' | 'PRESENT_OUTPUT' | 'USER_CHOICE' | 'CONFIRM_ACTION' | 'REVIEW_EDIT'
export type InteractionBindingSourceKind = 'NONE' | 'TOOL'
export type InteractionPresentationMode = 'card_only' | 'text_and_card' | 'text_only'

export interface InteractionPresentationConfig {
  mode?: InteractionPresentationMode
  [key: string]: unknown
}

export interface InteractionBindingConfig {
  sourceKind: InteractionBindingSourceKind
  assetType?: 'BUSINESS_METHOD'
  assetId?: number
  ref?: string
  qualifiedName?: string | null
  projectCode?: string | null
  projectId?: number | null
  apiNodeId?: number | null
  apiMethod?: string | null
  apiPath?: string | null
  generatedFrom?: string
  autoCreateCallNode?: boolean
  autoCreateDisplayNode?: boolean
  callNodeId?: string
  displayNodeId?: string
}

export interface InteractionCallNodeRequest {
  sourceKind: 'TOOL'
  assetType: 'BUSINESS_METHOD'
  assetId: number
  ref: string
  qualifiedName?: string | null
  projectCode?: string | null
  projectId?: number | null
  apiMethod?: string | null
  apiPath?: string | null
  responseType?: string | null
  autoCreateDisplayNode?: boolean
  label?: string
  description?: string
  outputAlias: string
  inputMapping: Record<string, string>
}

export type InteractionComponentType =
  | 'FORM'
  | 'DETAIL'
  | 'TABLE'
  | 'LIST_CARD'
  | 'CARD'
  | 'MARKDOWN'
  | 'CHOICE'
  | 'MULTI_SELECT'
  | 'CONFIRM'
  | 'REPORT'
  | 'CUSTOM'

export interface InteractionNodeConfig {
  interactionType: InteractionNodeType
  qualifiedName?: string
  binding?: InteractionBindingConfig
  title: string
  message?: string
  component: InteractionComponentType
  fields: StudioFieldSchema[]
  options?: Array<{ value: string; label: string; description?: string; route?: string }>
  actions?: Array<Record<string, unknown>>
  protectedAction?: string
  dataExpression?: string
  outputAlias: string
  dataSources?: Record<string, unknown>
  behavior?: Record<string, unknown>
  presentation?: InteractionPresentationConfig
  renderSchema?: Record<string, unknown>
}

export interface PageActionNodeConfig {
  projectCode?: string
  pageKey?: string
  routePattern?: string
  actionKey: string
  title: string
  confirm: boolean
  args: Record<string, string>
  outputAlias: string
  metadata?: Record<string, unknown>
}

export type VariableAssignOperator =
  | 'set'
  | 'append'
  | 'extend'
  | 'clear'
  | 'increment'
  | 'decrement'
  | 'multiply'
  | 'divide'

export interface VariableAssignOperation {
  target: string
  operator: VariableAssignOperator
  value?: unknown
}

export interface AnswerNodeConfig {
  template: string
  /** Deliver this text as the final reply when the read-only flow is hit directly. */
  directAnswer?: boolean
  /** Emit this reply as an intermediate output and keep executing downstream nodes. */
  continueAfterAnswer?: boolean
}

export type CodeExecutionMode = 'LIGHT' | 'SANDBOX' | 'MANAGED'

export interface CodeNodeConfig {
  /** Plugin calculations run in a fresh JS process within the LIGHT contract. */
  pluginProcess?: true
  /** javascript/python: sandboxed main(inputs); expression: each output is a variable path or template. */
  language: 'javascript' | 'python' | 'expression'
  code?: string
  /** javascript/python only: input name -> variable path or template. */
  inputs?: Record<string, string>
  /** javascript/python: declared output field -> type label; expression: output field -> expression. */
  outputs: Record<string, string>
  timeoutMs?: number
  /** LIGHT runs in lightweight runtime; SANDBOX runs in isolated platform sandbox environment. */
  executionMode?: CodeExecutionMode
  executorProvider?: string
  objective?: string
  /** Target sandbox environment id; empty string means automatic matching. */
  environmentId?: string
}

export type SkillExecutionMode = 'SCRIPT' | 'AI'

export interface SkillNodeConfig {
  skillId: number
  skillVersionId: number
  mode: SkillExecutionMode
  scriptPath: string
  /** Target sandbox environment id; empty string means automatic matching. */
  environmentId: string
  inputs: Record<string, string>
  prompt: string
  modelInstanceId?: number
  maxIterations: number
}

/** UI-only catalog display & contract metadata; never emitted as trusted GraphSpec snapshot. */
export interface SkillNodeMeta {
  publisher?: string
  name?: string
  displayName?: string
  version?: string
  hasScripts?: boolean
  packageManifest?: Record<string, unknown> | null
}

export type ListOperationType = 'filter' | 'sort' | 'unique' | 'limit' | 'offset' | 'pluck'

export interface ListOperation {
  type: ListOperationType
  field?: string
  order?: 'asc' | 'desc'
  count?: number
  logic?: ConditionLogic
  conditions?: StudioCondition[]
}

export interface ListOperatorNodeConfig {
  source: string
  operations: ListOperation[]
}

export interface SubWorkflowNodeConfig {
  workflowId: string
  workflowName?: string
  versionId?: number
  versionLabel?: string
  inputs: Record<string, string>
  /** When true, blocking INTERACTION / HUMAN_APPROVAL inside the child workflow suspends and resumes cleanly. */
  allowPause?: boolean
}

export interface IntentClassConfig {
  id: string
  label?: string
  description?: string
  keywords: string[]
}

export type IntentClassifierStrategy = 'KEYWORD' | 'LLM' | 'HYBRID'

export interface IntentClassifierNodeConfig {
  inputExpression: string
  strategy?: IntentClassifierStrategy
  classes: IntentClassConfig[]
  defaultRoute?: string
  modelInstanceId?: string
  confidenceThreshold?: number
  llmPrompt?: string
  modelParams?: Record<string, unknown>
}

export interface VariableAggregateItem {
  name: string
  source: string
}

export interface VariableAggregateNodeConfig {
  mode: 'object' | 'array' | 'text' | 'first_non_empty'
  items: VariableAggregateItem[]
  template?: string
}

export interface ApprovalApproverOption {
  username: string
  displayName?: string
}

export interface HumanApprovalNodeConfig {
  title: string
  prompt: string
  approvers: string[]
  timeoutSeconds?: number
  defaultRoute?: string
  /** RUNNER（默认，运行的人自己确认）或 ASSIGNED（指定审批人在「待办」里处理）。 */
  approverMode?: 'RUNNER' | 'ASSIGNED'
  approverUsers?: ApprovalApproverOption[]
  /** 平台角色编码：MANAGER / DEVELOPER / PLATFORM_ADMIN。 */
  approverRoles?: string[]
  allowRunnerApprove?: boolean
  /** 超时策略：fail（默认结束运行）或 route_timeout（走 route:timeout 分支）。 */
  onTimeout?: 'fail' | 'route_timeout'
  /** 外部 IM 审批卡片通知（标准 Webhook / 飞书 / 钉钉 / 企业微信）。 */
  notifyWebhookFormat?: '' | 'standard' | 'feishu' | 'dingtalk' | 'wecom'
  notifyWebhookUrl?: string
  notifyWebhookSecret?: string
}

export interface LoopVariable {
  name: string
  value: string
}

export interface LoopNodeConfig {
  /** FOREACH iterates a list; WHILE repeats until the break conditions hold. */
  mode?: 'FOREACH' | 'WHILE'
  /** FOREACH only: iterations processed at once (1–4). */
  parallelism?: number
  /** FOREACH only: TERMINATE stops the loop, SKIP drops failed items, KEEP keeps an error placeholder. */
  errorMode?: 'TERMINATE' | 'SKIP' | 'KEEP'
  /** WHILE only: checked after every round. */
  breakConditions?: StudioCondition[]
  breakLogic?: ConditionLogic
  /** WHILE only: carried across rounds as var.<name>. */
  loopVariables?: LoopVariable[]
  collection: string
  itemAlias: string
  indexAlias: string
  outputAlias: string
  bodyOutput: string
  maxIterations: number
  bodyEntry: string
  bodyExit: string
  bodyNodeIds: string[]
  /** @deprecated legacy field; migrated to collection */
  itemExpression?: string
  /** @deprecated unused in FOREACH v1 */
  loopKey?: string
  /** @deprecated replaced by breakConditions */
  breakCondition?: string
}

export interface ParallelNodeConfig {
  /** STATIC runs multiple wired branches; DYNAMIC_MAP fans out a single template branch over a runtime list. */
  mode?: 'STATIC' | 'DYNAMIC_MAP'
  /** DYNAMIC_MAP: runtime list expression (e.g. params.topics). */
  itemsExpression?: string
  /** DYNAMIC_MAP: element variable bound to var.<itemAlias> (default 'item'). */
  itemAlias?: string
  /** DYNAMIC_MAP: index variable bound to var.<indexAlias> (default 'index'). */
  indexAlias?: string
  /** DYNAMIC_MAP: upper bound on runtime fan-out items (1–64, default 32). */
  maxItems?: number
  /** DYNAMIC_MAP: explicit downstream join node id (optional when auto-detected). */
  joinNodeId?: string
  /** Branches running at once (1–4 for STATIC, 1–8 for DYNAMIC_MAP). */
  maxConcurrency: number
  /** FAIL_FAST fails the node when any branch fails; CONTINUE goes on with the successful branches. */
  failureMode: 'FAIL_FAST' | 'CONTINUE'
}

export interface KnowledgeWriteNodeConfig {
  knowledgeBaseCode: string
  titleExpression: string
  contentExpression: string
  tags: string[]
  mode: 'draft' | 'publish'
}

export interface WorkflowFileConfig {
  sourceExpression: string
  fileName?: string
}

export interface DocumentExtractNodeConfig {
  sourceExpression: string
  format: 'text' | 'markdown' | 'json'
  fields: StudioFieldSchema[]
  maxChars?: number
}

export interface McpNodeConfig {
  serverUrl?: string
  serverRef?: string
  toolName: string
  credentialRef?: string
  timeoutMs?: number
  headers?: Record<string, string>
  inputMapping: Record<string, string>
  retryAllowNonIdempotent?: boolean
}

export interface ConditionNodeConfig {
  groups: StudioConditionGroup[]
  defaultRoute?: string
}

export interface ToolNodeConfig {
  /** Source asset identity; published contract pins remain in the GraphSpec ref. */
  assetReference?: import('./agent').WorkflowGraphCapabilityRef
  ref?: string
  qualifiedName?: string | null
  projectCode?: string | null
  /** Capability-owned HTTP API asset identity; not a Runtime Tool definition pin. */
  httpApiAssetId?: number | null
  credentialRef?: string
  maxRequestTimeMs?: number
  inputMapping: Record<string, unknown>
  mappingNote?: string
  /** Internal canvas state: preserve explicit Runtime args={} semantics on reload. */
  argumentSource?: 'inputMapping' | 'args'
  /** Existing Runtime config fields not edited by Studio's Tool panel. */
  runtimeConfigExtras?: Record<string, unknown>
  /** Existing nested toolConfig fields not owned by the current editor. */
  nestedConfigExtras?: Record<string, unknown>
}

export interface CanvasNodeData {
  label: string
  kind: CanvasNodeKind
  configVersion: 2
  description?: string
  source?: 'CANVAS' | 'SDK'
  icon?: string
  category?: string
  collapsed?: boolean
  inputs?: StudioPort[]
  outputs?: StudioPort[]
  inputSchema?: Record<string, unknown>
  outputSchema?: Record<string, unknown>
  inputMapping?: Record<string, string>
  retry?: StudioRetryPolicy
  errorPolicy?: StudioErrorPolicy
  outputAlias?: string
  needsConfiguration?: boolean
  placeholderReason?: string
  /** API 市场目录引用；只含稳定身份与摘要，不含凭据。 */
  marketRef?: Record<string, unknown>
  userInputConfig?: UserInputNodeConfig
  interactionConfig?: InteractionNodeConfig
  pageActionConfig?: PageActionNodeConfig
  llmConfig?: LlmNodeConfig
  knowledgeConfig?: KnowledgeNodeConfig
  httpConfig?: HttpNodeConfig
  parameterConfig?: ParameterNodeConfig
  conditionConfig?: ConditionNodeConfig
  answerConfig?: AnswerNodeConfig
  codeConfig?: CodeNodeConfig
  classifierConfig?: IntentClassifierNodeConfig
  aggregateConfig?: VariableAggregateNodeConfig
  approvalConfig?: HumanApprovalNodeConfig
  loopConfig?: LoopNodeConfig
  parallelConfig?: ParallelNodeConfig
  listConfig?: ListOperatorNodeConfig
  subWorkflowConfig?: SubWorkflowNodeConfig
  /** Runtime decoration only: id of LOOP that owns this body node. */
  loopOwnerId?: string
  knowledgeWriteConfig?: KnowledgeWriteNodeConfig
  fileConfig?: WorkflowFileConfig
  documentExtractConfig?: DocumentExtractNodeConfig
  mcpConfig?: McpNodeConfig
  skillConfig?: SkillNodeConfig
  skillMeta?: SkillNodeMeta
  toolConfig?: ToolNodeConfig
  assignments?: Record<string, unknown>
  variableOperations?: VariableAssignOperation[]
  template?: string
  writeToAnswer?: boolean
}

export interface CanvasNode {
  id: string
  type: CanvasNodeKind
  position: { x: number; y: number }
  data: CanvasNodeData
  class?: string | string[] | Record<string, boolean>
  style?: Record<string, string | number>
}

export interface CanvasEdge {
  id: string
  source: string
  target: string
  label?: string
  condition?: string
  sourceHandle?: string
  targetHandle?: string
  priority?: number
  allowLoop?: boolean
  maxTraversals?: number
  type?: string
  class?: string
  animated?: boolean
  markerEnd?: string
  interactionWidth?: number
}

export type CanvasNoteColor = 'yellow' | 'blue' | 'green' | 'rose' | 'purple'

export interface CanvasNote {
  id: string
  text: string
  color?: CanvasNoteColor
  position: { x: number; y: number }
  width?: number
  height?: number
}

export interface CanvasSnapshot {
  version: 2
  nodes: CanvasNode[]
  edges: CanvasEdge[]
  notes?: CanvasNote[]
}
