import { readBusinessBinding } from './businessRead'
import { marketBinding } from '@/utils/marketBinding'
import type { WorkflowCanvasSource, WorkflowGraphNode } from '@/types/agent'
import type { CanvasNode, SkillNodeConfig } from '@/types/studio'
import {
  canvasKindValue,
  defaultAggregateConfig,
  defaultApprovalConfig,
  defaultClassifierConfig,
  defaultCodeConfig,
  defaultListOperatorConfig,
  defaultSubWorkflowConfig,
  defaultConditionConfig,
  defaultDocumentExtractConfig,
  defaultHttpConfig,
  defaultInteractionConfig,
  defaultKnowledgeConfig,
  defaultKnowledgeWriteConfig,
  defaultLlmConfig,
  defaultLlmMessages,
  defaultLoopConfig,
  defaultMcpConfig,
  defaultSkillConfig,
  defaultPageActionConfig,
  defaultParameterConfig,
  defaultToolConfig,
  defaultUserInputConfig,
  knowledgeRetrievalOverrides,
  normalizeLoopConfig,
  normalizeParallelConfig,
} from './defaults'
import { normalizeParams } from './values'
import { assertExtractMode, assertGraphNodeConfig, assertKnowledgeRetrievalConfig } from './graphConfig'
import { variableAssignmentFields } from './fromGraphNode'
import {
  defaultPorts,
  dynamicOutputPorts,
  interactionFieldsForGraph,
  interactionOutputPorts,
  userInputOutputPorts,
} from './ports'
import { graphSopRequirement } from './sopRequirement'

/** Converts an authored Studio node into its GraphSpec execution contract. */
export function canvasNodeToGraphNode(node: CanvasNode, base: WorkflowCanvasSource): WorkflowGraphNode {
  const common = commonNodeConfig(node)
  if (node.data.kind === 'userInput') {
    const userInput = node.data.userInputConfig || defaultUserInputConfig()
    const outputAlias = userInput.outputAlias || node.data.outputAlias || 'params'
    return {
      id: node.id,
      type: 'USER_INPUT',
      name: node.data.label,
      ...graphNodeChrome(node),
      outputs: userInputOutputPorts(userInput.fields || [], outputAlias),
      config: {
        ...common,
        fields: userInput.fields || [],
        outputAlias,
      },
    }
  }
  if (node.data.kind === 'interaction') {
    const interaction = node.data.interactionConfig || defaultInteractionConfig()
    const outputAlias = interaction.outputAlias || node.data.outputAlias || 'interaction_output'
    const fields = interactionFieldsForGraph(interaction.fields || [])
    const extraFields = {
      ...(interaction.message !== undefined && interaction.message !== '' ? { message: interaction.message } : {}),
      ...(interaction.options?.length ? { options: interaction.options.map((opt) => ({ ...opt })) } : {}),
      ...(interaction.actions?.length ? { actions: interaction.actions.map((act) => ({ ...act })) } : {}),
      ...(interaction.protectedAction ? { protectedAction: interaction.protectedAction } : {}),
    }
    return {
      id: node.id,
      type: 'INTERACTION',
      name: node.data.label,
      ...graphNodeChrome(node),
      outputs: interactionOutputPorts(interaction, outputAlias),
      ref: interaction.qualifiedName ? {
        kind: 'INTERACTION',
        name: interaction.qualifiedName,
        qualifiedName: interaction.qualifiedName,
      } : undefined,
      config: {
        ...common,
        interactionType: interaction.interactionType || 'COLLECT_INPUT',
        qualifiedName: interaction.qualifiedName,
        binding: interaction.binding || { sourceKind: 'NONE' },
        title: interaction.title || node.data.label,
        ...extraFields,
        component: interaction.component || 'FORM',
        fields,
        dataExpression: interaction.dataExpression,
        outputAlias,
        dataSources: interaction.dataSources || {},
        behavior: interaction.behavior || {},
        presentation: interaction.presentation || {},
        renderSchema: interaction.renderSchema || {},
      },
    }
  }
  if (node.data.kind === 'pageAction') {
    const pageAction = node.data.pageActionConfig || defaultPageActionConfig()
    const outputAlias = pageAction.outputAlias || node.data.outputAlias || 'page_action_result'
    return {
      id: node.id,
      type: 'PAGE_ACTION',
      name: node.data.label,
      ...graphNodeChrome(node),
      outputs: defaultPorts('pageAction', 'output', outputAlias),
      config: {
        ...common,
        actionKey: pageAction.actionKey,
        projectCode: pageAction.projectCode,
        pageKey: pageAction.pageKey,
        routePattern: pageAction.routePattern,
        title: pageAction.title || node.data.label,
        confirm: pageAction.confirm === true,
        inputMapping: pageAction.args || {},
        outputAlias,
        metadata: pageAction.metadata || {},
      },
    }
  }
  if (node.data.kind === 'llm') {
    const llm = node.data.llmConfig || defaultLlmConfig(base)
    const schemaRepairRetries =
      typeof llm.schemaRepairRetries === 'number' && Number.isFinite(llm.schemaRepairRetries)
        ? Math.max(0, Math.min(2, Math.round(llm.schemaRepairRetries)))
        : undefined
    return {
      id: node.id,
      type: 'LLM',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        modelInstanceId: llm.modelInstanceId || (llm.modelOperation ? undefined : base.modelInstanceId),
        ...(llm.publicUserOutput === true ? { publicUserOutput: true } : {}),
        ...(llm.modelOperation ? { modelOperation: llm.modelOperation, mediaInput: llm.mediaInput, voice: llm.voice } : {}),
        messages: llm.messages ?? defaultLlmMessages(base.systemPrompt || '', '{{ input }}'),
        contextVariables: llm.contextVariables || [],
        modelParams: normalizeParams(llm.modelParams),
        outputFormat: llm.outputFormat || 'text',
        structuredOutput: llm.structuredOutput === true || llm.outputFormat === 'json',
        strictJsonSchema: llm.strictJsonSchema !== false,
        ...(schemaRepairRetries !== undefined ? { schemaRepairRetries } : {}),
        outputSchema: llm.outputSchema || [],
        visionEnabled: llm.visionEnabled === true,
        visionInputs: llm.visionInputs || [],
        ...(llm.memoryEnabled === true ? { memoryEnabled: true } : {}),
        ...(llm.memoryEnabled === true || llm.memoryWindowSize !== undefined
          ? { memoryWindowSize: Math.max(1, Math.min(20, Number(llm.memoryWindowSize || 6))) } : {}),
        ...(llm.agentTools?.length ? { agentTools: llm.agentTools } : {}),
        ...(Number.isFinite(llm.maxToolIterations) ? { maxToolIterations: llm.maxToolIterations } : {}),
        promptTemplateMode: llm.promptTemplateMode || 'messages',
      },
    }
  }
  if (canvasKindValue(node.data.kind) === 'tool') {
    const tool = node.data.toolConfig || defaultToolConfig()
    if (tool.businessBinding) {
      const businessBinding = readBusinessBinding(tool.businessBinding, tool.assetReference)
      const { projectCode, key } = businessBinding
      const reference = 'internal-read:' + projectCode + ':' + key
      const outputAlias = node.data.outputAlias?.trim()
      return {
        id: node.id, type: 'TOOL', name: node.data.label, ...graphNodeChrome(node),
        ref: { kind: 'TOOL', qualifiedName: reference, projectCode },
        config: { businessBinding, inputMapping: tool.inputMapping || {}, ...(outputAlias ? { outputAlias } : {}) },
      }
    }
    const { inputMapping: _canvasInputMapping, ...toolCommon } = common
    const runtimeInput = tool.inputMapping || {}
    return {
      id: node.id,
      type: 'TOOL',
      name: node.data.label,
      ...graphNodeChrome(node),
      ref: {
        ...tool.assetReference,
        kind: 'TOOL',
        name: tool.ref,
        qualifiedName: tool.qualifiedName || tool.ref,
        projectCode: tool.projectCode,
      },
      config: {
        ...tool.runtimeConfigExtras,
        ...toolCommon,
        ...(tool.httpApiAssetId ? { httpApiAssetId: tool.httpApiAssetId } : {}),
        inputMapping: runtimeInput,
        mappingNote: tool.mappingNote,
        maxRequestTimeMs: tool.maxRequestTimeMs || 180000,
        credentialRef: tool.credentialRef,
      },
    }
  }
  if (node.data.kind === 'condition') {
    const condition = node.data.conditionConfig || defaultConditionConfig()
    return {
      id: node.id,
      type: 'IF_ELSE',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        conditionGroups: condition.groups || [],
        defaultRoute: condition.defaultRoute || 'else',
      },
    }
  }
  if (node.data.kind === 'variable') {
    return {
      id: node.id,
      type: 'VARIABLE_ASSIGN',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        ...variableAssignmentFields({ assignments: node.data.assignments, operations: node.data.variableOperations }),
      },
    }
  }
  if (node.data.kind === 'template') {
    return {
      id: node.id,
      type: 'TEMPLATE',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        template: node.data.template || '',
        // TEMPLATE is an intermediate transform node; ANSWER owns final user response.
        writeToAnswer: false,
      },
    }
  }
  if (node.data.kind === 'answer') {
    return {
      id: node.id,
      type: 'ANSWER',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        template: node.data.answerConfig?.template ?? '',
        writeToAnswer: true,
        ...(node.data.answerConfig?.directAnswer ? { directAnswer: true } : {}),
        ...(node.data.answerConfig?.continueAfterAnswer ? { continueAfterAnswer: true } : {}),
      },
    }
  }
  if (node.data.kind === 'code') {
    const code = node.data.codeConfig || defaultCodeConfig()
    if (code.executionMode === 'MANAGED') {
      const task = {
        executionMode: 'MANAGED' as const,
        executorProvider: code.executorProvider || '',
        objective: code.objective?.trim() || '',
        outputs: { executionId: 'string', status: 'string', executorProvider: 'string' },
      }
      return {
        id: node.id, type: 'CODE', name: node.data.label, ...graphNodeChrome(node),
        config: { ...common, ...task },
      }
    }
    const scripted = code.language === 'javascript' || code.language === 'python'
    const executionMode = code.executionMode === 'SANDBOX' ? 'SANDBOX' as const : 'LIGHT' as const
    const environmentId = String(code.environmentId || '').trim()
    const normalizedCodeConfig = scripted
      ? {
          language: code.language,
          code: code.code || '',
          inputs: code.inputs || {},
          outputs: code.outputs || {},
          executionMode,
          environmentId,
          ...(executionMode === 'LIGHT' && code.timeoutMs ? { timeoutMs: code.timeoutMs } : {}),
        }
      : {
          language: 'expression' as const,
          code: '',
          outputs: code.outputs || {},
          ...(code.executionMode === 'SANDBOX' ? { executionMode: 'SANDBOX' as const, environmentId } : {}),
        }
    return {
      id: node.id,
      type: 'CODE',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        ...normalizedCodeConfig,
        ...(code.pluginProcess ? { pluginProcess: true } : {}),
      },
    }
  }
  if (node.data.kind === 'classifier') {
    const classifier = node.data.classifierConfig || defaultClassifierConfig()
    assertGraphNodeConfig('classifier', { ...classifier })
    return {
      id: node.id,
      type: 'INTENT_CLASSIFIER',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        inputExpression: classifier.inputExpression || 'input',
        strategy: classifier.strategy || 'KEYWORD',
        classes: classifier.classes || [],
        defaultRoute: classifier.defaultRoute || 'else',
        modelInstanceId: classifier.modelInstanceId || '',
        confidenceThreshold: classifier.confidenceThreshold ?? 0.7,
        llmPrompt: classifier.llmPrompt || '',
        modelParams: normalizeParams(classifier.modelParams),
      },
    }
  }
  if (node.data.kind === 'aggregate') {
    const aggregate = node.data.aggregateConfig || defaultAggregateConfig()
    return {
      id: node.id,
      type: 'VARIABLE_AGGREGATOR',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        aggregateMode: aggregate.mode || 'object',
        items: aggregate.items || [],
        template: aggregate.template || '',
      },
    }
  }
  if (node.data.kind === 'approval') {
    const approval = node.data.approvalConfig || defaultApprovalConfig()
    const outputAlias = node.data.outputAlias || 'approval_result'
    return {
      id: node.id,
      type: 'HUMAN_APPROVAL',
      name: node.data.label,
      ...graphNodeChrome(node),
      outputs: defaultPorts('approval', 'output', outputAlias, { approvalConfig: approval }),
      config: {
        ...common,
        outputAlias,
        title: approval.title,
        prompt: approval.prompt,
        ...(approval.timeoutSeconds != null ? { timeoutSeconds: approval.timeoutSeconds } : {}),
        defaultRoute: approval.defaultRoute || 'approved',
        onTimeout: approval.onTimeout ?? 'fail',
        ...(approval.notifyWebhookUrl?.trim()
          ? {
              notifyWebhookFormat: approval.notifyWebhookFormat || 'standard',
              notifyWebhookUrl: approval.notifyWebhookUrl.trim(),
              ...(approval.notifyWebhookSecret?.trim() ? { notifyWebhookSecret: approval.notifyWebhookSecret.trim() } : {}),
            }
          : {}),
        approverMode: approval.approverMode === 'ASSIGNED' ? 'ASSIGNED' : 'RUNNER',
        ...(approval.approverMode === 'ASSIGNED'
          ? {
              approverUsers: approval.approverUsers || [],
              approverRoles: approval.approverRoles || [],
              allowRunnerApprove: Boolean(approval.allowRunnerApprove),
            }
          : {}),
      },
    }
  }
  if (node.data.kind === 'loop' || node.data.kind === 'parallel') {
    const loop = node.data.kind === 'loop'
    const plan = loop
      ? normalizeLoopConfig(node.data.loopConfig || defaultLoopConfig())
      : normalizeParallelConfig(node.data.parallelConfig)
    return {
      id: node.id,
      type: loop ? 'LOOP' : 'PARALLEL',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: { ...common, ...plan },
    }
  }
  if (node.data.kind === 'listOperator') {
    const list = node.data.listConfig || defaultListOperatorConfig()
    return {
      id: node.id,
      type: 'LIST_OPERATOR',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        source: list.source,
        operations: list.operations,
      },
    }
  }
  if (node.data.kind === 'subWorkflow') {
    const sub = node.data.subWorkflowConfig || defaultSubWorkflowConfig()
    assertGraphNodeConfig('subWorkflow', { ...sub })
    return {
      id: node.id,
      type: 'SUB_WORKFLOW',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        workflowId: sub.workflowId,
        ...(sub.workflowName ? { workflowName: sub.workflowName } : {}),
        versionId: sub.versionId,
        ...(sub.versionLabel ? { versionLabel: sub.versionLabel } : {}),
        inputs: sub.inputs || {},
        ...(sub.allowPause === true ? { allowPause: true } : {}),
      },
    }
  }
  if (node.data.kind === 'knowledgeWrite') {
    const knowledgeWrite = node.data.knowledgeWriteConfig || defaultKnowledgeWriteConfig()
    return {
      id: node.id,
      type: 'KNOWLEDGE_WRITE',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        knowledgeBaseCode: knowledgeWrite.knowledgeBaseCode,
        titleExpression: knowledgeWrite.titleExpression,
        contentExpression: knowledgeWrite.contentExpression,
      },
    }
  }
  if (node.data.kind === 'fileInput' || node.data.kind === 'fileOutput') {
    const output = node.data.kind === 'fileOutput'
    const fileConfig = node.data.fileConfig || (output
      ? { sourceExpression: 'lastOutput', fileName: 'report.txt' }
      : { sourceExpression: 'params.file' })
    return {
      id: node.id, type: output ? 'FILE_OUTPUT' : 'FILE_INPUT', name: node.data.label,
      ...graphNodeChrome(node),
      config: { ...common, ...fileConfig },
    }
  }
  if (node.data.kind === 'documentExtract') {
    const documentExtract = node.data.documentExtractConfig || defaultDocumentExtractConfig()
    return {
      id: node.id,
      type: 'DOCUMENT_EXTRACT',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        sourceExpression: documentExtract.sourceExpression,
        format: documentExtract.format,
        fields: documentExtract.fields,
        ...(typeof documentExtract.maxChars === 'number' && documentExtract.maxChars > 0
          ? { maxChars: documentExtract.maxChars }
          : {}),
      },
    }
  }
  if (node.data.kind === 'mcp') {
    const mcp = node.data.mcpConfig || defaultMcpConfig()
    const retryAllowNonIdempotent = Boolean(mcp.retryAllowNonIdempotent)
    return {
      id: node.id,
      type: 'MCP_CALL',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        ...(mcp.serverUrl ? { serverUrl: mcp.serverUrl } : {}),
        ...(mcp.serverRef ? { serverRef: mcp.serverRef } : {}),
        toolName: mcp.toolName,
        ...(mcp.credentialRef ? { credentialRef: mcp.credentialRef } : {}),
        ...(mcp.timeoutMs ? { timeoutMs: mcp.timeoutMs } : {}),
        ...(mcp.headers && Object.keys(mcp.headers).length ? { headers: mcp.headers } : {}),
        inputMapping: mcp.inputMapping,
        ...(retryAllowNonIdempotent ? { retryAllowNonIdempotent: true } : {}),
      },
    }
  }
  if (node.data.kind === 'skill') {
    const rawSkill = node.data.skillConfig || defaultSkillConfig()
    const skillId = typeof rawSkill.skillId === 'number' && Number.isSafeInteger(rawSkill.skillId) && rawSkill.skillId > 0
      ? rawSkill.skillId
      : 0
    const skillVersionId = typeof rawSkill.skillVersionId === 'number' && Number.isSafeInteger(rawSkill.skillVersionId) && rawSkill.skillVersionId > 0
      ? rawSkill.skillVersionId
      : 0
    const mode = String(rawSkill.mode || '').trim().toUpperCase() === 'AI' ? 'AI' as const : 'SCRIPT' as const
    let scriptPath = String(rawSkill.scriptPath || '').trim()
    while (scriptPath.startsWith('./')) {
      scriptPath = scriptPath.slice(2)
    }
    const environmentId = String(rawSkill.environmentId || '').trim()
    const inputs: Record<string, string> = {}
    for (const [key, value] of Object.entries(rawSkill.inputs || {})) {
      const cleanKey = key.trim()
      if (cleanKey) inputs[cleanKey] = value == null ? '' : String(value)
    }
    const prompt = String(rawSkill.prompt || '')
    const modelInstanceId = typeof rawSkill.modelInstanceId === 'string' ? rawSkill.modelInstanceId.trim() : ''
    const rawMaxIter = Number(rawSkill.maxIterations)
    const maxIterations = Number.isFinite(rawMaxIter)
      ? Math.max(1, Math.min(6, Math.round(rawMaxIter)))
      : 4
    const normalizedSkillConfig: SkillNodeConfig = {
      skillId,
      skillVersionId,
      mode,
      scriptPath,
      environmentId,
      inputs,
      prompt,
      ...(modelInstanceId ? { modelInstanceId } : {}),
      maxIterations,
    }
    return {
      id: node.id,
      type: 'SKILL',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        ...normalizedSkillConfig,
      },
    }
  }
  if (node.data.kind === 'parameter') {
    const parameter = node.data.parameterConfig || defaultParameterConfig()
    assertExtractMode(parameter.mode)
    return {
      id: node.id,
      type: 'PARAMETER_EXTRACT',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        extractMode: parameter.mode,
        modelInstanceId: parameter.modelInstanceId,
        inputExpression: parameter.inputExpression,
        systemPrompt: parameter.systemPrompt,
        userPrompt: parameter.userPrompt,
        modelParams: normalizeParams(parameter.modelParams),
        fields: parameter.fields || [],
      },
    }
  }
  if (node.data.kind === 'http') {
    const http = node.data.httpConfig || defaultHttpConfig()
    if (http.marketBinding) {
      const config = { ...common }
      delete config.marketRef
      return {
        id: node.id, type: 'HTTP_REQUEST', name: node.data.label, ...graphNodeChrome(node),
        config: { ...config, httpConfig: {
          marketBinding: marketBinding(http.marketBinding),
          pathParams: http.pathParams || {}, queryParams: http.queryParams || {},
        } },
      }
    }
    return {
      id: node.id,
      type: 'HTTP_REQUEST',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        method: http.method || 'GET',
        url: http.url || '',
        queryParams: http.queryParams || {},
        headers: http.headers || {},
        bodyType: http.bodyType || 'none',
        body: http.body || '',
        timeoutMs: http.timeoutMs || 30000,
        credentialRef: http.credentialRef,
        ...(http.retryAllowNonIdempotent ? { retryAllowNonIdempotent: true } : {}),
      },
    }
  }
  const knowledge = node.data.knowledgeConfig || defaultKnowledgeConfig()
    assertKnowledgeRetrievalConfig(knowledge)
  const evidencePolicy = knowledge.evidencePolicy === 'OPTIONAL' ? 'OPTIONAL' : 'REQUIRED'
  const metadataFilters = (knowledge.metadataFilters || []).filter((item) => item?.field?.trim())
  const metadataFilterLogic = knowledge.metadataFilterLogic === 'OR' ? 'OR' : 'AND'
  const contextWindowChunks =
    typeof knowledge.contextWindowChunks === 'number' && knowledge.contextWindowChunks > 0
      ? Math.min(3, Math.round(knowledge.contextWindowChunks))
      : undefined
  const queryRewriteEnabled = knowledge.queryRewriteEnabled === true ? true : undefined
  const maxRewriteQueries =
    queryRewriteEnabled && typeof knowledge.maxRewriteQueries === 'number'
      ? Math.max(1, Math.min(4, Math.round(knowledge.maxRewriteQueries)))
      : undefined
  const queryRewriteModelInstanceId =
    queryRewriteEnabled && knowledge.queryRewriteModelInstanceId?.trim()
      ? knowledge.queryRewriteModelInstanceId.trim()
      : undefined
  const advancedRag = {
    ...(contextWindowChunks !== undefined ? { contextWindowChunks } : {}),
    ...(queryRewriteEnabled ? { queryRewriteEnabled: true } : {}),
    ...(maxRewriteQueries !== undefined ? { maxRewriteQueries } : {}),
    ...(queryRewriteModelInstanceId ? { queryRewriteModelInstanceId } : {}),
  }
  return {
    id: node.id,
    type: 'KNOWLEDGE_RETRIEVAL',
    name: node.data.label,
    ...graphNodeChrome(node),
    config: {
      ...common,
      knowledgeBaseCodes: knowledge.knowledgeBaseCodes || [],
      ...(knowledge.expectedBaseId !== undefined ? { expectedBaseId: knowledge.expectedBaseId } : {}),
      query: knowledge.query || 'input',
      ...knowledgeRetrievalOverrides(knowledge),
      evidencePolicy,
      ...(metadataFilters.length ? { metadataFilters, metadataFilterLogic } : {}),
      ...advancedRag,
    },
  }
}

function commonNodeConfig(node: CanvasNode): Record<string, unknown> {
  return {
    configVersion: 2,
    ...graphSopRequirement(node.data),
    ...(node.data.kind === 'subWorkflow' ? {} : { inputMapping: node.data.inputMapping || {} }),
    outputAlias: node.data.outputAlias,
    needsConfiguration: node.data.needsConfiguration === true,
    placeholderReason: node.data.placeholderReason,
    marketRef: node.data.marketRef,
    description: node.data.description,
  }
}

function graphNodeChrome(node: CanvasNode) {
  const dynamicOutputs = dynamicOutputPorts(node.data)
  return {
    description: node.data.description,
    inputs: node.data.inputs || defaultPorts(node.data.kind, 'input'),
    outputs: dynamicOutputs || node.data.outputs || defaultPorts(node.data.kind, 'output', node.data.outputAlias),
    inputSchema: node.data.inputSchema,
    outputSchema: node.data.outputSchema,
    retry: node.data.retry,
    errorPolicy: node.data.errorPolicy,
  }
}
