import { parseCanvasLayout } from './studio/canvasLayout'
import { assertGraphNodeConfig } from './studio/graphConfig'
/**
 * ReachAI workflow file: GraphSpec + canvas layout + a list of what the workflow depends on.
 * Imports always become a new draft in the target project; dependencies are listed so the author can rebind
 * business capabilities and knowledge bases that don't exist there.
 */
export const WORKFLOW_FILE_FORMAT = 'reachai-workflow'
export const WORKFLOW_FILE_VERSION = 1
const MAX_FILE_BYTES = 2 * 1024 * 1024

export interface WorkflowFileDependencies {
  tools: string[]
  knowledgeBases: string[]
  subWorkflows: string[]
  models: string[]
  credentialRefs: string[]
  mcpServers: string[]
}

export interface WorkflowFile {
  format: typeof WORKFLOW_FILE_FORMAT
  version: number
  exportedAt: string
  workflow: {
    name: string
    keySlug: string
    description?: string | null
    workflowKind?: string | null
  }
  graphSpec: Record<string, unknown>
  canvas?: Record<string, unknown> | null
  dependencies: WorkflowFileDependencies
}

interface GraphNodeLike {
  id?: string
  type?: string
  ref?: { name?: string; qualifiedName?: string; assetType?: string } | null
  inputs?: unknown[]
  inputSchema?: unknown
  config?: Record<string, unknown> | null
}

function applicationBinding(node: GraphNodeLike) {
  const config = node.config
  if (node.ref?.assetType === 'INTERNAL_READ' || text(node.ref?.qualifiedName).startsWith('internal-read:')
    || config?.businessBinding !== undefined) return '业务系统只读操作'
  const http = config?.httpConfig as Record<string, unknown> | undefined
  if (http?.marketBinding !== undefined) return '市场 API 连接'
  return null
}

function text(value: unknown) {
  if (typeof value === 'number' && Number.isFinite(value)) return String(value)
  return typeof value === 'string' ? value.trim() : ''
}

function push(target: string[], value: unknown) {
  const item = text(value)
  if (item && !target.includes(item)) target.push(item)
}

const SECRET_CONFIG_KEYS = new Set([
  'notifyWebhookSecret',
  'skillSnapshot',
  '__skillSnapshot',
  '__trustedIdentity',
  'scriptApproved',
  'sandboxApproved',
])

function scrubSecretsInPlace(target: unknown): void {
  if (!target || typeof target !== 'object') return
  if (Array.isArray(target)) {
    for (const item of target) scrubSecretsInPlace(item)
    return
  }
  const record = target as Record<string, unknown>
  for (const key of Object.keys(record)) {
    if (SECRET_CONFIG_KEYS.has(key)) {
      delete record[key]
    } else {
      scrubSecretsInPlace(record[key])
    }
  }
}

function checkedCanvas(raw: unknown): Record<string, unknown> {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) throw new Error('Canvas 布局必须是对象')
  scrubSecretsInPlace(raw)
  // Validate with Studio, keeping the original viewport and layout metadata.
  parseCanvasLayout(JSON.stringify(raw))
  return raw as Record<string, unknown>
}

function visitModelBindings(
  type: string,
  config: Record<string, unknown>,
  visit: (owner: Record<string, unknown>, key: string) => void,
) {
  visit(config, 'modelInstanceId')
  if (type === 'KNOWLEDGE_RETRIEVAL') visit(config, 'queryRewriteModelInstanceId')
  if (type !== 'INTERACTION') return
  function visitFields(fields: unknown) {
    if (!Array.isArray(fields)) return
    for (const field of fields) {
      if (!field || typeof field !== 'object') continue
      const slot = field.slotFilling
      if (slot && typeof slot === 'object' && !Array.isArray(slot)) visit(slot, 'modelInstanceId')
      visitFields(field.properties)
      visitFields(field.itemProperties)
    }
  }
  visitFields(config.fields)
}

function stripCredentialBindingsInPlace(graphSpec: Record<string, unknown>): void {
  const nodes = Array.isArray(graphSpec.nodes) ? (graphSpec.nodes as GraphNodeLike[]) : []
  for (const node of nodes) {
    const config = node.config
    assertGraphNodeConfig(text(node.type).toUpperCase(), config || {})
    if (config) delete config.credentialRef
  }
}

export function workflowDependencies(graphSpec: Record<string, unknown>): WorkflowFileDependencies {
  const deps: WorkflowFileDependencies = {
    tools: [],
    knowledgeBases: [],
    subWorkflows: [],
    models: [],
    credentialRefs: [],
    mcpServers: [],
  }
  const nodes = Array.isArray(graphSpec.nodes) ? (graphSpec.nodes as GraphNodeLike[]) : []
  for (const node of nodes) {
    const config = node.config || {}
    const type = text(node.type).toUpperCase()
    assertGraphNodeConfig(type, config)
    const binding = applicationBinding(node)
    if (binding) {
      const original = text(node.ref?.qualifiedName)
      push(deps.tools, [binding, '节点 ' + text(node.id), original].filter(Boolean).join(' · ') + '（新流程需重新授权和映射）')
    } else if (type === 'TOOL') push(deps.tools, node.ref?.qualifiedName || node.ref?.name)
    if (type === 'KNOWLEDGE_RETRIEVAL' && Array.isArray(config.knowledgeBaseCodes)) {
      for (const code of config.knowledgeBaseCodes) push(deps.knowledgeBases, code)
    }
    if (type === 'KNOWLEDGE_WRITE') push(deps.knowledgeBases, config.knowledgeBaseCode)
    if (type === 'SUB_WORKFLOW') push(deps.subWorkflows, config.workflowName || config.workflowId)
    if (type === 'MCP_CALL') push(deps.mcpServers, config.serverUrl || config.serverRef)
    visitModelBindings(type, config, (owner, key) => push(deps.models, owner[key]))
    push(deps.credentialRefs, config.credentialRef)
  }
  return deps
}

export function buildWorkflowFile(input: {
  name: string
  keySlug: string
  description?: string | null
  workflowKind?: string | null
  graphSpecJson: string
  canvasJson?: string | null
}): WorkflowFile {
  const graphSpec = JSON.parse(input.graphSpecJson || '{}') as Record<string, unknown>
  const dependencies = workflowDependencies(graphSpec)
  scrubSecretsInPlace(graphSpec)
  stripCredentialBindingsInPlace(graphSpec)
  const canvas = input.canvasJson?.trim() ? checkedCanvas(JSON.parse(input.canvasJson)) : null
  return {
    format: WORKFLOW_FILE_FORMAT,
    version: WORKFLOW_FILE_VERSION,
    exportedAt: new Date().toISOString(),
    workflow: {
      name: input.name,
      keySlug: input.keySlug,
      description: input.description || null,
      workflowKind: input.workflowKind || null,
    },
    graphSpec,
    canvas,
    dependencies,
  }
}

export function downloadWorkflowFile(file: WorkflowFile) {
  const blob = new Blob([JSON.stringify(file, null, 2)], { type: 'application/json' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `${file.workflow.keySlug || 'workflow'}.reachai-workflow.json`
  document.body.appendChild(link)
  link.click()
  link.remove()
  URL.revokeObjectURL(url)
}

/** Parses and checks an uploaded workflow file. Throws an Error with a Chinese message when it's not usable. */
export function parseWorkflowFile(content: string): WorkflowFile {
  if (content.length > MAX_FILE_BYTES) throw new Error('文件太大（超过 2MB），不像是工作流文件')
  let parsed: unknown
  try {
    parsed = JSON.parse(content)
  } catch {
    throw new Error('文件不是有效的 JSON')
  }
  const file = parsed as Partial<WorkflowFile>
  if (!file || typeof file !== 'object' || file.format !== WORKFLOW_FILE_FORMAT) {
    throw new Error('不是 ReachAI 工作流文件（缺少 format: reachai-workflow）')
  }
  if (file.version !== WORKFLOW_FILE_VERSION) {
    throw new Error('工作流文件版本不受支持')
  }
  const graphSpec = file.graphSpec as Record<string, unknown> | undefined
  if (!graphSpec || typeof graphSpec !== 'object' || graphSpec.schemaVersion !== 2 || !Array.isArray(graphSpec.nodes)) {
    throw new Error('文件里没有可用的工作流图（GraphSpec v2）')
  }
  const workflow = file.workflow || { name: '', keySlug: '' }
  const computedDeps = workflowDependencies(graphSpec)
  const declaredDeps = (file.dependencies && typeof file.dependencies === 'object')
    ? (file.dependencies as Partial<WorkflowFileDependencies>)
    : undefined
  for (const ref of Array.isArray(declaredDeps?.credentialRefs) ? declaredDeps.credentialRefs : []) {
    push(computedDeps.credentialRefs, ref)
  }
  scrubSecretsInPlace(graphSpec)
  const canvas = file.canvas == null ? null : checkedCanvas(file.canvas)
  return {
    format: WORKFLOW_FILE_FORMAT,
    version: file.version,
    exportedAt: text(file.exportedAt),
    workflow: {
      name: text(workflow.name),
      keySlug: text(workflow.keySlug),
      description: text(workflow.description) || null,
      workflowKind: text(workflow.workflowKind) || null,
    },
    graphSpec,
    canvas,
    // Recomputed from the graph so a hand-edited list can't hide a dependency.
    dependencies: computedDeps,
  }
}

/**
 * Model choices and credential bindings point at another server's environment; drop them (along with
 * any webhook secrets) so imported nodes use the target project's bindings cleanly.
 */
export function stripEnvironmentBindings(graphSpec: Record<string, unknown>): Record<string, unknown> {
  const copy = JSON.parse(JSON.stringify(graphSpec)) as Record<string, unknown>
  scrubSecretsInPlace(copy)
  stripCredentialBindingsInPlace(copy)
  const nodes = Array.isArray(copy.nodes) ? (copy.nodes as GraphNodeLike[]) : []
  for (const node of nodes) {
    const config = node.config
    const binding = applicationBinding(node)
    if (binding) {
      // Another workflow's grant, approved version and argument mapping cannot be replayed on creation.
      delete node.ref
      delete node.inputSchema
      node.inputs = []
      node.config = { needsConfiguration: true, placeholderReason: '请向新流程授权并重新选择' + binding + '，核对输入参数。' }
      continue
    }
    if (!config) continue
    visitModelBindings(text(node.type).toUpperCase(), config, (owner, key) => { delete owner[key] })
    if (typeof config.environmentId === 'string') config.environmentId = ''
  }
  return copy
}
