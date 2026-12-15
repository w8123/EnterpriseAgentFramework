export interface PolyglotCodegenOptions {
  code?: string | null
  name?: string | null
  description?: string | null
  defaultModelInstanceId?: string | null
  graphSpec: string | Record<string, unknown>
}

export interface PolyglotCodegenResult {
  fileName: string
  definitionSource: string
  clientSnippet: string
  warnings: string[]
}

interface RawGraphSpec {
  entryNodeId?: string
  exitNodeIds?: string[]
  inputSchema?: unknown
  stateSchema?: Record<string, unknown>
  env?: Record<string, unknown>
  conversationVariables?: Array<Record<string, unknown>>
  nodes?: Array<Record<string, unknown>>
  edges?: Array<Record<string, unknown>>
}

interface NormalizedInputField {
  name: string
  type: string
  required: boolean
  description?: string
}

function asRecord(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : {}
}

function asList(value: unknown): unknown[] {
  return Array.isArray(value) ? value : []
}

function hasEntries(value: unknown): boolean {
  return Object.keys(asRecord(value)).length > 0
}

function str(value: unknown): string {
  if (typeof value === 'string') return value
  if (typeof value === 'number' || typeof value === 'boolean') return String(value)
  return ''
}

function num(value: unknown): number | undefined {
  if (typeof value === 'number' && Number.isFinite(value)) return value
  if (typeof value === 'string' && value.trim() !== '') {
    const parsed = Number(value)
    if (Number.isFinite(parsed)) return parsed
  }
  return undefined
}

function mergedNodeConfig(rawConfig: Record<string, unknown>, nestedKey?: string): Record<string, unknown> {
  if (!nestedKey) return rawConfig
  const nested = asRecord(rawConfig[nestedKey])
  if (!Object.keys(nested).length) return rawConfig
  const merged: Record<string, unknown> = { ...nested }
  for (const [k, v] of Object.entries(rawConfig)) {
    if (k !== nestedKey && v !== undefined && v !== null) merged[k] = v
  }
  return merged
}

function parseGraphSpec(input: string | Record<string, unknown>): RawGraphSpec {
  const parsed = typeof input === 'string' ? JSON.parse(input) : input
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new Error('GraphSpec 必须是合法的 JSON 对象')
  }
  return parsed as RawGraphSpec
}

function extractInputFields(rawSchema: unknown): NormalizedInputField[] {
  if (!rawSchema) return []
  if (Array.isArray(rawSchema)) {
    return rawSchema
      .filter((item): item is Record<string, unknown> => Boolean(item) && typeof item === 'object' && !Array.isArray(item))
      .map((item) => {
        const name = str(item.name || item.key).trim()
        const desc = str(item.description).trim()
        return {
          name,
          type: str(item.type).trim() || 'string',
          required: item.required !== false,
          ...(desc ? { description: desc } : {}),
        }
      })
      .filter((item) => Boolean(item.name))
  }
  if (typeof rawSchema === 'object') {
    const schemaObj = rawSchema as Record<string, unknown>
    if (Array.isArray(schemaObj.fields)) {
      return extractInputFields(schemaObj.fields)
    }
    const properties = asRecord(schemaObj.properties)
    if (Object.keys(properties).length) {
      const hasExplicitRequired = Array.isArray(schemaObj.required)
      const requiredSet = new Set(asList(schemaObj.required).map((item) => str(item).trim()).filter(Boolean))
      return Object.entries(properties)
        .map(([rawKey, rawProp]) => {
          const name = rawKey.trim()
          const prop = asRecord(rawProp)
          const desc = str(prop.description || prop.title).trim()
          return {
            name,
            type: str(prop.type).trim() || 'string',
            required: hasExplicitRequired ? requiredSet.has(name) : prop.required === true,
            ...(desc ? { description: desc } : {}),
          }
        })
        .filter((item) => Boolean(item.name))
    }
  }
  return []
}

function resolveSampleInputs(spec: RawGraphSpec, schemaFields: NormalizedInputField[]): Record<string, unknown> {
  const sampleInputs: Record<string, unknown> = {}
  for (const field of schemaFields) {
    if (field.name) sampleInputs[field.name] = `<${field.name}>`
  }
  if (Object.keys(sampleInputs).length) return sampleInputs
  for (const node of asList(spec.nodes).map(asRecord)) {
    if (str(node.type).trim().toUpperCase() !== 'USER_INPUT') continue
    const cfg = mergedNodeConfig(asRecord(node.config), 'userInputConfig')
    for (const field of asList(cfg.fields).map(asRecord)) {
      const fname = str(field.name).trim()
      if (fname) sampleInputs[fname] = `<${fname}>`
    }
  }
  return sampleInputs
}

function resolveKnowledgeBaseCodes(cfg: Record<string, unknown>): string[] {
  const codes = asList(cfg.knowledgeBaseCodes).map((item) => str(item).trim()).filter(Boolean)
  if (codes.length) return codes
  const fallback = str(cfg.knowledgeBaseCode || cfg.knowledgeBaseGroupId || cfg.knowledgeBaseId).trim()
  return fallback ? [fallback] : []
}

function resolveToolArguments(cfg: Record<string, unknown>): Record<string, unknown> {
  if (hasEntries(cfg.inputMapping)) return asRecord(cfg.inputMapping)
  if (Object.prototype.hasOwnProperty.call(cfg, 'args') && cfg.args && typeof cfg.args === 'object' && !Array.isArray(cfg.args)) {
    return asRecord(cfg.args)
  }
  if (hasEntries(cfg.arguments)) return asRecord(cfg.arguments)
  return asRecord(cfg.inputMapping)
}

function resolveConditionGroups(cfg: Record<string, unknown>): unknown[] {
  if (Array.isArray(cfg.conditionGroups)) return cfg.conditionGroups
  if (Array.isArray(cfg.groups)) return cfg.groups
  if (Array.isArray(cfg.cases)) return cfg.cases
  if (Array.isArray(cfg.conditions)) return cfg.conditions
  return []
}

const INTERNAL_FILE_NODE_KEYS = new Set([
  'configVersion',
  'inputMapping',
  'outputAlias',
  'needsConfiguration',
  'placeholderReason',
  'marketRef',
  'description',
  'fileConfig',
  'sourceExpression',
  'source',
  'fileRef',
  'fileName',
  'fileNameExpression',
  'contentExpression',
])

function hasMeaningfulInteractionBinding(raw: unknown): boolean {
  const binding = asRecord(raw)
  const keys = Object.keys(binding)
  if (!keys.length) return false
  if (str(binding.sourceKind).trim().toUpperCase() !== 'NONE') return true
  return keys.some((k) => {
    if (k === 'sourceKind') return false
    const v = binding[k]
    return v !== undefined && v !== null && v !== '' && v !== false
  })
}

function resolveApprovalOptions(cfg: Record<string, unknown>) {
  const approverUsers = asList(cfg.approverUsers).length
    ? asList(cfg.approverUsers)
    : asList(cfg.approverUserIds).length
      ? asList(cfg.approverUserIds)
      : asList(cfg.assignees)
  const approverRoles = asList(cfg.approverRoles).length
    ? asList(cfg.approverRoles)
    : asList(cfg.approverRoleCodes)
  const rawMode = str(cfg.approverMode || cfg.assigneeMode).trim().toUpperCase()
  const approverMode = rawMode === 'ASSIGNED' || (!rawMode && (approverUsers.length > 0 || approverRoles.length > 0))
    ? 'ASSIGNED'
    : 'RUNNER'
  const timeoutSeconds = num(cfg.timeoutSeconds)
  const onTimeout = str(cfg.onTimeout).trim()
  const defaultRoute = str(cfg.defaultRoute).trim()
  const allowRunnerApprove = cfg.allowRunnerApprove === true
  const notifyWebhookFormat = str(cfg.notifyWebhookFormat).trim()
  const notifyWebhookUrl = str(cfg.notifyWebhookUrl).trim()
  const hasNotifyWebhookSecret = Boolean(str(cfg.notifyWebhookSecret).trim())
  return {
    approverMode,
    approverUsers,
    approverRoles,
    timeoutSeconds: timeoutSeconds !== undefined ? Math.round(timeoutSeconds) : undefined,
    onTimeout: onTimeout || undefined,
    defaultRoute: defaultRoute || undefined,
    allowRunnerApprove,
    notifyWebhookFormat: notifyWebhookFormat || undefined,
    notifyWebhookUrl: notifyWebhookUrl || undefined,
    hasNotifyWebhookSecret,
  }
}

function toSlug(raw?: string | null): string {
  const cleaned = String(raw || 'workflow')
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9_-]+/g, '_')
    .replace(/^_+|_+$/g, '')
  return cleaned || 'workflow'
}

function pyLit(value: unknown): string {
  if (value === null || value === undefined) return 'None'
  if (typeof value === 'boolean') return value ? 'True' : 'False'
  if (typeof value === 'number') return String(value)
  if (typeof value === 'string') return JSON.stringify(value)
  if (Array.isArray(value)) return `[${value.map(pyLit).join(', ')}]`
  if (typeof value === 'object') {
    const entries = Object.entries(value as Record<string, unknown>)
      .filter(([, v]) => v !== undefined)
      .map(([k, v]) => `${JSON.stringify(k)}: ${pyLit(v)}`)
    return `{${entries.join(', ')}}`
  }
  return JSON.stringify(String(value))
}

function tsLit(value: unknown): string {
  return JSON.stringify(value ?? null)
}

export function generatePythonReachGraphCode(options: PolyglotCodegenOptions): PolyglotCodegenResult {
  const warnings: string[] = []
  let needsOsImport = false
  const spec = parseGraphSpec(options.graphSpec)
  const slug = toSlug(options.code)
  const fnName = `build_${slug.replace(/-/g, '_')}`
  const name = options.name?.trim() || slug
  const desc = options.description?.trim() || ''
  const schemaFields = extractInputFields(spec.inputSchema)

  const lines: string[] = [
    'from reachai_fastapi import ReachGraph',
    '',
    '',
    `def ${fnName}() -> ReachGraph:`,
    `    graph = (`,
    `        ReachGraph.workflow(${pyLit(slug)}, name=${pyLit(name)}${desc ? `, description=${pyLit(desc)}` : ''})`,
  ]

  for (const field of schemaFields) {
    const args = [
      pyLit(field.name),
      pyLit(field.type),
      `required=${field.required ? 'True' : 'False'}`,
    ]
    if (field.description) args.push(`description=${pyLit(field.description)}`)
    lines.push(`        .input_field(${args.join(', ')})`)
  }

  for (const [k, v] of Object.entries(asRecord(spec.env))) {
    lines.push(`        .env(${pyLit(k)}, ${pyLit(v)})`)
  }

  for (const rawVar of asList(spec.conversationVariables).map(asRecord)) {
    const cvName = str(rawVar.name).trim()
    if (!cvName) continue
    const cvType = str(rawVar.type).trim() || 'string'
    const args = [pyLit(cvName), pyLit(cvType)]
    if (rawVar.defaultValue !== undefined) args.push(`default_value=${pyLit(rawVar.defaultValue)}`)
    if (str(rawVar.description).trim()) args.push(`description=${pyLit(str(rawVar.description).trim())}`)
    lines.push(`        .conversation_var(${args.join(', ')})`)
  }

  for (const [field, strategy] of Object.entries(asRecord(asRecord(spec.stateSchema).reducers))) {
    const cleanField = str(field).trim()
    const cleanStrategy = str(strategy).trim().toLowerCase()
    if (!cleanField || !cleanStrategy) continue
    lines.push(`        .state_reducer(${pyLit(cleanField)}, ${pyLit(cleanStrategy)})`)
  }

  for (const rawNode of asList(spec.nodes).map(asRecord)) {
    const id = str(rawNode.id).trim()
    if (!id) continue
    const type = str(rawNode.type).trim().toUpperCase()
    const rawCfg = asRecord(rawNode.config)
    const ref = asRecord(rawNode.ref)

    switch (type) {
      case 'USER_INPUT': {
        const cfg = mergedNodeConfig(rawCfg, 'userInputConfig')
        const fields = asList(cfg.fields)
        const alias = str(cfg.outputAlias).trim() || 'params'
        const args = [pyLit(id), `fields=${pyLit(fields)}`]
        if (alias !== 'params') args.push(`output_alias=${pyLit(alias)}`)
        lines.push(`        .user_input(${args.join(', ')})`)
        break
      }
      case 'LLM': {
        const cfg = mergedNodeConfig(rawCfg, 'llmConfig')
        const args = [pyLit(id), pyLit(str(cfg.userPrompt) || '{{ input }}')]
        if (str(cfg.systemPrompt).trim()) args.push(`system_prompt=${pyLit(cfg.systemPrompt)}`)
        const model = str(cfg.modelInstanceId).trim() || str(options.defaultModelInstanceId).trim()
        if (model) args.push(`model_instance_id=${pyLit(model)}`)
        if (cfg.visionEnabled && Array.isArray(cfg.visionInputs) && cfg.visionInputs.length) {
          args.push(`vision_inputs=${pyLit(cfg.visionInputs)}`)
        }
        const hasOutputSchema = Array.isArray(cfg.outputSchema) && cfg.outputSchema.length > 0
        const isStructured = hasOutputSchema || cfg.structuredOutput === true || str(cfg.outputFormat).trim().toLowerCase() === 'json'
        if (hasOutputSchema) {
          args.push(`output_schema=${pyLit(cfg.outputSchema)}`)
        } else if (isStructured) {
          args.push('structured_output=True')
        }
        if (isStructured) {
          args.push(`strict_json_schema=${cfg.strictJsonSchema !== false ? 'True' : 'False'}`)
        }
        if (cfg.schemaRepairRetries !== undefined && cfg.schemaRepairRetries !== null) {
          const repairRetries = num(cfg.schemaRepairRetries)
          if (repairRetries !== undefined) {
            args.push(`schema_repair_retries=${Math.max(0, Math.min(2, Math.round(repairRetries)))}`)
          }
        }
        if (cfg.memoryEnabled === true) {
          args.push('memory_enabled=True')
          const memWin = num(cfg.memoryWindowSize)
          if (memWin !== undefined) {
            args.push(`memory_window_size=${Math.max(1, Math.min(20, Math.round(memWin)))}`)
          }
        }
        if (str(cfg.promptTemplateMode).trim()) {
          args.push(`prompt_template_mode=${pyLit(str(cfg.promptTemplateMode).trim())}`)
        }
        if (Array.isArray(cfg.messages) && cfg.messages.length) {
          args.push(`messages=${pyLit(cfg.messages)}`)
        }
        if (Array.isArray(cfg.contextVariables) && cfg.contextVariables.length) {
          args.push(`context_variables=${pyLit(cfg.contextVariables)}`)
        }
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        if (Array.isArray(cfg.agentTools) && cfg.agentTools.length) {
          args.push(`agent_tools=${pyLit(cfg.agentTools)}`)
          if (typeof cfg.maxToolIterations === 'number') args.push(`max_tool_iterations=${cfg.maxToolIterations}`)
        }
        if (hasEntries(cfg.modelParams)) {
          args.push(`model_params=${pyLit(cfg.modelParams)}`)
        }
        lines.push(`        .llm(${args.join(', ')})`)
        break
      }
      case 'KNOWLEDGE_RETRIEVAL': {
        const cfg = mergedNodeConfig(rawCfg, 'knowledgeConfig')
        const codes = resolveKnowledgeBaseCodes(cfg)
        const args = [
          pyLit(id),
          `knowledge_base_codes=${pyLit(codes)}`,
          `query=${pyLit(str(cfg.query) || '{{ input }}')}`,
        ]
        const topK = num(cfg.topK)
        if (topK !== undefined) args.push(`top_k=${Math.round(topK)}`)
        const threshold = num(cfg.similarityThreshold)
        if (threshold !== undefined) args.push(`similarity_threshold=${threshold}`)
        if (str(cfg.searchMode).trim()) args.push(`search_mode=${pyLit(str(cfg.searchMode).trim())}`)
        if (typeof cfg.rerankEnabled === 'boolean') args.push(`rerank_enabled=${pyLit(cfg.rerankEnabled)}`)
        args.push(`evidence_policy=${pyLit(str(cfg.evidencePolicy).trim() || 'OPTIONAL')}`)
        if (Array.isArray(cfg.metadataFilters) && cfg.metadataFilters.length) {
          args.push(`metadata_filters=${pyLit(cfg.metadataFilters)}`)
          if (str(cfg.metadataFilterLogic).trim()) {
            args.push(`metadata_filter_logic=${pyLit(str(cfg.metadataFilterLogic).trim().toUpperCase())}`)
          }
        }
        const pyCtxWindow = num(cfg.contextWindowChunks)
        if (pyCtxWindow !== undefined && pyCtxWindow > 0) {
          args.push(`context_window_chunks=${Math.min(3, Math.round(pyCtxWindow))}`)
        }
        if (cfg.queryRewriteEnabled === true) {
          args.push('query_rewrite_enabled=True')
          const pyMaxRewrite = num(cfg.maxRewriteQueries)
          if (pyMaxRewrite !== undefined) {
            args.push(`max_rewrite_queries=${Math.max(1, Math.min(4, Math.round(pyMaxRewrite)))}`)
          }
          if (str(cfg.queryRewriteModelInstanceId).trim()) {
            args.push(`query_rewrite_model_instance_id=${pyLit(str(cfg.queryRewriteModelInstanceId).trim())}`)
          }
        }
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .retrieve(${args.join(', ')})`)
        break
      }
      case 'KNOWLEDGE_WRITE': {
        const cfg = mergedNodeConfig(rawCfg, 'knowledgeWriteConfig')
        const kbCode = str(cfg.knowledgeBaseCode || cfg.knowledgeBaseGroupId).trim()
        const titleExpr = str(cfg.titleExpression || cfg.title) || '工作流写入'
        const contentExpr = str(cfg.contentExpression || cfg.content) || 'lastOutput'
        const mode = str(cfg.writeMode || cfg.mode).trim() || 'draft'
        const args = [
          pyLit(id),
          pyLit(kbCode),
          `title=${pyLit(titleExpr)}`,
          `content=${pyLit(contentExpr)}`,
          `mode=${pyLit(mode)}`,
        ]
        if (Array.isArray(cfg.tags) && cfg.tags.length) args.push(`tags=${pyLit(cfg.tags)}`)
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .knowledge_write(${args.join(', ')})`)
        break
      }
      case 'TOOL': {
        const cfg = mergedNodeConfig(rawCfg, 'toolConfig')
        const cap = str(ref.qualifiedName || ref.name || cfg.qualifiedName || cfg.ref || cfg.toolName).trim() || 'capability'
        const inputMap = resolveToolArguments(cfg)
        const args = [pyLit(id), pyLit(cap), `input_mapping=${pyLit(inputMap)}`]
        if (str(cfg.credentialRef).trim()) args.push(`credential_ref=${pyLit(str(cfg.credentialRef).trim())}`)
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .tool(${args.join(', ')})`)
        break
      }
      case 'HTTP_REQUEST': {
        const cfg = mergedNodeConfig(rawCfg, 'httpConfig')
        const args = [pyLit(id), pyLit(str(cfg.method).trim().toUpperCase() || 'GET'), pyLit(str(cfg.url))]
        if (hasEntries(cfg.queryParams)) args.push(`query_params=${pyLit(cfg.queryParams)}`)
        if (hasEntries(cfg.headers)) args.push(`headers=${pyLit(cfg.headers)}`)
        const bodyType = str(cfg.bodyType).trim().toLowerCase()
        if (bodyType && bodyType !== 'none') args.push(`body_type=${pyLit(bodyType)}`)
        if (cfg.body !== undefined && str(cfg.body) !== '') args.push(`body=${pyLit(cfg.body)}`)
        const timeoutMs = num(cfg.timeoutMs)
        if (timeoutMs !== undefined) args.push(`timeout_ms=${Math.round(timeoutMs)}`)
        if (str(cfg.credentialRef).trim()) args.push(`credential_ref=${pyLit(str(cfg.credentialRef).trim())}`)
        if (cfg.retryAllowNonIdempotent === true) args.push('retry_allow_non_idempotent=True')
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .http_request(${args.join(', ')})`)
        break
      }
      case 'MCP_CALL': {
        const cfg = mergedNodeConfig(rawCfg, 'mcpConfig')
        const serverUrl = str(cfg.serverUrl || cfg.serverRef).trim()
        const serverRef = str(cfg.serverRef).trim()
        const toolName = str(cfg.toolName).trim()
        const inputMap = hasEntries(cfg.inputMapping) ? asRecord(cfg.inputMapping) : asRecord(cfg.arguments)
        const args = [pyLit(id), pyLit(serverUrl), pyLit(toolName), `input_mapping=${pyLit(inputMap)}`]
        if (serverRef) args.push(`server_ref=${pyLit(serverRef)}`)
        if (hasEntries(cfg.headers)) args.push(`headers=${pyLit(cfg.headers)}`)
        const timeoutMs = num(cfg.timeoutMs)
        if (timeoutMs !== undefined) args.push(`timeout_ms=${Math.round(timeoutMs)}`)
        if (str(cfg.credentialRef).trim()) args.push(`credential_ref=${pyLit(str(cfg.credentialRef).trim())}`)
        if (cfg.retryAllowNonIdempotent === true) args.push('retry_allow_non_idempotent=True')
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .mcp_call(${args.join(', ')})`)
        break
      }
      case 'DOCUMENT_EXTRACT': {
        const cfg = mergedNodeConfig(rawCfg, 'documentExtractConfig')
        const args = [
          pyLit(id),
          pyLit(str(cfg.sourceExpression || cfg.source) || 'params.file'),
          `format=${pyLit(str(cfg.format) || 'text')}`,
        ]
        if (Array.isArray(cfg.fields) && cfg.fields.length) args.push(`fields=${pyLit(cfg.fields)}`)
        const maxChars = num(cfg.maxChars)
        if (maxChars !== undefined && maxChars > 0) args.push(`max_chars=${Math.round(maxChars)}`)
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .document_extract(${args.join(', ')})`)
        break
      }
      case 'PARAMETER_EXTRACT': {
        const cfg = mergedNodeConfig(rawCfg, 'parameterConfig')
        const fields = Array.isArray(cfg.fields) ? cfg.fields : asList(cfg.parameters)
        const mode = str(cfg.extractMode || cfg.mode).trim() || 'expression'
        const inputExpr = str(cfg.inputExpression || cfg.input).trim() || 'input'
        const args = [
          pyLit(id),
          `fields=${pyLit(fields)}`,
          `extract_mode=${pyLit(mode)}`,
          `input_expression=${pyLit(inputExpr)}`,
        ]
        const model = str(cfg.modelInstanceId).trim()
        if (model) args.push(`model_instance_id=${pyLit(model)}`)
        if (str(cfg.systemPrompt).trim()) args.push(`system_prompt=${pyLit(cfg.systemPrompt)}`)
        if (str(cfg.userPrompt).trim()) args.push(`user_prompt=${pyLit(cfg.userPrompt)}`)
        if (hasEntries(cfg.modelParams)) args.push(`model_params=${pyLit(cfg.modelParams)}`)
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .parameter_extract(${args.join(', ')})`)
        break
      }
      case 'INTENT_CLASSIFIER': {
        const cfg = mergedNodeConfig(rawCfg, 'classifierConfig')
        const classes = Array.isArray(cfg.classes) ? cfg.classes : asList(cfg.categories)
        const strategy = str(cfg.strategy).trim() || 'KEYWORD'
        const inputExpr = str(cfg.inputExpression || cfg.input).trim() || 'input'
        const defaultRoute = str(cfg.defaultRoute).trim() || 'else'
        const args = [
          pyLit(id),
          `classes=${pyLit(classes)}`,
          `strategy=${pyLit(strategy)}`,
          `input_expression=${pyLit(inputExpr)}`,
          `default_route=${pyLit(defaultRoute)}`,
        ]
        if (str(cfg.modelInstanceId).trim()) args.push(`model_instance_id=${pyLit(str(cfg.modelInstanceId).trim())}`)
        const threshold = num(cfg.confidenceThreshold)
        if (threshold !== undefined) args.push(`confidence_threshold=${threshold}`)
        if (str(cfg.llmPrompt).trim()) args.push(`llm_prompt=${pyLit(cfg.llmPrompt)}`)
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .intent_classifier(${args.join(', ')})`)
        break
      }
      case 'IF_ELSE': {
        const cfg = mergedNodeConfig(rawCfg, 'conditionConfig')
        const groups = resolveConditionGroups(cfg)
        const defaultRoute = str(cfg.defaultRoute).trim() || 'else'
        lines.push(
          `        .if_else(${pyLit(id)}, condition_groups=${pyLit(groups)}, default_route=${pyLit(defaultRoute)})`,
        )
        break
      }
      case 'VARIABLE_ASSIGN': {
        lines.push(
          `        .variable_assign(${pyLit(id)}, assignments=${pyLit(asRecord(rawCfg.assignments))}${Array.isArray(rawCfg.operations) && rawCfg.operations.length ? `, operations=${pyLit(rawCfg.operations)}` : ''})`,
        )
        break
      }
      case 'VARIABLE_AGGREGATOR': {
        const cfg = mergedNodeConfig(rawCfg, 'aggregateConfig')
        const mode = str(cfg.aggregateMode || cfg.mode).trim() || 'object'
        const items = asList(cfg.items)
        const args = [pyLit(id), `items=${pyLit(items)}`, `aggregate_mode=${pyLit(mode)}`]
        if (str(cfg.template).trim()) args.push(`template=${pyLit(cfg.template)}`)
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .variable_aggregator(${args.join(', ')})`)
        break
      }
      case 'TEMPLATE': {
        const args = [pyLit(id), pyLit(str(rawCfg.template || rawCfg.content))]
        if (str(rawCfg.outputAlias).trim()) args.push(`output_alias=${pyLit(rawCfg.outputAlias)}`)
        lines.push(`        .template(${args.join(', ')})`)
        break
      }
      case 'CODE': {
        const cfg = mergedNodeConfig(rawCfg, 'codeConfig')
        const args = [
          pyLit(id),
          pyLit(str(cfg.code)),
          `language=${pyLit(str(cfg.language).trim() || 'javascript')}`,
        ]
        if (hasEntries(cfg.inputs)) args.push(`inputs=${pyLit(cfg.inputs)}`)
        if (hasEntries(cfg.outputs)) args.push(`outputs=${pyLit(cfg.outputs)}`)
        const timeoutMs = num(cfg.timeoutMs)
        if (timeoutMs !== undefined && timeoutMs > 0) args.push(`timeout_ms=${Math.round(timeoutMs)}`)
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .code(${args.join(', ')})`)
        break
      }
      case 'LIST_OPERATOR': {
        const cfg = mergedNodeConfig(rawCfg, 'listConfig')
        const args = [
          pyLit(id),
          pyLit(str(cfg.source || cfg.input) || 'lastOutput'),
          `operations=${pyLit(asList(cfg.operations))}`,
        ]
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .list_operator(${args.join(', ')})`)
        break
      }
      case 'LOOP': {
        const cfg = mergedNodeConfig(rawCfg, 'loopConfig')
        const mode = str(cfg.mode).trim().toUpperCase() === 'WHILE' ? 'WHILE' : 'FOREACH'
        const bodyEntry = str(cfg.bodyEntry).trim()
        const bodyExit = str(cfg.bodyExit).trim() || bodyEntry
        const bodyNodeIds = asList(cfg.bodyNodeIds).map((item) => str(item).trim()).filter(Boolean)
        const args = [
          pyLit(id),
          `mode=${pyLit(mode)}`,
          `body_entry=${pyLit(bodyEntry)}`,
          `body_exit=${pyLit(bodyExit)}`,
          `body_node_ids=${pyLit(bodyNodeIds)}`,
        ]
        if (mode === 'FOREACH') {
          args.push(`collection=${pyLit(str(cfg.collection || cfg.itemExpression))}`)
          const parallelism = num(cfg.parallelism)
          if (parallelism !== undefined && parallelism > 1) args.push(`parallelism=${Math.round(parallelism)}`)
          if (str(cfg.errorMode).trim()) args.push(`error_mode=${pyLit(str(cfg.errorMode).trim())}`)
        } else {
          args.push(`break_conditions=${pyLit(asList(cfg.breakConditions))}`)
          if (str(cfg.breakLogic).trim()) args.push(`break_logic=${pyLit(str(cfg.breakLogic).trim())}`)
          if (Array.isArray(cfg.loopVariables) && cfg.loopVariables.length) {
            args.push(`loop_variables=${pyLit(cfg.loopVariables)}`)
          }
        }
        const maxIter = num(cfg.maxIterations)
        if (maxIter !== undefined) args.push(`max_iterations=${Math.round(maxIter)}`)
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .loop(${args.join(', ')})`)
        break
      }
      case 'PARALLEL': {
        const cfg = mergedNodeConfig(rawCfg, 'parallelConfig')
        const maxConcurrency = Math.round(num(cfg.maxConcurrency) ?? 4)
        const failureMode = str(cfg.failureMode).trim() || 'FAIL_FAST'
        if (str(cfg.mode).trim().toUpperCase() === 'DYNAMIC_MAP') {
          const itemsExpr = str(cfg.itemsExpression).trim() || 'params.items'
          const args = [
            pyLit(id),
            pyLit(itemsExpr),
            `item_alias=${pyLit(str(cfg.itemAlias).trim() || 'item')}`,
            `index_alias=${pyLit(str(cfg.indexAlias).trim() || 'index')}`,
            `max_items=${Math.round(num(cfg.maxItems) ?? 32)}`,
            `max_concurrency=${maxConcurrency}`,
            `failure_mode=${pyLit(failureMode)}`,
          ]
          if (str(cfg.joinNodeId).trim()) args.push(`join_node_id=${pyLit(str(cfg.joinNodeId).trim())}`)
          if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
          lines.push(`        .dynamic_parallel(${args.join(', ')})`)
        } else {
          const args = [pyLit(id), `max_concurrency=${maxConcurrency}`, `failure_mode=${pyLit(failureMode)}`]
          if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
          lines.push(`        .parallel(${args.join(', ')})`)
        }
        break
      }
      case 'SUB_WORKFLOW': {
        const cfg = mergedNodeConfig(rawCfg, 'subWorkflowConfig')
        const versionId = num(cfg.versionId)
        const args = [pyLit(id), pyLit(str(cfg.workflowId))]
        if (versionId !== undefined && versionId > 0) args.push(`version_id=${Math.round(versionId)}`)
        args.push(`inputs=${pyLit(asRecord(cfg.inputs))}`)
        if (cfg.allowPause === true) args.push('allow_pause=True')
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .sub_workflow(${args.join(', ')})`)
        break
      }
      case 'HUMAN_APPROVAL': {
        const cfg = mergedNodeConfig(rawCfg, 'approvalConfig')
        const approval = resolveApprovalOptions(cfg)
        const args = [
          pyLit(id),
          pyLit(str(cfg.title) || '人工确认'),
          pyLit(str(cfg.prompt) || '{{ lastOutput }}'),
          `approver_mode=${pyLit(approval.approverMode)}`,
        ]
        if (approval.approverUsers.length) args.push(`approver_users=${pyLit(approval.approverUsers)}`)
        if (approval.approverRoles.length) args.push(`approver_roles=${pyLit(approval.approverRoles)}`)
        if (approval.allowRunnerApprove) args.push('allow_runner_approve=True')
        if (approval.timeoutSeconds !== undefined) args.push(`timeout_seconds=${approval.timeoutSeconds}`)
        if (approval.onTimeout) args.push(`on_timeout=${pyLit(approval.onTimeout)}`)
        if (approval.defaultRoute) args.push(`default_route=${pyLit(approval.defaultRoute)}`)
        if (approval.notifyWebhookFormat) args.push(`notify_webhook_format=${pyLit(approval.notifyWebhookFormat)}`)
        if (approval.notifyWebhookUrl) args.push(`notify_webhook_url=${pyLit(approval.notifyWebhookUrl)}`)
        if (approval.hasNotifyWebhookSecret) {
          needsOsImport = true
          args.push('notify_webhook_secret=os.environ.get("REACHAI_APPROVAL_WEBHOOK_SECRET", "")')
          warnings.push(`节点 ${id}（HUMAN_APPROVAL）的 notifyWebhookSecret 已脱敏替换为环境变量 REACHAI_APPROVAL_WEBHOOK_SECRET，请在运行环境中配置该密钥。`)
        }
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .human_approval(${args.join(', ')})`)
        break
      }
      case 'INTERACTION': {
        const cfg = mergedNodeConfig(rawCfg, 'interactionConfig')
        const args = [
          pyLit(id),
          pyLit(str(cfg.interactionType).trim() || 'PRESENT_OUTPUT'),
          `title=${pyLit(str(cfg.title) || str(rawNode.name) || id)}`,
        ]
        if (str(cfg.message).trim()) args.push(`message=${pyLit(cfg.message)}`)
        if (str(cfg.component).trim()) args.push(`component=${pyLit(str(cfg.component).trim())}`)
        if (Array.isArray(cfg.fields) && cfg.fields.length) args.push(`fields=${pyLit(cfg.fields)}`)
        if (Array.isArray(cfg.options) && cfg.options.length) args.push(`options=${pyLit(cfg.options)}`)
        if (Array.isArray(cfg.actions) && cfg.actions.length) args.push(`actions=${pyLit(cfg.actions)}`)
        if (str(cfg.protectedAction).trim()) args.push(`protected_action=${pyLit(str(cfg.protectedAction).trim())}`)
        if (str(cfg.dataExpression).trim()) args.push(`data_expression=${pyLit(str(cfg.dataExpression).trim())}`)
        if (hasMeaningfulInteractionBinding(cfg.binding)) args.push(`binding=${pyLit(asRecord(cfg.binding))}`)
        if (hasEntries(cfg.dataSources)) args.push(`data_sources=${pyLit(cfg.dataSources)}`)
        if (hasEntries(cfg.renderSchema)) args.push(`render_schema=${pyLit(cfg.renderSchema)}`)
        const behavior = asRecord(cfg.behavior)
        if (typeof behavior.blocking === 'boolean') {
          args.push(`blocking=${pyLit(behavior.blocking)}`)
        } else if (typeof cfg.blocking === 'boolean') {
          args.push(`blocking=${pyLit(cfg.blocking)}`)
        }
        const presentation = asRecord(cfg.presentation)
        const presentationMode = str(presentation.mode || cfg.presentationMode).trim()
        if (presentationMode) args.push(`presentation_mode=${pyLit(presentationMode)}`)
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .interaction(${args.join(', ')})`)
        break
      }
      case 'PAGE_ACTION': {
        const cfg = mergedNodeConfig(rawCfg, 'pageActionConfig')
        const args = [
          pyLit(id),
          pyLit(str(cfg.actionKey).trim()),
        ]
        if (str(cfg.pageKey).trim()) args.push(`page_key=${pyLit(str(cfg.pageKey).trim())}`)
        if (str(cfg.projectCode).trim()) args.push(`project_code=${pyLit(str(cfg.projectCode).trim())}`)
        if (str(cfg.routePattern || cfg.route).trim()) args.push(`route_pattern=${pyLit(str(cfg.routePattern || cfg.route).trim())}`)
        if (str(cfg.title).trim()) args.push(`title=${pyLit(str(cfg.title).trim())}`)
        if (cfg.confirm !== undefined) args.push(`confirm=${pyLit(cfg.confirm === true)}`)
        const actionArgs = hasEntries(cfg.args) ? asRecord(cfg.args) : asRecord(cfg.inputMapping)
        if (Object.keys(actionArgs).length) args.push(`args=${pyLit(actionArgs)}`)
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(cfg.outputAlias)}`)
        lines.push(`        .page_action(${args.join(', ')})`)
        break
      }
      case 'FILE_INPUT': {
        const cfg = mergedNodeConfig(rawCfg, 'fileConfig')
        const sourceExpr = str(cfg.sourceExpression || cfg.source || cfg.fileRef).trim() || 'params.file'
        const args = [pyLit(id), pyLit(sourceExpr)]
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(str(cfg.outputAlias).trim())}`)
        for (const [ek, ev] of Object.entries(cfg)) {
          if (INTERNAL_FILE_NODE_KEYS.has(ek) || ev === undefined || ev === null) continue
          if (/^[A-Za-z_][A-Za-z0-9_]*$/.test(ek)) {
            args.push(`${ek}=${pyLit(ev)}`)
          }
        }
        lines.push(`        .file_input(${args.join(', ')})`)
        break
      }
      case 'FILE_OUTPUT': {
        const cfg = mergedNodeConfig(rawCfg, 'fileConfig')
        const fileName = str(cfg.fileName || cfg.fileNameExpression).trim() || 'report.txt'
        const sourceExpr = str(cfg.sourceExpression || cfg.contentExpression || cfg.source).trim() || 'lastOutput'
        const args = [pyLit(id), pyLit(fileName), pyLit(sourceExpr)]
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(str(cfg.outputAlias).trim())}`)
        for (const [ek, ev] of Object.entries(cfg)) {
          if (INTERNAL_FILE_NODE_KEYS.has(ek) || ev === undefined || ev === null) continue
          if (/^[A-Za-z_][A-Za-z0-9_]*$/.test(ek)) {
            args.push(`${ek}=${pyLit(ev)}`)
          }
        }
        lines.push(`        .file_output(${args.join(', ')})`)
        break
      }
      case 'ANSWER': {
        const cfg = mergedNodeConfig(rawCfg, 'answerConfig')
        const tpl = str(cfg.template || cfg.answer || cfg.content) || '{{ lastOutput }}'
        const args = [pyLit(id), pyLit(tpl)]
        if (cfg.continueAfterAnswer) args.push('continue_after_answer=True')
        if (cfg.directAnswer) args.push('direct_answer=True')
        if (str(cfg.outputAlias).trim()) args.push(`output_alias=${pyLit(str(cfg.outputAlias).trim())}`)
        lines.push(`        .answer(${args.join(', ')})`)
        break
      }
      default: {
        warnings.push(`节点 ${id}（${type}）暂无专用 Python DSL 方法，已通过公开 .node(...) 保留节点语义。`)
        lines.push(`        .node(${pyLit(id)}, ${pyLit(type)}, ${pyLit(rawCfg)})`)
        break
      }
    }

    const pyNodeName = str(rawNode.name).trim()
    const pyNodeDesc = str(rawNode.description).trim()
    const pyRetry = asRecord(rawNode.retry)
    const pyErrorPolicy = asRecord(rawNode.errorPolicy)
    if (pyNodeName && pyNodeName !== id) {
      lines.push(`        .node_name(${pyLit(pyNodeName)})`)
    }
    if (pyNodeDesc) {
      lines.push(`        .node_description(${pyLit(pyNodeDesc)})`)
    }
    if (pyRetry.enabled === true) {
      lines.push(
        `        .retry(${Math.round(num(pyRetry.maxAttempts) ?? 2)}, ${Math.round(num(pyRetry.backoffMs) ?? 500)})`,
      )
    }
    if (Object.keys(pyErrorPolicy).length) {
      const epTimeout = num(pyErrorPolicy.timeoutMs)
      if (epTimeout !== undefined && epTimeout > 0) {
        lines.push(`        .timeout_ms(${Math.round(epTimeout)})`)
      }
      const strategy = str(pyErrorPolicy.strategy).trim().toUpperCase()
      if (strategy === 'CONTINUE') {
        const defOut = hasEntries(pyErrorPolicy.defaultOutput) ? asRecord(pyErrorPolicy.defaultOutput) : {}
        lines.push(`        .error_continue(${pyLit(defOut)})`)
      } else if (strategy === 'FALLBACK' && str(pyErrorPolicy.fallbackNodeId).trim()) {
        lines.push(`        .error_fallback(${pyLit(str(pyErrorPolicy.fallbackNodeId).trim())})`)
      }
    }
  }

  for (const edge of asList(spec.edges).map(asRecord)) {
    const from = str(edge.from).trim()
    const to = str(edge.to).trim()
    if (!from || !to) continue
    const cond = str(edge.condition || 'always').trim()
    if (edge.allowLoop === true) {
      const maxTrav = Math.max(1, Math.min(32, Math.round(num(edge.maxTraversals) ?? 5)))
      lines.push(`        .cyclic_edge(${pyLit(from)}, ${pyLit(to)}, ${pyLit(cond || 'always')}, max_traversals=${maxTrav})`)
    } else if (cond.startsWith('route:')) {
      lines.push(`        .on_route(${pyLit(from)}, ${pyLit(cond.slice(6))}, ${pyLit(to)})`)
    } else if (cond && cond !== 'always') {
      lines.push(`        .edge(${pyLit(from)}, ${pyLit(to)}, condition=${pyLit(cond)})`)
    } else {
      lines.push(`        .edge(${pyLit(from)}, ${pyLit(to)})`)
    }
  }

  if (spec.entryNodeId) {
    lines.push(`        .entry(${pyLit(spec.entryNodeId)})`)
  }
  if (Array.isArray(spec.exitNodeIds) && spec.exitNodeIds.length) {
    lines.push(`        .exits(${spec.exitNodeIds.map(pyLit).join(', ')})`)
  }
  lines.push('    )', '    return graph')

  const sampleInputs = resolveSampleInputs(spec, schemaFields)

  const clientSnippet = [
    'import asyncio',
    'from reachai_fastapi import ReachWorkflowClient, WorkflowRunOptions',
    '',
    'async def run_workflow():',
    '    async with ReachWorkflowClient(',
    '        registry_url="https://reachai.example.com",',
    '        project_code="your-project-code",',
    '        app_key="your-app-key",',
    '        app_secret="your-app-secret",',
    '    ) as client:',
    `        result = await client.run(`,
    `            ${pyLit(slug)},`,
    `            inputs=${pyLit(sampleInputs)},`,
    '            options=WorkflowRunOptions(',
    '                idempotency_key="req-001",',
    '                business_key="ORD-2026-001",',
    '                callback_url="https://erp.example.com/webhooks/reachai",',
    '                webhook_format="feishu",',
    '            ),',
    '        )',
    '        print(result.status, result.answer)',
    '        trace = await client.get_trace(result.execution_id)',
    '        print(len(trace.get("resourceSpans", [])))',
    '',
    'asyncio.run(run_workflow())',
  ].join('\n')

  if (needsOsImport) {
    lines.unshift('import os')
  }
  const pyWarningHeader = warnings.length
    ? `# 导出提示：\n${warnings.map((w) => `# - ${w}`).join('\n')}\n\n`
    : ''

  return {
    fileName: `${slug.replace(/-/g, '_')}_workflow.py`,
    definitionSource: `${pyWarningHeader}${lines.join('\n')}`,
    clientSnippet,
    warnings,
  }
}

export function generateTypeScriptReachGraphCode(options: PolyglotCodegenOptions): PolyglotCodegenResult {
  const warnings: string[] = []
  const spec = parseGraphSpec(options.graphSpec)
  const slug = toSlug(options.code)
  const camel = slug.replace(/[-_]+([a-z0-9])/g, (_, ch: string) => ch.toUpperCase())
  const fnName = `build${camel.charAt(0).toUpperCase()}${camel.slice(1)}Workflow`
  const name = options.name?.trim() || slug
  const desc = options.description?.trim() || ''
  const schemaFields = extractInputFields(spec.inputSchema)

  const lines: string[] = [
    "import { ReachGraph } from '@reachai/node-sdk';",
    '',
    `export function ${fnName}(): ReachGraph {`,
    `  return ReachGraph.workflow(${tsLit(slug)}, ${tsLit(name)}${desc ? `, ${tsLit(desc)}` : ''})`,
  ]

  for (const field of schemaFields) {
    lines.push(
      `    .inputField(${tsLit(field.name)}, ${tsLit(field.type)}, ${field.required}${field.description ? `, ${tsLit(field.description)}` : ''})`,
    )
  }

  for (const [k, v] of Object.entries(asRecord(spec.env))) {
    lines.push(`    .env(${tsLit(k)}, ${tsLit(v)})`)
  }

  for (const rawVar of asList(spec.conversationVariables).map(asRecord)) {
    const cvName = str(rawVar.name).trim()
    if (!cvName) continue
    const cvType = str(rawVar.type).trim() || 'string'
    const cvDesc = str(rawVar.description).trim()
    const args = [tsLit(cvName), tsLit(cvType)]
    if (rawVar.defaultValue !== undefined || cvDesc) {
      args.push(tsLit(rawVar.defaultValue ?? null))
      if (cvDesc) args.push(tsLit(cvDesc))
    }
    lines.push(`    .conversationVar(${args.join(', ')})`)
  }

  for (const [field, strategy] of Object.entries(asRecord(asRecord(spec.stateSchema).reducers))) {
    const cleanField = str(field).trim()
    const cleanStrategy = str(strategy).trim().toLowerCase()
    if (!cleanField || !cleanStrategy) continue
    lines.push(`    .stateReducer(${tsLit(cleanField)}, ${tsLit(cleanStrategy)})`)
  }

  for (const rawNode of asList(spec.nodes).map(asRecord)) {
    const id = str(rawNode.id).trim()
    if (!id) continue
    const type = str(rawNode.type).trim().toUpperCase()
    const rawCfg = asRecord(rawNode.config)
    const ref = asRecord(rawNode.ref)

    switch (type) {
      case 'USER_INPUT': {
        const cfg = mergedNodeConfig(rawCfg, 'userInputConfig')
        const fields = asList(cfg.fields)
        const alias = str(cfg.outputAlias).trim() || 'params'
        lines.push(
          `    .userInput(${tsLit(id)}, ${tsLit(fields)}${alias !== 'params' ? `, ${tsLit({ outputAlias: alias })}` : ''})`,
        )
        break
      }
      case 'LLM': {
        const cfg = mergedNodeConfig(rawCfg, 'llmConfig')
        const opts: Record<string, unknown> = {}
        if (str(cfg.systemPrompt).trim()) opts.systemPrompt = cfg.systemPrompt
        const model = str(cfg.modelInstanceId).trim() || str(options.defaultModelInstanceId).trim()
        if (model) opts.modelInstanceId = model
        if (cfg.visionEnabled && Array.isArray(cfg.visionInputs) && cfg.visionInputs.length) {
          opts.visionInputs = cfg.visionInputs
        }
        const hasOutputSchema = Array.isArray(cfg.outputSchema) && cfg.outputSchema.length > 0
        const isStructured = hasOutputSchema || cfg.structuredOutput === true || str(cfg.outputFormat).trim().toLowerCase() === 'json'
        if (hasOutputSchema) {
          opts.outputSchema = cfg.outputSchema
        } else if (isStructured) {
          opts.structuredOutput = true
        }
        if (isStructured) {
          opts.strictJsonSchema = cfg.strictJsonSchema !== false
        }
        if (cfg.schemaRepairRetries !== undefined && cfg.schemaRepairRetries !== null) {
          const repairRetries = num(cfg.schemaRepairRetries)
          if (repairRetries !== undefined) {
            opts.schemaRepairRetries = Math.max(0, Math.min(2, Math.round(repairRetries)))
          }
        }
        if (cfg.memoryEnabled === true) {
          opts.memoryEnabled = true
          const memWin = num(cfg.memoryWindowSize)
          if (memWin !== undefined) {
            opts.memoryWindowSize = Math.max(1, Math.min(20, Math.round(memWin)))
          }
        }
        if (str(cfg.promptTemplateMode).trim()) {
          opts.promptTemplateMode = str(cfg.promptTemplateMode).trim()
        }
        if (Array.isArray(cfg.messages) && cfg.messages.length) {
          opts.messages = cfg.messages
        }
        if (Array.isArray(cfg.contextVariables) && cfg.contextVariables.length) {
          opts.contextVariables = cfg.contextVariables
        }
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        if (Array.isArray(cfg.agentTools) && cfg.agentTools.length) {
          opts.agentTools = cfg.agentTools
          if (typeof cfg.maxToolIterations === 'number') opts.maxToolIterations = cfg.maxToolIterations
        }
        if (hasEntries(cfg.modelParams)) {
          opts.modelParams = cfg.modelParams
        }
        lines.push(`    .llm(${tsLit(id)}, ${tsLit(str(cfg.userPrompt) || '{{ input }}')}, ${tsLit(opts)})`)
        break
      }
      case 'KNOWLEDGE_RETRIEVAL': {
        const cfg = mergedNodeConfig(rawCfg, 'knowledgeConfig')
        const codes = resolveKnowledgeBaseCodes(cfg)
        const query = str(cfg.query) || '{{ input }}'
        const opts: Record<string, unknown> = {
          knowledgeBaseCodes: codes,
          evidencePolicy: str(cfg.evidencePolicy).trim() || 'OPTIONAL',
        }
        const topK = num(cfg.topK)
        if (topK !== undefined) opts.topK = Math.round(topK)
        const threshold = num(cfg.similarityThreshold)
        if (threshold !== undefined) opts.similarityThreshold = threshold
        if (str(cfg.searchMode).trim()) opts.searchMode = str(cfg.searchMode).trim()
        if (typeof cfg.rerankEnabled === 'boolean') opts.rerankEnabled = cfg.rerankEnabled
        if (Array.isArray(cfg.metadataFilters) && cfg.metadataFilters.length) {
          opts.metadataFilters = cfg.metadataFilters
          if (str(cfg.metadataFilterLogic).trim()) {
            opts.metadataFilterLogic = str(cfg.metadataFilterLogic).trim().toUpperCase()
          }
        }
        const tsCtxWindow = num(cfg.contextWindowChunks)
        if (tsCtxWindow !== undefined && tsCtxWindow > 0) {
          opts.contextWindowChunks = Math.min(3, Math.round(tsCtxWindow))
        }
        if (cfg.queryRewriteEnabled === true) {
          opts.queryRewriteEnabled = true
          const tsMaxRewrite = num(cfg.maxRewriteQueries)
          if (tsMaxRewrite !== undefined) {
            opts.maxRewriteQueries = Math.max(1, Math.min(4, Math.round(tsMaxRewrite)))
          }
          if (str(cfg.queryRewriteModelInstanceId).trim()) {
            opts.queryRewriteModelInstanceId = str(cfg.queryRewriteModelInstanceId).trim()
          }
        }
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(`    .retrieve(${tsLit(id)}, ${tsLit(codes)}, ${tsLit(query)}, ${tsLit(opts)})`)
        break
      }
      case 'KNOWLEDGE_WRITE': {
        const cfg = mergedNodeConfig(rawCfg, 'knowledgeWriteConfig')
        const kbCode = str(cfg.knowledgeBaseCode || cfg.knowledgeBaseGroupId).trim()
        const titleExpr = str(cfg.titleExpression || cfg.title) || '工作流写入'
        const contentExpr = str(cfg.contentExpression || cfg.content) || 'lastOutput'
        const opts: Record<string, unknown> = {
          mode: str(cfg.writeMode || cfg.mode).trim() || 'draft',
        }
        if (Array.isArray(cfg.tags) && cfg.tags.length) opts.tags = cfg.tags
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(`    .knowledgeWrite(${tsLit(id)}, ${tsLit(kbCode)}, ${tsLit(titleExpr)}, ${tsLit(contentExpr)}, ${tsLit(opts)})`)
        break
      }
      case 'TOOL': {
        const cfg = mergedNodeConfig(rawCfg, 'toolConfig')
        const cap = str(ref.qualifiedName || ref.name || cfg.qualifiedName || cfg.ref || cfg.toolName).trim() || 'capability'
        const inputMap = resolveToolArguments(cfg)
        const opts: Record<string, unknown> = {}
        if (str(cfg.credentialRef).trim()) opts.credentialRef = str(cfg.credentialRef).trim()
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(
          `    .tool(${tsLit(id)}, ${tsLit(cap)}, ${tsLit(inputMap)}${Object.keys(opts).length ? `, ${tsLit(opts)}` : ''})`,
        )
        break
      }
      case 'HTTP_REQUEST': {
        const cfg = mergedNodeConfig(rawCfg, 'httpConfig')
        const opts: Record<string, unknown> = {}
        if (hasEntries(cfg.queryParams)) opts.queryParams = cfg.queryParams
        if (hasEntries(cfg.headers)) opts.headers = cfg.headers
        const bodyType = str(cfg.bodyType).trim().toLowerCase()
        if (bodyType && bodyType !== 'none') opts.bodyType = bodyType
        if (cfg.body !== undefined && str(cfg.body) !== '') opts.body = cfg.body
        const timeoutMs = num(cfg.timeoutMs)
        if (timeoutMs !== undefined) opts.timeoutMs = Math.round(timeoutMs)
        if (str(cfg.credentialRef).trim()) opts.credentialRef = str(cfg.credentialRef).trim()
        if (cfg.retryAllowNonIdempotent === true) opts.retryAllowNonIdempotent = true
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(
          `    .httpRequest(${tsLit(id)}, ${tsLit(str(cfg.method).trim().toUpperCase() || 'GET')}, ${tsLit(str(cfg.url))}${Object.keys(opts).length ? `, ${tsLit(opts)}` : ''})`,
        )
        break
      }
      case 'MCP_CALL': {
        const cfg = mergedNodeConfig(rawCfg, 'mcpConfig')
        const serverUrl = str(cfg.serverUrl || cfg.serverRef).trim()
        const serverRef = str(cfg.serverRef).trim()
        const toolName = str(cfg.toolName).trim()
        const inputMap = hasEntries(cfg.inputMapping) ? asRecord(cfg.inputMapping) : asRecord(cfg.arguments)
        const opts: Record<string, unknown> = {}
        if (serverRef) opts.serverRef = serverRef
        if (hasEntries(cfg.headers)) opts.headers = cfg.headers
        const timeoutMs = num(cfg.timeoutMs)
        if (timeoutMs !== undefined) opts.timeoutMs = Math.round(timeoutMs)
        if (str(cfg.credentialRef).trim()) opts.credentialRef = str(cfg.credentialRef).trim()
        if (cfg.retryAllowNonIdempotent === true) opts.retryAllowNonIdempotent = true
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(
          `    .mcpCall(${tsLit(id)}, ${tsLit(serverUrl)}, ${tsLit(toolName)}, ${tsLit(inputMap)}${Object.keys(opts).length ? `, ${tsLit(opts)}` : ''})`,
        )
        break
      }
      case 'DOCUMENT_EXTRACT': {
        const cfg = mergedNodeConfig(rawCfg, 'documentExtractConfig')
        const extra: Record<string, unknown> = {}
        const maxChars = num(cfg.maxChars)
        if (maxChars !== undefined && maxChars > 0) extra.maxChars = Math.round(maxChars)
        if (str(cfg.outputAlias).trim()) extra.outputAlias = cfg.outputAlias
        const hasFields = Array.isArray(cfg.fields) && cfg.fields.length > 0
        const hasExtra = Object.keys(extra).length > 0
        const args = [
          tsLit(id),
          tsLit(str(cfg.sourceExpression || cfg.source) || 'params.file'),
          tsLit(str(cfg.format) || 'text'),
        ]
        if (hasFields || hasExtra) args.push(tsLit(hasFields ? cfg.fields : []))
        if (hasExtra) args.push(tsLit(extra))
        lines.push(`    .documentExtract(${args.join(', ')})`)
        break
      }
      case 'PARAMETER_EXTRACT': {
        const cfg = mergedNodeConfig(rawCfg, 'parameterConfig')
        const fields = Array.isArray(cfg.fields) ? cfg.fields : asList(cfg.parameters)
        const opts: Record<string, unknown> = {
          extractMode: str(cfg.extractMode || cfg.mode).trim() || 'expression',
          inputExpression: str(cfg.inputExpression || cfg.input).trim() || 'input',
        }
        if (str(cfg.modelInstanceId).trim()) opts.modelInstanceId = str(cfg.modelInstanceId).trim()
        if (str(cfg.systemPrompt).trim()) opts.systemPrompt = cfg.systemPrompt
        if (str(cfg.userPrompt).trim()) opts.userPrompt = cfg.userPrompt
        if (hasEntries(cfg.modelParams)) opts.modelParams = cfg.modelParams
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(`    .parameterExtract(${tsLit(id)}, ${tsLit(fields)}, ${tsLit(opts)})`)
        break
      }
      case 'INTENT_CLASSIFIER': {
        const cfg = mergedNodeConfig(rawCfg, 'classifierConfig')
        const classes = Array.isArray(cfg.classes) ? cfg.classes : asList(cfg.categories)
        const opts: Record<string, unknown> = {
          strategy: str(cfg.strategy).trim() || 'KEYWORD',
          inputExpression: str(cfg.inputExpression || cfg.input).trim() || 'input',
          defaultRoute: str(cfg.defaultRoute).trim() || 'else',
        }
        if (str(cfg.modelInstanceId).trim()) opts.modelInstanceId = str(cfg.modelInstanceId).trim()
        const threshold = num(cfg.confidenceThreshold)
        if (threshold !== undefined) opts.confidenceThreshold = threshold
        if (str(cfg.llmPrompt).trim()) opts.llmPrompt = cfg.llmPrompt
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(`    .intentClassifier(${tsLit(id)}, ${tsLit(classes)}, ${tsLit(opts)})`)
        break
      }
      case 'IF_ELSE': {
        const cfg = mergedNodeConfig(rawCfg, 'conditionConfig')
        const groups = resolveConditionGroups(cfg)
        const defaultRoute = str(cfg.defaultRoute).trim() || 'else'
        lines.push(`    .ifElse(${tsLit(id)}, ${tsLit(groups)}, ${tsLit(defaultRoute)})`)
        break
      }
      case 'VARIABLE_ASSIGN': {
        lines.push(
          `    .variableAssign(${tsLit(id)}, ${tsLit(asRecord(rawCfg.assignments))}${Array.isArray(rawCfg.operations) && rawCfg.operations.length ? `, ${tsLit(rawCfg.operations)}` : ''})`,
        )
        break
      }
      case 'VARIABLE_AGGREGATOR': {
        const cfg = mergedNodeConfig(rawCfg, 'aggregateConfig')
        const opts: Record<string, unknown> = {
          aggregateMode: str(cfg.aggregateMode || cfg.mode).trim() || 'object',
        }
        if (str(cfg.template).trim()) opts.template = cfg.template
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(`    .variableAggregator(${tsLit(id)}, ${tsLit(asList(cfg.items))}, ${tsLit(opts)})`)
        break
      }
      case 'TEMPLATE': {
        const alias = str(rawCfg.outputAlias).trim()
        lines.push(
          `    .template(${tsLit(id)}, ${tsLit(str(rawCfg.template || rawCfg.content))}${alias ? `, ${tsLit({ outputAlias: alias })}` : ''})`,
        )
        break
      }
      case 'CODE': {
        const cfg = mergedNodeConfig(rawCfg, 'codeConfig')
        const opts: Record<string, unknown> = {}
        if (hasEntries(cfg.inputs)) opts.inputs = cfg.inputs
        if (hasEntries(cfg.outputs)) opts.outputs = cfg.outputs
        const timeoutMs = num(cfg.timeoutMs)
        if (timeoutMs !== undefined && timeoutMs > 0) opts.timeoutMs = Math.round(timeoutMs)
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(
          `    .code(${tsLit(id)}, ${tsLit(str(cfg.code))}, ${tsLit(str(cfg.language).trim() || 'javascript')}${Object.keys(opts).length ? `, ${tsLit(opts)}` : ''})`,
        )
        break
      }
      case 'LIST_OPERATOR': {
        const cfg = mergedNodeConfig(rawCfg, 'listConfig')
        const alias = str(cfg.outputAlias).trim()
        lines.push(
          `    .listOperator(${tsLit(id)}, ${tsLit(str(cfg.source || cfg.input) || 'lastOutput')}, ${tsLit(asList(cfg.operations))}${alias ? `, ${tsLit({ outputAlias: alias })}` : ''})`,
        )
        break
      }
      case 'LOOP': {
        const cfg = mergedNodeConfig(rawCfg, 'loopConfig')
        const mode = str(cfg.mode).trim().toUpperCase() === 'WHILE' ? 'WHILE' : 'FOREACH'
        const bodyEntry = str(cfg.bodyEntry).trim()
        const bodyExit = str(cfg.bodyExit).trim() || bodyEntry
        const opts: Record<string, unknown> = {
          mode,
          bodyEntry,
          bodyExit,
          bodyNodeIds: asList(cfg.bodyNodeIds).map((item) => str(item).trim()).filter(Boolean),
        }
        if (mode === 'FOREACH') {
          opts.collection = str(cfg.collection || cfg.itemExpression)
          const parallelism = num(cfg.parallelism)
          if (parallelism !== undefined && parallelism > 1) opts.parallelism = Math.round(parallelism)
          if (str(cfg.errorMode).trim()) opts.errorMode = str(cfg.errorMode).trim()
        } else {
          opts.breakConditions = asList(cfg.breakConditions)
          if (str(cfg.breakLogic).trim()) opts.breakLogic = str(cfg.breakLogic).trim()
          if (Array.isArray(cfg.loopVariables) && cfg.loopVariables.length) opts.loopVariables = cfg.loopVariables
        }
        const maxIter = num(cfg.maxIterations)
        if (maxIter !== undefined) opts.maxIterations = Math.round(maxIter)
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(`    .loop(${tsLit(id)}, ${tsLit(opts)})`)
        break
      }
      case 'PARALLEL': {
        const cfg = mergedNodeConfig(rawCfg, 'parallelConfig')
        if (str(cfg.mode).trim().toUpperCase() === 'DYNAMIC_MAP') {
          const itemsExpr = str(cfg.itemsExpression).trim() || 'params.items'
          const opts: Record<string, unknown> = {
            itemAlias: str(cfg.itemAlias).trim() || 'item',
            indexAlias: str(cfg.indexAlias).trim() || 'index',
            maxItems: Math.round(num(cfg.maxItems) ?? 32),
            maxConcurrency: Math.round(num(cfg.maxConcurrency) ?? 4),
            failureMode: str(cfg.failureMode).trim() || 'FAIL_FAST',
          }
          if (str(cfg.joinNodeId).trim()) opts.joinNodeId = str(cfg.joinNodeId).trim()
          if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
          lines.push(`    .dynamicParallel(${tsLit(id)}, ${tsLit(itemsExpr)}, ${tsLit(opts)})`)
        } else {
          const opts: Record<string, unknown> = {
            maxConcurrency: Math.round(num(cfg.maxConcurrency) ?? 4),
            failureMode: str(cfg.failureMode).trim() || 'FAIL_FAST',
          }
          if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
          lines.push(`    .parallel(${tsLit(id)}, ${tsLit(opts)})`)
        }
        break
      }
      case 'SUB_WORKFLOW': {
        const cfg = mergedNodeConfig(rawCfg, 'subWorkflowConfig')
        const versionId = num(cfg.versionId)
        const opts: Record<string, unknown> = {}
        if (versionId !== undefined && versionId > 0) opts.versionId = Math.round(versionId)
        if (cfg.allowPause === true) opts.allowPause = true
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(
          `    .subWorkflow(${tsLit(id)}, ${tsLit(str(cfg.workflowId))}, ${tsLit(asRecord(cfg.inputs))}${Object.keys(opts).length ? `, ${tsLit(opts)}` : ''})`,
        )
        break
      }
      case 'HUMAN_APPROVAL': {
        const cfg = mergedNodeConfig(rawCfg, 'approvalConfig')
        const approval = resolveApprovalOptions(cfg)
        const opts: Record<string, unknown> = {
          approverMode: approval.approverMode,
        }
        if (approval.approverUsers.length) opts.approverUsers = approval.approverUsers
        if (approval.approverRoles.length) opts.approverRoles = approval.approverRoles
        if (approval.allowRunnerApprove) opts.allowRunnerApprove = true
        if (approval.timeoutSeconds !== undefined) opts.timeoutSeconds = approval.timeoutSeconds
        if (approval.onTimeout) opts.onTimeout = approval.onTimeout
        if (approval.defaultRoute) opts.defaultRoute = approval.defaultRoute
        if (approval.notifyWebhookFormat) opts.notifyWebhookFormat = approval.notifyWebhookFormat
        if (approval.notifyWebhookUrl) opts.notifyWebhookUrl = approval.notifyWebhookUrl
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        let serializedApprovalOpts = tsLit(opts)
        if (approval.hasNotifyWebhookSecret) {
          const optEntries = Object.entries(opts).map(([k, v]) => `${JSON.stringify(k)}:${tsLit(v)}`)
          optEntries.push(`"notifyWebhookSecret":process.env.REACHAI_APPROVAL_WEBHOOK_SECRET ?? ''`)
          serializedApprovalOpts = `{${optEntries.join(',')}}`
          warnings.push(`节点 ${id}（HUMAN_APPROVAL）的 notifyWebhookSecret 已脱敏替换为环境变量 REACHAI_APPROVAL_WEBHOOK_SECRET，请在运行环境中配置该密钥。`)
        }
        lines.push(
          `    .humanApproval(${tsLit(id)}, ${tsLit(str(cfg.title) || '人工确认')}, ${tsLit(str(cfg.prompt) || '{{ lastOutput }}')}, ${serializedApprovalOpts})`,
        )
        break
      }
      case 'INTERACTION': {
        const cfg = mergedNodeConfig(rawCfg, 'interactionConfig')
        const opts: Record<string, unknown> = {}
        if (str(cfg.message).trim()) opts.message = cfg.message
        if (str(cfg.component).trim()) opts.component = str(cfg.component).trim()
        if (Array.isArray(cfg.fields) && cfg.fields.length) opts.fields = cfg.fields
        if (Array.isArray(cfg.options) && cfg.options.length) opts.options = cfg.options
        if (Array.isArray(cfg.actions) && cfg.actions.length) opts.actions = cfg.actions
        if (str(cfg.protectedAction).trim()) opts.protectedAction = str(cfg.protectedAction).trim()
        if (str(cfg.dataExpression).trim()) opts.dataExpression = str(cfg.dataExpression).trim()
        if (hasMeaningfulInteractionBinding(cfg.binding)) opts.binding = asRecord(cfg.binding)
        if (hasEntries(cfg.dataSources)) opts.dataSources = cfg.dataSources
        if (hasEntries(cfg.renderSchema)) opts.renderSchema = cfg.renderSchema
        const behavior = asRecord(cfg.behavior)
        if (typeof behavior.blocking === 'boolean') {
          opts.blocking = behavior.blocking
        } else if (typeof cfg.blocking === 'boolean') {
          opts.blocking = cfg.blocking
        }
        const presentation = asRecord(cfg.presentation)
        const presentationMode = str(presentation.mode || cfg.presentationMode).trim()
        if (presentationMode) opts.presentationMode = presentationMode
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(
          `    .interaction(${tsLit(id)}, ${tsLit(str(cfg.interactionType).trim() || 'PRESENT_OUTPUT')}, ${tsLit(str(cfg.title) || str(rawNode.name) || id)}, ${tsLit(opts)})`,
        )
        break
      }
      case 'PAGE_ACTION': {
        const cfg = mergedNodeConfig(rawCfg, 'pageActionConfig')
        const opts: Record<string, unknown> = {}
        if (str(cfg.pageKey).trim()) opts.pageKey = str(cfg.pageKey).trim()
        if (str(cfg.projectCode).trim()) opts.projectCode = str(cfg.projectCode).trim()
        if (str(cfg.routePattern || cfg.route).trim()) opts.routePattern = str(cfg.routePattern || cfg.route).trim()
        if (str(cfg.title).trim()) opts.title = str(cfg.title).trim()
        if (cfg.confirm !== undefined) opts.confirm = cfg.confirm === true
        const actionArgs = hasEntries(cfg.args) ? asRecord(cfg.args) : asRecord(cfg.inputMapping)
        if (Object.keys(actionArgs).length) opts.args = actionArgs
        if (str(cfg.outputAlias).trim()) opts.outputAlias = cfg.outputAlias
        lines.push(`    .pageAction(${tsLit(id)}, ${tsLit(str(cfg.actionKey).trim())}, ${tsLit(opts)})`)
        break
      }
      case 'FILE_INPUT': {
        const cfg = mergedNodeConfig(rawCfg, 'fileConfig')
        const sourceExpr = str(cfg.sourceExpression || cfg.source || cfg.fileRef).trim() || 'params.file'
        const opts: Record<string, unknown> = {}
        if (str(cfg.outputAlias).trim()) opts.outputAlias = str(cfg.outputAlias).trim()
        for (const [ek, ev] of Object.entries(cfg)) {
          if (INTERNAL_FILE_NODE_KEYS.has(ek) || ev === undefined || ev === null) continue
          opts[ek] = ev
        }
        lines.push(
          `    .fileInput(${tsLit(id)}, ${tsLit(sourceExpr)}${Object.keys(opts).length ? `, ${tsLit(opts)}` : ''})`,
        )
        break
      }
      case 'FILE_OUTPUT': {
        const cfg = mergedNodeConfig(rawCfg, 'fileConfig')
        const fileName = str(cfg.fileName || cfg.fileNameExpression).trim() || 'report.txt'
        const sourceExpr = str(cfg.sourceExpression || cfg.contentExpression || cfg.source).trim() || 'lastOutput'
        const opts: Record<string, unknown> = {}
        if (str(cfg.outputAlias).trim()) opts.outputAlias = str(cfg.outputAlias).trim()
        for (const [ek, ev] of Object.entries(cfg)) {
          if (INTERNAL_FILE_NODE_KEYS.has(ek) || ev === undefined || ev === null) continue
          opts[ek] = ev
        }
        lines.push(
          `    .fileOutput(${tsLit(id)}, ${tsLit(fileName)}, ${tsLit(sourceExpr)}${Object.keys(opts).length ? `, ${tsLit(opts)}` : ''})`,
        )
        break
      }
      case 'ANSWER': {
        const cfg = mergedNodeConfig(rawCfg, 'answerConfig')
        const tpl = str(cfg.template || cfg.answer || cfg.content) || '{{ lastOutput }}'
        lines.push(
          `    .answer(${tsLit(id)}, ${tsLit(tpl)}${cfg.continueAfterAnswer ? ', true' : (cfg.directAnswer ? ', false, true' : '')})`,
        )
        if (str(cfg.outputAlias).trim()) {
          lines.push(`    .outputAlias(${tsLit(str(cfg.outputAlias).trim())})`)
        }
        break
      }
      default: {
        warnings.push(`节点 ${id}（${type}）暂无专用 TypeScript DSL 方法，已通过公开 .node(...) 保留节点语义。`)
        lines.push(`    .node(${tsLit(id)}, ${tsLit(type)}, ${tsLit(rawCfg)})`)
        break
      }
    }

    const tsNodeName = str(rawNode.name).trim()
    const tsNodeDesc = str(rawNode.description).trim()
    const tsRetry = asRecord(rawNode.retry)
    const tsErrorPolicy = asRecord(rawNode.errorPolicy)
    if (tsNodeName && tsNodeName !== id) {
      lines.push(`    .nodeName(${tsLit(tsNodeName)})`)
    }
    if (tsNodeDesc) {
      lines.push(`    .nodeDescription(${tsLit(tsNodeDesc)})`)
    }
    if (tsRetry.enabled === true) {
      lines.push(
        `    .retry(${Math.round(num(tsRetry.maxAttempts) ?? 2)}, ${Math.round(num(tsRetry.backoffMs) ?? 500)})`,
      )
    }
    if (Object.keys(tsErrorPolicy).length) {
      const epTimeout = num(tsErrorPolicy.timeoutMs)
      if (epTimeout !== undefined && epTimeout > 0) {
        lines.push(`    .timeoutMs(${Math.round(epTimeout)})`)
      }
      const strategy = str(tsErrorPolicy.strategy).trim().toUpperCase()
      if (strategy === 'CONTINUE') {
        const defOut = hasEntries(tsErrorPolicy.defaultOutput) ? asRecord(tsErrorPolicy.defaultOutput) : {}
        lines.push(`    .errorContinue(${tsLit(defOut)})`)
      } else if (strategy === 'FALLBACK' && str(tsErrorPolicy.fallbackNodeId).trim()) {
        lines.push(`    .errorFallback(${tsLit(str(tsErrorPolicy.fallbackNodeId).trim())})`)
      }
    }
  }

  for (const edge of asList(spec.edges).map(asRecord)) {
    const from = str(edge.from).trim()
    const to = str(edge.to).trim()
    if (!from || !to) continue
    const cond = str(edge.condition || 'always').trim()
    if (edge.allowLoop === true) {
      const maxTrav = Math.max(1, Math.min(32, Math.round(num(edge.maxTraversals) ?? 5)))
      lines.push(`    .cyclicEdge(${tsLit(from)}, ${tsLit(to)}, ${tsLit(cond || 'always')}, ${maxTrav})`)
    } else if (cond.startsWith('route:')) {
      lines.push(`    .onRoute(${tsLit(from)}, ${tsLit(cond.slice(6))}, ${tsLit(to)})`)
    } else if (cond && cond !== 'always') {
      lines.push(`    .edge(${tsLit(from)}, ${tsLit(to)}, ${tsLit(cond)})`)
    } else {
      lines.push(`    .edge(${tsLit(from)}, ${tsLit(to)})`)
    }
  }

  if (spec.entryNodeId) {
    lines.push(`    .entry(${tsLit(spec.entryNodeId)})`)
  }
  if (Array.isArray(spec.exitNodeIds) && spec.exitNodeIds.length) {
    lines.push(`    .exits(${spec.exitNodeIds.map(tsLit).join(', ')})`)
  }
  lines.push('}')

  const sampleInputs = resolveSampleInputs(spec, schemaFields)

  const clientSnippet = [
    "import { ReachWorkflowClient } from '@reachai/node-sdk';",
    '',
    'const client = new ReachWorkflowClient({',
    "  registryUrl: 'https://reachai.example.com',",
    "  projectCode: 'your-project-code',",
    "  appKey: 'your-app-key',",
    "  appSecret: 'your-app-secret',",
    '});',
    '',
    `const result = await client.run(${tsLit(slug)}, ${tsLit(sampleInputs)}, {`,
    "  idempotencyKey: 'req-001',",
    "  businessKey: 'ORD-2026-001',",
    "  callbackUrl: 'https://erp.example.com/webhooks/reachai',",
    "  webhookFormat: 'dingtalk',",
    '});',
    'console.log(result.status, result.answer);',
    'const trace = await client.getTrace(result.executionId);',
    'console.log(trace.resourceSpans);',
  ].join('\n')

  const tsWarningHeader = warnings.length
    ? `// 导出提示：\n${warnings.map((w) => `// - ${w}`).join('\n')}\n\n`
    : ''

  return {
    fileName: `${slug.replace(/_/g, '-')}.workflow.ts`,
    definitionSource: `${tsWarningHeader}${lines.join('\n')}`,
    clientSnippet,
    warnings,
  }
}
