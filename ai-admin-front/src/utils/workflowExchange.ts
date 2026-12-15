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
  ref?: { name?: string; qualifiedName?: string } | null
  config?: Record<string, unknown> | null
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

function stripCredentialBindingsInPlace(graphSpec: Record<string, unknown>): void {
  const nodes = Array.isArray(graphSpec.nodes) ? (graphSpec.nodes as GraphNodeLike[]) : []
  for (const node of nodes) {
    const config = node.config
    if (!config) continue
    delete config.credentialRef
    for (const key of ['toolConfig', 'httpConfig', 'mcpConfig']) {
      const nested = config[key] as Record<string, unknown> | undefined
      if (nested && typeof nested === 'object') delete nested.credentialRef
    }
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
    if (type === 'TOOL') push(deps.tools, node.ref?.qualifiedName || node.ref?.name || config.qualifiedName || config.toolName)
    if (type === 'KNOWLEDGE_RETRIEVAL') {
      const kbNested = (config.knowledgeConfig as Record<string, unknown> | undefined) || {}
      const codes = Array.isArray(config.knowledgeBaseCodes) ? config.knowledgeBaseCodes
        : Array.isArray(kbNested.knowledgeBaseCodes) ? kbNested.knowledgeBaseCodes : []
      for (const code of codes) push(deps.knowledgeBases, code)
    }
    if (type === 'KNOWLEDGE_WRITE') {
      const write = (config.knowledgeWriteConfig as Record<string, unknown> | undefined) || {}
      push(deps.knowledgeBases, config.knowledgeBaseCode || write.knowledgeBaseCode)
    }
    if (type === 'SUB_WORKFLOW') {
      const sub = (config.subWorkflowConfig as Record<string, unknown> | undefined) || {}
      push(deps.subWorkflows, sub.workflowName || config.workflowName || config.workflowId || sub.workflowId)
    }
    if (type === 'MCP_CALL') {
      const mcp = (config.mcpConfig as Record<string, unknown> | undefined) || {}
      push(deps.mcpServers, config.serverUrl || mcp.serverUrl || config.serverRef || mcp.serverRef)
    }
    push(deps.models, config.modelInstanceId)
    for (const nestedKey of ['llmConfig', 'classifierConfig', 'parameterConfig', 'skillConfig']) {
      const nested = config[nestedKey] as Record<string, unknown> | undefined
      if (nested && typeof nested === 'object') push(deps.models, nested.modelInstanceId)
    }
    push(deps.credentialRefs, config.credentialRef)
    for (const nestedKey of ['toolConfig', 'httpConfig', 'mcpConfig']) {
      const nested = config[nestedKey] as Record<string, unknown> | undefined
      if (nested && typeof nested === 'object') push(deps.credentialRefs, nested.credentialRef)
    }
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
  let canvas: Record<string, unknown> | null = null
  if (input.canvasJson?.trim()) {
    try {
      canvas = JSON.parse(input.canvasJson) as Record<string, unknown>
      scrubSecretsInPlace(canvas)
    } catch {
      canvas = null
    }
  }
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
  if (typeof file.version !== 'number' || file.version > WORKFLOW_FILE_VERSION) {
    throw new Error('文件版本比当前系统新，请升级后再导入')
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
  const canvas = file.canvas && typeof file.canvas === 'object' ? file.canvas : null
  if (canvas) scrubSecretsInPlace(canvas)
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
    if (!config) continue
    delete config.modelInstanceId
    if (typeof config.environmentId === 'string') config.environmentId = ''
    for (const key of ['llmConfig', 'classifierConfig', 'parameterConfig', 'skillConfig']) {
      const nested = config[key] as Record<string, unknown> | undefined
      if (nested && typeof nested === 'object') delete nested.modelInstanceId
    }
    for (const key of ['codeConfig', 'skillConfig']) {
      const nested = config[key] as Record<string, unknown> | undefined
      if (nested && typeof nested === 'object' && typeof nested.environmentId === 'string') {
        nested.environmentId = ''
      }
    }
  }
  return copy
}
