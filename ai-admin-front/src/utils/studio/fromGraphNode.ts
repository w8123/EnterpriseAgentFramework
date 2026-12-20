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
  LoopNodeConfig,
  PageActionNodeConfig,
  ParameterNodeConfig,
  SkillNodeConfig,
  SkillNodeMeta,
  ToolNodeConfig,
  UserInputNodeConfig,
} from '@/types/studio'
import {
  defaultErrorPolicy,
  defaultRetryPolicy,
  knowledgeRetrievalOverrides,
  llmMessagesValue,
  nodeCategory,
  normalizeLoopConfig,
  normalizeParallelConfig,
} from './defaults'
import {
  aggregateItemsValue,
  aggregateModeValue,
  arrayValue,
  classifierClassesValue,
  classifierStrategyValue,
  configuredReferenceValue,
  documentFormatValue,
  firstNonEmptyText,
  firstRecordValue,
  interactionBindingValue,
  interactionComponentValue,
  interactionTypeValue,
  isSdkDefinition,
  jsonValueRecord,
  knowledgeWriteModeValue,
  numberValue,
  objectRecordValue,
  schemaValue,
  stringRecord,
  stringValue,
} from './values'
import { classifierOutputPorts, defaultPorts, interactionOutputPorts, userInputOutputPorts } from './ports'
import { toolNestedConfigExtras, toolRuntimeConfigExtras } from './toolConfig'

function mergeNestedConfig(config: Record<string, unknown>, nestedKey: string): Record<string, unknown> {
  const nested = objectRecordValue(config[nestedKey])
  const merged: Record<string, unknown> = { ...nested }
  for (const [key, value] of Object.entries(config)) {
    if (key === nestedKey || value === undefined || value === null) continue
    if (typeof value === 'string' && value === '' && typeof nested[key] === 'string' && nested[key] !== '') continue
    if (Array.isArray(value) && value.length === 0 && Array.isArray(nested[key]) && (nested[key] as unknown[]).length > 0) continue
    merged[key] = value
  }
  return merged
}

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

/** Restores Studio node configuration from GraphSpec, including legacy fields. */
export function graphConfigToNodeData(
  kind: CanvasNodeKind,
  label: string,
  config: Record<string, unknown>,
  def: WorkflowCanvasSource,
  ref?: WorkflowGraphNode['ref'],
) {
  const common = {
    label,
    kind,
    configVersion: 2 as const,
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
    inputMapping: stringRecord(config.inputMapping),
    retry: defaultRetryPolicy(kind),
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
    const merged = mergeNestedConfig(config, 'interactionConfig')
    const fields = schemaValue(merged.fields)
    const outputAlias = stringValue(merged.outputAlias) || 'interaction_output'
    const message = stringValue(merged.message)
    const options = normalizeInteractionOptions(merged.options)
    const actions = normalizeInteractionActions(merged.actions)
    const protectedAction = stringValue(merged.protectedAction).trim()
    const interactionType = interactionTypeValue(merged.interactionType)
    const interactionConfig = {
      interactionType,
      qualifiedName: stringValue(merged.qualifiedName),
      binding: interactionBindingValue(merged.binding),
      title: stringValue(merged.title) || label,
      ...(message ? { message } : {}),
      component: interactionComponentValue(merged.component, interactionType),
      fields,
      ...(options ? { options } : {}),
      ...(actions ? { actions } : {}),
      ...(protectedAction ? { protectedAction } : {}),
      dataExpression: stringValue(merged.dataExpression),
      outputAlias,
      dataSources: objectRecordValue(merged.dataSources),
      behavior: objectRecordValue(merged.behavior),
      presentation: objectRecordValue(merged.presentation),
      renderSchema: objectRecordValue(merged.renderSchema),
    } satisfies InteractionNodeConfig
    return {
      ...common,
      outputAlias,
      outputs: interactionOutputPorts(interactionConfig, outputAlias),
      interactionConfig,
    }
  }
  if (kind === 'pageAction') {
    const merged = mergeNestedConfig(config, 'pageActionConfig')
    const outputAlias = stringValue(merged.outputAlias) || 'page_action_result'
    const pageActionConfig = {
      projectCode: stringValue(merged.projectCode),
      pageKey: stringValue(merged.pageKey),
      routePattern: stringValue(merged.routePattern) || stringValue(merged.route),
      actionKey: stringValue(merged.actionKey),
      title: stringValue(merged.title) || label,
      confirm: merged.confirm === true,
      args: stringRecord(merged.args || merged.inputMapping),
      outputAlias,
      metadata: objectRecordValue(merged.metadata),
    } satisfies PageActionNodeConfig
    return {
      ...common,
      outputAlias,
      outputs: defaultPorts('pageAction', 'output', outputAlias),
      pageActionConfig,
    }
  }
  if (kind === 'llm') {
    const nested = objectRecordValue(config.llmConfig)
    const merged = { ...nested, ...config }
    const systemPrompt = firstNonEmptyText(merged.systemPrompt, merged.prompt, def.systemPrompt)
    const userPrompt = firstNonEmptyText(merged.userPrompt, '{{ input }}')
    const rawRepairRetries = merged.schemaRepairRetries
    const hasRepairRetries = rawRepairRetries !== undefined && rawRepairRetries !== null && rawRepairRetries !== ''
      && Number.isFinite(Number(rawRepairRetries))
    return {
      ...common,
      llmConfig: {
        modelInstanceId: stringValue(merged.modelInstanceId) || def.modelInstanceId,
        systemPrompt,
        userPrompt,
        messages: llmMessagesValue(merged.messages, systemPrompt, userPrompt),
        contextVariables: arrayValue(merged.contextVariables),
        modelParams: firstRecordValue(config.modelParams, config.options, nested.modelParams, nested.options),
        outputFormat: stringValue(merged.outputFormat) === 'json' ? 'json' : 'text',
        structuredOutput: merged.structuredOutput === true || stringValue(merged.outputFormat) === 'json',
        strictJsonSchema: merged.strictJsonSchema !== false,
        ...(hasRepairRetries
          ? { schemaRepairRetries: Math.max(0, Math.min(2, Math.round(Number(rawRepairRetries)))) }
          : {}),
        outputSchema: schemaValue(merged.outputSchema),
        modelOperation: (['OCR','TTS','ASR'].includes(String(merged.modelOperation)) ? merged.modelOperation : '') as 'OCR'|'TTS'|'ASR'|'',
        mediaInput: String(merged.mediaInput || ''),
        voice: String(merged.voice || ''),
        visionEnabled: merged.visionEnabled === true,
        visionInputs: arrayValue(merged.visionInputs),
        memoryEnabled: merged.memoryEnabled === true,
        memoryWindowSize: typeof merged.memoryWindowSize === 'number'
          ? Math.max(1, Math.min(20, Math.round(merged.memoryWindowSize)))
          : undefined,
        agentTools: arrayValue(merged.agentTools),
        maxToolIterations: typeof merged.maxToolIterations === 'number' ? merged.maxToolIterations : undefined,
        promptTemplateMode: stringValue(merged.promptTemplateMode) === 'simple' ? 'simple' : 'messages',
      } satisfies LlmNodeConfig,
    }
  }
  if (kind === 'tool') {
    const nested = objectRecordValue(config.toolConfig)
    const configuredRef = firstNonEmptyText(
      configuredReferenceValue(config.ref),
      config.toolName,
      config.qualifiedName,
      configuredReferenceValue(nested.ref),
      nested.toolName,
      nested.qualifiedName,
    )
    const resolvedQualifiedName = firstNonEmptyText(
      ref?.qualifiedName,
      ref?.name,
      config.qualifiedName,
      configuredReferenceValue(config.ref),
      config.toolName,
      nested.qualifiedName,
      configuredReferenceValue(nested.ref),
      nested.toolName,
    )
    const topLevelInputMapping = objectRecordValue(config.inputMapping)
    const topLevelArgs = objectRecordValue(config.args)
    // Legacy Tool definitions used non-empty args as a generic mapping alias.
    // Only a deliberately empty args object carries the zero-parameter Runtime
    // contract and must survive as args={} rather than the legacy fallback.
    const usesArgs = Object.prototype.hasOwnProperty.call(config, 'args')
      && Object.keys(topLevelArgs).length === 0
      && (!Object.prototype.hasOwnProperty.call(config, 'inputMapping') || Object.keys(topLevelInputMapping).length === 0)
    return {
      ...common,
      toolConfig: {
        assetReference: ref ? { ...ref } : undefined,
        ref: firstNonEmptyText(ref?.name, ref?.qualifiedName, configuredRef),
        qualifiedName: resolvedQualifiedName || null,
        projectCode: firstNonEmptyText(ref?.projectCode, config.projectCode, nested.projectCode) || null,
        ...(typeof config.httpApiAssetId === 'number' && Number.isInteger(config.httpApiAssetId)
          && config.httpApiAssetId > 0 ? { httpApiAssetId: config.httpApiAssetId } : {}),
        credentialRef: firstNonEmptyText(config.credentialRef, nested.credentialRef),
        maxRequestTimeMs: numberValue(config.maxRequestTimeMs, 180000),
        inputMapping: usesArgs
          ? topLevelArgs
          : firstRecordValue(config.inputMapping, config.args, nested.inputMapping, nested.args),
        mappingNote: stringValue(config.mappingNote),
        argumentSource: usesArgs ? 'args' : 'inputMapping',
        runtimeConfigExtras: toolRuntimeConfigExtras(config),
        nestedConfigExtras: toolNestedConfigExtras(nested),
      } satisfies ToolNodeConfig,
    }
  }
  if (kind === 'condition') {
    const nested = objectRecordValue(config.conditionConfig)
    const merged = { ...nested, ...config }
    delete merged.conditionConfig
    const rawGroups = merged.conditionGroups ?? merged.groups ?? merged.cases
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
        defaultRoute: stringValue(merged.defaultRoute) || 'else',
      } satisfies ConditionNodeConfig,
    }
  }
  if (kind === 'parameter') {
    const nested = objectRecordValue(config.parameterConfig)
    const explicitMode = firstNonEmptyText(config.extractMode, config.mode, nested.extractMode, nested.mode)
    const modelId = firstNonEmptyText(config.modelInstanceId, nested.modelInstanceId)
    const instruction = firstNonEmptyText(config.instruction, nested.instruction)
    const isLlm = explicitMode
      ? explicitMode.toLowerCase() === 'llm'
      : Boolean(modelId || instruction)
    return {
      ...common,
      parameterConfig: {
        mode: isLlm ? 'llm' : 'expression',
        modelInstanceId: modelId,
        inputExpression: firstNonEmptyText(config.inputExpression, config.input, nested.inputExpression, nested.input),
        systemPrompt: firstNonEmptyText(config.systemPrompt, nested.systemPrompt, instruction),
        userPrompt: firstNonEmptyText(config.userPrompt, nested.userPrompt),
        modelParams: firstRecordValue(
          config.modelParams,
          config.options,
          nested.modelParams,
          nested.options,
        ),
        fields: schemaValue(config.fields || config.parameters || nested.fields || nested.parameters),
      } satisfies ParameterNodeConfig,
    }
  }
  if (kind === 'answer') {
    const template = firstNonEmptyText(config.template, config.answer, config.content, config.message)
      || '{{ lastOutput }}'
    const nestedAnswer = objectRecordValue(config.answerConfig)
    return {
      ...common,
      answerConfig: {
        template,
        ...(config.directAnswer === true || nestedAnswer.directAnswer === true
          ? { directAnswer: true }
          : {}),
        ...(config.continueAfterAnswer === true || nestedAnswer.continueAfterAnswer === true
          ? { continueAfterAnswer: true }
          : {}),
      },
      template,
      writeToAnswer: true,
    }
  }
  if (kind === 'code') {
    const nested = objectRecordValue(config.codeConfig)
    const merged = { ...nested, ...config }
    const rawLang = stringValue(merged.language).toLowerCase()
    const isJs = rawLang === 'javascript' || rawLang === 'js'
    const isPy = rawLang === 'python' || rawLang === 'python3' || rawLang === 'py'
    const scripted = isJs || isPy
    const language = isPy ? 'python' as const : (isJs ? 'javascript' as const : 'expression' as const)
    const timeout = numberValue(merged.timeoutMs, 0)
    const rawExecMode = stringValue(merged.executionMode).trim().toUpperCase()
    if (rawExecMode === 'MANAGED') {
      return {
        ...common,
        codeConfig: {
          language: 'javascript' as const, executionMode: 'MANAGED' as const,
          executorProvider: stringValue(merged.executorProvider),
          objective: stringValue(merged.objective),
          outputs: { executionId: 'string', status: 'string', executorProvider: 'string' },
        },
      }
    }
    const executionMode = rawExecMode === 'SANDBOX' ? 'SANDBOX' as const : 'LIGHT' as const
    const environmentId = stringValue(merged.environmentId).trim()
    return {
      ...common,
      codeConfig: {
        language,
        code: stringValue(merged.code),
        ...(merged.pluginProcess === true ? { pluginProcess: true as const } : {}),
        ...(scripted ? { inputs: stringRecord(merged.inputs) } : {}),
        outputs: stringRecord(merged.outputs),
        ...(scripted && executionMode === 'LIGHT' && timeout > 0 ? { timeoutMs: timeout } : {}),
        ...(scripted || rawExecMode === 'SANDBOX' ? { executionMode, environmentId } : {}),
      },
    }
  }
  if (kind === 'listOperator') {
    const nested = objectRecordValue(config.listConfig)
    const merged = { ...nested, ...config }
    const operations: ListOperation[] = Array.isArray(merged.operations)
      ? merged.operations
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
        source: stringValue(merged.source || merged.input),
        operations,
      },
    }
  }
  if (kind === 'subWorkflow') {
    const nested = objectRecordValue(config.subWorkflowConfig)
    const merged = { ...nested, ...config }
    const versionId = numberValue(merged.versionId, 0)
    return {
      ...common,
      subWorkflowConfig: {
        workflowId: stringValue(merged.workflowId),
        ...(stringValue(merged.workflowName) ? { workflowName: stringValue(merged.workflowName) } : {}),
        ...(versionId > 0 ? { versionId } : {}),
        ...(stringValue(merged.versionLabel) ? { versionLabel: stringValue(merged.versionLabel) } : {}),
        inputs: stringRecord(merged.inputs),
        ...(merged.allowPause === true ? { allowPause: true } : {}),
      },
    }
  }
  if (kind === 'classifier') {
    const nested = objectRecordValue(config.classifierConfig)
    const merged = { ...nested, ...config }
    delete merged.classifierConfig
    const modelInstanceId = stringValue(merged.modelInstanceId)
    const rawStrategy = stringValue(merged.strategy) || (modelInstanceId ? 'HYBRID' : 'KEYWORD')
    const classifierConfig = {
      inputExpression: firstNonEmptyText(merged.inputExpression, merged.input) || 'input',
      strategy: classifierStrategyValue(rawStrategy),
      classes: classifierClassesValue(merged.classes ?? merged.categories),
      defaultRoute: stringValue(merged.defaultRoute) || 'else',
      modelInstanceId,
      confidenceThreshold: numberValue(merged.confidenceThreshold, 0.7),
      llmPrompt: stringValue(merged.llmPrompt),
      modelParams: firstRecordValue(
        config.modelParams,
        config.options,
        nested.modelParams,
        nested.options,
      ),
    } satisfies IntentClassifierNodeConfig
    return {
      ...common,
      outputs: classifierOutputPorts(classifierConfig),
      classifierConfig,
    }
  }
  if (kind === 'aggregate') {
    const nested = objectRecordValue(config.aggregateConfig)
    const merged = { ...nested, ...config }
    return {
      ...common,
      aggregateConfig: {
        mode: aggregateModeValue(merged.aggregateMode || merged.mode),
        items: aggregateItemsValue(merged.items),
        template: stringValue(merged.template),
      },
    }
  }
  if (kind === 'approval') {
    const nested = objectRecordValue(config.approvalConfig)
    const merged = { ...nested, ...config }
    const outputAlias = stringValue(merged.outputAlias) || 'approval_result'
    const onTimeout = (stringValue(merged.onTimeout) === 'route_timeout' ? 'route_timeout' : 'fail') as 'fail' | 'route_timeout'
    const approvalConfig = {
      title: stringValue(merged.title) || '人工确认',
      prompt: stringValue(merged.prompt) || '{{ lastOutput }}',
      approvers: arrayValue(merged.approvers),
      timeoutSeconds: numberValue(merged.timeoutSeconds, 3600),
      defaultRoute: stringValue(merged.defaultRoute) || 'approved',
      approverMode: (stringValue(merged.approverMode).toUpperCase() === 'ASSIGNED' ? 'ASSIGNED' : 'RUNNER') as 'ASSIGNED' | 'RUNNER',
      approverUsers: (Array.isArray(merged.approverUsers) ? merged.approverUsers : [])
        .map((item: unknown) => {
          if (item && typeof item === 'object') {
            const record = item as Record<string, unknown>
            return { username: stringValue(record.username), displayName: stringValue(record.displayName) || undefined }
          }
          return { username: stringValue(item), displayName: undefined }
        })
        .filter((item) => item.username),
      approverRoles: arrayValue(merged.approverRoles).map((role) => stringValue(role)).filter(Boolean),
      allowRunnerApprove: merged.allowRunnerApprove === true,
      onTimeout,
      notifyWebhookFormat: (['standard', 'feishu', 'dingtalk', 'wecom'].includes(stringValue(merged.notifyWebhookFormat))
        ? stringValue(merged.notifyWebhookFormat)
        : (stringValue(merged.notifyWebhookUrl) ? 'standard' : '')) as '' | 'standard' | 'feishu' | 'dingtalk' | 'wecom',
      notifyWebhookUrl: stringValue(merged.notifyWebhookUrl) || '',
      notifyWebhookSecret: stringValue(merged.notifyWebhookSecret) || '',
    }
    return {
      ...common,
      outputAlias,
      outputs: defaultPorts('approval', 'output', outputAlias, { approvalConfig }),
      approvalConfig,
    }
  }
  if (kind === 'loop') {
    const nested = (config.loopConfig && typeof config.loopConfig === 'object'
      ? config.loopConfig
      : {}) as Record<string, unknown>
    return {
      ...common,
      loopConfig: normalizeLoopConfig({
        mode: (config.mode || nested.mode) === 'WHILE' ? 'WHILE' : 'FOREACH',
        parallelism: numberValue(config.parallelism ?? nested.parallelism, 1),
        errorMode: stringValue(config.errorMode || nested.errorMode) as LoopNodeConfig['errorMode'],
        breakConditions: (Array.isArray(config.breakConditions) ? config.breakConditions
          : Array.isArray(nested.breakConditions) ? nested.breakConditions : []) as LoopNodeConfig['breakConditions'],
        breakLogic: (config.breakLogic || nested.breakLogic) === 'OR' ? 'OR' : 'AND',
        loopVariables: (config.loopVariables || nested.loopVariables) as LoopNodeConfig['loopVariables'],
        collection: stringValue(config.collection || nested.collection || config.itemExpression || nested.itemExpression),
        itemAlias: stringValue(config.itemAlias || nested.itemAlias) || 'item',
        indexAlias: stringValue(config.indexAlias || nested.indexAlias) || 'index',
        outputAlias: stringValue(config.outputAlias || nested.outputAlias || config.loopKey || nested.loopKey) || 'loop_results',
        bodyOutput: stringValue(config.bodyOutput || nested.bodyOutput) || 'lastOutput',
        maxIterations: numberValue(config.maxIterations ?? nested.maxIterations, 100),
        bodyEntry: stringValue(config.bodyEntry || nested.bodyEntry),
        bodyExit: stringValue(config.bodyExit || nested.bodyExit),
        bodyNodeIds: arrayValue(config.bodyNodeIds || nested.bodyNodeIds),
      }),
    }
  }
  if (kind === 'parallel') {
    const nested = objectRecordValue(config.parallelConfig)
    const merged = { ...nested, ...config }
    const isDynamicMap = stringValue(merged.mode).trim().toUpperCase() === 'DYNAMIC_MAP'
    return {
      ...common,
      parallelConfig: normalizeParallelConfig({
        ...(isDynamicMap
          ? {
              mode: 'DYNAMIC_MAP' as const,
              itemsExpression: stringValue(merged.itemsExpression),
              itemAlias: stringValue(merged.itemAlias) || 'item',
              indexAlias: stringValue(merged.indexAlias) || 'index',
              maxItems: numberValue(merged.maxItems, 32),
              joinNodeId: stringValue(merged.joinNodeId),
            }
          : {}),
        maxConcurrency: numberValue(merged.maxConcurrency, 4),
        failureMode: stringValue(merged.failureMode) === 'CONTINUE' ? 'CONTINUE' : 'FAIL_FAST',
      }),
    }
  }
  if (kind === 'knowledgeWrite') {
    const nested = objectRecordValue(config.knowledgeWriteConfig)
    const merged = { ...nested, ...config }
    return {
      ...common,
      knowledgeWriteConfig: {
        knowledgeBaseCode: firstNonEmptyText(merged.knowledgeBaseCode, merged.knowledgeBaseGroupId),
        titleExpression: firstNonEmptyText(merged.title, merged.titleExpression) || '工作流写入',
        contentExpression: firstNonEmptyText(merged.content, merged.contentExpression) || 'lastOutput',
        tags: arrayValue(merged.tags),
        mode: knowledgeWriteModeValue(merged.writeMode || merged.mode),
      },
    }
  }
  if (kind === 'fileInput' || kind === 'fileOutput') {
    const merged = mergeNestedConfig(config, 'fileConfig')
    return {
      ...common,
      fileConfig: {
        sourceExpression: stringValue(merged.sourceExpression) || (kind === 'fileInput' ? 'params.file' : 'lastOutput'),
        ...(kind === 'fileOutput' ? { fileName: stringValue(merged.fileName) || 'report.txt' } : {}),
      },
    }
  }
  if (kind === 'documentExtract') {
    const merged = mergeNestedConfig(config, 'documentExtractConfig')
    const maxChars = numberValue(merged.maxChars, 0)
    return {
      ...common,
      documentExtractConfig: {
        sourceExpression: firstNonEmptyText(merged.sourceExpression, merged.source, merged.fileRef) || 'lastOutput',
        format: documentFormatValue(merged.format),
        fields: schemaValue(merged.fields),
        ...(maxChars > 0 ? { maxChars } : {}),
      },
    }
  }
  if (kind === 'mcp') {
    const nested = objectRecordValue(config.mcpConfig)
    const merged = { ...nested, ...config }
    const retryAllowNonIdempotent = merged.retryAllowNonIdempotent === true || merged.retryAllowNonIdempotent === 'true'
    return {
      ...common,
      mcpConfig: {
        serverUrl: stringValue(merged.serverUrl),
        serverRef: stringValue(merged.serverRef),
        toolName: stringValue(merged.toolName),
        credentialRef: stringValue(merged.credentialRef),
        timeoutMs: numberValue(merged.timeoutMs, 30000),
        headers: stringRecord(merged.headers),
        inputMapping: stringRecord(merged.inputMapping),
        retryAllowNonIdempotent,
      },
    }
  }
  if (kind === 'skill') {
    const merged = mergeNestedConfig(config, 'skillConfig')
    const rawMode = stringValue(merged.mode).trim().toUpperCase()
    const mode = rawMode === 'AI' ? 'AI' as const : 'SCRIPT' as const
    const modelInstanceId = positiveIntValue(merged.modelInstanceId)
    const skillMeta = extractSnapshotMeta(config.skillSnapshot)
    return {
      ...common,
      skillConfig: {
        skillId: positiveIntValue(merged.skillId) ?? 0,
        skillVersionId: positiveIntValue(merged.skillVersionId) ?? 0,
        mode,
        scriptPath: normalizeSkillScriptPath(merged.scriptPath),
        environmentId: stringValue(merged.environmentId).trim(),
        inputs: stringRecord(merged.inputs),
        prompt: stringValue(merged.prompt),
        ...(modelInstanceId !== undefined ? { modelInstanceId } : {}),
        maxIterations: normalizeSkillIterationsValue(merged.maxIterations),
      } satisfies SkillNodeConfig,
      ...(skillMeta ? { skillMeta } : {}),
    }
  }
  if (kind === 'http') {
    const nested = objectRecordValue(config.httpConfig)
    const merged = { ...nested, ...config }
    return {
      ...common,
      httpConfig: {
        method: stringValue(merged.method) || 'GET',
        url: stringValue(merged.url),
        queryParams: stringRecord(merged.queryParams),
        headers: stringRecord(merged.headers),
        bodyType: (() => {
          const raw = stringValue(merged.bodyType).toLowerCase()
          if (raw === 'x-www-form-urlencoded') return 'form-urlencoded'
          if (['json', 'text', 'form-urlencoded', 'form-data'].includes(raw)) {
            return raw as 'json' | 'text' | 'form-urlencoded' | 'form-data'
          }
          return 'none'
        })(),
        body: stringValue(merged.body),
        timeoutMs: numberValue(merged.timeoutMs, 30000),
        credentialRef: stringValue(merged.credentialRef),
        ...(merged.retryAllowNonIdempotent === true ? { retryAllowNonIdempotent: true } : {}),
      } satisfies HttpNodeConfig,
    }
  }
  if (kind === 'knowledge') {
    const nested = objectRecordValue(config.knowledgeConfig)
    const merged = { ...nested, ...config }
    delete merged.knowledgeConfig
    const rawEvidencePolicy = stringValue(merged.evidencePolicy).toUpperCase()
    return {
      ...common,
      knowledgeConfig: {
        knowledgeBaseCodes: arrayValue(merged.knowledgeBaseCodes),
        query: stringValue(merged.query) || 'input',
        ...knowledgeRetrievalOverrides({
          topK: merged.topK == null || merged.topK === '' ? undefined : numberValue(merged.topK, 5),
          similarityThreshold: merged.similarityThreshold == null ? undefined : numberValue(merged.similarityThreshold, 0.5),
          searchMode: stringValue(merged.searchMode) || undefined,
          rerankEnabled: typeof merged.rerankEnabled === 'boolean' ? merged.rerankEnabled : undefined,
        }),
        // Missing means a legacy graph. Keep its historical linear fallback semantics.
        evidencePolicy: rawEvidencePolicy === 'REQUIRED' ? 'REQUIRED' : 'OPTIONAL',
        ...(Array.isArray(merged.metadataFilters) && merged.metadataFilters.length
          ? {
              metadataFilters: merged.metadataFilters
                .filter((item): item is Record<string, unknown> => Boolean(item) && typeof item === 'object')
                .map((item) => ({
                  field: (stringValue(item.field) || 'fileName') as import('@/types/studio').KnowledgeMetadataFilterField,
                  operator: (stringValue(item.operator) || 'equals') as import('@/types/studio').KnowledgeMetadataFilterOperator,
                  value: stringValue(item.value),
                })),
              metadataFilterLogic: stringValue(merged.metadataFilterLogic).toUpperCase() === 'OR' ? 'OR' as const : 'AND' as const,
            }
          : {}),
        ...(merged.contextWindowChunks != null && numberValue(merged.contextWindowChunks, 0) > 0
          ? { contextWindowChunks: Math.min(3, Math.max(0, Math.round(numberValue(merged.contextWindowChunks, 0)))) }
          : {}),
        ...(merged.queryRewriteEnabled === true
          ? {
              queryRewriteEnabled: true,
              ...(merged.maxRewriteQueries != null
                ? { maxRewriteQueries: Math.min(4, Math.max(1, Math.round(numberValue(merged.maxRewriteQueries, 3)))) }
                : {}),
              ...(stringValue(merged.queryRewriteModelInstanceId).trim()
                ? { queryRewriteModelInstanceId: stringValue(merged.queryRewriteModelInstanceId).trim() }
                : {}),
            }
          : {}),
      } satisfies KnowledgeNodeConfig,
    }
  }
  if (kind === 'variable') {
    const rawOps = Array.isArray(config.operations) ? config.operations : []
    const variableOperations = rawOps
      .filter((item): item is Record<string, unknown> => Boolean(item) && typeof item === 'object')
      .map((item) => ({
        target: stringValue(item.target),
        operator: (stringValue(item.operator) || 'set') as import('@/types/studio').VariableAssignOperator,
        ...('value' in item ? { value: item.value } : {}),
      }))
      .filter((item) => Boolean(item.target))
    return {
      ...common,
      assignments: jsonValueRecord(config.assignments),
      ...(variableOperations.length ? { variableOperations } : {}),
    }
  }
  return {
    ...common,
    assignments: jsonValueRecord(config.assignments),
    template: stringValue(config.template),
    writeToAnswer: config.writeToAnswer !== false,
  }
}
