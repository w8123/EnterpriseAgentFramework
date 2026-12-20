import type { AgentForm, WorkflowGraphNode } from '@/types/agent'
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
import {
  defaultPorts,
  dynamicOutputPorts,
  interactionFieldsForGraph,
  interactionOutputPorts,
  userInputOutputPorts,
} from './ports'
import { graphToolConfig } from './toolConfig'

/** Converts an authored Studio node into its GraphSpec execution contract. */
export function canvasNodeToGraphNode(node: CanvasNode, base: AgentForm): WorkflowGraphNode {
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
        userInputConfig: { fields: userInput.fields || [], outputAlias },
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
        interactionConfig: {
          ...interaction,
          ...extraFields,
          fields,
          outputAlias,
        },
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
        args: pageAction.args || {},
        outputAlias,
        metadata: pageAction.metadata || {},
        pageActionConfig: {
          ...pageAction,
          outputAlias,
        },
      },
    }
  }
  if (node.data.kind === 'llm') {
    const llm = node.data.llmConfig || defaultLlmConfig(base)
    const schemaRepairRetries =
      typeof llm.schemaRepairRetries === 'number' && Number.isFinite(llm.schemaRepairRetries)
        ? Math.max(0, Math.min(2, Math.round(llm.schemaRepairRetries)))
        : undefined
    const normalizedLlm = schemaRepairRetries !== undefined
      ? { ...llm, schemaRepairRetries }
      : llm
    return {
      id: node.id,
      type: 'LLM',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        modelInstanceId: llm.modelInstanceId || (llm.modelOperation ? undefined : base.modelInstanceId),
        ...(llm.modelOperation ? { modelOperation: llm.modelOperation, mediaInput: llm.mediaInput, voice: llm.voice } : {}),
        systemPrompt: llm.systemPrompt || base.systemPrompt || '',
        userPrompt: llm.userPrompt || '{{ input }}',
        messages: llm.messages?.length ? llm.messages : defaultLlmMessages(llm.systemPrompt || base.systemPrompt || '', llm.userPrompt || '{{ input }}'),
        contextVariables: llm.contextVariables || [],
        modelParams: normalizeParams(llm.modelParams),
        outputFormat: llm.outputFormat || 'text',
        structuredOutput: llm.structuredOutput === true || llm.outputFormat === 'json',
        strictJsonSchema: llm.strictJsonSchema !== false,
        ...(schemaRepairRetries !== undefined ? { schemaRepairRetries } : {}),
        outputSchema: llm.outputSchema || [],
        visionEnabled: llm.visionEnabled === true,
        visionInputs: llm.visionInputs || [],
        ...(llm.memoryEnabled === true ? { memoryEnabled: true, memoryWindowSize: Math.max(1, Math.min(20, Number(llm.memoryWindowSize || 6))) } : {}),
        ...(llm.agentTools?.length ? { agentTools: llm.agentTools, ...(llm.maxToolIterations ? { maxToolIterations: llm.maxToolIterations } : {}) } : {}),
        promptTemplateMode: llm.promptTemplateMode || 'messages',
        llmConfig: normalizedLlm,
      },
    }
  }
  if (canvasKindValue(node.data.kind) === 'tool') {
    const tool = node.data.toolConfig || defaultToolConfig()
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
        ...(tool.argumentSource === 'args'
          ? { args: runtimeInput }
          : { inputMapping: runtimeInput }),
        mappingNote: tool.mappingNote,
        maxRequestTimeMs: tool.maxRequestTimeMs || 180000,
        credentialRef: tool.credentialRef,
        toolConfig: graphToolConfig(tool),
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
        conditionConfig: condition,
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
        assignments: node.data.assignments || {},
        ...(node.data.variableOperations?.length ? { operations: node.data.variableOperations } : {}),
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
        template: node.data.answerConfig?.template || node.data.template || '{{ lastOutput }}',
        writeToAnswer: true,
        ...(node.data.answerConfig?.directAnswer ? { directAnswer: true } : {}),
        ...(node.data.answerConfig?.continueAfterAnswer ? { continueAfterAnswer: true } : {}),
        answerConfig: node.data.answerConfig,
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
        config: { ...common, ...task, codeConfig: task },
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
          ...(code.pluginProcess ? { pluginProcess: true } : {}),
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
        language: normalizedCodeConfig.language,
        code: normalizedCodeConfig.code,
        ...(code.pluginProcess ? { pluginProcess: true } : {}),
        ...('inputs' in normalizedCodeConfig ? { inputs: normalizedCodeConfig.inputs } : {}),
        outputs: normalizedCodeConfig.outputs,
        ...('executionMode' in normalizedCodeConfig && normalizedCodeConfig.executionMode
          ? {
              executionMode: normalizedCodeConfig.executionMode,
              environmentId: normalizedCodeConfig.environmentId ?? '',
            }
          : {}),
        ...('timeoutMs' in normalizedCodeConfig && normalizedCodeConfig.timeoutMs
          ? { timeoutMs: normalizedCodeConfig.timeoutMs }
          : {}),
        codeConfig: normalizedCodeConfig,
      },
    }
  }
  if (node.data.kind === 'classifier') {
    const classifier = node.data.classifierConfig || defaultClassifierConfig()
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
        classifierConfig: classifier,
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
        aggregateConfig: aggregate,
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
        approvers: approval.approvers,
        timeoutSeconds: approval.timeoutSeconds,
        defaultRoute: approval.defaultRoute || 'approved',
        ...(approval.onTimeout === 'route_timeout' ? { onTimeout: 'route_timeout' } : {}),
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
        approvalConfig: approval,
      },
    }
  }
  if (node.data.kind === 'loop') {
    const loop = normalizeLoopConfig(node.data.loopConfig || defaultLoopConfig())
    return {
      id: node.id,
      type: 'LOOP',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        mode: loop.mode || 'FOREACH',
        parallelism: loop.parallelism ?? 1,
        errorMode: loop.errorMode || 'TERMINATE',
        breakConditions: loop.breakConditions || [],
        breakLogic: loop.breakLogic || 'AND',
        loopVariables: loop.loopVariables || [],
        collection: loop.collection,
        itemAlias: loop.itemAlias,
        indexAlias: loop.indexAlias,
        outputAlias: loop.outputAlias,
        bodyOutput: loop.bodyOutput,
        maxIterations: loop.maxIterations,
        bodyEntry: loop.bodyEntry,
        bodyExit: loop.bodyExit,
        bodyNodeIds: loop.bodyNodeIds,
        loopConfig: loop,
      },
    }
  }
  if (node.data.kind === 'parallel') {
    const parallel = normalizeParallelConfig(node.data.parallelConfig)
    if (parallel.mode === 'DYNAMIC_MAP') {
      return {
        id: node.id,
        type: 'PARALLEL',
        name: node.data.label,
        ...graphNodeChrome(node),
        config: {
          ...common,
          mode: 'DYNAMIC_MAP',
          itemsExpression: parallel.itemsExpression || '',
          itemAlias: parallel.itemAlias || 'item',
          indexAlias: parallel.indexAlias || 'index',
          maxItems: parallel.maxItems ?? 32,
          ...(parallel.joinNodeId ? { joinNodeId: parallel.joinNodeId } : {}),
          maxConcurrency: parallel.maxConcurrency,
          failureMode: parallel.failureMode,
          parallelConfig: parallel,
        },
      }
    }
    return {
      id: node.id,
      type: 'PARALLEL',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        maxConcurrency: parallel.maxConcurrency,
        failureMode: parallel.failureMode,
      },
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
    return {
      id: node.id,
      type: 'SUB_WORKFLOW',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        workflowId: sub.workflowId,
        versionId: sub.versionId,
        inputs: sub.inputs || {},
        ...(sub.allowPause === true ? { allowPause: true } : {}),
        subWorkflowConfig: sub,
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
        title: knowledgeWrite.titleExpression,
        content: knowledgeWrite.contentExpression,
        titleExpression: knowledgeWrite.titleExpression,
        contentExpression: knowledgeWrite.contentExpression,
        tags: knowledgeWrite.tags,
        writeMode: knowledgeWrite.mode,
        knowledgeWriteConfig: knowledgeWrite,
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
      config: { ...common, ...fileConfig, fileConfig },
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
        documentExtractConfig: documentExtract,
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
        mcpConfig: {
          ...mcp,
          retryAllowNonIdempotent,
        },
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
    const rawModelId: unknown = rawSkill.modelInstanceId
    const parsedModelId = typeof rawModelId === 'number' && Number.isSafeInteger(rawModelId) && rawModelId > 0
      ? rawModelId
      : (typeof rawModelId === 'string' && /^[1-9]\d{0,15}$/.test(rawModelId.trim()) ? Number(rawModelId.trim()) : undefined)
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
      ...(parsedModelId !== undefined ? { modelInstanceId: parsedModelId } : {}),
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
        skillConfig: normalizedSkillConfig,
      },
    }
  }
  if (node.data.kind === 'parameter') {
    const parameter = node.data.parameterConfig || defaultParameterConfig()
    return {
      id: node.id,
      type: 'PARAMETER_EXTRACT',
      name: node.data.label,
      ...graphNodeChrome(node),
      config: {
        ...common,
        extractMode: parameter.mode || 'expression',
        modelInstanceId: parameter.modelInstanceId,
        inputExpression: parameter.inputExpression,
        systemPrompt: parameter.systemPrompt,
        userPrompt: parameter.userPrompt,
        modelParams: normalizeParams(parameter.modelParams),
        fields: parameter.fields || [],
        parameterConfig: parameter,
      },
    }
  }
  if (node.data.kind === 'http') {
    const http = node.data.httpConfig || defaultHttpConfig()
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
        httpConfig: http,
      },
    }
  }
  const knowledge = node.data.knowledgeConfig || defaultKnowledgeConfig()
  const evidencePolicy = knowledge.evidencePolicy === 'REQUIRED' ? 'REQUIRED' : 'OPTIONAL'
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
      knowledgeBaseGroupId: (knowledge.knowledgeBaseCodes || [])[0] || '',
      query: knowledge.query || 'input',
      ...knowledgeRetrievalOverrides(knowledge),
      evidencePolicy,
      ...(metadataFilters.length ? { metadataFilters, metadataFilterLogic } : {}),
      ...advancedRag,
      knowledgeConfig: {
        ...knowledge,
        evidencePolicy,
        ...(metadataFilters.length ? { metadataFilters, metadataFilterLogic } : {}),
        ...advancedRag,
      },
    },
  }
}

function commonNodeConfig(node: CanvasNode): Record<string, unknown> {
  return {
    configVersion: 2,
    inputMapping: node.data.inputMapping || {},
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
