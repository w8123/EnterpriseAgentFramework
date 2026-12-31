import type { WorkflowConversationVariable } from '@/types/agent'
import type {
  CanvasNodeData,
  CanvasNodeKind,
  FieldType,
  ListOperation,
  StudioCondition,
  StudioConditionGroup,
  StudioFieldSchema,
  VariableAssignOperation,
  VariableAssignOperator,
} from '@/types/studio'
import {
  DraftGraph,
  answerData,
  asList,
  asRecord,
  conditionOperator,
  llmData,
  placeholderTool,
  routeId,
  slugFrom,
  str,
  type ForeignImportResult,
} from './shared'

/**
 * Converts a Dify app DSL (the YAML from 「导出 DSL」, already parsed) into a ReachAI draft.
 * Every Dify node maps onto an existing ReachAI node type; what has no counterpart becomes an unbound
 * tool placeholder so the shape of the flow is kept.
 */

interface DifyNode {
  id: string
  type: string
  title: string
  data: Record<string, unknown>
  x: number
  y: number
  parent: string
}

interface DifyEdge {
  source: string
  target: string
  sourceHandle: string
}

/** How later nodes read a converted node's outputs. */
type OutputRef = (rest: string[]) => string

const SKIPPED = new Set(['iteration-start', 'loop-start', 'loop-end', ''])

const SYS_VARS: Record<string, string> = {
  query: 'input.message',
  files: 'input.files',
  user_id: 'sys.userId',
  conversation_id: 'sys.conversationId',
  dialogue_count: 'sys.dialogueCount',
  app_id: 'sys.appId',
  workflow_id: 'sys.workflowId',
  workflow_run_id: 'sys.runId',
}

export function isDifyDsl(value: unknown): boolean {
  const root = asRecord(value)
  const graph = asRecord(asRecord(root.workflow).graph)
  if (Array.isArray(graph.nodes)) return true
  return root.kind === 'app' && !!root.app
}

export function convertDifyDsl(value: unknown): ForeignImportResult {
  const root = asRecord(value)
  const app = asRecord(root.app)
  const mode = str(app.mode)
  if (mode && !['workflow', 'advanced-chat'].includes(mode)) {
    throw new Error(`这是 Dify 的「${mode === 'agent-chat' ? 'Agent' : mode === 'completion' ? '文本生成' : '聊天助手'}」应用，没有工作流图。只有「工作流」和「Chatflow」能导入；这类应用可以在「添加 API」里按 Dify 应用接入后直接调用。`)
  }
  const graph = asRecord(asRecord(root.workflow).graph)
  const rawNodes = asList(graph.nodes).map(asRecord)
  if (!rawNodes.length) throw new Error('Dify 文件里没有工作流节点')

  const positions = new Map<string, { x: number; y: number }>()
  for (const raw of rawNodes) {
    const position = asRecord(raw.position)
    positions.set(str(raw.id), { x: Number(position.x) || 0, y: Number(position.y) || 0 })
  }
  const allParsedNodes: DifyNode[] = rawNodes.map((raw) => {
    const data = asRecord(raw.data)
    const id = str(raw.id)
    const parent = str(raw.parentId) || str(data.iteration_id) || str(data.loop_id)
    const own = positions.get(id) || { x: 0, y: 0 }
    const parentPos = parent ? positions.get(parent) : undefined
    const rawType = str(raw.type)
    return {
      id,
      type: rawType === 'custom-note' ? 'custom-note' : (str(data.type) || rawType),
      title: str(data.title) || str(data.type) || id,
      data: {
        ...data,
        __rawWidth: Number(raw.width) || Number(data.width) || undefined,
        __rawHeight: Number(raw.height) || Number(data.height) || undefined,
      },
      // Children of an iteration/loop are positioned relative to it.
      x: own.x + (parentPos && parent !== id ? parentPos.x : 0),
      y: own.y + (parentPos && parent !== id ? parentPos.y + 80 : 0),
      parent: parent === id ? '' : parent,
    }
  }).filter((node) => node.id)
  const noteNodes = allParsedNodes.filter((node) => node.type === 'custom-note')
  const nodes: DifyNode[] = allParsedNodes.filter((node) => node.type !== 'custom-note')
  const edges: DifyEdge[] = asList(graph.edges).map(asRecord).map((edge) => ({
    source: str(edge.source),
    target: str(edge.target),
    sourceHandle: str(edge.sourceHandle) || 'source',
  }))

  const draft = new DraftGraph()
  for (const noteNode of noteNodes) {
    const text = extractDifyNoteText(noteNode.data.text) || str(noteNode.data.title)
    const theme = str(noteNode.data.theme).toLowerCase()
    const color = theme === 'blue' || theme === 'cyan'
      ? 'blue'
      : theme === 'green'
        ? 'green'
        : theme === 'pink' || theme === 'red' || theme === 'rose'
          ? 'rose'
          : theme === 'violet' || theme === 'purple' || theme === 'indigo'
            ? 'purple'
            : 'yellow'
    draft.addCanvasNote({
      id: noteNode.id,
      x: noteNode.x,
      y: noteNode.y,
      text,
      color,
      width: Number(noteNode.data.__rawWidth) || undefined,
      height: Number(noteNode.data.__rawHeight) || undefined,
    })
  }
  const workflowObj = asRecord(root.workflow)
  const skippedSecrets: string[] = []
  for (const rawEnv of asList(workflowObj.environment_variables).map(asRecord)) {
    const envName = str(rawEnv.name).trim()
    if (!envName) continue
    const envType = str(rawEnv.value_type).toLowerCase()
    if (envType === 'secret') {
      skippedSecrets.push(envName)
      continue
    }
    if (rawEnv.value !== undefined) draft.env[envName] = rawEnv.value
  }
  const seenConvVars = new Set<string>()
  for (const rawConv of asList(workflowObj.conversation_variables).map(asRecord)) {
    const convName = str(rawConv.name).trim()
    if (!convName || seenConvVars.has(convName)) continue
    const rawType = str(rawConv.value_type || rawConv.type).trim().toLowerCase()
    if (rawType === 'secret') {
      skippedSecrets.push(convName)
      continue
    }
    seenConvVars.add(convName)
    const convType: WorkflowConversationVariable['type'] = rawType === 'integer'
      ? 'integer'
      : rawType === 'number'
        ? 'number'
        : rawType === 'boolean' || rawType === 'bool'
          ? 'boolean'
          : rawType === 'object'
            ? 'object'
            : rawType.startsWith('array')
              ? 'array'
              : 'string'
    const defaultValue = coerceDifyConversationDefault(rawConv.value, convType)
    const desc = str(rawConv.description).trim()
    draft.conversationVariables.push({
      name: convName,
      type: convType,
      ...(defaultValue !== undefined ? { defaultValue } : {}),
      ...(desc ? { description: desc } : {}),
    })
  }
  if (skippedSecrets.length) {
    draft.remarks.push(`未导入 ${skippedSecrets.length} 个密钥型环境变量（${skippedSecrets.join('、')}），请在目标环境凭据或环境变量中重新配置。`)
  }
  const ids = new Map<string, string>()
  const refs = new Map<string, OutputRef>()
  const startIds = new Set<string>()
  const loopItem = new Map<string, { item: string; index: string }>()
  const byId = new Map(nodes.map((node) => [node.id, node]))

  for (const node of nodes) {
    if (SKIPPED.has(node.type)) continue
    ids.set(node.id, draft.uniqueId(node.id, node.type.replace(/-/g, '_')))
  }
  const hasOutgoing = new Set<string>()
  for (const edge of edges) {
    if (ids.has(edge.source) && ids.has(edge.target)) {
      hasOutgoing.add(edge.source)
    }
  }
  // Output references are known before any node is converted, so forward references (rare) still resolve.
  for (const node of nodes) {
    const id = ids.get(node.id)
    if (!id) continue
    if (node.type === 'start') startIds.add(node.id)
    refs.set(node.id, outputRef(node, id))
    if (node.type === 'iteration') loopItem.set(node.id, { item: 'item', index: 'index' })
  }

  function outputRef(node: DifyNode, id: string): OutputRef {
    const base = `nodeOutput.${id}`
    const tail = (rest: string[]) => (rest.length ? `${base}.${rest.join('.')}` : base)
    switch (node.type) {
      case 'llm':
      case 'knowledge-retrieval':
      case 'template-transform':
      case 'question-classifier':
      case 'document-extractor':
      case 'agent':
        return (rest) => (!rest.length || ['text', 'result', 'output', 'class_name'].includes(rest[0]) ? base
          : rest[0] === 'structured_output' ? tail(rest.slice(1)) : tail(rest))
      case 'http-request':
        return (rest) => {
          if (rest[0] === 'status_code') return `${base}.statusCode`
          if (rest[0] === 'headers') return tail(['headers', ...rest.slice(1)])
          return `${base}.body`
        }
      case 'iteration':
        return () => `var.${id}_results`
      case 'loop':
        return (rest) => (rest.length ? `var.${rest.join('.')}` : base)
      case 'list-operator':
        return (rest) => (rest[0] === 'first_record' ? `${base}.first` : rest[0] === 'last_record' ? `${base}.last` : `${base}.items`)
      case 'parameter-extractor':
        return (rest) => (!rest.length || rest[0].startsWith('__') ? base : tail(rest))
      case 'variable-aggregator':
      case 'variable-assigner': {
        const advanced = asRecord(node.data.advanced_settings)
        const isGrouped = advanced.group_enabled === true && asList(advanced.groups).length > 0
        if (!isGrouped) {
          return (rest) => (!rest.length || rest[0] === 'output' ? base : tail(rest))
        }
        return (rest) => (!rest.length ? `${base}.output` : `${base}.${rest.join('.')}`)
      }
      default:
        return tail
    }
  }

  function refPath(selector: unknown): string {
    const parts = asList(selector).map(str).filter(Boolean)
    if (!parts.length) return ''
    const [head, ...rest] = parts
    if (head === 'sys') return SYS_VARS[rest[0]] || `sys.${rest.join('.')}`
    if (head === 'env') return `env.${rest.join('.')}`
    if (head === 'conversation') return rest.length ? `conversation.${rest.join('.')}` : 'conversation'
    if (startIds.has(head)) return rest.length ? `params.${rest.join('.')}` : 'params'
    const loop = loopItem.get(head)
    if (loop && (rest[0] === 'item' || rest[0] === 'index')) {
      return `var.${rest[0] === 'item' ? loop.item : loop.index}${rest.length > 1 ? `.${rest.slice(1).join('.')}` : ''}`
    }
    const ref = refs.get(head)
    if (ref) return ref(rest)
    return `nodeOutput.${head}${rest.length ? `.${rest.join('.')}` : ''}`
  }

  /** `{{#node.var#}}` → `{{ path }}`; `{{#context#}}` → the LLM's context variable. */
  function text(value: unknown, context = ''): string {
    return str(value).replace(/\{\{#([^#}]+)#\}\}/g, (_all, inner: string) => {
      const trimmed = inner.trim()
      if (trimmed === 'context') return context ? `{{ ${context} }}` : ''
      return `{{ ${refPath(trimmed.split('.'))} }}`
    })
  }

  /** A whole value that is a single reference becomes a bare path; anything else stays a template/literal. */
  function valueExpr(value: unknown): string {
    if (Array.isArray(value)) return refPath(value)
    const raw = str(value).trim()
    const single = raw.match(/^\{\{#([^#}]+)#\}\}$/)
    if (single) return refPath(single[1].trim().split('.'))
    return text(raw)
  }

  for (const node of nodes) {
    const id = ids.get(node.id)
    if (!id) continue
    convert(node, id)
  }

  function add(node: DifyNode, id: string, kind: CanvasNodeKind, data: Partial<CanvasNodeData>) {
    const description = str(node.data.desc)
    draft.add({ id, kind, label: node.title, x: node.x, y: node.y, data: { ...(description ? { description } : {}), ...data } })
    if (node.data.error_strategy === 'default-value') {
      const last = draft.nodes[draft.nodes.length - 1]
      last.data = { ...last.data, errorPolicy: { strategy: 'CONTINUE', defaultOutput: difyDefaultOutput(node) } }
    }
  }

  function convert(node: DifyNode, id: string) {
    const d = node.data
    const from = `Dify ${node.type}`
    switch (node.type) {
      case 'start': {
        const fields: StudioFieldSchema[] = asList(d.variables).map(asRecord).map((item) => {
          const options = asList(item.options).map(str).filter(Boolean)
          const field: StudioFieldSchema = {
            name: str(item.variable) || 'value',
            type: fieldType(str(item.type)),
            required: item.required !== false,
            description: str(item.label) || str(item.variable),
            source: `input.${str(item.variable) || 'value'}`,
          }
          if (options.length) field.options = options.map((option) => ({ label: option, value: option }))
          if (item.default !== undefined && item.default !== null && item.default !== '') field.defaultValue = str(item.default)
          return field
        })
        add(node, id, 'userInput', { userInputConfig: { outputAlias: 'params', fields } } as Partial<CanvasNodeData>)
        draft.note(node.title, from, fields.length ? `开始输入，${fields.length} 个字段` : '开始输入', 'ok')
        return
      }
      case 'end': {
        const outputs = asList(d.outputs).map(asRecord)
        const template = outputs.length === 1
          ? `{{ ${refPath(outputs[0].value_selector)} }}`
          : outputs.map((item) => `${str(item.variable)}：{{ ${refPath(item.value_selector)} }}`).join('\n') || '{{ lastOutput }}'
        add(node, id, 'answer', answerData(template))
        draft.note(node.title, from, '回复（结束输出）', 'ok')
        return
      }
      case 'answer': {
        const isIntermediate = hasOutgoing.has(node.id)
        add(node, id, 'answer', answerData(text(d.answer) || '{{ lastOutput }}', { continueAfterAnswer: isIntermediate }))
        draft.note(node.title, from, isIntermediate ? '回复（中间流式输出，输出后继续执行下游）' : '回复', 'ok')
        return
      }
      case 'llm': {
        const context = asRecord(d.context)
        const contextPath = context.enabled ? refPath(context.variable_selector) : ''
        const prompts = Array.isArray(d.prompt_template) ? asList(d.prompt_template).map(asRecord) : [asRecord(d.prompt_template)]
        const pick = (item: Record<string, unknown>) => text(item.edition_type === 'jinja2' ? item.jinja2_text || item.text : item.text, contextPath)
        const messages = prompts.map(item => ({ role: str(item.role) || 'user', content: pick(item) }))
          .filter(item => item.content)
        if (!messages.some(item => item.role === 'user')) {
          messages.push({ role: 'user', content: contextPath ? '{{ input.message }}\n\n参考资料：{{ ' + contextPath + ' }}' : '{{ input.message }}' })
        }
        const model = asRecord(d.model)
        const params = asRecord(model.completion_params)
        const outputSchema = parseDifyStructuredSchema(d.structured_output)
        const structuredEnabled = d.structured_output_enabled === true || outputSchema.length > 0
        const vision = asRecord(d.vision)
        const visionEnabled = vision.enabled === true
        const visionSelector = refPath(asRecord(vision.configs).variable_selector) || 'input.files'
        add(node, id, 'llm', llmData(messages, {
          json: structuredEnabled,
          structuredOutput: structuredEnabled,
          strictJsonSchema: outputSchema.length > 0 ? true : undefined,
          outputSchema: outputSchema.length ? outputSchema : undefined,
          contextVariables: contextPath ? [contextPath] : undefined,
          visionEnabled,
          visionInputs: visionEnabled ? [visionSelector] : undefined,
          temperature: typeof params.temperature === 'number' ? params.temperature : undefined,
        }))
        const extras: string[] = []
        if (outputSchema.length) extras.push(`已导入 ${outputSchema.length} 个结构化输出字段`)
        if (visionEnabled) extras.push(`已启用视觉输入（${visionSelector}）`)
        if (str(model.name)) extras.push(`原模型 ${str(model.provider).split('/').pop() || ''} ${str(model.name)}，现用工作流默认模型`)
        if (asRecord(d.memory).window || d.memory) extras.push('Dify 的对话记忆没有带过来')
        if (prompts.some((item) => item.edition_type === 'jinja2')) extras.push('Jinja2 提示词请检查')
        const reviewReasons = extras.filter((note) => !note.startsWith('已导入') && !note.startsWith('已启用视觉') && !note.startsWith('原模型'))
        draft.note(node.title, from, `LLM${extras.length ? `（${extras.join('；')}）` : ''}`, reviewReasons.length > 0 ? 'review' : 'ok')
        return
      }
      case 'knowledge-retrieval': {
        const datasets = asList(d.dataset_ids).length
        const multi = asRecord(d.multiple_retrieval_config)
        const topK = Number(multi.top_k) || undefined
        add(node, id, 'knowledge', {
          knowledgeConfig: {
            knowledgeBaseCodes: [],
            query: refPath(d.query_variable_selector) || 'input.message',
            evidencePolicy: 'REQUIRED',
            ...(topK ? { topK: Math.min(20, topK) } : {}),
          },
          needsConfiguration: true,
          placeholderReason: `请选择知识库（原来连了 Dify 的 ${datasets} 个知识库）`,
        } as Partial<CanvasNodeData>)
        draft.note(node.title, from, `知识检索，请连接有证据和无证据分支，并重新选择知识库（原 ${datasets} 个）`, 'todo')
        return
      }
      case 'if-else': {
        const cases = asList(d.cases).map(asRecord)
        const groups: StudioConditionGroup[] = (cases.length ? cases : [{ case_id: 'true', logical_operator: d.logical_operator, conditions: d.conditions }])
          .map((item, index) => ({
            id: routeId(str(item.case_id), `case_${index + 1}`),
            label: cases.length > 1 ? `分支 ${index + 1}` : '是',
            logic: str(item.logical_operator).toLowerCase() === 'or' ? 'OR' : 'AND',
            conditions: asList(item.conditions).map(asRecord).map(condition).filter((c): c is StudioCondition => !!c),
          }))
        add(node, id, 'condition', { conditionConfig: { groups, defaultRoute: 'else' } } as Partial<CanvasNodeData>)
        const total = cases.length ? cases.reduce((sum, item) => sum + asList(item.conditions).length, 0) : asList(d.conditions).length
        const kept = groups.reduce((sum, group) => sum + group.conditions.length, 0)
        draft.note(node.title, from, `条件分支，${groups.length} 个分支${kept < total ? `，有 ${total - kept} 个条件没转过来，请补上` : ''}`, kept < total ? 'review' : 'ok')
        return
      }
      case 'question-classifier': {
        const classes = asList(d.classes).map(asRecord).map((item, index) => ({
          id: routeId(str(item.id), `class_${index + 1}`),
          label: str(item.name) || `分类 ${index + 1}`,
          description: str(item.name),
          keywords: [],
        }))
        add(node, id, 'classifier', {
          classifierConfig: {
            inputExpression: refPath(d.query_variable_selector) || 'input.message',
            strategy: 'LLM',
            classes,
            defaultRoute: classes[classes.length - 1]?.id || 'else',
            confidenceThreshold: 0.5,
            llmPrompt: text(d.instruction || d.instructions),
            modelInstanceId: '',
            modelParams: {},
          },
        } as Partial<CanvasNodeData>)
        draft.note(node.title, from, `问题分类（AI 判断），${classes.length} 类；判断不出时走最后一类`, 'ok')
        return
      }
      case 'parameter-extractor': {
        const fields: StudioFieldSchema[] = asList(d.parameters).map(asRecord).map((item) => {
          const options = asList(item.options).map(str).filter(Boolean)
          return {
            name: str(item.name) || 'value',
            type: fieldType(str(item.type)),
            required: item.required === true,
            description: str(item.description),
            ...(options.length ? { options: options.map((option) => ({ label: option, value: option })) } : {}),
          }
        })
        add(node, id, 'parameter', {
          parameterConfig: {
            mode: 'llm',
            inputExpression: refPath(d.query) || 'input.message',
            systemPrompt: text(d.instruction),
            userPrompt: '',
            modelParams: {},
            fields,
          },
        } as Partial<CanvasNodeData>)
        draft.note(node.title, from, `参数提取（AI），${fields.length} 个字段`, 'ok')
        return
      }
      case 'code': {
        const language = str(d.code_language).toLowerCase()
        const inputs: Record<string, string> = {}
        for (const item of asList(d.variables).map(asRecord)) {
          if (str(item.variable)) inputs[str(item.variable)] = refPath(item.value_selector)
        }
        const outputs: Record<string, string> = {}
        for (const [name, spec] of Object.entries(asRecord(d.outputs))) outputs[name] = str(asRecord(spec).type) || 'string'
        if (!Object.keys(outputs).length) outputs.result = 'string'
        const isPy = language === 'python3' || language === 'python'
        const isJs = language === 'javascript' || language === 'js'
        const targetLang = isPy ? 'python' : 'javascript'
        const code = (isJs || isPy) ? str(d.code) : unsupportedCodeStub(str(d.code), Object.keys(outputs))
        add(node, id, 'code', {
          codeConfig: { language: targetLang, code, inputs, outputs },
          ...(isJs || isPy ? {} : { needsConfiguration: true, placeholderReason: `原来是 ${language || '未知'} 代码，请改写为 JavaScript 或 Python` }),
        } as Partial<CanvasNodeData>)
        draft.note(
          node.title,
          from,
          isPy
            ? '代码（Python 原样保留，在受限沙箱中运行，请试运行确认）'
            : (isJs ? '代码（JavaScript 原样保留，请试运行确认）' : `代码：${language || '未知'} 需要改写`),
          isJs || isPy ? 'review' : 'todo',
        )
        return
      }
      case 'template-transform': {
        const names = new Map<string, string>()
        for (const item of asList(d.variables).map(asRecord)) names.set(str(item.variable), refPath(item.value_selector))
        const source = str(d.template)
        const { converted, hasNativeBlocksOrFilters, hasUnsupportedJinja } = convertDifyJinjaTemplate(source, names)
        add(node, id, 'template', { template: converted } as Partial<CanvasNodeData>)
        const noteText = hasUnsupportedJinja
          ? '模板（含部分未原生支持的 Jinja2 语法，请检查）'
          : hasNativeBlocksOrFilters
            ? '模板（已保留条件/循环与常用过滤器）'
            : '模板'
        draft.note(node.title, from, noteText, hasUnsupportedJinja ? 'review' : 'ok')
        return
      }
      case 'http-request': {
        const body = asRecord(d.body)
        const bodyType = str(body.type)
        const auth = asRecord(d.authorization)
        let bodyText = ''
        if (Array.isArray(body.data)) {
          const items = asList(body.data).map(asRecord)
          if (bodyType === 'json' || bodyType === 'raw-text') bodyText = text(items[0]?.value)
          else bodyText = JSON.stringify(Object.fromEntries(items.map((item) => [str(item.key), valueTemplate(item.value)])), null, 2)
        } else {
          bodyText = text(body.data)
        }
        const timeout = asRecord(d.timeout)
        const httpMethod = (str(d.method) || 'get').toUpperCase()
        const idempotent = ['GET', 'HEAD', 'OPTIONS'].includes(httpMethod)
        add(node, id, 'http', {
          httpConfig: {
            method: httpMethod,
            url: text(d.url),
            queryParams: keyValues(str(d.params), text),
            headers: keyValues(str(d.headers), text),
            bodyType: bodyType === 'none' || !bodyType
              ? 'none'
              : bodyType === 'raw-text'
                ? 'text'
                : bodyType === 'x-www-form-urlencoded'
                  ? 'form-urlencoded'
                  : bodyType === 'form-data'
                    ? 'form-data'
                    : 'json',
            body: bodyText,
            timeoutMs: Math.min(120000, Math.max(1000, (Number(timeout.max_read_timeout) || 30) * 1000)),
            credentialRef: '',
          },
          ...(idempotent ? {} : { retry: { enabled: false, maxAttempts: 1, backoffMs: 800 } }),
        } as Partial<CanvasNodeData>)
        const notes: string[] = []
        if (str(auth.type) && str(auth.type) !== 'no-auth') notes.push('原来带了鉴权，请在节点里选择凭据（密钥没有导入）')
        draft.note(node.title, from, `HTTP 请求${notes.length ? `（${notes.join('；')}）` : ''}`, notes.length ? 'review' : 'ok')
        return
      }
      case 'variable-aggregator':
      case 'variable-assigner': {
        const advanced = asRecord(d.advanced_settings)
        const groups = advanced.group_enabled ? asList(advanced.groups).map(asRecord) : []
        if (groups.length) {
          const inputs: Record<string, string> = {}
          const lines: string[] = []
          const outputs: Record<string, string> = {}
          groups.forEach((group, groupIndex) => {
            const name = routeId(str(group.group_name), `group_${groupIndex + 1}`)
            const keys = asList(group.variables).map((selector, index) => {
              const key = `${name}_${index}`
              inputs[key] = refPath(selector)
              return key
            })
            outputs[name] = 'object'
            lines.push(`    ${name}: { output: first(${JSON.stringify(keys)}) },`)
          })
          const code = coalesceCode(lines.join('\n'))
          add(node, id, 'code', { codeConfig: { language: 'javascript', code, inputs, outputs } } as Partial<CanvasNodeData>)
          draft.note(node.title, from, `变量聚合（多分组模式，用代码节点输出 ${groups.length} 组结果）`, 'ok')
          return
        }
        const items = asList(d.variables)
          .map((selector, index) => ({ name: `v${index}`, source: refPath(selector) }))
          .filter((item) => !!item.source)
        add(node, id, 'aggregate', {
          aggregateConfig: {
            mode: 'first_non_empty',
            items,
          },
        } as Partial<CanvasNodeData>)
        draft.note(node.title, from, '变量聚合（原生首个非空模式）', 'ok')
        return
      }
      case 'assigner': {
        if (d.items !== undefined && !Array.isArray(d.items)) {
          throw new Error(`Dify VARIABLE_ASSIGN「${node.title}」的 items 必须是数组`)
        }
        const items = asList(d.items).map(asRecord)
        if (d.assigned_variable_selector != null
          && (!Array.isArray(d.assigned_variable_selector) || d.assigned_variable_selector.length)) {
          if (items.length) throw new Error(`Dify VARIABLE_ASSIGN「${node.title}」不能同时使用 items 和单个赋值目标`)
          items.push({ variable_selector: d.assigned_variable_selector, operation: d.write_mode,
            input_type: 'variable', value: d.input_variable_selector })
        }
        if (!items.length) throw new Error(`Dify VARIABLE_ASSIGN「${node.title}」缺少赋值操作`)
        // Later writes can read earlier ones even when all operators are set.
        const variableOperations = items.map((item, index): VariableAssignOperation => {
          const field = `Dify VARIABLE_ASSIGN「${node.title}」第 ${index + 1} 项`
          const path = assignSelector(item.variable_selector, field)
          const target = path[0] === 'conversation' ? path.join('.') : path[path.length - 1]
          const operator = mapDifyAssignOperator(item.operation, field)
          if (operator === 'clear') return { target, operator }
          if (item.input_type === 'constant' && item.value !== undefined) {
            return { target, operator, value: parseDifyAssignConstant(item.value, operator, field) }
          }
          if (item.input_type !== undefined && item.input_type !== 'variable') {
            throw new Error(`${field} 的输入类型或值无效`)
          }
          return { target, operator, value: refPath(assignSelector(item.value, field)) }
        })
        // Override the editor's default snapshot assignment when building the draft.
        add(node, id, 'variable', { assignments: undefined, variableOperations })
        const hasConvTarget = variableOperations.some((op) => op.target.startsWith('conversation.'))
        draft.note(
          node.title,
          from,
          `变量赋值（按顺序保留 ${variableOperations.length} 项操作，${hasConvTarget ? '已映射为跨轮次 conversation.对话变量' : '写入流程变量'}）`,
          'ok',
        )
        return
      }
      case 'list-operator': {
        const operations: ListOperation[] = []
        const filter = asRecord(d.filter_by)
        if (filter.enabled) {
          const conditions: StudioCondition[] = []
          for (const item of asList(filter.conditions).map(asRecord)) {
            const operator = conditionOperator(str(item.comparison_operator))
            const key = str(item.key).trim()
            if (operator) conditions.push({ left: key ? `item.${key}` : 'item', operator, right: valueExpr(item.value) })
          }
          if (conditions.length) operations.push({ type: 'filter', logic: 'AND', conditions })
        }
        const order = asRecord(d.order_by)
        if (order.enabled) operations.push({ type: 'sort', field: str(order.key) || undefined, order: str(order.value) === 'desc' ? 'desc' : 'asc' })
        const extract = asRecord(d.extract_by)
        if (extract.enabled) {
          const serial = Math.max(1, Number(extract.serial) || 1)
          operations.push({ type: 'offset', count: serial - 1 }, { type: 'limit', count: 1 })
        }
        const limit = asRecord(d.limit)
        if (limit.enabled) operations.push({ type: 'limit', count: Number(limit.size) || 10 })
        add(node, id, 'listOperator', { listConfig: { source: refPath(d.variable), operations } } as Partial<CanvasNodeData>)
        draft.note(node.title, from, '列表操作', 'ok')
        return
      }
      case 'iteration': {
        const children = nodes.filter((child) => child.parent === node.id && !SKIPPED.has(child.type))
        const bodyIds = children.map((child) => ids.get(child.id)).filter((value): value is string => !!value)
        const startId = str(d.start_node_id)
        const entryEdge = edges.find((edge) => edge.source === startId)
        const entry = (entryEdge && ids.get(entryEdge.target)) || bodyIds[0] || ''
        const exit = children.map((child) => child.id).find((childId) => !edges.some((edge) => edge.source === childId && ids.has(edge.target) && byId.get(edge.target)?.parent === node.id))
        const errorMode = str(d.error_handle_mode)
        add(node, id, 'loop', {
          loopConfig: {
            mode: 'FOREACH',
            collection: refPath(d.iterator_selector),
            itemAlias: 'item',
            indexAlias: 'index',
            outputAlias: `${id}_results`,
            bodyOutput: refPath(d.output_selector) || 'lastOutput',
            maxIterations: 100,
            parallelism: d.is_parallel ? Math.min(4, Math.max(1, Number(d.parallel_nums) || 1)) : 1,
            errorMode: errorMode === 'continue-on-error' ? 'KEEP'
              : errorMode === 'remove-abnormal-output' ? 'SKIP' : 'TERMINATE',
            bodyEntry: entry,
            bodyExit: (exit && ids.get(exit)) || entry,
            bodyNodeIds: bodyIds,
          },
        } as Partial<CanvasNodeData>)
        draft.note(node.title, from, `循环（逐项处理），循环体 ${bodyIds.length} 个节点`, 'ok')
        return
      }
      case 'loop': {
        const children = nodes.filter((child) => child.parent === node.id && !SKIPPED.has(child.type))
        const bodyIds = children.map((child) => ids.get(child.id)).filter((value): value is string => !!value)
        const startId = str(d.start_node_id)
        const entryEdge = edges.find((edge) => edge.source === startId)
        const entry = (entryEdge && ids.get(entryEdge.target)) || bodyIds[0] || ''
        const exit = children.map((child) => child.id).find((childId) => !edges.some((edge) => edge.source === childId && ids.has(edge.target) && byId.get(edge.target)?.parent === node.id))
        const breakConditions = asList(d.break_conditions).map(asRecord).map(condition).filter((c): c is StudioCondition => !!c)
        add(node, id, 'loop', {
          loopConfig: {
            mode: 'WHILE',
            collection: '',
            itemAlias: 'item',
            indexAlias: 'index',
            outputAlias: `${id}_results`,
            bodyOutput: 'lastOutput',
            maxIterations: Math.min(50, Math.max(1, Number(d.loop_count) || 10)),
            breakConditions,
            breakLogic: str(d.logical_operator).toLowerCase() === 'or' ? 'OR' : 'AND',
            loopVariables: asList(d.loop_variables).map(asRecord).map((item) => ({
              name: str(item.label) || 'value',
              value: item.value_type === 'variable' ? refPath(item.value) : str(item.value),
            })),
            bodyEntry: entry,
            bodyExit: (exit && ids.get(exit)) || entry,
            bodyNodeIds: bodyIds,
          },
        } as Partial<CanvasNodeData>)
        draft.note(node.title, from, `循环（直到满足条件），最多 ${Math.min(50, Math.max(1, Number(d.loop_count) || 10))} 轮`, 'review')
        return
      }
      case 'tool': {
        const inputs: Record<string, string> = {}
        for (const [name, spec] of Object.entries(asRecord(d.tool_parameters))) {
          const value = asRecord(spec)
          inputs[name] = value.type === 'variable' ? refPath(value.value) : valueTemplate(value.value)
        }
        const label = `${str(d.provider_name) || str(d.provider_id)} / ${str(d.tool_label) || str(d.tool_name)}`
        add(node, id, 'tool', placeholderTool(`原 Dify 工具「${label}」`, inputs))
        draft.note(node.title, from, `待绑定业务能力（原 Dify 工具 ${label}），入参已保留`, 'todo')
        return
      }
      case 'agent': {
        const params = asRecord(d.agent_parameters)
        const instruction = text(asRecord(params.instruction).value)
        const query = text(asRecord(params.query).value) || '{{ input.message }}'
        add(node, id, 'llm', {
          ...llmData([
            ...(instruction ? [{ role: 'system', content: instruction }] : []),
            { role: 'user', content: query },
          ]),
          needsConfiguration: true,
          placeholderReason: 'Dify Agent 节点改成了普通 LLM；它原来会调用的工具请改用工具节点或业务能力',
        } as Partial<CanvasNodeData>)
        draft.note(node.title, from, 'Agent 改成了 LLM，原来挂的工具需要另接', 'todo')
        return
      }
      case 'document-extractor': {
        const source = refPath(d.variable_selector) || 'input.files'
        add(node, id, 'documentExtract', {
          documentExtractConfig: {
            sourceExpression: source,
            format: 'text',
            fields: [],
          },
        } as Partial<CanvasNodeData>)
        draft.note(node.title, from, `文档抽取（来源 ${source}）`, 'ok')
        return
      }
      default:
        add(node, id, 'tool', placeholderTool(`原 Dify 节点「${node.title}」（${node.type}）`))
        draft.note(node.title, from, `ReachAI 没有对应节点，留了占位`, 'todo')
    }
  }

  function condition(item: Record<string, unknown>): StudioCondition | null {
    const operator = conditionOperator(str(item.comparison_operator))
    const left = refPath(item.variable_selector)
    if (!operator || !left) return null
    const value = item.value
    const out: StudioCondition = { left, operator }
    if (['empty', 'not_empty', 'exists'].includes(operator)) return out
    if (Array.isArray(value)) {
      const head = str(value[0])
      out.right = head === 'sys' || head === 'env' || head === 'conversation' || startIds.has(head) || refs.has(head) ? refPath(value) : value.map(str).join(',')
    } else {
      out.right = valueExpr(value)
    }
    return out
  }

  function valueTemplate(value: unknown): string {
    if (Array.isArray(value)) return `{{ ${refPath(value)} }}`
    return text(value)
  }

  // Edges: skip the iteration/loop start markers (they define the body entry), map handles onto routes.
  for (const edge of edges) {
    const source = byId.get(edge.source)
    const from = ids.get(edge.source)
    const to = ids.get(edge.target)
    if (!source || !from || !to) continue
    const handle = edge.sourceHandle
    let condition = 'always'
    if (handle === 'fail-branch') condition = 'error'
    else if (source.type === 'if-else') condition = handle === 'false' ? 'else' : `route:${routeId(handle, 'true')}`
    else if (source.type === 'question-classifier') condition = `route:${routeId(handle, 'class_1')}`
    draft.connect(from, to, condition)
  }

  const name = str(app.name) || 'Dify 工作流'
  return draft.build({
    name,
    keySlug: slugFrom(name, 'dify-workflow'),
    description: str(app.description),
    source: 'dify',
    sourceLabel: mode === 'advanced-chat' ? 'Dify Chatflow' : 'Dify 工作流',
  })
}

/** Convert Dify's typed fallback outputs into the object shape used by the Runtime node. */
function difyDefaultOutput(node: DifyNode): Record<string, unknown> {
  if (!['code', 'http-request'].includes(node.type) || !Array.isArray(node.data.default_value)) {
    throw new Error(`Dify 节点「${node.title}」的默认值错误处理暂不能安全转换，请先在 Dify 中改为失败分支后再导入。`)
  }
  const entries: Array<[string, unknown]> = []
  const keys = new Set<string>()
  for (const raw of node.data.default_value) {
    const item = asRecord(raw)
    const sourceKey = str(item.key).trim()
    const type = str(item.type).toLowerCase()
    const key = node.type === 'http-request' && sourceKey === 'status_code' ? 'statusCode' : sourceKey
    if (!key || keys.has(key) || !Object.prototype.hasOwnProperty.call(item, 'value')) {
      throw new Error(`Dify 节点「${node.title}」的默认输出不完整或重复，无法安全导入。`)
    }
    keys.add(key)
    let value = item.value
    if (type === 'number' && typeof value === 'string' && value.trim() !== '') value = Number(value)
    if ((type === 'object' || type.startsWith('array[')) && typeof value === 'string') {
      try {
        value = JSON.parse(value)
      } catch {
        throw new Error(`Dify 节点「${node.title}」的默认输出「${sourceKey}」不是有效 JSON。`)
      }
    }
    const arrayElementType = type.match(/^array\[(string|number|object|boolean)\]$/)?.[1]
    const validArray = !!arrayElementType && Array.isArray(value) && value.every((item) => {
      if (arrayElementType === 'object') return item !== null && typeof item === 'object' && !Array.isArray(item)
      if (arrayElementType === 'number') return typeof item === 'number' && Number.isFinite(item)
      return typeof item === arrayElementType
    })
    if (!(type === 'string' && typeof value === 'string'
        || type === 'number' && typeof value === 'number' && Number.isFinite(value)
        || type === 'boolean' && typeof value === 'boolean'
        || type === 'object' && value !== null && typeof value === 'object' && !Array.isArray(value)
        || validArray)) {
      throw new Error(`Dify 节点「${node.title}」的默认输出「${sourceKey}」类型无法安全转换。`)
    }
    entries.push([key, value])
  }
  if (!entries.length) throw new Error(`Dify 节点「${node.title}」没有可转换的默认输出。`)
  return Object.fromEntries(entries)
}

function coerceDifyConversationDefault(raw: unknown, type: WorkflowConversationVariable['type']): unknown {
  if (raw === undefined || raw === null) return undefined
  if (type === 'integer') {
    const n = typeof raw === 'number' ? raw : Number(String(raw).trim())
    return Number.isFinite(n) ? Math.trunc(n) : 0
  }
  if (type === 'number') {
    const n = typeof raw === 'number' ? raw : Number(String(raw).trim())
    return Number.isFinite(n) ? n : 0
  }
  if (type === 'boolean') {
    if (typeof raw === 'boolean') return raw
    return String(raw).trim().toLowerCase() === 'true'
  }
  if (type === 'array') {
    if (Array.isArray(raw)) return raw
    if (typeof raw === 'string' && raw.trim()) {
      try {
        const parsed = JSON.parse(raw)
        if (Array.isArray(parsed)) return parsed
      } catch {
        return []
      }
    }
    return []
  }
  if (type === 'object') {
    if (raw && typeof raw === 'object' && !Array.isArray(raw)) return raw
    if (typeof raw === 'string' && raw.trim()) {
      try {
        const parsed = JSON.parse(raw)
        if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) return parsed
      } catch {
        return {}
      }
    }
    return {}
  }
  return String(raw)
}

function fieldType(type: string): FieldType {
  switch (type) {
    case 'integer': return 'integer'
    case 'number': return 'number'
    case 'checkbox':
    case 'bool':
    case 'boolean': return 'boolean'
    case 'file': return 'file'
    case 'file-list':
    case 'array[string]':
    case 'array[number]':
    case 'array[object]':
    case 'array[boolean]': return 'array'
    case 'object': return 'object'
    default: return 'string'
  }
}

function keyValues(raw: string, convert: (value: string) => string): Record<string, string> {
  const out: Record<string, string> = {}
  for (const line of raw.split('\n')) {
    const at = line.indexOf(':')
    if (at <= 0) continue
    const key = line.slice(0, at).trim()
    if (key) out[key] = convert(line.slice(at + 1).trim())
  }
  return out
}

function coalesceCode(body: string) {
  return `function main(inputs) {
  // 取第一个有值的变量（对应 Dify 变量聚合器）
  function first(keys) {
    for (var i = 0; i < keys.length; i++) {
      var value = inputs[keys[i]]
      if (value !== undefined && value !== null && value !== '') return value
    }
    return null
  }
  return {
${body}
  }
}`
}

function unsupportedCodeStub(code: string, outputs: string[]) {
  const commented = code.split('\n').map((line) => `  // ${line}`).join('\n')
  return `function main(inputs) {
  // TODO：原语言不受支持，请将以下代码改写为 JavaScript 或 Python
${commented}
  return {
${outputs.map((name) => `    ${name}: null,`).join('\n')}
  }
}`
}

const SUPPORTED_TEMPLATE_FILTERS = new Set([
  'default', 'length', 'join', 'upper', 'lower', 'trim', 'json', 'first', 'last', 'truncate',
])

function parseDifyStructuredSchema(raw: unknown): StudioFieldSchema[] {
  const container = asRecord(raw)
  const schema = asRecord(container.schema)
  const effective = Object.keys(schema).length ? schema : container
  const properties = asRecord(effective.properties)
  const requiredSet = new Set(asList(effective.required).map(str).filter(Boolean))
  const fields: StudioFieldSchema[] = []
  for (const [name, propRaw] of Object.entries(properties)) {
    const prop = asRecord(propRaw)
    const propType = str(prop.type).toLowerCase()
    const mappedType = fieldType(propType)
    fields.push({
      name,
      type: mappedType,
      required: requiredSet.has(name),
      description: str(prop.description),
    })
  }
  return fields
}

function assignSelector(value: unknown, field: string): string[] {
  const selector = asList(value).map(part => str(part).trim())
  if (!selector.length || selector.some(part => !part)) throw new Error(`${field} 的变量选择器无效`)
  return selector
}

function mapDifyAssignOperator(raw: unknown, field: string): VariableAssignOperator {
  if (raw === undefined) return 'set'
  const normalized = str(raw).trim().toLowerCase()
  switch (normalized) {
    case 'append': return 'append'
    case 'extend': return 'extend'
    case 'clear': return 'clear'
    case '+=':
    case 'add':
    case 'increment': return 'increment'
    case '-=':
    case 'subtract':
    case 'decrement': return 'decrement'
    case '*=':
    case 'multiply': return 'multiply'
    case '/=':
    case 'divide': return 'divide'
    case 'over-write':
    case 'overwrite':
    case '=':
    case 'set': return 'set'
    default: throw new Error(`${field} 的赋值操作不受支持`)
  }
}

function parseDifyAssignConstant(value: unknown, operator: VariableAssignOperator, field: string): unknown {
  if (['increment', 'decrement', 'multiply', 'divide'].includes(operator)) {
    const numeric = typeof value === 'string' && value.trim() ? Number(value) : value
    if (typeof numeric !== 'number' || !Number.isFinite(numeric)) throw new Error(`${field} 的算术常量必须是有限数字`)
    return numeric
  }
  return value
}

function convertDifyJinjaTemplate(
  source: string,
  names: Map<string, string>,
): { converted: string; hasNativeBlocksOrFilters: boolean; hasUnsupportedJinja: boolean } {
  let hasNativeBlocksOrFilters = false
  let hasUnsupportedJinja = false

  const rewriteVarPath = (expr: string): string =>
    expr.replace(/\b([A-Za-z_][A-Za-z0-9_]*)((?:\.[A-Za-z0-9_]+|\[\d+\])*)/g, (match, name: string, rest: string) => {
      const target = names.get(name)
      return target ? `${target}${rest || ''}` : match
    })

  // Convert {{ expr | filter(arg) }} expressions
  let converted = source.replace(/\{\{([\s\S]*?)\}\}/g, (_all, rawInner: string) => {
    const parts = rawInner.split('|')
    const head = rewriteVarPath(parts[0].trim())
    if (parts.length === 1) {
      return `{{ ${head} }}`
    }
    hasNativeBlocksOrFilters = true
    const rewrittenFilters = parts.slice(1).map((segment) => {
      const trimmed = segment.trim()
      const callMatch = trimmed.match(/^([A-Za-z_][A-Za-z0-9_]*)\s*\((.*)\)$/)
      if (callMatch) {
        const filterName = callMatch[1].toLowerCase()
        if (!SUPPORTED_TEMPLATE_FILTERS.has(filterName)) hasUnsupportedJinja = true
        const arg = callMatch[2].trim()
        return arg ? `${filterName}:${arg}` : filterName
      }
      const colonMatch = trimmed.match(/^([A-Za-z_][A-Za-z0-9_]*)(?::(.*))?$/)
      if (colonMatch) {
        const filterName = colonMatch[1].toLowerCase()
        if (!SUPPORTED_TEMPLATE_FILTERS.has(filterName)) hasUnsupportedJinja = true
        return trimmed
      }
      hasUnsupportedJinja = true
      return trimmed
    })
    return `{{ ${head} | ${rewrittenFilters.join(' | ')} }}`
  })

  // Inspect and rewrite {% ... %} Jinja control blocks
  converted = converted.replace(/\{%([\s\S]*?)%\}/g, (full, rawTag: string) => {
    const tag = rawTag.trim()
    if (/^(?:endif|endfor|else)\b/.test(tag)) {
      hasNativeBlocksOrFilters = true
      return full
    }
    const ifMatch = tag.match(/^(if|elif)\s+([\s\S]+)$/)
    if (ifMatch) {
      hasNativeBlocksOrFilters = true
      return `{% ${ifMatch[1]} ${rewriteVarPath(ifMatch[2])} %}`
    }
    const forMatch = tag.match(/^for\s+([A-Za-z_][A-Za-z0-9_]*)\s+in\s+([\s\S]+)$/)
    if (forMatch) {
      hasNativeBlocksOrFilters = true
      return `{% for ${forMatch[1]} in ${rewriteVarPath(forMatch[2])} %}`
    }
    hasUnsupportedJinja = true
    return full
  })

  return { converted, hasNativeBlocksOrFilters, hasUnsupportedJinja }
}

/** Extracts plain text from Dify custom-note text (plain string or Lexical editor JSON). */
function extractDifyNoteText(raw: unknown): string {
  if (typeof raw !== 'string') return ''
  const trimmed = raw.trim()
  if (!trimmed) return ''
  if (!trimmed.startsWith('{')) return trimmed
  try {
    const parsed = JSON.parse(trimmed) as { root?: unknown }
    if (!parsed || typeof parsed !== 'object' || !parsed.root) return trimmed
    const lines: string[] = []
    const walk = (node: unknown) => {
      if (!node || typeof node !== 'object') return
      const rec = node as Record<string, unknown>
      if (typeof rec.text === 'string') {
        lines.push(rec.text)
        return
      }
      if (Array.isArray(rec.children)) {
        const before = lines.length
        for (const child of rec.children) walk(child)
        if (rec.type === 'paragraph' && lines.length > before) lines.push('\n')
      }
    }
    walk(parsed.root)
    return lines.join('').replace(/\n{3,}/g, '\n\n').trim() || trimmed
  } catch {
    return trimmed
  }
}
