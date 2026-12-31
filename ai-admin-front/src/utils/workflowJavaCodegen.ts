import { actionInputs } from './studio/values'
import { variableAssignmentFields } from './studio/fromGraphNode'
import { graphLoopConfig, graphParallelConfig } from './studio/defaults'
import { workflowInputSchema, workflowMediaOptions, workflowSdkExport } from './workflowSdkExport'

/**
 * Generates idiomatic, Java 8 compatible ReachAI SDK (`ReachGraph.workflow(...)`) source code
 * and a matching `ReachWorkflowClient` invocation snippet from any ReachAI GraphSpec v2 JSON.
 */

export interface JavaWorkflowCodegenInput {
  code?: string | null
  name?: string | null
  description?: string | null
  defaultModelInstanceId?: string | null
  graphSpec: Record<string, unknown> | string
}

export interface JavaWorkflowCodegenResult {
  className: string
  methodName: string
  workflowCode: string
  javaSource: string
  clientSnippet: string
  warnings: string[]
}

interface RawNode {
  id?: string
  type?: string
  name?: string
  description?: string
  ref?: {
    kind?: string
    name?: string
    qualifiedName?: string
  } | null
  retry?: {
    enabled?: boolean
    maxAttempts?: number
    backoffMs?: number
  } | null
  errorPolicy?: {
    strategy?: string
    fallbackNodeId?: string
    defaultOutput?: Record<string, unknown> | null
    timeoutMs?: number
  } | null
  config?: Record<string, unknown> | null
}

interface RawEdge {
  from?: string
  to?: string
  condition?: string
  sourceHandle?: string
  allowLoop?: boolean
  maxTraversals?: number
}

function asRecord(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : {}
}

function asList(value: unknown): unknown[] {
  return Array.isArray(value) ? value : []
}

function str(value: unknown): string {
  if (typeof value === 'string') return value
  if (typeof value === 'number' || typeof value === 'boolean') return String(value)
  return ''
}

function num(value: unknown): number | null {
  if (typeof value === 'number' && Number.isFinite(value)) return value
  if (typeof value === 'string' && value.trim() !== '') {
    const parsed = Number(value)
    if (Number.isFinite(parsed)) return parsed
  }
  return null
}

function javaString(value: string): string {
  const escaped = value
    .replace(/\\/g, '\\\\')
    .replace(/"/g, '\\"')
    .replace(/\r/g, '\\r')
    .replace(/\n/g, '\\n')
    .replace(/\t/g, '\\t')
  return `"${escaped}"`
}

function javaValue(value: unknown): string {
  if (value === null || value === undefined) return 'null'
  if (typeof value === 'string') return javaString(value)
  if (typeof value === 'boolean') return value ? 'Boolean.TRUE' : 'Boolean.FALSE'
  if (typeof value === 'number') {
    if (!Number.isFinite(value) || (Number.isInteger(value) && !Number.isSafeInteger(value))) {
      throw new Error('Java 导出不支持非有限数或超出 JavaScript 安全整数范围的数值：' + value)
    }
    if (Number.isInteger(value)) {
      return value > 2147483647 || value < -2147483648
        ? `Long.valueOf(${value}L)`
        : `Integer.valueOf(${value})`
    }
    return `Double.valueOf(${value})`
  }
  if (Array.isArray(value)) {
    if (!value.length) return 'Collections.<Object>emptyList()'
    if (value.length === 1 && value[0] == null) return 'Arrays.<Object>asList((Object) null)'
    return `Arrays.<Object>asList(${value.map((item) => javaValue(item)).join(', ')})`
  }
  if (typeof value === 'object') {
    const entries = Object.entries(value as Record<string, unknown>)
    if (!entries.length) return 'Collections.<String, Object>emptyMap()'
    return `mapOf(${entries.map(([k, v]) => `${javaString(k)}, ${javaValue(v)}`).join(', ')})`
  }
  return javaString(String(value))
}

function toIdentifierParts(raw: string): string[] {
  const parts = String(raw || '')
    .replace(/[^A-Za-z0-9]+/g, ' ')
    .trim()
    .split(/\s+/)
    .filter(Boolean)
  return parts.length ? parts : ['reach', 'workflow']
}

function toPascalCase(raw: string): string {
  const joined = toIdentifierParts(raw)
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1).toLowerCase())
    .join('')
  return /^[0-9]/.test(joined) ? `Workflow${joined}` : joined
}

function toCamelCase(raw: string): string {
  const pascal = toPascalCase(raw)
  return pascal.charAt(0).toLowerCase() + pascal.slice(1)
}

const INTERNAL_NODE_CONFIG_KEYS = new Set([
  'configVersion',
  'inputMapping',
  'outputAlias',
  'needsConfiguration',
  'placeholderReason',
  'marketRef',
  'description',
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

export function generateJavaReachGraphCode(input: JavaWorkflowCodegenInput): JavaWorkflowCodegenResult {
  const warnings: string[] = []
  let spec: Record<string, unknown>
  if (typeof input.graphSpec === 'string') {
    try {
      spec = asRecord(JSON.parse(input.graphSpec || '{}'))
    } catch {
      throw new Error('GraphSpec JSON 无法解析，无法生成 Java 代码')
    }
  } else {
    spec = asRecord(input.graphSpec)
  }

  const workflowCode = str(input.code).trim() || 'custom-workflow'
  const workflowName = str(input.name).trim() || workflowCode
  const workflowDescription = str(input.description).trim()
  const baseClass = toPascalCase(workflowCode)
  const className = baseClass.endsWith('WorkflowConfiguration')
    ? baseClass
    : `${baseClass}WorkflowConfiguration`
  const methodName = `${toCamelCase(workflowCode)}Workflow`

  const resources = workflowSdkExport(asList(spec.nodes).map(asRecord), str(input.defaultModelInstanceId).trim(), warnings)
  const nodes = resources.nodes as RawNode[]
  const edges = asList(spec.edges).map((item) => asRecord(item) as RawEdge)
  const env = asRecord(spec.env)
  const entryNodeId = str(spec.entryNodeId).trim()
  const exitNodeIds = asList(spec.exitNodeIds).map((item) => str(item).trim()).filter(Boolean)

  let needsMapHelper = false
  let needsArraysImport = false
  let needsCollectionsImport = false
  let hasApproval = false
  const startFields: Array<{ name: string; type: string }> = []

  const markJavaValueImports = (val: unknown) => {
    if (Array.isArray(val)) {
      if (val.length) needsArraysImport = true
      else needsCollectionsImport = true
      val.forEach(markJavaValueImports)
    } else if (val && typeof val === 'object') {
      const entries = Object.entries(val as Record<string, unknown>)
      if (entries.length) needsMapHelper = true
      else needsCollectionsImport = true
      entries.forEach(([, v]) => markJavaValueImports(v))
    }
  }

  const lines: string[] = []
  const push = (line: string) => lines.push(line)

  push(`        return ReachGraph.workflow(${javaString(workflowCode)})`)
  push('                .revision(1L) // 修改声明后请递增修订号')
  if (workflowName && workflowName !== workflowCode) {
    push(`                .name(${javaString(workflowName)})`)
  }
  if (workflowDescription) {
    push(`                .description(${javaString(workflowDescription)})`)
  }
  if (resources.defaultModel) {
    push(`                .modelInstanceId(${javaString(resources.defaultModel)})`)
  }
  const inputSchema = workflowInputSchema(spec.inputSchema)
  if (inputSchema) {
    markJavaValueImports(inputSchema)
    push(`                .inputSchema(${javaValue(inputSchema)})`)
  }

  for (const [k, v] of Object.entries(env)) {
    markJavaValueImports(v)
    push(`                .env(${javaString(k)}, ${javaValue(v)})`)
  }

  for (const cv of asList(spec.conversationVariables).map(asRecord)) {
    const cvName = str(cv.name).trim()
    if (!cvName) continue
    const cvType = str(cv.type).trim() || 'string'
    const cvDesc = str(cv.description).trim()
    const hasDef = cv.defaultValue !== undefined && cv.defaultValue !== null && cv.defaultValue !== ''
    if (hasDef) {
      markJavaValueImports(cv.defaultValue)
      if (cvDesc) {
        push(`                .conversationVar(${javaString(cvName)}, ${javaString(cvType)}, ${javaValue(cv.defaultValue)}, ${javaString(cvDesc)})`)
      } else {
        push(`                .conversationVar(${javaString(cvName)}, ${javaString(cvType)}, ${javaValue(cv.defaultValue)})`)
      }
    } else if (cvDesc) {
      push(`                .conversationVar(${javaString(cvName)}, ${javaString(cvType)}, null, ${javaString(cvDesc)})`)
    } else {
      push(`                .conversationVar(${javaString(cvName)}, ${javaString(cvType)})`)
    }
  }

  const stateReducers = asRecord(asRecord(spec.stateSchema).reducers)
  for (const [field, strategy] of Object.entries(stateReducers)) {
    const cleanField = str(field).trim()
    const cleanStrategy = str(strategy).trim().toLowerCase()
    if (!cleanField || !cleanStrategy) continue
    push(`                .stateReducer(${javaString(cleanField)}, ${javaString(cleanStrategy)})`)
  }

  for (const node of nodes) {
    const id = str(node.id).trim()
    const type = str(node.type).trim().toUpperCase()
    if (!id || !type) continue
    const rawConfig = asRecord(node.config)
    const nodeName = str(node.name).trim()
    const nodeDesc = str(node.description).trim()
    let alias = str(rawConfig.outputAlias).trim()
    let handledOutputAlias = false

    function emitCustomNode() {
      push('                .customNode(' + javaString(id) + ', ' + javaString(type) + ')')
      for (const [key, value] of Object.entries(rawConfig)) {
        if (INTERNAL_NODE_CONFIG_KEYS.has(key) || value == null) continue
        markJavaValueImports(value)
        push('                .config(' + javaString(key) + ', ' + javaValue(value) + ')')
      }
    }

    switch (type) {
      case 'USER_INPUT': {
        const cfg = rawConfig
        push(`                .userInput(${javaString(id)})`)
        const fields = asList(cfg.fields)
        // inputField() synthesizes source and omits options. Preserve the full node contract.
        if (fields.length) {
          markJavaValueImports(fields)
          push(`                .config("fields", ${javaValue(fields)})`)
        }
        for (const field of fields.map(asRecord)) {
          const name = str(field.name || field.key).trim()
          if (name) startFields.push({ name, type: str(field.type).trim() || 'string' })
        }
        handledOutputAlias = str(cfg.outputAlias).trim() === 'params'
        break
      }
      case 'LLM': {
        const cfg = rawConfig
        push(`                .llm(${javaString(id)})`)
        const modelId = str(cfg.modelInstanceId).trim()
        if (modelId && (modelId !== resources.defaultModel || cfg.modelOperation)) {
          push(`                .nodeModel(${javaString(modelId)})`)
        }
        for (const key of workflowMediaOptions(cfg)) {
          markJavaValueImports(cfg[key])
          push(`                .config(${javaString(key)}, ${javaValue(cfg[key])})`)
        }
        const outputSchema = asList(cfg.outputSchema).map(asRecord)
        const structured = cfg.structuredOutput === true || str(cfg.outputFormat).toLowerCase() === 'json' || outputSchema.length > 0
        const hasNestedOutputSchema = outputSchema.some((field) => (
          (Array.isArray(field.properties) && field.properties.length > 0)
          || Boolean(str(field.itemType).trim())
          || (Array.isArray(field.itemProperties) && field.itemProperties.length > 0)
        ))
        if (outputSchema.length) {
          if (hasNestedOutputSchema) {
            markJavaValueImports(outputSchema)
            push(`                .outputSchema(${javaValue(outputSchema)})`)
          } else {
            for (const field of outputSchema) {
              const fname = str(field.name).trim()
              if (!fname) continue
              push(`                .outputSchemaField(${javaString(fname)}, ${javaString(str(field.type).trim() || 'string')}, ${field.required === true}, ${javaString(str(field.description).trim())})`)
            }
          }
        } else if (structured) {
          push(`                .structuredOutput(true)`)
        }
        if (structured) {
          push(`                .strictJsonSchema(${cfg.strictJsonSchema !== false})`)
        }
        if (cfg.schemaRepairRetries !== undefined && cfg.schemaRepairRetries !== null) {
          const repairRetries = num(cfg.schemaRepairRetries)
          if (repairRetries !== null) {
            push(`                .schemaRepairRetries(${Math.max(0, Math.min(2, Math.round(repairRetries)))})`)
          }
        }
        if (cfg.memoryEnabled === true) {
          const memoryWin = num(cfg.memoryWindowSize)
          if (memoryWin !== null) {
            push(`                .memory(true, ${Math.max(1, Math.min(20, Math.round(memoryWin)))})`)
          } else {
            push(`                .memory(true)`)
          }
        }
        const promptMode = str(cfg.promptTemplateMode).trim()
        if (promptMode) {
          push(`                .promptTemplateMode(${javaString(promptMode)})`)
        }
        const messages = asList(cfg.messages).filter(
          (item) => Boolean(item) && typeof item === 'object' && !Array.isArray(item),
        )
        if (messages.length) {
          markJavaValueImports(messages)
          push(`                .messages(${javaValue(messages)})`)
        }
        for (const ctxVar of asList(cfg.contextVariables).map((item) => str(item).trim()).filter(Boolean)) {
          push(`                .contextVariable(${javaString(ctxVar)})`)
        }
        if (cfg.visionEnabled === true) {
          const visionInputs = asList(cfg.visionInputs).map((item) => str(item).trim()).filter(Boolean)
          push(`                .vision(${visionInputs.map(javaString).join(', ')})`)
        }
        const agentTools = asList(cfg.agentTools).map((item) => str(item).trim()).filter(Boolean)
        if (agentTools.length > 0) {
          const maxIter = typeof cfg.maxToolIterations === 'number' ? cfg.maxToolIterations : 4
          push(`                .agentTools(${maxIter}, ${agentTools.map(javaString).join(', ')})`)
        }
        const modelParams = asRecord(cfg.modelParams)
        for (const [pk, pv] of Object.entries(modelParams)) {
          if (pv === undefined || pv === null || pv === '') continue
          markJavaValueImports(pv)
          push(`                .modelParam(${javaString(pk)}, ${javaValue(pv)})`)
        }
        break
      }
      case 'KNOWLEDGE_RETRIEVAL': {
        const cfg = rawConfig
        const codes = asList(cfg.knowledgeBaseCodes).map((item) => str(item).trim()).filter(Boolean)
        const firstKb = codes[0] || 'TODO_KB_ALIAS'
        const query = str(cfg.query).trim() || 'input.message'
        push(`                .retrieve(${javaString(id)}, ${javaString(firstKb)}, ${javaString(query)})`)
        for (const extraKb of codes.slice(1)) {
          push(`                .knowledgeBase(${javaString(extraKb)})`)
        }
        const topK = num(cfg.topK)
        if (topK !== null) push(`                .topK(${Math.round(topK)})`)
        const threshold = num(cfg.similarityThreshold)
        if (threshold !== null) push(`                .similarityThreshold(${threshold})`)
        if (str(cfg.searchMode).trim()) push(`                .searchMode(${javaString(str(cfg.searchMode).trim())})`)
        if (typeof cfg.rerankEnabled === 'boolean') push(`                .rerankEnabled(${cfg.rerankEnabled})`)
        push(`                .evidencePolicy(${javaString(str(cfg.evidencePolicy).trim() || 'REQUIRED')})`)
        const metadataFilters = asList(cfg.metadataFilters).map(asRecord).filter((item) => str(item.field).trim())
        if (metadataFilters.length) {
          markJavaValueImports(metadataFilters)
          push(`                .metadataFilters(${javaValue(metadataFilters)})`)
          if (str(cfg.metadataFilterLogic).trim()) {
            push(`                .metadataFilterLogic(${javaString(str(cfg.metadataFilterLogic).trim().toUpperCase())})`)
          }
        }
        const ctxWindow = num(cfg.contextWindowChunks)
        if (ctxWindow !== null && ctxWindow > 0) {
          push(`                .contextWindowChunks(${Math.min(3, Math.round(ctxWindow))})`)
        }
        if (cfg.queryRewriteEnabled === true) {
          const rewriteModel = str(cfg.queryRewriteModelInstanceId).trim()
          const maxRewrites = num(cfg.maxRewriteQueries)
          if (rewriteModel || maxRewrites !== null) {
            push(
              `                .queryRewrite(true, ${rewriteModel ? javaString(rewriteModel) : 'null'}, ${
                maxRewrites !== null ? `Integer.valueOf(${Math.max(1, Math.min(4, Math.round(maxRewrites)))})` : 'null'
              })`,
            )
          } else {
            push('                .queryRewrite(true)')
          }
        }
        break
      }
      case 'KNOWLEDGE_WRITE': {
        const cfg = rawConfig
        const kbCode = str(cfg.knowledgeBaseCode).trim() || 'TODO_KB_CODE'
        const titleExpr = str(cfg.titleExpression)
        const contentExpr = str(cfg.contentExpression) || 'lastOutput'
        push(`                .knowledgeWrite(${javaString(id)}, ${javaString(kbCode)}, ${javaString(titleExpr)}, ${javaString(contentExpr)})`)
        break
      }
      case 'TOOL': {
        const cfg = rawConfig
        const qualifiedName = str(node.ref?.qualifiedName).trim()
        const methodNameRef = str(node.ref?.name).trim()
        if (qualifiedName) {
          push(`                .tool(${javaString(id)})`)
          push(`                .qualifiedName(${javaString(qualifiedName)})`)
        } else if (methodNameRef) {
          push(`                .projectMethod(${javaString(id)}, ${javaString(methodNameRef)})`)
        } else {
          push(`                .tool(${javaString(id)})`)
          warnings.push(`节点 ${id}（TOOL）未绑定 qualifiedName，请补全业务方法或 API 引用。`)
        }
        const mapping = actionInputs(cfg)
        markJavaValueImports(mapping)
        push('                .config("inputMapping", ' + javaValue(mapping) + ')')
        break
      }
      case 'IF_ELSE': {
        const cfg = rawConfig
        push(`                .ifElse(${javaString(id)})`)
        const groups = asList(cfg.conditionGroups).map(asRecord)
        for (const group of groups) {
          const gid = str(group.id).trim()
          if (!gid) continue
          const label = str(group.label).trim() || gid
          const logic = str(group.logic).trim().toUpperCase() || 'AND'
          const conds = asList(group.conditions).map(asRecord)
          if (conds.length === 1 && logic === 'AND' && label === gid) {
            const c = conds[0]
            if (c.right !== undefined && c.right !== null && c.right !== '') {
              markJavaValueImports(c.right)
              push(`                .when(${javaString(gid)}, ${javaString(str(c.left))}, ${javaString(str(c.operator))}, ${javaValue(c.right)})`)
            } else {
              push(`                .when(${javaString(gid)}, ${javaString(str(c.left))}, ${javaString(str(c.operator))})`)
            }
          } else {
            needsArraysImport = true
            const condCalls = conds.map((c) => {
              if (c.right !== undefined && c.right !== null && c.right !== '') {
                markJavaValueImports(c.right)
                return `ReachGraph.cond(${javaString(str(c.left))}, ${javaString(str(c.operator))}, ${javaValue(c.right)})`
              }
              return `ReachGraph.cond(${javaString(str(c.left))}, ${javaString(str(c.operator))})`
            })
            push(`                .whenGroup(${javaString(gid)}, ${javaString(label)}, ${javaString(logic)}, Arrays.asList(${condCalls.join(', ')}))`)
          }
        }
        const defaultRoute = str(cfg.defaultRoute).trim()
        if (defaultRoute && defaultRoute !== 'else') {
          push(`                .defaultRoute(${javaString(defaultRoute)})`)
        }
        break
      }
      case 'INTENT_CLASSIFIER': {
        const cfg = rawConfig
        push(`                .intentClassifier(${javaString(id)}, ${javaString(str(cfg.strategy).trim() || 'KEYWORD')}, ${javaString(str(cfg.inputExpression).trim() || 'input')})`)
        const modelId = str(cfg.modelInstanceId).trim()
        if (modelId && modelId !== resources.defaultModel) {
          push(`                .nodeModel(${javaString(modelId)})`)
        }
        for (const cls of asList(cfg.classes).map(asRecord)) {
          const cid = str(cls.id).trim()
          if (!cid) continue
          const kws = asList(cls.keywords).map((k) => str(k).trim()).filter(Boolean)
          const kwArgs = kws.length ? `, ${kws.map(javaString).join(', ')}` : ''
          push(`                .intentClass(${javaString(cid)}, ${javaString(str(cls.label).trim() || cid)}, ${javaString(str(cls.description).trim())}${kwArgs})`)
        }
        const conf = num(cfg.confidenceThreshold)
        if (conf !== null) push(`                .confidenceThreshold(${conf})`)
        if (str(cfg.llmPrompt).trim()) push(`                .llmPrompt(${javaString(str(cfg.llmPrompt))})`)
        const defaultRoute = str(cfg.defaultRoute).trim()
        if (defaultRoute && defaultRoute !== 'else') push(`                .defaultRoute(${javaString(defaultRoute)})`)
        break
      }
      case 'PARAMETER_EXTRACT': {
        const cfg = rawConfig
        const mode = str(cfg.extractMode)
        push(`                .parameterExtract(${javaString(id)}, ${javaString(mode)}, ${javaString(str(cfg.inputExpression).trim() || 'input')})`)
        const paramModelId = str(cfg.modelInstanceId).trim()
        if (paramModelId) {
          push(`                .nodeModel(${javaString(paramModelId)})`)
        }
        if (str(cfg.systemPrompt).trim()) push(`                .systemPrompt(${javaString(str(cfg.systemPrompt))})`)
        if (str(cfg.userPrompt).trim()) push(`                .userPrompt(${javaString(str(cfg.userPrompt))})`)
        const cleanedModelParams: Record<string, unknown> = {}
        for (const [pk, pv] of Object.entries(asRecord(cfg.modelParams))) {
          if (pv !== undefined && pv !== null && pv !== '') cleanedModelParams[pk] = pv
        }
        if (Object.keys(cleanedModelParams).length) {
          markJavaValueImports(cleanedModelParams)
          push(`                .config("modelParams", ${javaValue(cleanedModelParams)})`)
        }
        for (const field of asList(cfg.fields).map(asRecord)) {
          const fname = str(field.name).trim()
          if (!fname) continue
          const source = str(field.source).trim()
          const desc = str(field.description).trim()
          const defVal = field.defaultValue
          if (source || (defVal !== undefined && defVal !== null && defVal !== '')) {
            markJavaValueImports(defVal)
            push(`                .extractField(${javaString(fname)}, ${javaString(str(field.type).trim() || 'string')}, ${field.required === true}, ${source ? javaString(source) : 'null'}, ${javaString(desc)}, ${defVal !== undefined && defVal !== null && defVal !== '' ? javaValue(defVal) : 'null'})`)
          } else {
            push(`                .extractField(${javaString(fname)}, ${javaString(str(field.type).trim() || 'string')}, ${field.required === true}, ${javaString(desc)})`)
          }
        }
        break
      }
      case 'VARIABLE_ASSIGN': {
        const fields = variableAssignmentFields(rawConfig)
        push(`                .variableAssign(${javaString(id)})`)
        if (fields.assignments) {
          for (const [target, value] of Object.entries(fields.assignments)) {
            markJavaValueImports(value)
            push(`                .assign(${javaString(target)}, ${javaValue(value)})`)
          }
          break
        }
        for (const { target, operator, value } of fields.operations) {
          markJavaValueImports(value)
          const operand = value === undefined ? '' : `, ${javaValue(value)}`
          push(`                .assignOp(${javaString(target)}, ${javaString(operator)}${operand})`)
        }
        break
      }
      case 'TEMPLATE': {
        const tpl = str(rawConfig.template) || '{{ lastOutput }}'
        push(`                .template(${javaString(id)}, ${javaString(tpl)})`)
        break
      }
      case 'VARIABLE_AGGREGATOR': {
        const cfg = rawConfig
        const mode = str(cfg.aggregateMode).trim() || 'object'
        push(`                .variableAggregator(${javaString(id)}, ${javaString(mode)})`)
        for (const item of asList(cfg.items).map(asRecord)) {
          const src = str(item.source || item.expression).trim()
          if (!src) continue
          push(`                .aggregateItem(${javaString(str(item.name).trim())}, ${javaString(src)})`)
        }
        if (str(cfg.template).trim()) push(`                .template(${javaString(str(cfg.template))})`)
        break
      }
      case 'HTTP_REQUEST': {
        const cfg = rawConfig
        if (cfg.httpConfig) {
          markJavaValueImports(cfg.httpConfig)
          push(`                .customNode(${javaString(id)}, "HTTP_REQUEST")`)
          push(`                .config("httpConfig", ${javaValue(cfg.httpConfig)})`)
          break
        }
        push(`                .httpRequest(${javaString(id)}, ${javaString(str(cfg.method).trim() || 'GET')}, ${javaString(str(cfg.url).trim() || 'https://example.com')})`)
        for (const [hk, hv] of Object.entries(asRecord(cfg.headers))) {
          push(`                .header(${javaString(hk)}, ${javaString(str(hv))})`)
        }
        for (const [qk, qv] of Object.entries(asRecord(cfg.queryParams))) {
          push(`                .queryParam(${javaString(qk)}, ${javaString(str(qv))})`)
        }
        const bodyType = str(cfg.bodyType).trim().toLowerCase()
        if (bodyType && bodyType !== 'none') {
          push(`                .body(${javaString(bodyType)}, ${javaString(str(cfg.body))})`)
        }
        if (str(cfg.credentialRef).trim()) push(`                .credentialRef(${javaString(str(cfg.credentialRef).trim())})`)
        const timeout = num(cfg.timeoutMs)
        if (timeout !== null) push(`                .httpTimeoutMs(${Math.round(timeout)})`)
        if (cfg.retryAllowNonIdempotent === true) push(`                .retryAllowNonIdempotent(true)`)
        break
      }
      case 'CODE': {
        const cfg = rawConfig
        if (cfg.executionMode === 'MANAGED' || cfg.executionMode === 'SANDBOX') {
          emitCustomNode()
          break
        }
        const lang = str(cfg.language).trim().toLowerCase()
        const isPython = lang === 'python' || lang === 'python3' || lang === 'py'
        if (lang === 'expression') {
          push(`                .codeExpression(${javaString(id)})`)
        } else {
          const defaultCode = isPython ? 'def main(inputs):\n    return {}' : 'function main(inputs) { return {}; }'
          push(`                .code(${javaString(id)}, ${javaString(str(cfg.code) || defaultCode)})`)
          if (isPython) {
            push(`                .language("python")`)
          }
          for (const [ik, iv] of Object.entries(asRecord(cfg.inputs))) {
            push(`                .codeInput(${javaString(ik)}, ${javaString(str(iv))})`)
          }
          const timeout = num(cfg.timeoutMs)
          if (timeout !== null) push(`                .codeTimeoutMs(${Math.round(timeout)})`)
        }
        if (cfg.executionMode === 'LIGHT') push('                .config("executionMode", "LIGHT")')
        if (cfg.pluginProcess === true) push('                .config("pluginProcess", true)')
        for (const [ok, ov] of Object.entries(asRecord(cfg.outputs))) {
          push(`                .codeOutput(${javaString(ok)}, ${javaString(str(ov))})`)
        }
        break
      }
      case 'LIST_OPERATOR': {
        const cfg = rawConfig
        push(`                .listOperator(${javaString(id)}, ${javaString(str(cfg.source).trim() || 'lastOutput')})`)
        for (const op of asList(cfg.operations).map(asRecord)) {
          const opType = str(op.type).trim().toLowerCase()
          if (opType === 'filter') {
            const conds = asList(op.conditions).map(asRecord)
            const logic = str(op.logic).trim().toUpperCase() || 'AND'
            if (conds.length === 1 && logic === 'AND') {
              const c = conds[0]
              markJavaValueImports(c.right)
              push(`                .listFilter(${javaString(str(c.left))}, ${javaString(str(c.operator))}, ${javaValue(c.right)})`)
            } else if (conds.length > 0) {
              needsArraysImport = true
              const calls = conds.map((c) => {
                markJavaValueImports(c.right)
                return `ReachGraph.cond(${javaString(str(c.left))}, ${javaString(str(c.operator))}, ${javaValue(c.right)})`
              })
              push(`                .listFilter(${javaString(logic)}, Arrays.asList(${calls.join(', ')}))`)
            }
          } else if (opType === 'sort') {
            push(`                .listSort(${op.field ? javaString(str(op.field)) : 'null'}, ${javaString(str(op.order).trim() || 'asc')})`)
          } else if (opType === 'unique') {
            push(op.field ? `                .listUnique(${javaString(str(op.field))})` : `                .listUnique()`)
          } else if (opType === 'limit') {
            push(`                .listLimit(${Math.round(num(op.count) ?? 10)})`)
          } else if (opType === 'offset') {
            push(`                .listOffset(${Math.round(num(op.count) ?? 0)})`)
          } else if (opType === 'pluck' && str(op.field).trim()) {
            push(`                .listPluck(${javaString(str(op.field).trim())})`)
          }
        }
        break
      }
      case 'LOOP': {
        const cfg = graphLoopConfig(rawConfig)
        alias = cfg.outputAlias
        const mode = str(cfg.mode).trim().toUpperCase() || 'FOREACH'
        const bodyEntry = str(cfg.bodyEntry).trim() || 'body_entry'
        const bodyExit = str(cfg.bodyExit).trim() || bodyEntry
        const bodyNodeIds = asList(cfg.bodyNodeIds).map((item) => str(item).trim()).filter(Boolean)
        const bodyArgs = bodyNodeIds.length ? `, ${bodyNodeIds.map(javaString).join(', ')}` : ''
        if (mode === 'WHILE') {
          push(`                .loopWhile(${javaString(id)}, ${javaString(bodyEntry)}, ${javaString(bodyExit)}${bodyArgs})`)
          if (str(cfg.breakLogic).trim()) push(`                .breakLogic(${javaString(str(cfg.breakLogic).trim())})`)
          for (const bc of asList(cfg.breakConditions).map(asRecord)) {
            markJavaValueImports(bc.right)
            push(`                .breakCondition(${javaString(str(bc.left))}, ${javaString(str(bc.operator))}, ${javaValue(bc.right)})`)
          }
          for (const lv of asList(cfg.loopVariables).map(asRecord)) {
            if (!str(lv.name).trim()) continue
            markJavaValueImports(lv.value)
            push(`                .loopVariable(${javaString(str(lv.name).trim())}, ${javaValue(lv.value)})`)
          }
        } else {
          push(`                .loopForEach(${javaString(id)}, ${javaString(str(cfg.collection).trim() || 'params.items')}, ${javaString(bodyEntry)}, ${javaString(bodyExit)}${bodyArgs})`)
          const parallelism = num(cfg.parallelism)
          if (parallelism !== null && parallelism > 1) push(`                .parallelism(${Math.round(parallelism)})`)
          if (str(cfg.errorMode).trim() && str(cfg.errorMode).trim().toUpperCase() !== 'TERMINATE') {
            push(`                .loopErrorMode(${javaString(str(cfg.errorMode).trim())})`)
          }
        }
        if (str(cfg.itemAlias).trim() && str(cfg.itemAlias).trim() !== 'item') push(`                .itemAlias(${javaString(str(cfg.itemAlias).trim())})`)
        if (str(cfg.indexAlias).trim() && str(cfg.indexAlias).trim() !== 'index') push(`                .indexAlias(${javaString(str(cfg.indexAlias).trim())})`)
        if (str(cfg.bodyOutput).trim() && str(cfg.bodyOutput).trim() !== 'lastOutput') push(`                .bodyOutput(${javaString(str(cfg.bodyOutput).trim())})`)
        const maxIter = num(cfg.maxIterations)
        if (maxIter !== null) push(`                .maxIterations(${Math.round(maxIter)})`)
        break
      }
      case 'PARALLEL': {
        const cfg = graphParallelConfig(rawConfig)
        if (str(cfg.mode).trim().toUpperCase() === 'DYNAMIC_MAP') {
          const itemsExpr = str(cfg.itemsExpression).trim() || 'params.items'
          const itemAlias = str(cfg.itemAlias).trim() || 'item'
          const indexAlias = str(cfg.indexAlias).trim() || 'index'
          const maxItems = Math.round(num(cfg.maxItems) ?? 32)
          const maxConcurrency = Math.round(num(cfg.maxConcurrency) ?? 4)
          const joinNodeId = str(cfg.joinNodeId).trim()
          push(`                .dynamicParallel(${javaString(id)}, ${javaString(itemsExpr)}, ${javaString(itemAlias)}, ${javaString(indexAlias)}, ${maxItems}, ${maxConcurrency}, ${joinNodeId ? javaString(joinNodeId) : 'null'})`)
          if (str(cfg.failureMode).trim().toUpperCase() === 'CONTINUE') {
            push(`                .config("failureMode", "CONTINUE")`)
          }
        } else {
          push(`                .parallel(${javaString(id)}, ${Math.round(num(cfg.maxConcurrency) ?? 4)}, ${javaString(str(cfg.failureMode).trim() || 'FAIL_FAST')})`)
        }
        break
      }
      case 'SUB_WORKFLOW': {
        const cfg = rawConfig
        push(`                .subWorkflow(${javaString(id)}, ${javaString(str(cfg.workflowId).trim())}, ${cfg.versionId}L)`)
        if (cfg.allowPause === true) {
          push('                .subWorkflowAllowPause(true)')
        }
        if (cfg.inputs) {
          markJavaValueImports(cfg.inputs)
          push('                .config("inputs", ' + javaValue(cfg.inputs) + ')')
        }
        break
      }
      case 'HUMAN_APPROVAL': {
        hasApproval = true
        const cfg = rawConfig
        push(`                .humanApproval(${javaString(id)}, ${javaString(str(cfg.title).trim() || nodeName || '人工确认')}, ${javaString(str(cfg.prompt).trim() || '请确认是否继续执行')})`)
        const timeoutSec = num(cfg.timeoutSeconds)
        if (timeoutSec !== null) push(`                .timeoutSeconds(${Math.round(timeoutSec)}L)`)
        const usernames = asList(cfg.approverUsers)
          .map((item) => (item && typeof item === 'object' ? str((item as Record<string, unknown>).username).trim() : str(item).trim()))
          .filter(Boolean)
        const roleCodes = asList(cfg.approverRoles)
          .map((item) => str(item).trim())
          .filter(Boolean)
        push(`                .approverMode(${javaString(str(cfg.approverMode))})`)
        if (usernames.length) push(`                .approverUsers(${usernames.map(javaString).join(', ')})`)
        if (roleCodes.length) push(`                .approverRoles(${roleCodes.map(javaString).join(', ')})`)
        if (cfg.allowRunnerApprove === true) push(`                .allowRunnerApprove(true)`)
        const onTimeout = str(cfg.onTimeout).trim()
        if (onTimeout && onTimeout !== 'fail') push(`                .onTimeout(${javaString(onTimeout)})`)
        const approvalDefaultRoute = str(cfg.defaultRoute).trim()
        if (approvalDefaultRoute) push(`                .defaultRoute(${javaString(approvalDefaultRoute)})`)
        const notifyFmt = str(cfg.notifyWebhookFormat).trim()
        const notifyUrl = str(cfg.notifyWebhookUrl).trim()
        if (notifyFmt) push(`                .notifyWebhookFormat(${javaString(notifyFmt)})`)
        if (notifyUrl) push(`                .notifyWebhookUrl(${javaString(notifyUrl)})`)
        if (str(cfg.notifyWebhookSecret).trim()) {
          push(`                .notifyWebhookSecret(System.getenv("REACHAI_APPROVAL_WEBHOOK_SECRET"))`)
          warnings.push(`节点 ${id}（HUMAN_APPROVAL）的 notifyWebhookSecret 已脱敏替换为环境变量 REACHAI_APPROVAL_WEBHOOK_SECRET，请在运行环境中配置该密钥。`)
        }
        break
      }
      case 'INTERACTION': {
        const cfg = rawConfig
        push(`                .interaction(${javaString(id)}, ${javaString(str(cfg.interactionType).trim() || 'COLLECT_INPUT')}, ${javaString(str(cfg.title).trim() || nodeName || id)})`)
        if (str(cfg.message).trim()) push(`                .interactionMessage(${javaString(str(cfg.message))})`)
        if (str(cfg.dataExpression).trim()) push(`                .interactionData(${javaString(str(cfg.dataExpression).trim())})`)
        if (str(cfg.component).trim()) push(`                .interactionComponent(${javaString(str(cfg.component).trim())})`)
        for (const field of asList(cfg.fields).map(asRecord)) {
          const fname = str(field.name || field.key).trim()
          if (!fname) continue
          const ftype = str(field.type).trim() || 'string'
          const freq = field.required === true
          const fdesc = str(field.description || field.label).trim()
          push(`                .interactionField(${javaString(fname)}, ${javaString(ftype)}, ${freq}, ${javaString(fdesc)})`)
        }
        for (const opt of asList(cfg.options)) {
          if (opt && typeof opt === 'object' && !Array.isArray(opt)) {
            const rec = opt as Record<string, unknown>
            const val = str(rec.value || rec.id || rec.label).trim()
            if (!val) continue
            const lbl = str(rec.label || rec.value || val).trim()
            const route = str(rec.route).trim()
            if (route) {
              push(`                .interactionOption(${javaString(val)}, ${javaString(lbl)}, ${javaString(route)})`)
            } else {
              push(`                .interactionOption(${javaString(val)}, ${javaString(lbl)})`)
            }
          } else if (str(opt).trim()) {
            const val = str(opt).trim()
            push(`                .interactionOption(${javaString(val)}, ${javaString(val)})`)
          }
        }
        const actions = asList(cfg.actions).filter(
          (item) => Boolean(item) && typeof item === 'object' && !Array.isArray(item),
        )
        if (actions.length) {
          markJavaValueImports(actions)
          push(`                .interactionActions(${javaValue(actions)})`)
        }
        if (str(cfg.protectedAction).trim()) {
          push(`                .interactionProtectedAction(${javaString(str(cfg.protectedAction).trim())})`)
        }
        if (hasMeaningfulInteractionBinding(cfg.binding)) {
          const binding = asRecord(cfg.binding)
          markJavaValueImports(binding)
          push(`                .interactionBinding(${javaValue(binding)})`)
        }
        const dataSources = asRecord(cfg.dataSources)
        if (Object.keys(dataSources).length) {
          markJavaValueImports(dataSources)
          push(`                .interactionDataSources(${javaValue(dataSources)})`)
        }
        const behavior = asRecord(cfg.behavior)
        if (behavior.blocking !== undefined) push(`                .interactionBlocking(${behavior.blocking === true})`)
        const presentation = asRecord(cfg.presentation)
        if (str(presentation.mode).trim()) push(`                .interactionPresentationMode(${javaString(str(presentation.mode).trim())})`)
        const renderSchema = asRecord(cfg.renderSchema)
        if (Object.keys(renderSchema).length) {
          markJavaValueImports(renderSchema)
          push(`                .renderSchema(${javaValue(renderSchema)})`)
        }
        break
      }
      case 'MCP_CALL': {
        const cfg = rawConfig
        const serverUrl = str(cfg.serverUrl).trim() || str(cfg.serverRef).trim() || 'https://mcp.example.com/mcp'
        const toolName = str(cfg.toolName).trim() || 'TODO_MCP_TOOL'
        push(`                .mcpCall(${javaString(id)}, ${javaString(serverUrl)}, ${javaString(toolName)})`)
        if (str(cfg.serverRef).trim()) {
          push(`                .serverRef(${javaString(str(cfg.serverRef).trim())})`)
        }
        if (str(cfg.credentialRef).trim()) {
          push(`                .credentialRef(${javaString(str(cfg.credentialRef).trim())})`)
        }
        const timeout = num(cfg.timeoutMs)
        if (timeout !== null) push(`                .mcpTimeoutMs(${Math.round(timeout)})`)
        for (const [hk, hv] of Object.entries(asRecord(cfg.headers))) {
          push(`                .header(${javaString(hk)}, ${javaString(str(hv))})`)
        }
        for (const [key, value] of Object.entries(asRecord(cfg.inputMapping))) {
          markJavaValueImports(value)
          push('                .mcpInput(' + javaString(key) + ', ' + javaValue(value) + ')')
        }
        if (cfg.retryAllowNonIdempotent === true) {
          push(`                .retryAllowNonIdempotent(true)`)
        }
        break
      }
      case 'PAGE_ACTION': {
        const cfg = rawConfig
        const pageKey = str(cfg.pageKey).trim()
        const actionKey = str(cfg.actionKey).trim() || 'TODO_ACTION_KEY'
        if (pageKey) {
          push(`                .pageAction(${javaString(id)}, ${javaString(pageKey)}, ${javaString(actionKey)})`)
        } else {
          push(`                .pageAction(${javaString(id)}, ${javaString(actionKey)})`)
        }
        if (str(cfg.projectCode).trim()) push(`                .projectCode(${javaString(str(cfg.projectCode).trim())})`)
        if (str(cfg.routePattern).trim()) push(`                .routePattern(${javaString(str(cfg.routePattern).trim())})`)
        if (str(cfg.title).trim()) push(`                .actionTitle(${javaString(str(cfg.title).trim())})`)
        if (cfg.confirm !== undefined) push(`                .confirm(${cfg.confirm === true})`)
        const mapping = actionInputs(cfg)
        markJavaValueImports(mapping)
        push('                .config("inputMapping", ' + javaValue(mapping) + ')')
        break
      }
      case 'ANSWER': {
        const cfg = rawConfig
        const tpl = str(cfg.template)
        push(`                .answer(${javaString(id)}, ${javaString(tpl)})`)
        if (cfg.directAnswer === true) push(`                .directAnswer(true)`)
        if (cfg.continueAfterAnswer === true) push(`                .continueAfterAnswer(true)`)
        break
      }
      case 'FILE_INPUT': {
        const cfg = rawConfig
        const sourceExpr = str(cfg.sourceExpression).trim() || 'params.file'
        push(`                .fileInput(${javaString(id)}, ${javaString(sourceExpr)})`)
        for (const [ek, ev] of Object.entries(cfg)) {
          if (
            INTERNAL_NODE_CONFIG_KEYS.has(ek)
            || ek === 'fileConfig'
            || ek === 'sourceExpression'
            || ev === undefined
            || ev === null
          ) {
            continue
          }
          markJavaValueImports(ev)
          push(`                .config(${javaString(ek)}, ${javaValue(ev)})`)
        }
        break
      }
      case 'FILE_OUTPUT': {
        const cfg = rawConfig
        const fileName = str(cfg.fileName).trim() || 'report.txt'
        const sourceExpr = str(cfg.sourceExpression).trim() || 'lastOutput'
        push(`                .fileOutput(${javaString(id)}, ${javaString(fileName)}, ${javaString(sourceExpr)})`)
        for (const [ek, ev] of Object.entries(cfg)) {
          if (
            INTERNAL_NODE_CONFIG_KEYS.has(ek)
            || ek === 'fileConfig'
            || ek === 'fileName'
            || ek === 'sourceExpression'
            || ev === undefined
            || ev === null
          ) {
            continue
          }
          markJavaValueImports(ev)
          push(`                .config(${javaString(ek)}, ${javaValue(ev)})`)
        }
        break
      }
      case 'DOCUMENT_EXTRACT': {
        const cfg = rawConfig
        push(`                .documentExtract(${javaString(id)}, ${javaString(str(cfg.sourceExpression).trim() || 'lastOutput')}, ${javaString(str(cfg.format).trim() || 'text')})`)
        for (const field of asList(cfg.fields).map(asRecord)) {
          const fname = str(field.name).trim()
          if (!fname) continue
          push(`                .extractDocField(${javaString(fname)}, ${javaString(str(field.type).trim() || 'string')}, ${str(field.source).trim() ? javaString(str(field.source).trim()) : 'null'})`)
        }
        const maxChars = num(cfg.maxChars)
        if (maxChars !== null && maxChars > 0) {
          push(`                .maxChars(${Math.round(maxChars)})`)
        }
        break
      }
      case 'SKILL':
        emitCustomNode()
        break
      default: {
        warnings.push(`节点 ${id}（${type}）暂无专用 DSL 方法，已通过 customNode 保留节点与配置语义。`)
        emitCustomNode()
        break
      }
    }

    if (nodeName && nodeName !== id) push(`                .nodeName(${javaString(nodeName)})`)
    if (nodeDesc) push(`                .nodeDescription(${javaString(nodeDesc)})`)
    if (alias && !handledOutputAlias && !(type === 'LOOP' && alias === `${id}_results`)) {
      push(`                .outputAlias(${javaString(alias)})`)
    }
    if (node.retry?.enabled) {
      push(`                .retry(${Math.round(num(node.retry.maxAttempts) ?? 2)}, ${Math.round(num(node.retry.backoffMs) ?? 500)}L)`)
    }
    if (node.errorPolicy) {
      const epTimeout = num(node.errorPolicy.timeoutMs)
      if (epTimeout !== null) push(`                .timeoutMs(${Math.round(epTimeout)}L)`)
      const strategy = str(node.errorPolicy.strategy).trim().toUpperCase()
      if (strategy === 'CONTINUE') {
        const defOut = node.errorPolicy.defaultOutput
        markJavaValueImports(defOut || {})
        push(`                .errorContinue(${defOut ? javaValue(defOut) : 'Collections.<String, Object>emptyMap()'})`)
      } else if (strategy === 'FALLBACK' && str(node.errorPolicy.fallbackNodeId).trim()) {
        push(`                .errorFallback(${javaString(str(node.errorPolicy.fallbackNodeId).trim())})`)
      }
    }
  }

  for (const edge of edges) {
    const from = str(edge.from).trim()
    const to = str(edge.to).trim()
    if (!from || !to) continue
    const cond = str(edge.condition).trim() || 'always'
    if (edge.allowLoop === true) {
      const maxTrav = Math.max(1, Math.min(32, Math.round(num(edge.maxTraversals) ?? 5)))
      push(`                .cyclicEdge(${javaString(from)}, ${javaString(to)}, ${javaString(cond)}, ${maxTrav})`)
    } else if (cond === 'always') {
      push(`                .edge(${javaString(from)}, ${javaString(to)})`)
    } else if (cond === 'error') {
      push(`                .errorEdge(${javaString(from)}, ${javaString(to)})`)
    } else if (cond === 'else' || cond === 'route:else') {
      push(`                .elseEdge(${javaString(from)}, ${javaString(to)})`)
    } else if (cond.startsWith('route:')) {
      push(`                .routeEdge(${javaString(from)}, ${javaString(cond.slice('route:'.length))}, ${javaString(to)})`)
    } else {
      push(`                .edge(${javaString(from)}, ${javaString(to)}, ${javaString(cond)})`)
    }
  }

  if (entryNodeId) {
    push(`                .entry(${javaString(entryNodeId)})`)
  }
  if (exitNodeIds.length) {
    push(`                .exit(${exitNodeIds.map(javaString).join(', ')})`)
  }
  push('                .build();')

  const imports: string[] = [
    'import com.enterprise.ai.reach.sdk.graph.ReachAgentGraph;',
    'import com.enterprise.ai.reach.sdk.graph.ReachGraph;',
    'import org.springframework.context.annotation.Bean;',
    'import org.springframework.context.annotation.Configuration;',
  ]
  if (needsArraysImport) imports.push('import java.util.Arrays;')
  if (needsCollectionsImport) imports.push('import java.util.Collections;')
  if (needsMapHelper) {
    imports.push('import java.util.LinkedHashMap;')
    imports.push('import java.util.Map;')
  }

  const helperBlock = needsMapHelper
    ? `
    private static Map<String, Object> mapOf(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }`
    : ''

  const warningHeader = warnings.length
    ? `// 导出提示：\n${warnings.map((w) => `// - ${w}`).join('\n')}\n\n`
    : ''

  const javaSource = `${warningHeader}${imports.join('\n')}

@Configuration
public class ${className} {

    @Bean
    public ReachAgentGraph ${methodName}() {
${lines.join('\n')}
    }${helperBlock}
}
`

  const sampleInputs = startFields.length
    ? startFields.map((f) => {
        const sample = f.type === 'number' ? '100' : f.type === 'boolean' ? 'Boolean.TRUE' : javaString(`sample-${f.name}`)
        return `inputs.put(${javaString(f.name)}, ${sample});`
      }).join('\n')
    : `inputs.put("message", "请执行工作流");`

  const approvalSnippet = hasApproval
    ? '// 等待状态可能需要用户输入。仅在授权审批人明确作出决定后，才在审批回调中恢复对应的人工确认任务。'
    : ''

  const clientSnippet = `// 在业务 Service 中直接注入 Spring Boot Starter 自动装配的 ReachWorkflowClient：
// @Autowired private ReachWorkflowClient reachWorkflowClient;

Map<String, Object> inputs = new LinkedHashMap<String, Object>();
${sampleInputs}

// 同步运行（自动走项目级 HMAC 签名与治理）
ReachWorkflowClient.WorkflowExecutionResult result = reachWorkflowClient.run(${javaString(workflowCode)}, inputs);
String answer = result.getAnswer();
${approvalSnippet}

// 如需流式事件，改用 ReachWorkflowClient.stream 发起这一次执行。
`

  return {
    className,
    methodName,
    workflowCode,
    javaSource,
    clientSnippet,
    warnings,
  }
}
