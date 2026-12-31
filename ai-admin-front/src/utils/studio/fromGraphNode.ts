import { assertGraphNodeConfig } from './graphConfig'
import { readBusinessBinding } from './businessRead'
import { marketBinding } from '@/utils/marketBinding'
import type { WorkflowCanvasSource, WorkflowGraphNode } from '@/types/agent'
import type {
  CanvasNodeKind,
  ConditionNodeConfig,
  HttpNodeConfig,
  InteractionNodeConfig,
  IntentClassifierNodeConfig,
  KnowledgeNodeConfig,
  ListOperation,
  LlmNodeConfig,
  PageActionNodeConfig,
  ParameterNodeConfig,
  SkillNodeConfig,
  SkillNodeMeta,
  ToolNodeConfig,
  UserInputNodeConfig,
  VariableAssignOperation,
  VariableAssignOperator,
} from '@/types/studio'
import {
  defaultErrorPolicy,
  defaultRetryPolicy,
  knowledgeRetrievalOverrides,
  llmMessagesValue,
  nodeCategory,
  graphLoopConfig,
  graphParallelConfig,
} from './defaults'
import {
  aggregateItemsValue,
  aggregateModeValue,
  arrayValue,
  classifierClassesValue,
  classifierStrategyValue,
  documentFormatValue,
  firstNonEmptyText,
  actionInputs,
  interactionBindingValue,
  interactionComponentValue,
  interactionTypeValue,
  isSdkDefinition,
  jsonValueRecord,
  numberValue,
  objectRecordValue,
  schemaValue,
  stringRecord,
  stringValue,
} from './values'
import { classifierOutputPorts, defaultPorts, interactionOutputPorts, userInputOutputPorts } from './ports'
import { toolRuntimeConfigExtras } from './toolConfig'
import { readSopRequirement } from './sopRequirement'

function normalizeInteractionOptions(raw: unknown): InteractionNodeConfig['options'] {
  if (!Array.isArray(raw)) return undefined
  const normalized: NonNullable<InteractionNodeConfig['options']> = []
  for (const item of raw) {
    if (typeof item === 'string' || typeof item === 'number' || typeof item === 'boolean') {
      const val = String(item).trim()
      if (val) normalized.push({ value: val, label: val })
    } else if (item && typeof item === 'object' && !Array.isArray(item)) {
      const rec = item as Record<string, unknown>
      const value = firstNonEmptyText(rec.value, rec.id, rec.key, rec.label)
      if (!value) continue
      const label = firstNonEmptyText(rec.label, rec.title, rec.name, value) || value
      const description = stringValue(rec.description).trim()
      const route = stringValue(rec.route).trim()
      normalized.push({
        value,
        label,
        ...(description ? { description } : {}),
        ...(route ? { route } : {}),
      })
    }
  }
  return normalized.length ? normalized : undefined
}

function normalizeInteractionActions(raw: unknown): InteractionNodeConfig['actions'] {
  if (!Array.isArray(raw)) return undefined
  const actions = raw
    .filter((item): item is Record<string, unknown> => Boolean(item) && typeof item === 'object' && !Array.isArray(item))
    .map((item) => ({ ...item }))
  return actions.length ? actions : undefined
}

function positiveIntValue(raw: unknown): number | undefined {
  if (typeof raw === 'number') {
    return Number.isSafeInteger(raw) && raw > 0 ? raw : undefined
  }
  if (typeof raw === 'string') {
    const trimmed = raw.trim()
    if (!/^[1-9]\d{0,15}$/.test(trimmed)) return undefined
    const parsed = Number(trimmed)
    return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : undefined
  }
  return undefined
}

function normalizeSkillIterationsValue(raw: unknown): number {
  if (raw == null || (typeof raw === 'string' && !raw.trim())) return 4
  const parsed = Number(raw)
  if (!Number.isFinite(parsed)) return 4
  return Math.max(1, Math.min(6, Math.round(parsed)))
}

function normalizeSkillScriptPath(raw: unknown): string {
  let trimmed = stringValue(raw).trim()
  while (trimmed.startsWith('./')) {
    trimmed = trimmed.slice(2)
  }
  return trimmed
}

function extractSnapshotMeta(rawSnapshot: unknown): SkillNodeMeta | undefined {
  if (!rawSnapshot || typeof rawSnapshot !== 'object' || Array.isArray(rawSnapshot)) return undefined
  const snap = rawSnapshot as Record<string, unknown>
  let packageManifest: Record<string, unknown> | null = null
  if (typeof snap.packageManifestJson === 'string' && snap.packageManifestJson.trim()) {
    try {
      const parsed = JSON.parse(snap.packageManifestJson)
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        packageManifest = parsed as Record<string, unknown>
      }
    } catch {
      packageManifest = null
    }
  } else if (snap.packageManifest && typeof snap.packageManifest === 'object' && !Array.isArray(snap.packageManifest)) {
    packageManifest = snap.packageManifest as Record<string, unknown>
  }
  const publisher = stringValue(snap.publisher).trim()
  const name = stringValue(snap.name).trim()
  const displayName = stringValue(snap.displayName).trim()
  const version = stringValue(snap.version).trim()
  const hasScripts = snap.hasScripts === true || String(snap.hasScripts).toLowerCase() === 'true'
  if (!publisher && !name && !displayName && !version && !packageManifest) return undefined
  return {
    ...(publisher ? { publisher } : {}),
    ...(name ? { name } : {}),
    ...(displayName ? { displayName } : {}),
    ...(version ? { version } : {}),
    hasScripts,
    packageManifest,
  }
}

const reservedVariableNames = new Set([
  'input', 'message', 'params', 'sys', 'env', 'conversation', 'nodeOutput', 'lastOutput',
  'previousOutput', 'route', 'lastRoute', 'var',
])
const variableOperators: readonly VariableAssignOperator[] = [
  'set', 'append', 'extend', 'clear', 'increment', 'decrement', 'multiply', 'divide',
]

function variableTargetKey(target: string, field: string) {
  const name = target.trim().replace(/^\$\./, '')
  const root = name.startsWith('conversation.') ? 'conversation.' : 'var.'
  const path = name.startsWith(root) ? name.slice(root.length) : name
  for (const part of path.split('.')) {
    if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(part) || part.startsWith('__') || reservedVariableNames.has(part)) {
      throw new Error(`VARIABLE_ASSIGN config.${field} 的赋值目标无效`)
    }
  }
  return root + path
}

function isConfigObject(value: unknown): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value)
}

/** Validate both directions before projecting either representation into the editor or GraphSpec. */
export function variableAssignmentFields(config: unknown) {
  if (!isConfigObject(config)) throw new Error('VARIABLE_ASSIGN config 必须是对象')
  const { assignments = {}, operations = [] } = config
  if (!isConfigObject(assignments)) throw new Error('VARIABLE_ASSIGN config.assignments 必须是对象')
  if (!Array.isArray(operations)) throw new Error('VARIABLE_ASSIGN config.operations 必须是数组')
  const keys = Object.keys(assignments)
  if (Boolean(keys.length) === Boolean(operations.length)) {
    throw new Error('VARIABLE_ASSIGN config.assignments 和 config.operations 必须且只能有一个非空')
  }
  if (keys.length) {
    const targets = new Set(keys.map(key => variableTargetKey(key, 'assignments')))
    if (targets.size !== keys.length) throw new Error('VARIABLE_ASSIGN config.assignments 有重复目标，请使用 operations')
    return { assignments: { ...assignments } }
  }
  const steps = Array.from(operations, (step: unknown, index): VariableAssignOperation => {
    const field = `operations[${index}]`
    if (!isConfigObject(step)) throw new Error(`VARIABLE_ASSIGN config.${field} 必须是对象`)
    const { target, operator = 'set' } = step
    if (typeof target !== 'string') throw new Error(`VARIABLE_ASSIGN config.${field}.target 必须是字符串`)
    variableTargetKey(target, field + '.target')
    const normalized = typeof operator === 'string' ? operator.trim().toLowerCase() : ''
    const name = variableOperators.find(candidate => candidate === normalized)
    if (!name) throw new Error(`VARIABLE_ASSIGN config.${field}.operator 无效`)
    return { ...step, target, operator: name }
  })
  return { operations: steps }
}

/** Restores Studio node configuration from GraphSpec. */
export function graphConfigToNodeData(
  kind: CanvasNodeKind,
  label: string,
  config: Record<string, unknown>,
  def: WorkflowCanvasSource,
  ref?: WorkflowGraphNode['ref'],
) {
  assertGraphNodeConfig(kind, config)
  const common = {
    label,
    kind,
    configVersion: 2 as const,
    ...readSopRequirement(config.sopRequirement),
    description: stringValue(config.description),
    outputAlias: stringValue(config.outputAlias),
    needsConfiguration: config.needsConfiguration === true,
    placeholderReason: stringValue(config.placeholderReason),
    marketRef: config.marketRef && typeof config.marketRef === 'object' && !Array.isArray(config.marketRef)
      ? objectRecordValue(config.marketRef)
      : undefined,
    source: isSdkDefinition(def) ? 'SDK' as const : 'CANVAS' as const,
    category: nodeCategory(kind),
    collapsed: config.ui && typeof config.ui === 'object'
      ? (config.ui as Record<string, unknown>).collapsed === true
      : false,
    inputs: defaultPorts(kind, 'input'),
    outputs: defaultPorts(kind, 'output', stringValue(config.outputAlias)),
    inputSchema: objectRecordValue(config.inputSchema),
    outputSchema: objectRecordValue(config.outputSchema),
    inputMapping: kind === 'pageAction' || kind === 'tool' || kind === 'mcp' ? {} : stringRecord(config.inputMapping),
    // Runtime makes one attempt when the existing graph omits a retry policy.
    retry: defaultRetryPolicy(),
    errorPolicy: defaultErrorPolicy(),
  }
  if (kind === 'userInput') {
    const fields = schemaValue(config.fields)
    const outputAlias = stringValue(config.outputAlias) || 'params'
    return {
      ...common,
      outputAlias,
      outputs: userInputOutputPorts(fields, outputAlias),
      userInputConfig: {
        fields,
        outputAlias,
      } satisfies UserInputNodeConfig,
    }
  }
  if (kind === 'interaction') {
    const fields = schemaValue(config.fields)
    const outputAlias = stringValue(config.outputAlias) || 'interaction_output'
    const message = stringValue(config.message)
    const options = normalizeInteractionOptions(config.options)
    const actions = normalizeInteractionActions(config.actions)
    const protectedAction = stringValue(config.protectedAction).trim()
    const interactionType = interactionTypeValue(config.interactionType)
    const interactionConfig = {
      interactionType,
      qualifiedName: stringValue(config.qualifiedName),
      binding: interactionBindingValue(config.binding),
      title: stringValue(config.title) || label,
      ...(message ? { message } : {}),
      component: interactionComponentValue(config.component, interactionType),
      fields,
      ...(options ? { options } : {}),
      ...(actions ? { actions } : {}),
      ...(protectedAction ? { protectedAction } : {}),
      dataExpression: stringValue(config.dataExpression),
      outputAlias,
      dataSources: objectRecordValue(config.dataSources),
      behavior: objectRecordValue(config.behavior),
      presentation: objectRecordValue(config.presentation),
      renderSchema: objectRecordValue(config.renderSchema),
    } satisfies InteractionNodeConfig
    return {
      ...common,
      outputAlias,
      outputs: interactionOutputPorts(interactionConfig, outputAlias),
      interactionConfig,
    }
  }
  if (kind === 'pageAction') {
    const outputAlias = stringValue(config.outputAlias) || 'page_action_result'
    const pageActionConfig = {
      projectCode: stringValue(config.projectCode),
      pageKey: stringValue(config.pageKey),
      routePattern: stringValue(config.routePattern),
      actionKey: stringValue(config.actionKey),
      title: stringValue(config.title) || label,
      confirm: config.confirm === true,
      args: actionInputs(config),
      outputAlias,
      metadata: objectRecordValue(config.metadata),
    } satisfies PageActionNodeConfig
    return {
      ...common,
      outputAlias,
      outputs: defaultPorts('pageAction', 'output', outputAlias),
      pageActionConfig,
    }
  }
  if (kind === 'llm') {
    const rawRepairRetries = config.schemaRepairRetries
    const hasRepairRetries = rawRepairRetries !== undefined && rawRepairRetries !== null && rawRepairRetries !== ''
      && Number.isFinite(Number(rawRepairRetries))
    return {
      ...common,
      llmConfig: {
        ...(config.publicUserOutput === true ? { publicUserOutput: true } : {}),
        modelInstanceId: stringValue(config.modelInstanceId) || def.modelInstanceId,
        messages: llmMessagesValue(config.messages),
        contextVariables: arrayValue(config.contextVariables),
        modelParams: objectRecordValue(config.modelParams),
        outputFormat: stringValue(config.outputFormat) === 'json' ? 'json' : 'text',
        structuredOutput: config.structuredOutput === true || stringValue(config.outputFormat) === 'json',
        strictJsonSchema: config.strictJsonSchema !== false,
        ...(hasRepairRetries
          ? { schemaRepairRetries: Math.max(0, Math.min(2, Math.round(Number(rawRepairRetries)))) }
          : {}),
        outputSchema: schemaValue(config.outputSchema),
        modelOperation: (['OCR','TTS','ASR'].includes(String(config.modelOperation)) ? config.modelOperation : '') as 'OCR'|'TTS'|'ASR'|'',
        mediaInput: String(config.mediaInput || ''),
        voice: String(config.voice || ''),
        visionEnabled: config.visionEnabled === true,
        visionInputs: arrayValue(config.visionInputs),
        memoryEnabled: config.memoryEnabled === true,
        memoryWindowSize: typeof config.memoryWindowSize === 'number'
          ? Math.max(1, Math.min(20, Math.round(config.memoryWindowSize)))
          : undefined,
        agentTools: arrayValue(config.agentTools),
        maxToolIterations: typeof config.maxToolIterations === 'number' ? config.maxToolIterations : undefined,
        promptTemplateMode: stringValue(config.promptTemplateMode) === 'simple' ? 'simple' : 'messages',
      } satisfies LlmNodeConfig,
    }
  }
  if (kind === 'tool') {
    if (config.businessBinding !== undefined || ref?.assetType === 'INTERNAL_READ' || ref?.qualifiedName?.startsWith('internal-read:')) {
      const binding = readBusinessBinding(config.businessBinding, ref)
      const reference = 'internal-read:' + binding.projectCode + ':' + binding.key
      const inputMapping = objectRecordValue(config.inputMapping)
      return {
        ...common,
        inputs: Object.keys(inputMapping).map(id => ({ id, name: id, type: 'any' as const })),
        toolConfig: {
          businessBinding: binding, ref: reference, qualifiedName: reference, projectCode: binding.projectCode, inputMapping,
        } satisfies ToolNodeConfig,
      }
    }
    const resolvedQualifiedName = firstNonEmptyText(ref?.qualifiedName, ref?.name)
    return {
      ...common,
      toolConfig: {
        assetReference: ref ? { ...ref } : undefined,
        ref: firstNonEmptyText(ref?.name, ref?.qualifiedName),
        qualifiedName: resolvedQualifiedName || null,
        projectCode: firstNonEmptyText(ref?.projectCode, config.projectCode) || null,
        ...(typeof config.httpApiAssetId === 'number' && Number.isInteger(config.httpApiAssetId)
          && config.httpApiAssetId > 0 ? { httpApiAssetId: config.httpApiAssetId } : {}),
        credentialRef: firstNonEmptyText(config.credentialRef),
        maxRequestTimeMs: numberValue(config.maxRequestTimeMs, 180000),
        inputMapping: actionInputs(config),
        mappingNote: stringValue(config.mappingNote),
        runtimeConfigExtras: toolRuntimeConfigExtras(config),
      } satisfies ToolNodeConfig,
    }
  }
  if (kind === 'condition') {
    const rawGroups = config.conditionGroups
    const groups = Array.isArray(rawGroups)
      ? rawGroups
          .filter((item): item is Record<string, unknown> => !!item && typeof item === 'object')
          .map((group) => ({
            ...group,
            id: stringValue(group.id),
            label: stringValue(group.label || group.name),
            logic: (stringValue(group.logic || group.logicalOperator).toUpperCase() === 'OR' ? 'OR' : 'AND') as 'AND' | 'OR',
            conditions: Array.isArray(group.conditions)
              ? group.conditions
                  .filter((c): c is Record<string, unknown> => !!c && typeof c === 'object')
                  .map((c) => ({
                    ...c,
                    left: stringValue(c.left || c.variable),
                    operator: stringValue(c.operator) || 'equals',
                    right: c.right !== undefined ? c.right : c.value,
                  }))
              : [],
          })) as ConditionNodeConfig['groups']
      : []
    return {
      ...common,
      conditionConfig: {
        groups,
        defaultRoute: stringValue(config.defaultRoute) || 'else',
      } satisfies ConditionNodeConfig,
    }
  }
  if (kind === 'parameter') {
    const modelId = firstNonEmptyText(config.modelInstanceId)
    return {
      ...common,
      parameterConfig: {
        mode: config.extractMode as ParameterNodeConfig['mode'],
        modelInstanceId: modelId,
        inputExpression: firstNonEmptyText(config.inputExpression),
        systemPrompt: stringValue(config.systemPrompt),
        userPrompt: firstNonEmptyText(config.userPrompt),
        modelParams: objectRecordValue(config.modelParams),
        fields: schemaValue(config.fields),
      } satisfies ParameterNodeConfig,
    }
  }
  if (kind === 'answer') {
    const template = stringValue(config.template)
    return {
      ...common,
      answerConfig: {
        template,
        ...(config.directAnswer === true ? { directAnswer: true } : {}),
        ...(config.continueAfterAnswer === true ? { continueAfterAnswer: true } : {}),
      },
    }
  }
  if (kind === 'code') {
    const rawLang = stringValue(config.language).toLowerCase()
    const isJs = rawLang === 'javascript' || rawLang === 'js'
    const isPy = rawLang === 'python' || rawLang === 'python3' || rawLang === 'py'
    const scripted = isJs || isPy
    const language = isPy ? 'python' as const : (isJs ? 'javascript' as const : 'expression' as const)
    const timeout = numberValue(config.timeoutMs, 0)
    const rawExecMode = stringValue(config.executionMode).trim().toUpperCase()
    if (rawExecMode === 'MANAGED') {
      return {
        ...common,
        codeConfig: {
          language: 'javascript' as const, executionMode: 'MANAGED' as const,
          executorProvider: stringValue(config.executorProvider),
          objective: stringValue(config.objective),
          outputs: { executionId: 'string', status: 'string', executorProvider: 'string' },
        },
      }
    }
    const executionMode = rawExecMode === 'SANDBOX' ? 'SANDBOX' as const : 'LIGHT' as const
    const environmentId = stringValue(config.environmentId).trim()
    return {
      ...common,
      codeConfig: {
        language,
        code: stringValue(config.code),
        ...(config.pluginProcess === true ? { pluginProcess: true as const } : {}),
        ...(scripted ? { inputs: stringRecord(config.inputs) } : {}),
        outputs: stringRecord(config.outputs),
        ...(scripted && executionMode === 'LIGHT' && timeout > 0 ? { timeoutMs: timeout } : {}),
        ...(scripted || rawExecMode === 'SANDBOX' ? { executionMode, environmentId } : {}),
      },
    }
  }
  if (kind === 'listOperator') {
    const operations: ListOperation[] = Array.isArray(config.operations)
      ? config.operations
          .filter((op): op is Record<string, unknown> => !!op && typeof op === 'object')
          .map((op) => {
            if (op.type === 'filter' && Array.isArray(op.conditions)) {
              return {
                ...op,
                logic: (stringValue(op.logic || op.logicalOperator).toUpperCase() === 'OR' ? 'OR' : 'AND') as 'AND' | 'OR',
                conditions: op.conditions
                  .filter((c): c is Record<string, unknown> => !!c && typeof c === 'object')
                  .map((c) => {
                    const fieldName = stringValue(c.field)
                    const fallbackLeft = fieldName
                      ? (fieldName.startsWith('item.') || fieldName === 'item' ? fieldName : `item.${fieldName}`)
                      : ''
                    return {
                      ...c,
                      left: stringValue(c.left || c.variable) || fallbackLeft,
                      operator: stringValue(c.operator) || 'equals',
                      right: c.right !== undefined ? c.right : c.value,
                    }
                  }),
              } as unknown as ListOperation
            }
            if (op.type === 'sort' && !op.order && op.direction) {
              return { ...op, order: stringValue(op.direction).toLowerCase() === 'desc' ? 'desc' : 'asc' } as unknown as ListOperation
            }
            return op as unknown as ListOperation
          })
      : []
    return {
      ...common,
      listConfig: {
        source: stringValue(config.source),
        operations,
      },
    }
  }
  if (kind === 'subWorkflow') {
    const versionId = config.versionId
    return {
      ...common,
      subWorkflowConfig: {
        workflowId: stringValue(config.workflowId),
        ...(stringValue(config.workflowName) ? { workflowName: stringValue(config.workflowName) } : {}),
        ...(typeof versionId === 'number' ? { versionId } : {}),
        ...(stringValue(config.versionLabel) ? { versionLabel: stringValue(config.versionLabel) } : {}),
        inputs: objectRecordValue(config.inputs),
        ...(config.allowPause === true ? { allowPause: true } : {}),
      },
    }
  }
  if (kind === 'classifier') {
    const modelInstanceId = stringValue(config.modelInstanceId)
    const rawStrategy = stringValue(config.strategy) || 'KEYWORD'
    const classifierConfig = {
      inputExpression: firstNonEmptyText(config.inputExpression) || 'input',
      strategy: classifierStrategyValue(rawStrategy),
      classes: classifierClassesValue(config.classes),
      defaultRoute: stringValue(config.defaultRoute) || 'else',
      modelInstanceId,
      confidenceThreshold: numberValue(config.confidenceThreshold, 0.7),
      llmPrompt: stringValue(config.llmPrompt),
      modelParams: objectRecordValue(config.modelParams),
    } satisfies IntentClassifierNodeConfig
    return {
      ...common,
      outputs: classifierOutputPorts(classifierConfig),
      classifierConfig,
    }
  }
  if (kind === 'aggregate') {
    return {
      ...common,
      aggregateConfig: {
        mode: aggregateModeValue(config.aggregateMode),
        items: aggregateItemsValue(config.items),
        template: stringValue(config.template),
      },
    }
  }
  if (kind === 'approval') {
    const outputAlias = stringValue(config.outputAlias) || 'approval_result'
    const onTimeout: 'fail' | 'route_timeout' = config.onTimeout === 'route_timeout' ? 'route_timeout' : 'fail'
    const approvalConfig = {
      title: stringValue(config.title) || '人工确认',
      prompt: stringValue(config.prompt) || '{{ lastOutput }}',
      ...(config.timeoutSeconds != null ? { timeoutSeconds: Number(config.timeoutSeconds) } : {}),
      defaultRoute: stringValue(config.defaultRoute) || 'approved',
      approverMode: (stringValue(config.approverMode).toUpperCase() === 'ASSIGNED' ? 'ASSIGNED' : 'RUNNER') as 'ASSIGNED' | 'RUNNER',
      approverUsers: (Array.isArray(config.approverUsers) ? config.approverUsers : [])
        .map((item: unknown) => {
          if (item && typeof item === 'object') {
            const record = item as Record<string, unknown>
            return { username: stringValue(record.username), displayName: stringValue(record.displayName) || undefined }
          }
          return { username: stringValue(item), displayName: undefined }
        })
        .filter((item) => item.username),
      approverRoles: arrayValue(config.approverRoles).map((role) => stringValue(role)).filter(Boolean),
      allowRunnerApprove: config.allowRunnerApprove === true,
      onTimeout,
      notifyWebhookFormat: (['standard', 'feishu', 'dingtalk', 'wecom'].includes(stringValue(config.notifyWebhookFormat))
        ? stringValue(config.notifyWebhookFormat)
        : (stringValue(config.notifyWebhookUrl) ? 'standard' : '')) as '' | 'standard' | 'feishu' | 'dingtalk' | 'wecom',
      notifyWebhookUrl: stringValue(config.notifyWebhookUrl) || '',
      notifyWebhookSecret: stringValue(config.notifyWebhookSecret) || '',
    }
    return {
      ...common,
      outputAlias,
      outputs: defaultPorts('approval', 'output', outputAlias, { approvalConfig }),
      approvalConfig,
    }
  }
  if (kind === 'loop') {
    const loopConfig = graphLoopConfig(config)
    return { ...common, outputAlias: loopConfig.outputAlias, loopConfig }
  }
  if (kind === 'parallel') {
    return { ...common, parallelConfig: graphParallelConfig(config) }
  }
  if (kind === 'knowledgeWrite') {
    return {
      ...common,
      knowledgeWriteConfig: {
        knowledgeBaseCode: stringValue(config.knowledgeBaseCode),
        titleExpression: stringValue(config.titleExpression) || '工作流写入',
        contentExpression: stringValue(config.contentExpression) || 'lastOutput',
      },
    }
  }
  if (kind === 'fileInput' || kind === 'fileOutput') {
    return {
      ...common,
      fileConfig: {
        sourceExpression: stringValue(config.sourceExpression) || (kind === 'fileInput' ? 'params.file' : 'lastOutput'),
        ...(kind === 'fileOutput' ? { fileName: stringValue(config.fileName) || 'report.txt' } : {}),
      },
    }
  }
  if (kind === 'documentExtract') {
    const maxChars = numberValue(config.maxChars, 0)
    return {
      ...common,
      documentExtractConfig: {
        sourceExpression: firstNonEmptyText(config.sourceExpression) || 'lastOutput',
        format: documentFormatValue(config.format),
        fields: schemaValue(config.fields),
        ...(maxChars > 0 ? { maxChars } : {}),
      },
    }
  }
  if (kind === 'mcp') {
    const retryAllowNonIdempotent = config.retryAllowNonIdempotent === true || config.retryAllowNonIdempotent === 'true'
    return {
      ...common,
      mcpConfig: {
        serverUrl: stringValue(config.serverUrl),
        serverRef: stringValue(config.serverRef),
        toolName: stringValue(config.toolName),
        credentialRef: stringValue(config.credentialRef),
        timeoutMs: numberValue(config.timeoutMs, 30000),
        headers: stringRecord(config.headers),
        inputMapping: objectRecordValue(config.inputMapping),
        retryAllowNonIdempotent,
      },
    }
  }
  if (kind === 'skill') {
    const outputAlias = firstNonEmptyText(config.outputAlias)
    const rawMode = stringValue(config.mode).trim().toUpperCase()
    const mode = rawMode === 'AI' ? 'AI' as const : 'SCRIPT' as const
    const modelInstanceId = typeof config.modelInstanceId === 'string' ? config.modelInstanceId.trim() : ''
    const skillMeta = extractSnapshotMeta(config.skillSnapshot)
    return {
      ...common,
      outputAlias,
      outputs: defaultPorts('skill', 'output', outputAlias),
      skillConfig: {
        skillId: positiveIntValue(config.skillId) ?? 0,
        skillVersionId: positiveIntValue(config.skillVersionId) ?? 0,
        mode,
        scriptPath: normalizeSkillScriptPath(config.scriptPath),
        environmentId: stringValue(config.environmentId).trim(),
        inputs: stringRecord(config.inputs),
        prompt: stringValue(config.prompt),
        ...(modelInstanceId ? { modelInstanceId } : {}),
        maxIterations: normalizeSkillIterationsValue(config.maxIterations),
      } satisfies SkillNodeConfig,
      ...(skillMeta ? { skillMeta } : {}),
    }
  }
  if (kind === 'http') {
    const nested = objectRecordValue(config.httpConfig)
    if (nested.marketBinding !== undefined) {
      return { ...common, marketRef: undefined, httpConfig: {
        method: 'GET', url: '', body: '', bodyType: 'none', headers: {}, timeoutMs: 30000,
        marketBinding: marketBinding(nested.marketBinding),
        pathParams: stringRecord(nested.pathParams), queryParams: stringRecord(nested.queryParams),
      } satisfies HttpNodeConfig }
    }
    return {
      ...common,
      httpConfig: {
        method: stringValue(config.method) || 'GET',
        url: stringValue(config.url),
        queryParams: stringRecord(config.queryParams),
        headers: stringRecord(config.headers),
        bodyType: (() => {
          const raw = stringValue(config.bodyType).toLowerCase()
          if (raw === 'x-www-form-urlencoded') return 'form-urlencoded'
          if (['json', 'text', 'form-urlencoded', 'form-data'].includes(raw)) {
            return raw as 'json' | 'text' | 'form-urlencoded' | 'form-data'
          }
          return 'none'
        })(),
        body: stringValue(config.body),
        timeoutMs: numberValue(config.timeoutMs, 30000),
        credentialRef: stringValue(config.credentialRef),
        ...(config.retryAllowNonIdempotent === true ? { retryAllowNonIdempotent: true } : {}),
      } satisfies HttpNodeConfig,
    }
  }
  if (kind === 'knowledge') {
    const rawEvidencePolicy = stringValue(config.evidencePolicy).trim().toUpperCase()
    return {
      ...common,
      knowledgeConfig: {
        knowledgeBaseCodes: arrayValue(config.knowledgeBaseCodes),
        ...(typeof config.expectedBaseId === 'number' && Number.isSafeInteger(config.expectedBaseId)
          ? { expectedBaseId: config.expectedBaseId } : {}),
        query: stringValue(config.query) || 'input',
        ...knowledgeRetrievalOverrides({
          topK: config.topK == null || config.topK === '' ? undefined : numberValue(config.topK, 5),
          similarityThreshold: config.similarityThreshold as number | undefined,
          searchMode: stringValue(config.searchMode) || undefined,
          rerankEnabled: typeof config.rerankEnabled === 'boolean' ? config.rerankEnabled : undefined,
        }),
        evidencePolicy: rawEvidencePolicy === 'OPTIONAL' ? 'OPTIONAL' : 'REQUIRED',
        ...(Array.isArray(config.metadataFilters) && config.metadataFilters.length
          ? {
              metadataFilters: config.metadataFilters
                .filter((item): item is Record<string, unknown> => Boolean(item) && typeof item === 'object')
                .map((item) => ({
                  field: (stringValue(item.field) || 'fileName') as import('@/types/studio').KnowledgeMetadataFilterField,
                  operator: (stringValue(item.operator) || 'equals') as import('@/types/studio').KnowledgeMetadataFilterOperator,
                  value: stringValue(item.value),
                })),
              metadataFilterLogic: stringValue(config.metadataFilterLogic).toUpperCase() === 'OR' ? 'OR' as const : 'AND' as const,
            }
          : {}),
        ...(config.contextWindowChunks != null && numberValue(config.contextWindowChunks, 0) > 0
          ? { contextWindowChunks: Math.min(3, Math.max(0, Math.round(numberValue(config.contextWindowChunks, 0)))) }
          : {}),
        ...(config.queryRewriteEnabled === true
          ? {
              queryRewriteEnabled: true,
              ...(config.maxRewriteQueries != null
                ? { maxRewriteQueries: Math.min(4, Math.max(1, Math.round(numberValue(config.maxRewriteQueries, 3)))) }
                : {}),
              ...(stringValue(config.queryRewriteModelInstanceId).trim()
                ? { queryRewriteModelInstanceId: stringValue(config.queryRewriteModelInstanceId).trim() }
                : {}),
            }
          : {}),
      } satisfies KnowledgeNodeConfig,
    }
  }
  if (kind === 'variable') {
    const fields = variableAssignmentFields(config)
    return {
      ...common,
      ...(fields.operations ? { variableOperations: fields.operations } : { assignments: fields.assignments }),
    }
  }
  return {
    ...common,
    assignments: jsonValueRecord(config.assignments),
    template: stringValue(config.template),
  }
}
