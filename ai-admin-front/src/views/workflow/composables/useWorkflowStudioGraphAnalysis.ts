import { computed, type Ref } from 'vue'
import type { WorkflowConversationVariable } from '@/types/agent'
import type { SandboxOptions } from '@/types/sandbox'
import type { CanvasEdge, CanvasNode, FieldType } from '@/types/studio'
import {
  evaluateSandboxSelection,
  inferScriptRuntimeFromPath,
  parseSkillSandboxContract,
} from '@/utils/sandboxConsumer'
import { isMultiSelectUserChoice } from '@/utils/studio'
import { normalizeVariableType } from '@/views/workflow/studio-panels/variableOptions'
import { BUSINESS_METHOD_SCALAR_OUTPUT } from '@/views/workflow/businessMethodWorkflow'
import {
  isRouteCondition,
  isSupportedCanvasCondition,
} from '@/views/workflow/composables/useWorkflowStudioCanvasActions'
import {
  autoLayoutWorkflowNodes,
  type WorkflowNodeMeasurement,
} from '@/utils/workflowAutoLayout'

export type GraphLintItem = {
  level: 'error' | 'warning'
  message: string
  nodeId?: string
  edgeId?: string
}

export type WorkflowStudioGraphVariable = {
  name: string
  source: string
  nodeId: string
  label?: string
  group?: string
  description?: string
  valueType?: FieldType | 'any'
}

export interface UseWorkflowStudioGraphAnalysisDeps {
  nodes: Ref<CanvasNode[]>
  edges: Ref<CanvasEdge[]>
  workflowInputSchemaJson?: Ref<string | null | undefined>
  conversationVariables?: Ref<WorkflowConversationVariable[] | null | undefined>
  graphSpecJson?: Ref<string | null | undefined>
  sandboxOptions?: Ref<SandboxOptions | null>
  sandboxOptionsLoading?: Ref<boolean>
  sandboxOptionsError?: Ref<string>
  decorateWorkflowNode: (node: CanvasNode) => CanvasNode
  markCanvasDirty: () => void
  syncJsonFromCanvas: () => void
  waitForNodeMeasurements: () => Promise<void>
  getNodeMeasurement: (nodeId: string) => WorkflowNodeMeasurement | undefined
}

function nodeInputMapping(data: CanvasNode['data']) {
  if (data.kind === 'tool') return data.toolConfig?.inputMapping || data.inputMapping || {}
  if (data.kind === 'mcp') return data.mcpConfig?.inputMapping || data.inputMapping || {}
  if (data.kind === 'skill') return data.skillConfig?.inputs || data.inputMapping || {}
  return data.inputMapping || {}
}

function normalizeAndValidateSkillScriptPath(rawPath: string | null | undefined): {
  normalized: string | null
  runtime: string | null
} {
  let trimmed = String(rawPath || '').trim()
  while (trimmed.startsWith('./')) trimmed = trimmed.slice(2)
  if (!trimmed || trimmed.length > 512 || trimmed.startsWith('/') || trimmed.includes('\\')) {
    return { normalized: null, runtime: null }
  }
  const segments = trimmed.split('/')
  for (const seg of segments) {
    if (!seg || seg === '.' || seg === '..') {
      return { normalized: null, runtime: null }
    }
  }
  const normalized = segments.join('/')
  return { normalized, runtime: inferScriptRuntimeFromPath(normalized) }
}

function isProbablyVariableReference(source: string) {
  const value = source.trim()
  if (!value || value.startsWith('const:') || value.startsWith('"') || value.startsWith("'")) return false
  if (['true', 'false', 'null'].includes(value)) return false
  return Number.isNaN(Number(value))
}

function declaredWorkflowInputNames(inputSchemaJson: string | null | undefined) {
  if (!inputSchemaJson) return []
  try {
    const schema = JSON.parse(inputSchemaJson) as { properties?: unknown }
    if (!schema || typeof schema !== 'object' || Array.isArray(schema.properties)) return []
    if (!schema.properties || typeof schema.properties !== 'object') return []
    return Object.keys(schema.properties)
      .map((name) => name.trim())
      .filter(Boolean)
  } catch {
    return []
  }
}

function normalizedEdgeRoute(edge: CanvasEdge) {
  const condition = (edge.condition || edge.label || '').trim().toLowerCase()
  if (condition.startsWith('route:')) return condition.slice('route:'.length).trim()
  return ['evidence', 'no_evidence'].includes(condition) ? condition : ''
}

function normalizedInteractionRoute(edge: CanvasEdge) {
  const condition = (edge.condition || edge.label || '').trim().toLowerCase()
  if (!condition) return ''
  if (condition.startsWith('route:')) return condition.slice('route:'.length).trim()
  if (['always', 'success', 'error', 'failure', 'empty', 'not_empty'].includes(condition)) return ''
  return condition
}

function isUnconditionalEdge(edge: CanvasEdge) {
  const condition = (edge.condition || edge.label || '').trim().toLowerCase()
  return !condition || ['always', 'success'].includes(condition)
}

function isKnownVariableReference(
  source: string,
  graphVariables: WorkflowStudioGraphVariable[],
  nodes: CanvasNode[],
  currentNodeId?: string,
) {
  let value = source.trim()
  const wrapped = value.match(/^\{\{\s*([^{}\s]+)\s*\}\}$/)
  if (wrapped) value = wrapped[1].trim()
  if (value.includes('{{')) return true
  value = value.replace(/^\$\.?/, '')
  if (!value) return true
  if (['input', 'answer', 'lastOutput', 'previousOutput', 'lastRoute', 'lastSuccess', 'lastError', 'params', 'sys', 'env', 'item', 'conversation'].includes(value)) return true
  if (value.startsWith('params.') || value.startsWith('sys.') || value.startsWith('env.') || value.startsWith('item.') || value.startsWith('conversation.')) return true
  if (value.startsWith('nodeOutput.')) {
    const nodeId = value.slice('nodeOutput.'.length).split('.', 1)[0]
    // Output declarations power candidate hints only. Existing generic Tools
    // may legitimately traverse dynamic JSON once the producer node exists.
    return Boolean(nodeId) && nodes.some((node) => node.id === nodeId)
  }
  if (value.startsWith('var.')) {
    const alias = value.slice('var.'.length).split('.', 1)[0]
    const root = `var.${alias}`
    if (currentNodeId && alias) {
      const ownerLoop = nodes.find((n) => n.data.kind === 'loop' && (n.data.loopConfig?.bodyNodeIds || []).includes(currentNodeId))
      if (ownerLoop) {
        const lc = ownerLoop.data.loopConfig
        if (alias === (lc?.itemAlias || 'item') || alias === (lc?.indexAlias || 'index')) return true
        if ((lc?.loopVariables || []).some((v) => v.name?.trim().replace(/^var\./, '') === alias)) return true
      }
    }
    // A business-method declaration must not narrow the legacy dynamic value
    // contract. Removing or renaming the alias root still remains an error.
    return Boolean(alias) && graphVariables.some((item) => item.name === root || item.name === alias)
  }
  const alias = value.split('.', 1)[0]
  return graphVariables.some((item) => item.name === alias || item.nodeId === alias) || alias === currentNodeId
}

function parseConversationVariablesFromGraphSpec(graphSpecJson: string | null | undefined): WorkflowConversationVariable[] {
  if (!graphSpecJson) return []
  try {
    const parsed = JSON.parse(graphSpecJson) as { conversationVariables?: unknown }
    if (!parsed || typeof parsed !== 'object' || !Array.isArray(parsed.conversationVariables)) return []
    return parsed.conversationVariables.filter(
      (item): item is WorkflowConversationVariable => Boolean(item) && typeof item === 'object' && !Array.isArray(item),
    )
  } catch {
    return []
  }
}

export function useWorkflowStudioGraphAnalysis(deps: UseWorkflowStudioGraphAnalysisDeps) {
  const resolvedConversationVariables = computed<WorkflowConversationVariable[]>(() => {
    if (Array.isArray(deps.conversationVariables?.value)) {
      return deps.conversationVariables.value
    }
    return parseConversationVariablesFromGraphSpec(deps.graphSpecJson?.value)
  })

  const graphVariables = computed<WorkflowStudioGraphVariable[]>(() => {
    const vars: WorkflowStudioGraphVariable[] = []
    for (const name of declaredWorkflowInputNames(deps.workflowInputSchemaJson?.value)) {
      vars.push({
        name,
        source: 'Workflow 输入',
        nodeId: 'workflow-input',
        label: `Workflow 输入 · ${name}`,
        group: 'Workflow 输入',
        description: name,
      })
    }
    for (const cv of resolvedConversationVariables.value) {
      const cvName = cv.name?.trim()
      if (!cvName) continue
      vars.push({
        name: `conversation.${cvName}`,
        source: '对话变量',
        nodeId: 'conversation-variable',
        label: `对话变量 · ${cv.description || cvName}`,
        group: '对话变量',
        description: cv.description || `conversation.${cvName}`,
        valueType: normalizeVariableType(cv.type),
      })
    }
    for (const node of deps.nodes.value) {
      if (node.data.kind === 'start' || node.data.kind === 'end') continue
      if (node.data.kind === 'userInput') {
        const alias = node.data.userInputConfig?.outputAlias || node.data.outputAlias || 'params'
        const nodeLabel = node.data.label || node.id
        vars.push({ name: alias, source: nodeLabel, nodeId: node.id, label: `${nodeLabel} · 全部输入`, group: '用户输入', description: alias, valueType: 'object' })
        for (const field of node.data.userInputConfig?.fields || []) {
          const name = field.name?.trim()
          if (name) {
            vars.push({
              name: `${alias}.${name}`,
              source: nodeLabel,
              nodeId: node.id,
              label: `${nodeLabel} · ${field.description || field.name}`,
              group: '用户输入',
              description: `${alias}.${name}`,
              valueType: normalizeVariableType(field.type),
            })
          }
        }
        continue
      }
      if (node.data.kind === 'interaction') {
        const alias = node.data.interactionConfig?.outputAlias || node.data.outputAlias || 'interaction_output'
        const nodeLabel = node.data.interactionConfig?.title || node.data.label || node.id
        vars.push({ name: alias, source: nodeLabel, nodeId: node.id, label: `${nodeLabel} · 交互输出`, group: '交互变量', description: alias, valueType: 'object' })
        for (const field of node.data.interactionConfig?.fields || []) {
          const name = (field.key || field.name || '').trim()
          if (name) {
            vars.push({
              name: `${alias}.${name}`,
              source: nodeLabel,
              nodeId: node.id,
              label: `${nodeLabel} · ${field.description || name}`,
              group: '交互变量',
              description: `${alias}.${name}`,
              valueType: normalizeVariableType(field.type),
            })
          }
        }
        continue
      }
      const nodeLabel = node.data.label || node.id
      const effectiveAlias = node.data.kind === 'loop'
        ? (node.data.loopConfig?.outputAlias || node.data.outputAlias || 'loop_results')
        : node.data.kind === 'approval'
          ? (node.data.outputAlias || 'approval_result')
          : node.data.outputAlias
      const varRoot = effectiveAlias ? (effectiveAlias.startsWith('var.') ? effectiveAlias : `var.${effectiveAlias}`) : ''
      if (effectiveAlias) {
        const alias = effectiveAlias
        const varPath = varRoot
        vars.push({
          name: varPath,
          source: nodeLabel,
          nodeId: node.id,
          label: `${nodeLabel} · 输出`,
          group: '业务变量',
          description: `规范路径：${varPath}`,
        })
        const declaredFields = (node.data.outputs || [])
          .map((port) => String(port.id || port.name || '').trim())
          .filter((port) => port.startsWith(`${alias}.`))
          .map((port) => port.slice(`${alias}.`.length))
          .filter(Boolean)
        for (const field of [...new Set(declaredFields)]) {
          const declaration = (node.data.outputs || []).find((port) => port.id === `${alias}.${field}`)
          const fieldLabel = declaration?.source && declaration.source !== field
            ? `${field}（${declaration.source}）`
            : field
          vars.push({
            name: `${varPath}.${field}`,
            source: nodeLabel,
            nodeId: node.id,
            label: `${nodeLabel} · 输出变量 · ${fieldLabel}`,
            group: '业务变量',
            description: `规范路径：${varPath}.${field}`,
          })
          vars.push({
            name: `nodeOutput.${node.id}.${field}`,
            source: nodeLabel,
            nodeId: node.id,
            label: `${nodeLabel} · 节点输出 · ${fieldLabel}`,
            group: '节点输出',
            description: `节点声明字段：${field}`,
          })
        }
      }
      vars.push({
        name: `nodeOutput.${node.id}`,
        source: nodeLabel,
        nodeId: node.id,
        label: (node.data.outputs || []).some((port) => port.id === node.data.outputAlias
          && port.source === BUSINESS_METHOD_SCALAR_OUTPUT)
          ? `${nodeLabel} · ${BUSINESS_METHOD_SCALAR_OUTPUT}`
          : `${nodeLabel} · 节点输出`,
        group: '节点输出',
        description: node.data.kind,
      })

      const pushStructuredFields = (fields: Array<{ key: string; desc: string; valueType?: FieldType | 'any' }>) => {
        for (const field of fields) {
          vars.push({
            name: `nodeOutput.${node.id}.${field.key}`,
            source: nodeLabel,
            nodeId: node.id,
            label: `${nodeLabel} · ${field.key}`,
            group: '节点输出',
            description: field.desc,
            valueType: field.valueType || 'any',
          })
          if (varRoot) {
            vars.push({
              name: `${varRoot}.${field.key}`,
              source: nodeLabel,
              nodeId: node.id,
              label: `${nodeLabel} · ${field.key}`,
              group: '业务变量',
              description: field.desc,
              valueType: field.valueType || 'any',
            })
          }
        }
      }

      if (node.data.kind === 'code') {
        const outputKeys = Object.entries(node.data.codeConfig?.outputs || {})
        pushStructuredFields(outputKeys.map(([key, type]) => ({
          key,
          desc: `代码输出（${type || 'any'}）`,
          valueType: normalizeVariableType(type),
        })))
      } else if (node.data.kind === 'listOperator') {
        pushStructuredFields([
          { key: 'items', desc: '处理后的列表', valueType: 'array' },
          { key: 'count', desc: '列表项数量', valueType: 'integer' },
          { key: 'first', desc: '列表第一项', valueType: 'any' },
          { key: 'last', desc: '列表最后一项', valueType: 'any' },
        ])
      } else if (node.data.kind === 'subWorkflow') {
        pushStructuredFields([
          { key: 'answer', desc: '子流程最终回复', valueType: 'string' },
          { key: 'output', desc: '子流程结构化输出', valueType: 'object' },
        ])
      } else if (node.data.kind === 'parallel') {
        pushStructuredFields([
          { key: 'branches', desc: '各分支执行结果列表', valueType: 'array' },
          { key: 'succeeded', desc: '成功分支数', valueType: 'integer' },
          { key: 'failed', desc: '失败分支数', valueType: 'integer' },
        ])
        if (node.data.parallelConfig?.mode === 'DYNAMIC_MAP') {
          const itemAlias = node.data.parallelConfig.itemAlias?.trim() || 'item'
          const indexAlias = node.data.parallelConfig.indexAlias?.trim() || 'index'
          vars.push({
            name: `var.${itemAlias}`,
            source: nodeLabel,
            nodeId: node.id,
            label: `${nodeLabel} · 扇出当前项 (${itemAlias})`,
            group: '业务变量',
            description: `动态集合扇出元素：var.${itemAlias}`,
            valueType: 'any',
          })
          vars.push({
            name: `var.${indexAlias}`,
            source: nodeLabel,
            nodeId: node.id,
            label: `${nodeLabel} · 扇出索引 (${indexAlias})`,
            group: '业务变量',
            description: `动态集合扇出索引：var.${indexAlias}`,
            valueType: 'integer',
          })
        }
      } else if (node.data.kind === 'http') {
        pushStructuredFields([
          { key: 'statusCode', desc: 'HTTP 状态码', valueType: 'integer' },
          { key: 'body', desc: '响应体', valueType: 'any' },
          { key: 'headers', desc: '响应头', valueType: 'object' },
        ])
      } else if (node.data.kind === 'knowledge') {
        pushStructuredFields([
          { key: 'hits', desc: '命中片段列表', valueType: 'array' },
          { key: 'hitCount', desc: '命中条数', valueType: 'integer' },
          { key: 'context', desc: '拼接后的检索上下文文本', valueType: 'string' },
          { key: 'total', desc: '检索总命中数', valueType: 'number' },
          { key: 'outcome', desc: '检索结果状态（evidence/no_evidence）', valueType: 'string' },
          { key: 'empty', desc: '检索结果是否为空', valueType: 'boolean' },
        ])
      } else if (node.data.kind === 'knowledgeWrite') {
        pushStructuredFields([
          { key: 'written', desc: '是否已写入', valueType: 'boolean' },
          { key: 'fileId', desc: '写入文档 ID', valueType: 'string' },
          { key: 'chunkCount', desc: '切片数量', valueType: 'integer' },
        ])
      } else if (node.data.kind === 'approval') {
        pushStructuredFields([
          { key: 'decision', desc: '审批结果（approved/rejected/timeout）', valueType: 'string' },
          { key: 'comment', desc: '审批意见', valueType: 'string' },
          { key: 'approved', desc: '是否已批准', valueType: 'boolean' },
          { key: 'timedOut', desc: '是否已超时', valueType: 'boolean' },
          { key: 'approverUsername', desc: '审批人账号', valueType: 'string' },
          { key: 'approverName', desc: '审批人姓名', valueType: 'string' },
          { key: 'decidedAt', desc: '审批决定时间', valueType: 'string' },
        ])
      } else if (node.data.kind === 'fileInput') {
        pushStructuredFields([
          { key: 'text', desc: '文件文本', valueType: 'string' },
          { key: 'charCount', desc: '文本长度', valueType: 'number' },
        ])
      } else if (node.data.kind === 'fileOutput') {
        pushStructuredFields([
          { key: 'id', desc: '产物标识', valueType: 'string' },
          { key: 'name', desc: '文件名', valueType: 'string' },
          { key: 'version', desc: '文件版本', valueType: 'number' },
          { key: 'text', desc: '可供知识写入的报表正文', valueType: 'string' },
        ])
      } else if (node.data.kind === 'documentExtract') {
        const builtinKeys = new Set(['text', 'format', 'charCount', 'data', 'fields'])
        const declaredFields = (node.data.documentExtractConfig?.fields || [])
          .filter((f) => f.name?.trim() && !builtinKeys.has(f.name.trim()))
          .map((f) => ({
            key: f.name.trim(),
            desc: f.description || `抽取字段（${f.type || 'string'}）`,
            valueType: normalizeVariableType(f.type),
          }))
        pushStructuredFields([
          { key: 'text', desc: '抽取后的文档文本', valueType: 'string' },
          { key: 'format', desc: '输出格式（text/markdown/json）', valueType: 'string' },
          { key: 'charCount', desc: '文档字符数', valueType: 'number' },
          { key: 'data', desc: '解析后的 JSON 数据对象', valueType: 'object' },
          { key: 'fields', desc: '抽取字段映射对象', valueType: 'object' },
          ...declaredFields,
        ])
      } else if (node.data.kind === 'mcp') {
        pushStructuredFields([
          { key: 'text', desc: 'MCP 文本输出', valueType: 'string' },
          { key: 'content', desc: 'MCP 原始响应内容列表', valueType: 'array' },
          { key: 'structuredContent', desc: 'MCP 结构化输出对象', valueType: 'object' },
          { key: 'toolName', desc: '调用的 MCP 工具名', valueType: 'string' },
          { key: 'serverUrl', desc: 'MCP Server 地址摘要', valueType: 'string' },
          { key: 'isError', desc: 'MCP 工具是否返回错误', valueType: 'boolean' },
          { key: 'durationMs', desc: '调用耗时（毫秒）', valueType: 'number' },
        ])
      } else if (node.data.kind === 'skill') {
        const skillCfg = node.data.skillConfig
        const isAi = skillCfg?.mode === 'AI'
        const builtinKeys = new Set([
          'answer', 'stdout', 'scriptPath', 'rounds', 'scriptCalls', 'files', 'artifacts', 'skill', 'version', 'mode',
        ])
        const parsedSandbox = node.data.skillMeta
          ? parseSkillSandboxContract({
              packageManifest: node.data.skillMeta.packageManifest ?? null,
              hasScripts: Boolean(node.data.skillMeta.hasScripts),
            })
          : null
        const matchedScript = !isAi && parsedSandbox && skillCfg?.scriptPath
          ? parsedSandbox.scriptOptions.find((opt) => opt.path === skillCfg.scriptPath.trim())
          : null
        const contractFields = Object.entries(matchedScript?.outputs || {})
          .filter(([key]) => key.trim() && !builtinKeys.has(key.trim()))
          .map(([key, type]) => ({
            key: key.trim(),
            desc: `Skill 契约输出（${type || 'any'}）`,
            valueType: normalizeVariableType(type),
          }))
        pushStructuredFields([
          ...(isAi
            ? [
                { key: 'answer', desc: 'AI 驱动模式最终回复', valueType: 'string' as const },
                { key: 'rounds', desc: 'AI 实际推理轮数', valueType: 'integer' as const },
                { key: 'scriptCalls', desc: '已登记脚本调用记录', valueType: 'array' as const },
              ]
            : [
                { key: 'stdout', desc: '脚本标准输出', valueType: 'string' as const },
                { key: 'scriptPath', desc: '执行的登记脚本路径', valueType: 'string' as const },
              ]),
          { key: 'files', desc: '生成的沙箱文件视图列表', valueType: 'array' },
          { key: 'artifacts', desc: '交付产物列表', valueType: 'array' },
          { key: 'skill', desc: 'Skill 标识 (publisher/name)', valueType: 'string' },
          { key: 'version', desc: '锁定的 Skill 版本', valueType: 'string' },
          { key: 'mode', desc: 'Skill 运行模式 (SCRIPT/AI)', valueType: 'string' },
          ...contractFields,
        ])
      } else if (node.data.kind === 'llm') {
        const llm = node.data.llmConfig
        if ((llm?.structuredOutput || llm?.outputFormat === 'json') && llm?.outputSchema?.length) {
          pushStructuredFields(llm.outputSchema
            .filter((f) => f.name?.trim())
            .map((f) => ({
              key: f.name.trim(),
              desc: f.description || `结构化输出（${f.type || 'string'}）`,
              valueType: normalizeVariableType(f.type),
            })))
        }
      } else if (node.data.kind === 'parameter') {
        pushStructuredFields((node.data.parameterConfig?.fields || [])
          .filter((f) => f.name?.trim())
          .map((f) => ({
            key: f.name.trim(),
            desc: f.description || `提取字段（${f.type}）`,
            valueType: normalizeVariableType(f.type),
          })))
      } else if (node.data.kind === 'aggregate' && (node.data.aggregateConfig?.mode || 'object') === 'object') {
        pushStructuredFields((node.data.aggregateConfig?.items || [])
          .filter((item) => item.name?.trim())
          .map((item) => ({ key: item.name.trim(), desc: `聚合项（${item.source || '-'}）`, valueType: 'any' })))
      } else if (node.data.kind === 'variable') {
        const targets = new Set<string>([
          ...Object.keys(node.data.assignments || {}),
          ...(node.data.variableOperations || []).map((op) => op.target || ''),
        ])
        for (const rawKey of targets) {
          const rawTarget = rawKey.trim()
          if (!rawTarget) continue
          if (rawTarget.startsWith('conversation.')) {
            const convName = rawTarget.slice('conversation.'.length).trim()
            if (!convName) continue
            if (!vars.some((v) => v.name === `conversation.${convName}`)) {
              vars.push({
                name: `conversation.${convName}`,
                source: nodeLabel,
                nodeId: node.id,
                label: `${nodeLabel} · ${convName}`,
                group: '对话变量',
                description: `对话变量赋值：conversation.${convName}`,
                valueType: 'any',
              })
            }
            continue
          }
          const clean = rawTarget.replace(/^var\./, '')
          if (!clean) continue
          vars.push({
            name: `var.${clean}`,
            source: nodeLabel,
            nodeId: node.id,
            label: `${nodeLabel} · ${clean}`,
            group: '业务变量',
            description: `变量赋值：var.${clean}`,
            valueType: 'any',
          })
        }
      } else if (node.data.kind === 'loop') {
        const lc = node.data.loopConfig
        if (lc?.mode === 'WHILE') {
          pushStructuredFields([
            { key: 'iterations', desc: '实际执行轮数', valueType: 'integer' },
            { key: 'outputs', desc: '各轮输出列表', valueType: 'array' },
            { key: 'variables', desc: '循环变量终值', valueType: 'object' },
            { key: 'stoppedBy', desc: '停止原因（CONDITION/MAX_ITERATIONS）', valueType: 'string' },
          ])
          for (const lv of lc.loopVariables || []) {
            const clean = lv.name?.trim().replace(/^var\./, '')
            if (clean) {
              vars.push({
                name: `var.${clean}`,
                source: nodeLabel,
                nodeId: node.id,
                label: `${nodeLabel} · 循环变量 ${clean}`,
                group: '业务变量',
                description: `循环体内外可读：var.${clean}`,
                valueType: 'any',
              })
            }
          }
        } else {
          const itemAlias = lc?.itemAlias?.trim() || 'item'
          vars.push({
            name: `var.${itemAlias}`,
            source: nodeLabel,
            nodeId: node.id,
            label: `${nodeLabel} · 当前项 (${itemAlias})`,
            group: '业务变量',
            description: `循环体当前元素：var.${itemAlias}`,
            valueType: 'any',
          })
        }
        const indexAlias = lc?.indexAlias?.trim() || 'index'
        vars.push({
          name: `var.${indexAlias}`,
          source: nodeLabel,
          nodeId: node.id,
          label: `${nodeLabel} · ${lc?.mode === 'WHILE' ? '当前轮次' : '当前索引'} (${indexAlias})`,
          group: '业务变量',
          description: `从 0 开始计数：var.${indexAlias}`,
          valueType: 'integer',
        })
      }
    }
    return vars
  })

  const graphLintItems = computed<GraphLintItem[]>(() => {
    const items: GraphLintItem[] = []
    const nodeIds = new Set(deps.nodes.value.map((node) => node.id))
    const incoming = new Map<string, number>()
    const outgoing = new Map<string, number>()
    for (const edge of deps.edges.value) {
      if (!nodeIds.has(edge.source)) {
        items.push({ level: 'error', edgeId: edge.id, message: `连线来源不存在：${edge.source}` })
      }
      if (!nodeIds.has(edge.target)) {
        items.push({ level: 'error', edgeId: edge.id, message: `连线目标不存在：${edge.target}` })
      }
      outgoing.set(edge.source, (outgoing.get(edge.source) || 0) + 1)
      incoming.set(edge.target, (incoming.get(edge.target) || 0) + 1)
      const sourceNode = deps.nodes.value.find((node) => node.id === edge.source)
      if (!isSupportedCanvasCondition(edge.condition || edge.label, sourceNode)) {
        items.push({ level: 'warning', edgeId: edge.id, message: `连线条件可能无法命中：${edge.condition || edge.label}` })
      }
      if (edge.allowLoop === true) {
        if (edge.source === 'start' || edge.target === 'end' || edge.source === 'end' || edge.target === 'start') {
          items.push({ level: 'error', edgeId: edge.id, message: '受控循环回边不能直接连接开始或结束边界' })
        }
        const maxTraversals = edge.maxTraversals ?? 5
        if (!Number.isFinite(maxTraversals) || maxTraversals < 1 || maxTraversals > 32) {
          items.push({ level: 'error', edgeId: edge.id, message: '受控循环回边的最大回跳次数必须在 1–32 之间' })
        }
      }
    }
    const startCount = deps.nodes.value.filter((node) => node.data.kind === 'start').length
    const endCount = deps.nodes.value.filter((node) => node.data.kind === 'end').length
    if (startCount !== 1) items.push({ level: 'error', message: `画布需要且仅需要 1 个开始节点，当前 ${startCount} 个` })
    if (endCount !== 1) items.push({ level: 'error', message: `画布需要且仅需要 1 个结束节点，当前 ${endCount} 个` })
    if (!(outgoing.get('start') || 0)) items.push({ level: 'error', nodeId: 'start', message: '开始节点没有出边' })
    if (!(incoming.get('end') || 0)) items.push({ level: 'warning', nodeId: 'end', message: '结束节点没有入边，保存时会尝试自动补边' })
    const allLoopBodyNodeIds = new Set<string>()
    for (const node of deps.nodes.value) {
      if (node.data.kind === 'loop') {
        for (const bodyId of node.data.loopConfig?.bodyNodeIds || []) allLoopBodyNodeIds.add(bodyId)
      }
    }
    for (const node of deps.nodes.value) {
      if (node.data.kind === 'start' || node.data.kind === 'end') continue
      const inLoopBody = allLoopBodyNodeIds.has(node.id)
      if (!inLoopBody && !(incoming.get(node.id) || 0)) {
        items.push({ level: 'warning', nodeId: node.id, message: `${node.data.label || node.id} 没有入边` })
      }
      if (!inLoopBody && !(outgoing.get(node.id) || 0)) {
        items.push({ level: 'warning', nodeId: node.id, message: `${node.data.label || node.id} 没有出边` })
      }
      if (node.data.kind === 'tool' && !node.data.toolConfig?.ref) {
        items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未选择引用能力` })
      }
      const mapping = nodeInputMapping(node.data)
      for (const input of node.data.inputs || []) {
        const target = input.id || input.name || ''
        if (input.required && target && !mapping[target] && !input.source) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 必填输入未绑定：${target}` })
        }
        const mappedSource = mapping[target]
        const source = typeof mappedSource === 'string' ? mappedSource : input.source || ''
        if (source && isProbablyVariableReference(source) && !isKnownVariableReference(source, graphVariables.value, deps.nodes.value, node.id)) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 引用了不存在的变量：${source}` })
        }
      }
      if (node.data.kind === 'interaction') {
        const config = node.data.interactionConfig
        const interactionType = config?.interactionType || 'COLLECT_INPUT'
        const interactionEdges = deps.edges.value.filter((edge) => edge.source === node.id)
        const routes = new Set(interactionEdges.map(normalizedInteractionRoute).filter(Boolean))
        if (interactionType === 'COLLECT_INPUT' || interactionType === 'REVIEW_EDIT') {
          const fields = config?.fields || []
          if (!fields.length) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 没有交互字段` })
          }
          const seenKeys = new Set<string>()
          for (const field of fields) {
            const key = (field.key || field.name || '').trim()
            if (!key) {
              items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 存在未填写 key 的采集字段` })
              continue
            }
            const lowerKey = key.toLowerCase()
            if (seenKeys.has(lowerKey)) {
              items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 存在重复的采集字段 key：${key}` })
            } else {
              seenKeys.add(lowerKey)
            }
            if (['select', 'enum', 'multi_select'].includes((field.type || '').toLowerCase()) && !(field.options || []).length) {
              items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 字段「${key}」为下拉/枚举类型，需配置候选项` })
            }
          }
        } else if (interactionType === 'CONFIRM_ACTION') {
          const hasConfirm = routes.has('confirm') || routes.has('approve')
          if (!hasConfirm) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 确认动作缺少确认分支（route:confirm / approve）` })
          }
          const hasRejectOrCancel = routes.has('reject') || routes.has('cancel') || routes.has('deny')
          const hasAlways = interactionEdges.some(isUnconditionalEdge)
          if (hasAlways && !hasRejectOrCancel) {
            items.push({
              level: 'error',
              nodeId: node.id,
              message: `${node.data.label || node.id} 确认动作存在默认回退连线（always），必须显式声明拒绝/取消分支（route:reject / cancel）`,
            })
          }
        } else if (interactionType === 'USER_CHOICE') {
          const options = config?.options || []
          if (!options.length) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 用户选择至少需要 1 个候选项` })
          } else {
            const seenValues = new Set<string>()
            const isMulti = isMultiSelectUserChoice(config)
            const hasFallback = interactionEdges.some(isUnconditionalEdge)
            for (const opt of options) {
              const val = String(opt?.value ?? '').trim()
              if (!val) {
                items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 存在未填写 value 的候选项` })
                continue
              }
              const lowerVal = val.toLowerCase()
              if (seenValues.has(lowerVal)) {
                items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 存在重复的候选项 value：${val}` })
              } else {
                seenValues.add(lowerVal)
              }
              if (!isMulti) {
                const rawRoute = (opt.route?.trim() || val)
                if (!routes.has(rawRoute.toLowerCase()) && !hasFallback) {
                  items.push({
                    level: 'error',
                    nodeId: node.id,
                    message: `${node.data.label || node.id} 候选项「${opt.label || rawRoute}」缺少对应的 route:${rawRoute} 分支连线或默认回退连线`,
                  })
                }
              }
            }
          }
        } else if (interactionType === 'PRESENT_OUTPUT') {
          const comp = String(config?.component || 'DETAIL').trim().toLowerCase().replace(/[-\s]+/g, '_')
          if (!['detail', 'card', 'table', 'list_card', 'summary_card', 'output_card', 'markdown'].includes(comp)) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 展示输出不支持渲染组件：${config?.component}` })
          }
          if (config?.behavior?.blocking === true) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 展示输出不能设为阻塞等待（blocking=true）` })
          }
        }
      }
      if (node.data.kind === 'classifier' && !(node.data.classifierConfig?.classes || []).length) {
        items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 没有分类分支` })
      }
      if (node.data.kind === 'pageAction') {
        if (!node.data.pageActionConfig?.pageKey?.trim()) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未配置 pageKey` })
        }
        if (!node.data.pageActionConfig?.actionKey?.trim()) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未配置 actionKey` })
        }
      }
      if (node.data.kind === 'knowledge' && !(node.data.knowledgeConfig?.knowledgeBaseCodes || []).some((code) => code?.trim())) {
        items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未配置知识库` })
      }
      if (node.data.kind === 'knowledge') {
        const policy = node.data.knowledgeConfig?.evidencePolicy || 'OPTIONAL'
        if (!['REQUIRED', 'OPTIONAL'].includes(policy)) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 的证据策略无效` })
        }
        if (policy === 'REQUIRED') {
          const knowledgeEdges = deps.edges.value.filter((edge) => edge.source === node.id)
          const routes = new Set(knowledgeEdges.map(normalizedEdgeRoute).filter(Boolean))
          if (!routes.has('evidence')) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 缺少“有证据”分支` })
          }
          if (!routes.has('no_evidence')) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 缺少“无证据”分支` })
          }
          if (knowledgeEdges.some(isUnconditionalEdge)) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 必须证据模式下不能使用 always/success 回退连线` })
          }
          for (const edge of knowledgeEdges.filter((item) => normalizedEdgeRoute(item) === 'no_evidence')) {
            const target = deps.nodes.value.find((item) => item.id === edge.target)
            if (target?.data.kind !== 'answer') {
              items.push({ level: 'error', nodeId: node.id, edgeId: edge.id, message: `${node.data.label || node.id} 的“无证据”分支必须直接连接固定回复节点` })
            }
          }
        }
      }
      if (node.data.kind === 'http') {
        if (!node.data.httpConfig?.url) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未配置 URL` })
        }
        const method = (node.data.httpConfig?.method || 'GET').toUpperCase()
        const idempotent = ['GET', 'HEAD', 'OPTIONS'].includes(method)
        if (node.data.retry?.enabled && !idempotent && !node.data.httpConfig?.retryAllowNonIdempotent) {
          items.push({
            level: 'error',
            nodeId: node.id,
            message: `${node.data.label || node.id} 是 ${method} 请求，开启重试需在「异常处理」勾选允许非幂等重试或关闭重试`,
          })
        }
      }
      if (node.data.kind === 'variable') {
        const assignKeys = Object.keys(node.data.assignments || {})
        const opTargets = (node.data.variableOperations || []).map((op) => op.target || '')
        if (assignKeys.length === 0 && opTargets.length === 0) {
          items.push({ level: 'warning', nodeId: node.id, message: `${node.data.label || node.id} 没有变量赋值` })
        }
        const declaredConvNames = new Set(
          resolvedConversationVariables.value.map((cv) => cv.name?.trim()).filter((n): n is string => Boolean(n)),
        )
        const hasExplicitConvScope = deps.conversationVariables !== undefined || deps.graphSpecJson !== undefined
        const seenConvMissing = new Set<string>()
        for (const rawKey of [...assignKeys, ...opTargets]) {
          const trimmedTarget = rawKey.trim()
          if (!trimmedTarget.startsWith('conversation.')) continue
          const rootConvName = trimmedTarget.slice('conversation.'.length).split('.', 1)[0]?.trim() || ''
          if (!rootConvName) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 对话变量目标不合法：${trimmedTarget}` })
          } else if (!declaredConvNames.has(rootConvName) && !seenConvMissing.has(rootConvName)) {
            seenConvMissing.add(rootConvName)
            items.push({
              level: hasExplicitConvScope ? 'error' : 'warning',
              nodeId: node.id,
              message: `${node.data.label || node.id} 写入了未在对话变量中声明的变量：conversation.${rootConvName}`,
            })
          }
        }
      }
      if (node.data.kind === 'llm') {
        const llm = node.data.llmConfig
        if (llm?.structuredOutput && llm.outputSchema?.length) {
          const seen = new Set<string>()
          for (const field of llm.outputSchema) {
            const name = field.name?.trim() || ''
            if (!name) {
              items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 存在未命名的结构化输出字段` })
            } else if (seen.has(name.toLowerCase())) {
              items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 存在重复的结构化输出字段：${name}` })
            } else {
              seen.add(name.toLowerCase())
            }
          }
        }
      }
      if (node.data.kind === 'parameter' && !(node.data.parameterConfig?.fields || []).length) {
        items.push({ level: 'warning', nodeId: node.id, message: `${node.data.label || node.id} 没有参数字段` })
      }
      if (node.data.kind === 'template' && !node.data.template) {
        items.push({ level: 'warning', nodeId: node.id, message: `${node.data.label || node.id} 没有模板内容` })
      }
      if (node.data.kind === 'answer' && !node.data.answerConfig?.template) {
        items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 没有回复模板` })
      }
      if (node.data.kind === 'code') {
        const codeCfg = node.data.codeConfig
        if (codeCfg?.executionMode === 'MANAGED') {
          if (!['CODEX', 'OPENCODE'].includes(codeCfg.executorProvider || '') || !codeCfg.objective?.trim() || codeCfg.objective.length > 8000) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 请选择执行器并填写 1 到 8000 字的任务目标` })
          }
        } else {
          const rawCode = codeCfg?.code || ''
          const isSandboxCode = codeCfg?.executionMode === 'SANDBOX'
          const maxCodeLen = isSandboxCode ? 60000 : 20000
          if (codeCfg?.executionMode && !['LIGHT', 'SANDBOX'].includes(codeCfg.executionMode)) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 代码节点运行模式仅支持 LIGHT、SANDBOX 或 MANAGED` })
          }
          const codeEnvId = (codeCfg?.environmentId || '').trim()
          if (codeEnvId && !/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(codeEnvId)) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 沙箱环境 ID 格式不合法：${codeEnvId}` })
          }
          if (rawCode.length > maxCodeLen) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 代码超过 ${maxCodeLen} 个字符` })
          }
          if (codeCfg?.language === 'javascript' || codeCfg?.language === 'python') {
            for (const key of Object.keys(codeCfg.inputs || {})) {
              if (!/^[A-Za-z_][A-Za-z0-9_]{0,63}$/.test(key)) {
                items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 输入变量名不合法：${key}` })
              }
            }
            if (isSandboxCode && deps.sandboxOptions !== undefined) {
              const evalRes = evaluateSandboxSelection({
                options: deps.sandboxOptions.value,
                loading: deps.sandboxOptionsLoading?.value,
                loadError: deps.sandboxOptionsError?.value,
                environmentId: codeEnvId,
                executionEnabled: true,
                requiredLanguages: [codeCfg.language === 'python' ? 'python' : 'node'],
                requiresDynamicCode: true,
              })
              if (evalRes.blocking) {
                items.push({
                  level: 'error',
                  nodeId: node.id,
                  message: `${node.data.label || node.id} ${evalRes.title}`,
                })
              }
            }
          } else if (isSandboxCode) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 独立沙箱模式仅支持 Python 或 JavaScript 代码` })
          }
          if (codeCfg?.language === 'javascript') {
            const src = rawCode.trim()
            if (!src) {
              items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未填写 JavaScript 代码` })
            } else if (!/(?:function\s+main\s*\(|(?:const|let|var)\s+main\s*=\s*(?:function\b|\([^)]*\)\s*=>|[A-Za-z_$][A-Za-z0-9_$]*\s*=>))/.test(src)) {
              items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 代码缺少 function main(inputs) 入口` })
            }
          } else if (codeCfg?.language === 'python') {
            const src = rawCode.trim()
            if (!src) {
              items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未填写 Python 代码` })
            } else if (!/\bdef\s+main\s*\(/.test(src)) {
              items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} Python 代码缺少 def main(inputs): 入口` })
            }
          } else if (!Object.keys(codeCfg?.outputs || {}).length) {
            items.push({ level: 'warning', nodeId: node.id, message: `${node.data.label || node.id} 没有输出字段` })
          }
        }
      }
      if (node.data.kind === 'classifier' && (outgoing.get(node.id) || 0) > 1) {
        const routeEdges = deps.edges.value.filter((edge) => edge.source === node.id && isRouteCondition(edge.condition || edge.label))
        if (!routeEdges.length) {
          items.push({ level: 'warning', nodeId: node.id, message: `${node.data.label || node.id} 有多条出边，但还没有配置 route 分支条件` })
        }
      }
      if (node.data.kind === 'aggregate' && !(node.data.aggregateConfig?.items || []).length) {
        items.push({ level: 'warning', nodeId: node.id, message: `${node.data.label || node.id} 没有聚合项` })
      }
      if (node.data.kind === 'approval') {
        const approval = node.data.approvalConfig
        if (!approval?.prompt) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 没有确认内容` })
        }
        if (approval?.approverMode === 'ASSIGNED'
          && !(approval.approverUsers || []).length
          && !(approval.approverRoles || []).length) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 选择了指定审批人，请至少选一个人员或角色` })
        }
        if (approval?.timeoutSeconds !== undefined && approval?.timeoutSeconds !== null) {
          const secs = Number(approval.timeoutSeconds)
          if (!Number.isFinite(secs) || secs < 60 || secs > 2592000) {
            items.push({
              level: 'error',
              nodeId: node.id,
              message: `${node.data.label || node.id} 的等待时间必须在 60–2592000 秒之间`,
            })
          }
        }
        if (approval?.onTimeout === 'route_timeout') {
          const hasTimeoutEdge = deps.edges.value.some((edge) => {
            if (edge.source !== node.id) return false
            const cond = (edge.condition || edge.label || '').trim().toLowerCase()
            return cond === 'route:timeout' || cond === 'timeout'
          })
          if (!hasTimeoutEdge) {
            items.push({
              level: 'error',
              nodeId: node.id,
              message: `${node.data.label || node.id} 开启了超时走超时分支（route_timeout），但缺少 route:timeout 出边`,
            })
          }
        }
      }
      if (node.data.kind === 'loop') {
        const loop = node.data.loopConfig
        const isWhile = loop?.mode === 'WHILE'
        const max = loop?.maxIterations
        const maxLimit = isWhile ? 50 : 1000
        if (max != null && (!Number.isFinite(max) || max < 1 || max > maxLimit)) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} ${isWhile ? '最多轮数' : 'maxIterations'} 必须在 1–${maxLimit}` })
        }
        if (isWhile) {
          if (!(loop?.breakConditions || []).length) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 按条件重复至少需要 1 个退出条件` })
          }
        } else if (!loop?.collection?.trim()) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未配置集合表达式` })
        }
        if (!(loop?.bodyNodeIds || []).length || !loop?.bodyEntry || !loop?.bodyExit) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 需配置循环体入口/出口与成员` })
        }
      }
      if (node.data.kind === 'parallel') {
        const branchCount = outgoing.get(node.id) || 0
        if (node.data.parallelConfig?.mode === 'DYNAMIC_MAP') {
          if (!node.data.parallelConfig.itemsExpression?.trim()) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 动态集合扇出未配置集合表达式` })
          }
          if (branchCount < 1) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 动态集合扇出需要连出 1 条工作分支` })
          } else if (branchCount > 1) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 动态集合扇出只需连出 1 条模板工作分支` })
          }
        } else if (branchCount < 2) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 至少需要连出 2 条并行分支` })
        } else if (branchCount > 8) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 最多支持 8 条并行分支` })
        }
      }
      if (node.data.kind === 'listOperator') {
        const list = node.data.listConfig
        if (!list?.source?.trim()) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未选择要处理的列表` })
        }
        if ((list?.operations || []).some((op) => op.type === 'pluck' && !op.field?.trim())) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 的「提取字段」步骤需要填写字段名` })
        }
      }
      if (node.data.kind === 'subWorkflow') {
        const sub = node.data.subWorkflowConfig
        if (!sub?.workflowId?.trim()) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未选择要调用的子流程` })
        } else if (!sub?.versionId) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 需要固定一个已发布版本` })
        }
      }
      if (node.data.kind === 'knowledgeWrite' && !node.data.knowledgeWriteConfig?.knowledgeBaseCode?.trim()) {
        items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未选择写入知识库` })
      }
      if (node.data.kind === 'fileInput' || node.data.kind === 'fileOutput') {
        if (!node.data.fileConfig?.sourceExpression?.trim()) {
          items.push({ level: 'error', nodeId: node.id, message: '文件节点需要配置来源表达式' })
        }
        if (node.data.kind === 'fileOutput' && !/^[^.~\\/][^~\\/]*\.(txt|json|csv|xlsx|docx)$/i.test(node.data.fileConfig?.fileName || '')) {
          items.push({ level: 'error', nodeId: node.id, message: '请填写合法的报表文件名和扩展名' })
        }
      }
      if (node.data.kind === 'documentExtract') {
        if (!node.data.documentExtractConfig?.sourceExpression?.trim()) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 没有文档来源表达式` })
        }
        const seenDocFields = new Set<string>()
        for (const field of node.data.documentExtractConfig?.fields || []) {
          const fname = field.name?.trim() || ''
          if (!fname) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 存在未命名的文档抽取字段` })
          } else if (seenDocFields.has(fname.toLowerCase())) {
            items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 存在重复的文档抽取字段：${fname}` })
          } else {
            seenDocFields.add(fname.toLowerCase())
          }
        }
      }
      if (node.data.kind === 'mcp') {
        const mcpUrl = (node.data.mcpConfig?.serverUrl || '').trim()
        const mcpRef = (node.data.mcpConfig?.serverRef || '').trim()
        const effectiveUrl = mcpUrl || ((/^https?:\/\//i.test(mcpRef) || mcpRef.includes('{{')) ? mcpRef : '')
        if (!effectiveUrl) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未配置 MCP Server URL` })
        } else if (!effectiveUrl.includes('{{') && !/^https?:\/\//i.test(effectiveUrl)) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 的 MCP Server URL 必须以 http:// 或 https:// 开头` })
        }
        if (!node.data.mcpConfig?.toolName?.trim()) {
          items.push({ level: 'error', nodeId: node.id, message: `${node.data.label || node.id} 未配置 MCP 工具名称` })
        }
      }
      if (node.data.kind === 'skill') {
        const skillCfg = node.data.skillConfig
        const nodeLabel = node.data.label || node.id
        if (!skillCfg?.skillId || skillCfg.skillId <= 0) {
          items.push({ level: 'error', nodeId: node.id, message: `${nodeLabel} 未选择已发布的 Skill` })
        } else if (!skillCfg?.skillVersionId || skillCfg.skillVersionId <= 0) {
          items.push({ level: 'error', nodeId: node.id, message: `${nodeLabel} 需要固定一个已发布的 Skill 版本` })
        }
        const mode = skillCfg?.mode
        if (mode !== 'SCRIPT' && mode !== 'AI') {
          items.push({ level: 'error', nodeId: node.id, message: `${nodeLabel} Skill 运行模式仅支持 SCRIPT 或 AI` })
        }
        const envId = (skillCfg?.environmentId || '').trim()
        if (envId && !/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(envId)) {
          items.push({ level: 'error', nodeId: node.id, message: `${nodeLabel} 沙箱环境 ID 格式不合法：${envId}` })
        }
        const parsedSkillSandbox = node.data.skillMeta
          ? parseSkillSandboxContract({
              packageManifest: node.data.skillMeta.packageManifest ?? null,
              hasScripts: Boolean(node.data.skillMeta.hasScripts),
            })
          : null
        if (mode === 'SCRIPT') {
          const { normalized, runtime } = normalizeAndValidateSkillScriptPath(skillCfg?.scriptPath)
          if (!normalized || !runtime) {
            items.push({
              level: 'error',
              nodeId: node.id,
              message: `${nodeLabel} 脚本模式需要选择合法的包内脚本路径（支持 .py/.js/.mjs/.cjs/.sh/.bash）`,
            })
          } else if (parsedSkillSandbox && !parsedSkillSandbox.hasExecutableScripts) {
            items.push({
              level: 'error',
              nodeId: node.id,
              message: `${nodeLabel} 所选 Skill 版本不含已登记的可执行脚本`,
            })
          } else if (
            parsedSkillSandbox
            && parsedSkillSandbox.scriptOptions.length > 0
            && !parsedSkillSandbox.scriptOptions.some((opt) => opt.path === normalized)
          ) {
            items.push({
              level: 'error',
              nodeId: node.id,
              message: `${nodeLabel} 脚本未在所选 Skill 版本清单中登记：${normalized}`,
            })
          }
        } else if (mode === 'AI') {
          if (!skillCfg?.prompt?.trim()) {
            items.push({ level: 'error', nodeId: node.id, message: `${nodeLabel} AI 驱动模式需要填写任务说明 prompt` })
          }
          const maxIter = Number(skillCfg?.maxIterations ?? 4)
          if (!Number.isInteger(maxIter) || maxIter < 1 || maxIter > 6) {
            items.push({ level: 'error', nodeId: node.id, message: `${nodeLabel} 最大推理轮数必须在 1–6 之间` })
          }
        }
        const needsSandbox = mode === 'SCRIPT' || Boolean(parsedSkillSandbox?.hasExecutableScripts) || Boolean(envId)
        if (needsSandbox && deps.sandboxOptions !== undefined) {
          const requiredLangs: string[] = []
          if (mode === 'SCRIPT') {
            const { normalized, runtime } = normalizeAndValidateSkillScriptPath(skillCfg?.scriptPath)
            const matchedOpt = normalized && parsedSkillSandbox
              ? parsedSkillSandbox.scriptOptions.find((opt) => opt.path === normalized)
              : null
            if (matchedOpt) {
              if (matchedOpt.runtime) requiredLangs.push(matchedOpt.runtime)
              for (const step of matchedOpt.steps) {
                const stepRt = inferScriptRuntimeFromPath(step)
                if (stepRt && !requiredLangs.includes(stepRt)) requiredLangs.push(stepRt)
              }
            } else if (runtime) {
              requiredLangs.push(runtime)
            }
          }
          if (!requiredLangs.length && parsedSkillSandbox?.inferredRuntimes.length) {
            requiredLangs.push(...parsedSkillSandbox.inferredRuntimes)
          }
          const skillIdentities = node.data.skillMeta?.publisher && node.data.skillMeta?.name
            ? [`${node.data.skillMeta.publisher}/${node.data.skillMeta.name}`]
            : []
          const evalRes = evaluateSandboxSelection({
            options: deps.sandboxOptions.value,
            loading: deps.sandboxOptionsLoading?.value,
            loadError: deps.sandboxOptionsError?.value,
            environmentId: envId,
            executionEnabled: true,
            requiredLanguages: requiredLangs,
            requiredComponents: parsedSkillSandbox?.required || [],
            skillIdentities,
            requiresDynamicCode: false,
          })
          if (evalRes.blocking) {
            items.push({
              level: 'error',
              nodeId: node.id,
              message: `${nodeLabel} ${evalRes.title}`,
            })
          }
        }
      }
    }
    return items
  })

  const graphLintErrors = computed(() => graphLintItems.value.filter((item) => item.level === 'error'))
  const graphLintWarnings = computed(() => graphLintItems.value.filter((item) => item.level === 'warning'))

  async function autoLayoutWorkflowCanvas() {
    await deps.waitForNodeMeasurements()
    const measurements = Object.fromEntries(
      deps.nodes.value
        .map((node) => [node.id, deps.getNodeMeasurement(node.id)] as const)
        .filter((entry): entry is readonly [string, WorkflowNodeMeasurement] => Boolean(entry[1])),
    )
    const layoutNodes = await autoLayoutWorkflowNodes(deps.nodes.value, deps.edges.value, {
      measurements,
    })
    deps.nodes.value = layoutNodes.map(deps.decorateWorkflowNode)
    deps.syncJsonFromCanvas()
    deps.markCanvasDirty()
  }

  return {
    graphVariables,
    graphLintItems,
    graphLintErrors,
    graphLintWarnings,
    autoLayoutWorkflowCanvas,
  }
}
