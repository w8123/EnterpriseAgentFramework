import type { CanvasNode, CanvasNodeKind } from '@/types/studio'
import { interactionChoiceRouteItems, isMultiSelectUserChoice } from '@/utils/studio'
import { useWorkflowStudioNodeMetadata } from '../composables/useWorkflowStudioNodeMetadata'
import { resolveStudioLlmDisplayName, resolveStudioLlmProvider, type StudioLlmModelContext } from './studioLlmModel'

type NodeData = CanvasNode['data']

export interface StudioNodeRouteRow {
  id: string
  handleId: string
  label: string
  meta: string
  badge?: string
  tone?: 'default' | 'warn' | 'info' | 'danger' | 'success'
  isDefault?: boolean
}

/** What one canvas node card shows; every node kind renders through the same template. */
export interface StudioNodeCardModel {
  /** CSS modifier, e.g. `tool-node`; drives the accent colour. */
  kindClass: string
  icon: string
  modelProvider?: string
  /** Start/end use a single kicker instead of the kind/state pair. */
  kicker?: string
  kind?: string
  state?: string
  label: string
  description: string
  ports: string
  showAlias: boolean
  hasTarget: boolean
  hasSource: boolean
  hasErrorHandle: boolean
  isBoundary: boolean
  routes: StudioNodeRouteRow[]
  needsConfig: boolean
  /** Optional container badge, e.g. when a node belongs to a LOOP body. */
  groupBadge?: string
}

/** Studio-level values some cards display (default model, project, loop body ownership). */
export interface StudioNodeCardContext extends StudioLlmModelContext {
  projectCode?: string | null
  loopOwners?: Record<string, string>
}

const { assignmentCount, userInputFieldCount, interactionFieldCount, interactionTypeLabel } =
  useWorkflowStudioNodeMetadata()

export function portSummary(ports: NodeData['inputs'] | NodeData['outputs'], fallback: string) {
  if (!ports?.length) return fallback
  const labels = ports
    .map((port) => port.name || port.id)
    .filter(Boolean)
    .slice(0, 2)
  return labels.length ? labels.join(', ') : fallback
}

function inOut(data: NodeData) {
  return `${portSummary(data.inputs, '入')} · ${portSummary(data.outputs, '出')}`
}

export function conditionRouteRows(data: NodeData): StudioNodeRouteRow[] {
  const config = data.conditionConfig
  const rows: StudioNodeRouteRow[] = (config?.groups || [])
    .filter((group) => group.id?.trim())
    .map((group) => ({
      id: group.id.trim(),
      handleId: group.id.trim(),
      label: group.label || group.id,
      meta: `${group.logic || 'AND'} · ${group.conditions?.length || 0} 条条件`,
      isDefault: false,
    }))
  const defaultRoute = (config?.defaultRoute || 'else').trim()
  if (defaultRoute && !rows.some((row) => row.handleId === defaultRoute)) {
    rows.push({
      id: `default-${defaultRoute}`,
      handleId: defaultRoute,
      label: defaultRoute === 'else' ? '默认分支' : defaultRoute,
      meta: '未命中条件时进入',
      isDefault: true,
    })
  }
  if (!rows.length) {
    for (const port of data.outputs || []) {
      const extended = port as { id?: string; name?: string; key?: string; label?: string }
      const id = String(extended.id || extended.name || extended.key || '').trim()
      if (!id) continue
      rows.push({
        id,
        handleId: id,
        label: String(extended.label || extended.name || id),
        meta: '条件分支',
        isDefault: id === 'else',
      })
    }
  }
  return rows.length ? rows : [{
    id: 'default-else',
    handleId: 'else',
    label: '默认分支',
    meta: '未命中条件时进入',
    isDefault: true,
  }]
}

export function approvalRouteRows(onTimeout?: string): StudioNodeRouteRow[] {
  const rows: StudioNodeRouteRow[] = [
    { id: 'approved', handleId: 'approved', label: '批准', meta: '审批通过' },
    { id: 'rejected', handleId: 'rejected', label: '拒绝', meta: '审批驳回' },
  ]
  if (onTimeout === 'route_timeout') {
    rows.push({
      id: 'timeout',
      handleId: 'timeout',
      label: '超时',
      meta: '超时自动路由',
      badge: 'TIMEOUT',
      tone: 'warn',
    })
  }
  return rows
}

export function interactionRouteRows(data: NodeData): StudioNodeRouteRow[] {
  const config = data.interactionConfig
  if (!config) return []
  if (config.interactionType === 'CONFIRM_ACTION') {
    return [
      { id: 'confirm', handleId: 'confirm', label: '确认', meta: '确认执行' },
      { id: 'reject', handleId: 'reject', label: '拒绝', meta: '拒绝或取消' },
    ]
  }
  if (config.interactionType === 'USER_CHOICE' && !isMultiSelectUserChoice(config)) {
    return interactionChoiceRouteItems(config).map((item) => ({
      id: item.routeId,
      handleId: item.routeId,
      label: item.label,
      meta: item.description || `route:${item.routeId}`,
    }))
  }
  return []
}

export function knowledgeEvidenceRouteRows(): StudioNodeRouteRow[] {
  return [
    { id: 'evidence', handleId: 'evidence', label: '有证据', meta: '检索命中，可基于证据回答', isDefault: false },
    { id: 'no_evidence', handleId: 'no_evidence', label: '无证据', meta: '固定回复，不进入 LLM 生成', isDefault: true },
  ]
}

export function loopNodeSummary(loopConfig?: {
  mode?: string
  collection?: string
  outputAlias?: string
  maxIterations?: number
  bodyNodeIds?: string[]
  parallelism?: number
  breakConditions?: unknown[]
} | null) {
  if (loopConfig?.mode === 'WHILE') {
    const rounds = loopConfig.maxIterations && loopConfig.maxIterations > 0 ? loopConfig.maxIterations : 10
    const conditions = Array.isArray(loopConfig.breakConditions) ? loopConfig.breakConditions.length : 0
    const bodyCount = Array.isArray(loopConfig.bodyNodeIds) ? loopConfig.bodyNodeIds.length : 0
    return `条件循环 · ${conditions} 个退出条件 · 最多 ${rounds} 轮 · 循环体 ${bodyCount} 个节点`
  }
  const parallel = loopConfig?.parallelism && loopConfig.parallelism > 1 ? ` · 并行 ${loopConfig.parallelism}` : ''
  const collection = loopConfig?.collection?.trim() || '未配置集合'
  const outputAlias = loopConfig?.outputAlias?.trim() || 'loop_results'
  const maxIterations = loopConfig?.maxIterations && loopConfig.maxIterations > 0
    ? loopConfig.maxIterations
    : 100
  const bodyCount = Array.isArray(loopConfig?.bodyNodeIds) ? loopConfig.bodyNodeIds.length : 0
  return `${collection} → var.${outputAlias} · 最多 ${maxIterations} 次${parallel} · 循环体 ${bodyCount} 个节点`
}

export function classifierRouteRows(data: NodeData): StudioNodeRouteRow[] {
  const config = data.classifierConfig
  const rows: StudioNodeRouteRow[] = (config?.classes || [])
    .filter((item) => item.id?.trim())
    .map((item) => {
      const keywords = (item.keywords || []).filter(Boolean)
      return {
        id: item.id.trim(),
        handleId: item.id.trim(),
        label: item.label || item.id,
        meta: keywords.length ? keywords.slice(0, 3).join(' / ') : item.id,
        isDefault: false,
      }
    })
  const defaultRoute = (config?.defaultRoute || 'else').trim()
  if (defaultRoute && !rows.some((row) => row.handleId === defaultRoute)) {
    rows.push({
      id: `default-${defaultRoute}`,
      handleId: defaultRoute,
      label: defaultRoute === 'else' ? '默认分支' : defaultRoute,
      meta: '未命中分类时进入',
      isDefault: true,
    })
  }
  return rows.length ? rows : [{
    id: 'default-else',
    handleId: 'else',
    label: '默认分支',
    meta: '未命中分类时进入',
    isDefault: true,
  }]
}

const ERROR_HANDLE_UNSUPPORTED_KINDS = new Set<CanvasNodeKind>([
  'start',
  'end',
  'userInput',
  'interaction',
  'approval',
  'condition',
  'classifier',
  'answer',
  'pageAction',
  'loop',
])

const base = (kindClass: string, icon: string, data: NodeData, id: string) => ({
  kindClass,
  icon,
  label: data.label || id,
  description: '',
  ports: inOut(data),
  showAlias: true,
  hasTarget: true,
  hasSource: true,
  hasErrorHandle: false,
  isBoundary: false,
  routes: [] as StudioNodeRouteRow[],
  needsConfig: false,
})

export function studioNodeCardModel(
  kind: CanvasNodeKind,
  id: string,
  data: NodeData,
  context: StudioNodeCardContext = {},
): StudioNodeCardModel {
  const model = buildStudioNodeCardModel(kind, id, data, context)
  const loopOwner = context.loopOwners?.[id]
  const strategy = data.errorPolicy?.strategy
  const hasErrorHandle = !ERROR_HANDLE_UNSUPPORTED_KINDS.has(kind)
    && model.routes.length === 0
    && strategy !== 'CONTINUE'
    && strategy !== 'FALLBACK'
  const isBoundary = kind === 'start' || kind === 'end'
  return {
    ...model,
    hasErrorHandle,
    isBoundary,
    ...(loopOwner ? { groupBadge: `循环体 · ${loopOwner}` } : {}),
  }
}

function buildStudioNodeCardModel(
  kind: CanvasNodeKind,
  id: string,
  data: NodeData,
  context: StudioNodeCardContext = {},
): StudioNodeCardModel {
  switch (kind) {
    case 'start':
      return {
        ...base('start-node', 'VideoPlay', data, id),
        label: data.label,
        kicker: '入口',
        description: '用户输入 / 上下文入口',
        ports: portSummary(data.outputs, '输出'),
        showAlias: false,
        hasTarget: false,
      }
    case 'end':
      return {
        ...base('end-node', 'Finished', data, id),
        label: data.label,
        kicker: '结束',
        description: '响应输出 / 流程结束',
        ports: portSummary(data.inputs, '输入'),
        showAlias: false,
        hasSource: false,
      }
    case 'classifier':
      return {
        ...base('classifier-node', 'Switch', data, id),
        kind: '意图',
        state: '分类',
        ports: portSummary(data.outputs, '分支'),
        showAlias: false,
        hasSource: false,
        routes: classifierRouteRows(data),
      }
    case 'userInput':
      return {
        ...base('user-input-node', 'SetUp', data, id),
        kind: '用户输入',
        state: data.userInputConfig?.outputAlias || data.outputAlias || 'params',
        description: `${userInputFieldCount(data)} 个输入字段，写入 params`,
        ports: portSummary(data.outputs, '变量'),
      }
    case 'interaction': {
      const routes = interactionRouteRows(data)
      const alias = data.interactionConfig?.outputAlias || data.outputAlias || 'interaction_output'
      const interactionType = data.interactionConfig?.interactionType
      const description = interactionType === 'CONFIRM_ACTION'
        ? (data.interactionConfig?.message?.trim() || `确认或拒绝，写入 ${alias}`)
        : interactionType === 'USER_CHOICE'
          ? `${(data.interactionConfig?.options || []).length} 个选项，写入 ${alias}`
          : `${interactionFieldCount(data)} 个字段，写入 ${alias}`
      return {
        ...base('interaction-node', 'SetUp', data, id),
        kind: '交互',
        state: interactionTypeLabel(interactionType),
        label: data.interactionConfig?.title || data.label || id,
        description,
        ports: routes.length
          ? portSummary(routes.map((r) => ({ id: r.handleId, name: r.label })), '分支')
          : portSummary(data.outputs, '变量'),
        hasSource: routes.length === 0,
        routes,
      }
    }
    case 'pageAction':
      return {
        ...base('page-action-node', 'Link', data, id),
        kind: '页面动作',
        state: data.pageActionConfig?.confirm ? '需确认' : '直接触发',
        label: data.pageActionConfig?.title || data.label || id,
        description: data.pageActionConfig?.actionKey || '未配置页面动作',
        ports: `${portSummary(data.inputs, '输入')} · ${portSummary(data.outputs, '输出')}`,
      }
    case 'llm': {
      const llm = data.llmConfig
      const isStructured = llm?.structuredOutput === true || llm?.outputFormat === 'json'
      const schemaCount = llm?.outputSchema?.length || 0
      const ctxCount = llm?.contextVariables?.length || 0
      const visionBadge = llm?.visionEnabled ? ' · 视觉' : ''
      const toolLoopCount = llm?.agentTools?.length || 0
      const toolLoopBadge = toolLoopCount ? ` · 工具循环 ${toolLoopCount}` : ''
      const state = isStructured
        ? (schemaCount ? `JSON · ${schemaCount}字段` : 'JSON 输出')
        : '推理'
      const desc = `模型 · ${resolveStudioLlmDisplayName(data, context)}${ctxCount ? ` · 上下文 ${ctxCount}` : ''}${visionBadge}${toolLoopBadge}`
      return {
        ...base('llm-node', 'LlmModel', data, id),
        modelProvider: resolveStudioLlmProvider(data, context),
        kind: '大模型',
        state,
        description: desc,
        showAlias: false,
      }
    }
    case 'tool': {
      const isApi = !!data.toolConfig?.httpApiAssetId
      return {
        ...base('tool-node', 'Briefcase', data, id),
        kind: isApi ? 'API' : '业务方法',
        state: data.toolConfig?.projectCode || context.projectCode || '全局',
        // The author's node name is the title; the called method stays visible underneath.
        label: data.label || data.toolConfig?.ref || id,
        description: isApi ? 'API 调用' : data.toolConfig?.ref || '未选择业务方法',
        needsConfig: !!data.needsConfiguration,
      }
    }
    case 'knowledge': {
      const required = data.knowledgeConfig?.evidencePolicy === 'REQUIRED'
      return {
        ...base('knowledge-node', 'Coin', data, id),
        kind: '知识',
        state: required ? '必须证据' : '可回退',
        label: data.label || id,
        description: `${data.knowledgeConfig?.knowledgeBaseCodes?.join(', ') || '未选择知识库'} · ${data.knowledgeConfig?.topK ? `返回 ${data.knowledgeConfig.topK} 条` : '按知识库设置'}`,
        hasSource: !required,
        routes: required ? knowledgeEvidenceRouteRows() : [],
      }
    }
    case 'condition':
      return {
        ...base('condition-node', 'Switch', data, id),
        kind: '条件',
        state: '路由',
        description: data.description || '按连线条件分流',
        ports: portSummary(data.outputs, '分支'),
        showAlias: false,
        hasSource: false,
        routes: conditionRouteRows(data),
      }
    case 'variable': {
      const opCount = data.variableOperations?.length || 0
      return {
        ...base('variable-node', 'SetUp', data, id),
        kind: '变量',
        state: opCount ? '多操作' : '状态',
        description: opCount ? `${opCount} 条变量操作` : `${assignmentCount(data.assignments)} 个变量赋值`,
      }
    }
    case 'template':
      return {
        ...base('template-node', 'Document', data, id),
        kind: '模板',
        state: '渲染',
        description: data.description || '模板转换与响应组装',
      }
    case 'parameter':
      return {
        ...base('parameter-node', 'MagicStick', data, id),
        kind: '参数',
        state: '提取',
        description: `${data.parameterConfig?.fields?.length || 0} 个参数字段`,
      }
    case 'http':
      return {
        ...base('http-node', 'Link', data, id),
        kind: '接口',
        state: data.httpConfig?.method || 'GET',
        description: data.httpConfig?.url || '未配置 URL',
      }
    case 'answer': {
      const isIntermediate = data.answerConfig?.continueAfterAnswer === true
      const isDirect = data.answerConfig?.directAnswer === true
      return {
        ...base('answer-node', 'Finished', data, id),
        kind: '回复',
        state: isIntermediate ? '中间回复' : isDirect ? '直出' : '输出',
        description: data.answerConfig?.template || data.template || '未配置回复模板',
        ports: `${portSummary(data.inputs, '入')} · ${isIntermediate ? '输出后继续' : '写入 answer'}`,
        showAlias: false,
      }
    }
    case 'code': {
      const lang = (data.codeConfig?.language || '').toLowerCase()
      const scripted = ['python', 'python3', 'py', 'javascript', 'js'].includes(lang)
      const langLabel = ['python', 'python3', 'py'].includes(lang)
        ? 'Python'
        : (['javascript', 'js'].includes(lang) ? 'JavaScript' : '表达式')
      const stateLabel = data.codeConfig?.executionMode === 'MANAGED'
        ? `委派分析 · ${data.codeConfig.executorProvider || '未选择执行器'}`
        : scripted && data.codeConfig?.executionMode === 'SANDBOX'
        ? `${langLabel} · 独立沙箱`
        : langLabel
      return {
        ...base('code-node', 'Document', data, id),
        kind: '代码',
        state: stateLabel,
        description: `${Object.keys(data.codeConfig?.outputs || {}).length} 个输出字段`,
      }
    }
    case 'listOperator':
      return {
        ...base('list-operator-node', 'Filter', data, id),
        kind: '列表',
        state: `${data.listConfig?.operations?.length || 0} 步`,
        description: data.listConfig?.source ? `处理 ${data.listConfig.source}` : '未选择列表',
      }
    case 'subWorkflow':
      return {
        ...base('sub-workflow-node', 'Operation', data, id),
        kind: '子流程',
        state: data.subWorkflowConfig?.versionLabel || (data.subWorkflowConfig?.versionId ? `版本 ${data.subWorkflowConfig.versionId}` : '未选择'),
        description: data.subWorkflowConfig?.workflowName || data.subWorkflowConfig?.workflowId || '选择要调用的工作流',
      }
    case 'aggregate': {
      const modeLabels: Record<string, string> = {
        object: '对象',
        array: '数组',
        text: '文本',
        first_non_empty: '首个非空',
      }
      const mode = data.aggregateConfig?.mode || 'object'
      return {
        ...base('aggregate-node', 'SetUp', data, id),
        kind: '聚合',
        state: modeLabels[mode] || mode,
        description: `${data.aggregateConfig?.items?.length || 0} 个变量聚合项`,
      }
    }
    case 'approval':
      return {
        ...base('approval-node', 'Finished', data, id),
        kind: '人工',
        state: '确认',
        description: data.approvalConfig?.title || '人工确认',
        ports: portSummary(data.outputs, '分支'),
        showAlias: false,
        hasSource: false,
        routes: approvalRouteRows(data.approvalConfig?.onTimeout),
      }
    case 'loop':
      return {
        ...base('loop-node', 'RefreshRight', data, id),
        kind: '循环',
        state: data.loopConfig?.mode === 'WHILE'
          ? `≤${data.loopConfig?.maxIterations || 10} 轮`
          : `${data.loopConfig?.maxIterations || 100} 次`,
        description: loopNodeSummary(data.loopConfig),
        ports: portSummary(data.outputs, '输出'),
        showAlias: false,
      }
    case 'parallel':
      return {
        ...base('parallel-node', 'Share', data, id),
        kind: '并行',
        state: `同时 ${data.parallelConfig?.maxConcurrency || 4} 路`,
        description: data.parallelConfig?.failureMode === 'CONTINUE'
          ? '分支失败时继续汇合'
          : '任一分支失败即整体失败',
        ports: portSummary(data.outputs, '输出'),
        showAlias: false,
      }
    case 'knowledgeWrite':
      return {
        ...base('knowledge-write-node', 'Collection', data, id),
        kind: '知识',
        state: '写入',
        description: data.knowledgeWriteConfig?.knowledgeBaseCode || '未选择知识库',
        showAlias: false,
      }
    case 'fileInput':
    case 'fileOutput':
      return {
        ...base('document-extract-node', 'Files', data, id),
        kind: data.kind === 'fileOutput' ? '文件输出' : '文件输入',
        state: data.fileConfig?.fileName || '读取文件',
        description: data.fileConfig?.sourceExpression || '',
        showAlias: true,
      }
    case 'documentExtract':
      return {
        ...base('document-extract-node', 'Files', data, id),
        kind: '文档',
        state: data.documentExtractConfig?.format || 'text',
        description: `${data.documentExtractConfig?.fields?.length || 0} 个抽取字段`,
        showAlias: false,
      }
    case 'mcp':
      return {
        ...base('mcp-node', 'Connection', data, id),
        kind: 'MCP',
        state: '调用',
        description: data.mcpConfig?.toolName || '未配置工具',
        showAlias: false,
      }
    case 'skill': {
      const cfg = data.skillConfig
      const meta = data.skillMeta
      const isAi = cfg?.mode === 'AI'
      const versionSuffix = meta?.version ? ` v${meta.version}` : ''
      const skillName = meta?.displayName
        || (meta?.publisher && meta?.name ? `${meta.publisher}/${meta.name}` : '')
        || (cfg?.skillId ? `Skill #${cfg.skillId}` : '')
      const description = !cfg?.skillId
        ? '未选择 Skill'
        : isAi
          ? `${skillName}${versionSuffix} · ≤${cfg.maxIterations || 4} 轮`
          : `${skillName}${versionSuffix}${cfg.scriptPath ? ` · ${cfg.scriptPath}` : ' · 未选择脚本'}`
      return {
        ...base('skill-node', 'Guide', data, id),
        kind: 'Skill',
        state: isAi ? 'AI 驱动' : '脚本模式',
        description,
        needsConfig: data.needsConfiguration === true || !cfg?.skillId || !cfg?.skillVersionId,
      }
    }
  }
}
