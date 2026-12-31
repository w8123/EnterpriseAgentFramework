import type { CanvasNodeKind } from '@/types/studio'
import { marketBinding } from '@/utils/marketBinding'

const nodeKinds = new Map<string, CanvasNodeKind>([
  ['USER_INPUT', 'userInput'],
  ['INTERACTION', 'interaction'],
  ['PAGE_ACTION', 'pageAction'],
  ['LLM', 'llm'],
  ['TOOL', 'tool'],
  ['IF_ELSE', 'condition'],
  ['VARIABLE_ASSIGN', 'variable'],
  ['TEMPLATE', 'template'],
  ['ANSWER', 'answer'],
  ['CODE', 'code'],
  ['INTENT_CLASSIFIER', 'classifier'],
  ['VARIABLE_AGGREGATOR', 'aggregate'],
  ['HUMAN_APPROVAL', 'approval'],
  ['LOOP', 'loop'],
  ['PARALLEL', 'parallel'],
  ['LIST_OPERATOR', 'listOperator'],
  ['SUB_WORKFLOW', 'subWorkflow'],
  ['KNOWLEDGE_WRITE', 'knowledgeWrite'],
  ['FILE_INPUT', 'fileInput'],
  ['FILE_OUTPUT', 'fileOutput'],
  ['DOCUMENT_EXTRACT', 'documentExtract'],
  ['MCP_CALL', 'mcp'],
  ['SKILL', 'skill'],
  ['PARAMETER_EXTRACT', 'parameter'],
  ['HTTP_REQUEST', 'http'],
  ['KNOWLEDGE_RETRIEVAL', 'knowledge'],
])

const canvasKinds = new Set<string>(nodeKinds.values())

export function graphNodeKindToCanvas(type: string): CanvasNodeKind {
  const kind = nodeKinds.get(type)
  if (!kind) throw new Error(`GraphSpec node.type must use a canonical value: ${type}`)
  return kind
}

export function assertKnowledgeRetrievalConfig(config: unknown): void {
  if (!config || typeof config !== 'object' || Array.isArray(config)) {
    throw new Error('KNOWLEDGE_RETRIEVAL config 必须是对象')
  }
  for (const key of ['knowledgeBaseCode', 'minScore']) {
    if (key in config) throw new Error('KNOWLEDGE_RETRIEVAL config.' + key + ' 已移除')
  }
  if ('knowledgeBaseCodes' in config && (!Array.isArray(config.knowledgeBaseCodes)
      || config.knowledgeBaseCodes.some(code => typeof code !== 'string' || !code.trim()))) {
    throw new Error('KNOWLEDGE_RETRIEVAL config.knowledgeBaseCodes 必须是非空编码组成的数组')
  }
  if ('similarityThreshold' in config && config.similarityThreshold !== undefined
      && (typeof config.similarityThreshold !== 'number' || !Number.isFinite(config.similarityThreshold))) {
    throw new Error('KNOWLEDGE_RETRIEVAL config.similarityThreshold 必须是数字')
  }
}

export function assertExtractMode(mode: unknown): asserts mode is 'expression' | 'llm' {
  if (mode !== 'expression' && mode !== 'llm') {
    throw new Error('PARAMETER_EXTRACT config.extractMode 必须是 expression 或 llm')
  }
}

// Canvas keeps typed editor state. A GraphSpec with both copies is ambiguous and cannot be resaved safely.
export function assertGraphNodeConfig(typeOrKind: string, config: Record<string, unknown>) {
  const kind = nodeKinds.get(typeOrKind) ?? typeOrKind
  if (!canvasKinds.has(kind) || kind === 'variable') return
  if (kind === 'http' && (config.marketRef !== undefined || config.marketBinding !== undefined)) {
    throw new Error('HTTP 请求不能直接配置 marketRef 或 marketBinding，请重新选择市场操作')
  }
  if (kind === 'http' && Object.prototype.hasOwnProperty.call(config, 'httpConfig')) {
    const http = config.httpConfig as Record<string, unknown> | null
    if (http && typeof http === 'object' && Object.prototype.hasOwnProperty.call(http, 'marketBinding')) {
      if (Object.keys(http).some(key => !['marketBinding', 'pathParams', 'queryParams'].includes(key))
        || ['pathParams', 'queryParams'].some(key => Object.prototype.hasOwnProperty.call(http, key)
          && (!http[key] || typeof http[key] !== 'object' || Array.isArray(http[key])))
        || ['url', 'method', 'headers', 'body', 'credentialRef', 'pathParams', 'queryParams']
          .some(key => Object.prototype.hasOwnProperty.call(config, key))) {
        throw new Error('市场操作节点不能混用普通 HTTP 请求配置')
      }
      marketBinding(http.marketBinding)
      return
    }
  }
  if (kind === 'approval' && 'onTimeout' in config && config.onTimeout !== 'fail' && config.onTimeout !== 'route_timeout') {
    throw new Error('HUMAN_APPROVAL config.onTimeout 必须是 fail 或 route_timeout')
  }
  if (kind === 'knowledge') assertKnowledgeRetrievalConfig(config)
  if (kind === 'knowledge' && 'evidencePolicy' in config && config.evidencePolicy !== 'REQUIRED' && config.evidencePolicy !== 'OPTIONAL') {
    throw new Error('KNOWLEDGE_RETRIEVAL config.evidencePolicy 必须是 REQUIRED 或 OPTIONAL')
  }
  if (kind === 'pageAction' || kind === 'tool' || kind === 'mcp') {
    for (const key of ['inputMapping', 'args']) {
      const value = config[key]
      if (key in config && (!value || typeof value !== 'object' || Array.isArray(value))) {
        throw new Error('GraphSpec ' + typeOrKind + ' config.' + key + ' 必须是对象')
      }
    }
  }
  if (kind === 'pageAction' && (('confirm' in config && typeof config.confirm !== 'boolean')
    || ('routePattern' in config && typeof config.routePattern !== 'string'))) {
    throw new Error('PAGE_ACTION 需要布尔值 confirm 和字符串 routePattern')
  }
  if (kind === 'interaction' && 'interactionType' in config && typeof config.interactionType !== 'string') {
    throw new Error('INTERACTION 的 interactionType 必须是字符串')
  }
  const field = kind === 'fileInput' || kind === 'fileOutput' ? 'fileConfig'
    : kind === 'listOperator' ? 'listConfig' : kind + 'Config'
  const retired = kind === 'llm' ? [field, 'systemPrompt', 'userPrompt', 'prompt', 'options', 'temperature', 'topP', 'maxTokens']
    : kind === 'template' ? [field, 'content']
    : kind === 'aggregate' ? [field, 'mode']
    : kind === 'condition' ? [field, 'groups', 'cases', 'conditions']
    : kind === 'parameter' ? [field, 'parameters', 'mode', 'input']
    : kind === 'classifier' ? [field, 'categories', 'input']
    : kind === 'mcp' ? [field, 'arguments', 'args']
    : kind === 'listOperator' ? [field, 'input']
    : kind === 'subWorkflow' ? [field, 'workflowCode', 'inputMapping']
    : kind === 'fileInput' || kind === 'documentExtract' ? [field, 'source', 'fileRef']
    : kind === 'fileOutput' ? [field, 'source', 'fileNameExpression', 'contentExpression']
    : kind === 'knowledgeWrite' ? [field, 'title', 'content', 'writeMode', 'mode', 'tags']
    : kind === 'answer' ? [field, 'answer', 'content', 'message']
    : kind === 'approval' ? [field, 'approvers', 'assignees', 'assigneeMode', 'approverUserIds', 'approverRoleCodes', 'timeoutAction']
    : kind === 'pageAction' ? [field, 'route', 'confirmRequired']
    : kind === 'interaction' ? [field, 'mode', 'type', 'renderer', 'actionKey']
    : kind === 'tool' ? [field, 'qualifiedName', 'ref', 'toolName', 'arguments']
    : kind === 'loop' ? [field, 'itemExpression', 'loopKey'] : [field]
  const invalid = retired.find(key => Object.prototype.hasOwnProperty.call(config, key))
  if (invalid && kind === 'mcp') throw new Error('MCP_CALL 不支持 config.' + invalid + '，请使用 inputMapping')
  if (invalid) throw new Error(`GraphSpec ${typeOrKind} 不支持 config.${invalid}，请使用新版节点配置。`)
  if (kind === 'subWorkflow') {
    if ('inputs' in config && (!config.inputs || typeof config.inputs !== 'object' || Array.isArray(config.inputs))) {
      throw new Error('SUB_WORKFLOW config.inputs 必须是对象')
    }
    if ((config.versionId !== undefined || config.workflowId)
      && (typeof config.versionId !== 'number' || !Number.isSafeInteger(config.versionId) || config.versionId < 1)) {
      throw new Error('SUB_WORKFLOW config.versionId 必须是安全正整数')
    }
  }
  if (kind === 'parameter') assertExtractMode(config.extractMode)
}
