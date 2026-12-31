import { graphLoopConfig, graphParallelConfig } from './studio/defaults'

/**
 * Pure structural GraphSpec v2 diff engine for Workflow Studio version history and pre-publish review.
 * Compares execution semantics (nodes, configs, policies, edges, env, entry/exit) while ignoring visual canvas layout.
 */

export interface WorkflowDiffNodeItem {
  id: string
  type: string
  name: string
}

export interface WorkflowDiffModifiedNode extends WorkflowDiffNodeItem {
  previousType: string
  previousName: string
  changes: string[]
}

export interface WorkflowDiffEdgeItem {
  from: string
  to: string
  condition: string
}

export interface WorkflowDiffEnvChange {
  key: string
  kind: 'added' | 'removed' | 'modified'
  before?: unknown
  after?: unknown
}

export interface WorkflowGraphDiffResult {
  hasChanges: boolean
  addedNodes: WorkflowDiffNodeItem[]
  removedNodes: WorkflowDiffNodeItem[]
  modifiedNodes: WorkflowDiffModifiedNode[]
  addedEdges: WorkflowDiffEdgeItem[]
  removedEdges: WorkflowDiffEdgeItem[]
  envChanges: WorkflowDiffEnvChange[]
  graphChanges: string[]
  entryChanged: { before: string; after: string } | null
  exitsChanged: { before: string[]; after: string[] } | null
  stats: {
    addedNodes: number
    removedNodes: number
    modifiedNodes: number
    addedEdges: number
    removedEdges: number
    envChanges: number
    graphChanges: number
    totalChanges: number
  }
}

interface RawNode {
  id?: string
  type?: string
  name?: string
  description?: string
  ref?: Record<string, unknown> | null
  retry?: Record<string, unknown> | null
  errorPolicy?: Record<string, unknown> | null
  config?: Record<string, unknown> | null
}

interface RawEdge {
  from?: string
  to?: string
  condition?: string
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
  if (typeof value === 'string') return value.trim()
  if (typeof value === 'number' || typeof value === 'boolean') return String(value)
  return ''
}

function parseSpec(raw: unknown): Record<string, unknown> {
  if (!raw) return {}
  if (typeof raw === 'string') {
    const trimmed = raw.trim()
    if (!trimmed) return {}
    try {
      return asRecord(JSON.parse(trimmed))
    } catch {
      return {}
    }
  }
  return asRecord(raw)
}

/** Deterministic deep canonical JSON for order-independent object comparisons. */
function canonicalJson(value: unknown): string {
  if (value === null || value === undefined) return 'null'
  if (Array.isArray(value)) return `[${value.map(canonicalJson).join(',')}]`
  if (typeof value === 'object') {
    const entries = Object.entries(value as Record<string, unknown>)
      .filter(([, v]) => v !== undefined)
      .sort(([a], [b]) => a.localeCompare(b))
    return `{${entries.map(([k, v]) => `${JSON.stringify(k)}:${canonicalJson(v)}`).join(',')}}`
  }
  return JSON.stringify(value)
}

const NODE_TYPE_LABELS: Record<string, string> = {
  USER_INPUT: '用户输入',
  LLM: '大模型',
  TOOL: '业务方法 / API',
  KNOWLEDGE_RETRIEVAL: '知识检索',
  KNOWLEDGE_WRITE: '知识写入',
  IF_ELSE: '条件分支',
  INTENT_CLASSIFIER: '意图分类',
  PARAMETER_EXTRACT: '参数提取',
  VARIABLE_ASSIGN: '变量赋值',
  VARIABLE_AGGREGATOR: '变量聚合',
  TEMPLATE: '文本模板',
  HTTP_REQUEST: 'HTTP 请求',
  CODE: '代码执行',
  LIST_OPERATOR: '列表处理',
  FILE_INPUT: '文件输入',
  FILE_OUTPUT: '文件输出',
  DOCUMENT_EXTRACT: '文档抽取',
  MCP_CALL: 'MCP 调用',
  SKILL: 'Skill 节点',
  LOOP: '循环控制',
  PARALLEL: '并行分支',
  SUB_WORKFLOW: '子流程',
  HUMAN_APPROVAL: '人工确认',
  INTERACTION: '交互节点',
  PAGE_ACTION: '页面动作',
  ANSWER: '回复',
}

export function formatDiffNodeType(type: string): string {
  const normalized = str(type).toUpperCase()
  return NODE_TYPE_LABELS[normalized] || normalized || '未知'
}

const CONFIG_SEMANTIC_GROUPS: Array<{ keys: string[]; label: string }> = [
  { keys: ['modelInstanceId', 'modelParams', 'options'], label: '模型与参数' },
  { keys: ['systemPrompt', 'userPrompt', 'messages', 'prompt', 'llmPrompt', 'contextVariables'], label: '提示词与上下文' },
  { keys: ['outputFormat', 'structuredOutput', 'strictJsonSchema', 'outputSchema'], label: '结构化输出' },
  { keys: ['visionEnabled', 'visionInputs'], label: '视觉输入' },
  { keys: ['agentTools', 'maxToolIterations'], label: '自主工具循环' },
  { keys: ['template', 'directAnswer', 'continueAfterAnswer'], label: '模板 / 回复配置' },
  { keys: ['conditionGroups', 'groups', 'defaultRoute', 'classes', 'strategy', 'confidenceThreshold'], label: '分支 / 路由规则' },
  { keys: ['assignments', 'operations'], label: '变量赋值 / 列表操作' },
  { keys: ['inputMapping', 'args', 'qualifiedName', 'httpApiAssetId', 'ref'], label: '入参映射 / 能力绑定' },
  { keys: ['knowledgeBaseCodes', 'knowledgeBaseCode', 'query', 'topK', 'similarityThreshold', 'evidencePolicy', 'searchMode'], label: '知识库配置' },
  { keys: ['method', 'url', 'headers', 'queryParams', 'bodyType', 'body', 'credentialRef', 'httpConfig'], label: 'HTTP 请求配置' },
  { keys: ['language', 'code', 'inputs', 'outputs', 'timeoutMs', 'executionMode', 'environmentId'], label: '代码与沙箱配置' },
  { keys: ['skillId', 'skillVersionId', 'scriptPath'], label: 'Skill 版本与脚本绑定' },
  { keys: ['mode', 'collection', 'bodyEntry', 'bodyExit', 'bodyNodeIds', 'maxIterations', 'parallelism', 'breakConditions', 'loopVariables', 'maxConcurrency', 'failureMode'], label: '循环 / 并行配置' },
  { keys: ['title', 'approverUsers', 'approverRoles', 'approverMode', 'allowRunnerApprove', 'timeoutSeconds'], label: '审批 / 交互配置' },
  { keys: ['sourceExpression', 'format', 'fields'], label: '抽取 / 输入字段' },
  { keys: ['workflowId', 'versionId'], label: '子流程版本绑定' },
  { keys: ['outputAlias'], label: '输出别名' },
]

function comparableConfig(rawConfig: Record<string, unknown>, type: string): Record<string, unknown> {
  const result: Record<string, unknown> = {}
  for (const [key, value] of Object.entries(rawConfig)) {
    if (key !== 'configVersion' && value != null) result[key] = value
  }
  if (type === 'LOOP') {
    Object.assign(result, graphLoopConfig(rawConfig))
  }
  if (type === 'PARALLEL') {
    Object.assign(result, graphParallelConfig(rawConfig), { outputAlias: rawConfig.outputAlias })
  }
  return result
}

function summarizeNodeChanges(before: RawNode, after: RawNode): string[] {
  const changes: string[] = []
  const bType = str(before.type).toUpperCase()
  const aType = str(after.type).toUpperCase()
  if (bType !== aType) {
    changes.push(`节点类型：${formatDiffNodeType(bType)} → ${formatDiffNodeType(aType)}`)
  }
  if (str(before.name) !== str(after.name)) {
    changes.push(`名称：${str(before.name) || before.id} → ${str(after.name) || after.id}`)
  }
  if (str(before.description) !== str(after.description)) {
    changes.push('节点说明变更')
  }
  if (canonicalJson(before.ref || null) !== canonicalJson(after.ref || null)) {
    changes.push('绑定业务能力 / 工具引用变更')
  }
  if (canonicalJson(before.retry || null) !== canonicalJson(after.retry || null)) {
    changes.push('重试策略变更')
  }
  if (canonicalJson(before.errorPolicy || null) !== canonicalJson(after.errorPolicy || null)) {
    changes.push('超时 / 异常处理策略变更')
  }

  const bCfg = comparableConfig(asRecord(before.config), bType)
  const aCfg = comparableConfig(asRecord(after.config), aType)
  const allCfgKeys = new Set([...Object.keys(bCfg), ...Object.keys(aCfg)])
  const changedKeys = new Set<string>()
  for (const key of allCfgKeys) {
    if (canonicalJson(bCfg[key]) !== canonicalJson(aCfg[key])) {
      changedKeys.add(key)
    }
  }
  if (changedKeys.size > 0) {
    const covered = new Set<string>()
    for (const group of CONFIG_SEMANTIC_GROUPS) {
      if (group.keys.some((k) => changedKeys.has(k))) {
        changes.push(`${group.label}变更`)
        group.keys.forEach((k) => covered.add(k))
      }
    }
    const remaining = [...changedKeys].filter((k) => !covered.has(k))
    if (remaining.length > 0) {
      changes.push(`其他配置变更（${remaining.slice(0, 3).join('、')}${remaining.length > 3 ? '…' : ''}）`)
    }
  }
  return changes
}

function edgeKey(edge: WorkflowDiffEdgeItem): string {
  return `${edge.from}=>${edge.to}|${edge.condition}`
}

export function diffWorkflowGraphSpecs(baseRaw: unknown, targetRaw: unknown): WorkflowGraphDiffResult {
  const base = parseSpec(baseRaw)
  const target = parseSpec(targetRaw)

  const baseNodes = new Map<string, RawNode>()
  for (const raw of asList(base.nodes).map((n) => asRecord(n) as RawNode)) {
    const id = str(raw.id)
    if (id) baseNodes.set(id, raw)
  }
  const targetNodes = new Map<string, RawNode>()
  for (const raw of asList(target.nodes).map((n) => asRecord(n) as RawNode)) {
    const id = str(raw.id)
    if (id) targetNodes.set(id, raw)
  }

  const addedNodes: WorkflowDiffNodeItem[] = []
  const removedNodes: WorkflowDiffNodeItem[] = []
  const modifiedNodes: WorkflowDiffModifiedNode[] = []

  for (const [id, node] of targetNodes.entries()) {
    const prev = baseNodes.get(id)
    if (!prev) {
      addedNodes.push({
        id,
        type: str(node.type).toUpperCase(),
        name: str(node.name) || id,
      })
    } else {
      const changes = summarizeNodeChanges(prev, node)
      if (changes.length > 0) {
        modifiedNodes.push({
          id,
          type: str(node.type).toUpperCase(),
          name: str(node.name) || id,
          previousType: str(prev.type).toUpperCase(),
          previousName: str(prev.name) || id,
          changes,
        })
      }
    }
  }

  for (const [id, node] of baseNodes.entries()) {
    if (!targetNodes.has(id)) {
      removedNodes.push({
        id,
        type: str(node.type).toUpperCase(),
        name: str(node.name) || id,
      })
    }
  }

  const normalizeEdges = (spec: Record<string, unknown>): Map<string, WorkflowDiffEdgeItem> => {
    const map = new Map<string, WorkflowDiffEdgeItem>()
    for (const raw of asList(spec.edges).map((e) => asRecord(e) as RawEdge)) {
      const from = str(raw.from)
      const to = str(raw.to)
      if (!from || !to) continue
      const item: WorkflowDiffEdgeItem = { from, to, condition: str(raw.condition) || 'always' }
      map.set(edgeKey(item), item)
    }
    return map
  }

  const baseEdges = normalizeEdges(base)
  const targetEdges = normalizeEdges(target)
  const addedEdges: WorkflowDiffEdgeItem[] = []
  const removedEdges: WorkflowDiffEdgeItem[] = []

  for (const [key, edge] of targetEdges.entries()) {
    if (!baseEdges.has(key)) addedEdges.push(edge)
  }
  for (const [key, edge] of baseEdges.entries()) {
    if (!targetEdges.has(key)) removedEdges.push(edge)
  }

  const baseEnv = asRecord(base.env)
  const targetEnv = asRecord(target.env)
  const envChanges: WorkflowDiffEnvChange[] = []
  const envKeys = new Set([...Object.keys(baseEnv), ...Object.keys(targetEnv)])
  for (const key of [...envKeys].sort()) {
    const hasBefore = Object.prototype.hasOwnProperty.call(baseEnv, key)
    const hasAfter = Object.prototype.hasOwnProperty.call(targetEnv, key)
    if (!hasBefore && hasAfter) {
      envChanges.push({ key, kind: 'added', after: targetEnv[key] })
    } else if (hasBefore && !hasAfter) {
      envChanges.push({ key, kind: 'removed', before: baseEnv[key] })
    } else if (canonicalJson(baseEnv[key]) !== canonicalJson(targetEnv[key])) {
      envChanges.push({ key, kind: 'modified', before: baseEnv[key], after: targetEnv[key] })
    }
  }

  const graphChanges = [
    ['conversationVariables', '会话变量'],
    ['inputSchema', '输入结构'],
    ['stateSchema', '状态结构'],
  ].filter(([key]) => canonicalJson(base[key]) !== canonicalJson(target[key])).map(([, label]) => label)

  const baseEntry = str(base.entryNodeId)
  const targetEntry = str(target.entryNodeId)
  const entryChanged = baseEntry !== targetEntry ? { before: baseEntry, after: targetEntry } : null

  const baseExits = asList(base.exitNodeIds).map(str).filter(Boolean).sort()
  const targetExits = asList(target.exitNodeIds).map(str).filter(Boolean).sort()
  const exitsChanged = canonicalJson(baseExits) !== canonicalJson(targetExits)
    ? { before: baseExits, after: targetExits }
    : null

  const totalChanges = addedNodes.length
    + removedNodes.length
    + modifiedNodes.length
    + addedEdges.length
    + removedEdges.length
    + graphChanges.length
    + envChanges.length
    + (entryChanged ? 1 : 0)
    + (exitsChanged ? 1 : 0)

  return {
    hasChanges: totalChanges > 0,
    addedNodes,
    removedNodes,
    modifiedNodes,
    addedEdges,
    removedEdges,
    envChanges,
    graphChanges,
    entryChanged,
    exitsChanged,
    stats: {
      addedNodes: addedNodes.length,
      removedNodes: removedNodes.length,
      modifiedNodes: modifiedNodes.length,
      addedEdges: addedEdges.length,
      removedEdges: removedEdges.length,
      envChanges: envChanges.length,
      graphChanges: graphChanges.length,
      totalChanges,
    },
  }
}
