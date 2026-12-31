import { assertGraphNodeConfig } from './studio/graphConfig'

type Config = Record<string, unknown>

function record(value: unknown): Config {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Config : {}
}

function records(value: unknown): Config[] {
  return Array.isArray(value) ? value.map(record) : []
}

function text(value: unknown) {
  return typeof value === 'string' ? value.trim() : ''
}

function boundAlias(bindings: Config[], kind: string, target: string, workspaceId: unknown = null) {
  if (!target) return ''
  const matches = bindings.filter(binding => binding.kind === kind && binding.target === target
    && (binding.workspaceId ?? null) === workspaceId)
  const aliases = new Set(matches.map(binding => binding.alias))
  const alias = matches[0]?.alias
  return aliases.size === 1 && typeof alias === 'string' && /^[a-z][a-z0-9_-]{0,63}$/.test(alias) ? alias : ''
}

function usesModel(type: string, cfg: Config) {
  if (type === 'LLM') return true
  if (type === 'INTENT_CLASSIFIER') return ['LLM', 'HYBRID'].includes(text(cfg.strategy).toUpperCase())
  if (type === 'PARAMETER_EXTRACT') return cfg.extractMode === 'llm'
  return false
}

export function workflowMediaOptions(config: Config) {
  return config.modelOperation
    ? ['modelOperation', 'mediaInput', 'voice'].filter(key => config[key] != null)
    : []
}

export function workflowInputSchema(value: unknown): Config | undefined {
  if (value == null) return undefined
  if (typeof value !== 'object' || Array.isArray(value)) {
    throw new Error('GraphSpec.inputSchema 必须是 JSON Schema 对象')
  }
  return value as Config
}

// Runtime only assigns reviewers for explicit ASSIGNED mode. SDK setters can
// switch the mode implicitly, so never emit a dormant reviewer list.
function normalizeApproval(config: Config) {
  const mode = text(config.approverMode).toUpperCase() || 'RUNNER'
  if (mode !== 'ASSIGNED' && mode !== 'RUNNER') throw new Error('人工确认的审批方式必须是 RUNNER 或 ASSIGNED')
  config.approverMode = mode
  if (mode === 'RUNNER') {
    delete config.approverUsers
    delete config.approverRoles
    delete config.allowRunnerApprove
  }
}

/** Convert Control's node-local pins back to SDK references without changing the Studio graph. */
export function workflowSdkExport(rawNodes: Config[], defaultModelId: string, warnings: string[]) {
  const defaultAliases = new Set<string>()
  const notices = new Set<string>()
  const modelNotice = '登记前请将未匹配授权的模型实例 ID 替换为「SDK 资源授权」中已勾选代码定义用途的模型别名。'
  const knowledgeNotice = '登记前请将未匹配授权的知识库编码替换为「SDK 资源授权」中已勾选代码定义用途的知识库别名。'
  const nodes = rawNodes.map((node): Config => {
    const type = text(node.type).toUpperCase()
    const config = { ...record(node.config) }
    assertGraphNodeConfig(type, config)
    const ref = record(node.ref)
    if (type === 'TOOL' && ('businessBinding' in config || ref.assetType === 'INTERNAL_READ'
      || text(ref.qualifiedName).startsWith('internal-read:'))) {
      throw new Error('SDK 无法保留独立流程的业务只读授权与版本，请使用工作流文件导出并在目标项目重新授权')
    }
    if (type === 'SUB_WORKFLOW' && !text(config.workflowId)) {
      throw new Error('SUB_WORKFLOW 导出需要 workflowId 和明确的正整数 versionId')
    }
    if (type === 'CODE' || type === 'SKILL') {
      for (const key of ['skillSnapshot', '__skillSnapshot', '__trustedIdentity', 'scriptApproved', 'sandboxApproved']) {
        delete config[key]
      }
    }
    const access = record(config.sdkResourceAccess)
    const bindings = records(access.bindings)
    const bases = records(config.sdkKnowledgeBindings)
    delete config.sdkResourceAccess
    delete config.sdkKnowledgeBindings
    delete config.expectedBaseId
    if (type === 'HUMAN_APPROVAL') normalizeApproval(config)

    function model(target: string, kind: string, rewrite = false) {
      const alias = boundAlias(bindings, kind, target)
      if (alias && target === defaultModelId && kind === 'MODEL') defaultAliases.add(alias)
      if (!alias) {
        if (rewrite) notices.add('登记前请为查询改写模型填写已获代码定义授权的别名，替换原模型实例 ID。')
        else if (target) notices.add(modelNotice)
        else notices.add('登记前请为需要模型的节点填写已获代码定义授权的模型别名。')
      }
      return alias || target
    }

    if (type === 'KNOWLEDGE_RETRIEVAL') {
      const codes = Array.isArray(config.knowledgeBaseCodes) ? config.knowledgeBaseCodes : []
      if (!codes.length) notices.add(knowledgeNotice)
      config.knowledgeBaseCodes = codes.map((code, index) => {
        const base = bases[index]
        const matches = base && base.code === code && text(code) && base.projectCode === access.projectCode
          && typeof base.baseId === 'number' && Number.isSafeInteger(base.baseId) && base.baseId > 0
        const alias = matches && boundAlias(bindings, 'KNOWLEDGE', String(base.baseId), base.workspaceId ?? null)
        if (!alias) notices.add(knowledgeNotice)
        return alias || code
      })
      if (config.queryRewriteEnabled === true) {
        config.queryRewriteModelInstanceId = model(text(config.queryRewriteModelInstanceId) || defaultModelId, 'MODEL', true)
      }
    } else if (type === 'KNOWLEDGE_WRITE') {
      notices.add('SDK 资源授权仅支持知识库检索。登记前请移除 KNOWLEDGE_WRITE 节点。')
    } else if (usesModel(type, config) || text(config.modelInstanceId)) {
      const operation = text(config.modelOperation)
      const kind = operation && operation !== 'LLM' ? 'MODEL_' + operation : 'MODEL'
      config.modelInstanceId = model(text(config.modelInstanceId) || defaultModelId, kind)
    }
    return { ...node, config }
  })

  // Multiple aliases may point to one model. Keep them on the individual nodes
  // instead of promoting an arbitrary alias to the workflow default.
  if (defaultModelId && !defaultAliases.size) notices.add(modelNotice)
  const defaultModel = defaultAliases.size > 1 ? '' : [...defaultAliases][0] || defaultModelId
  warnings.push(...notices)
  return { nodes, defaultModel }
}
