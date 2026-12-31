import type { AgentWorkflowToolConfig } from '@/types/agent'
import { modeNames, routingNames } from '@/utils/sopPresentation'

export { modeNames, routingNames }
export const scopeNames = { WORKFLOW: '仅限此流程', AGENT_READ: '允许补充智能体的只读查询' }

export interface WorkflowPolicy {
  mode: keyof typeof modeNames
  routing: keyof typeof routingNames
  maxDecisions: number
  maxExtraCalls: number
  scope: keyof typeof scopeNames
}

export type WorkflowPolicies = Record<string, WorkflowPolicy>

export function defaultWorkflowPolicy(): WorkflowPolicy {
  return { mode: 'STRICT', routing: 'AUTO', maxDecisions: 5, maxExtraCalls: 3, scope: 'WORKFLOW' }
}

// Absence is meaningful. Legacy bindings remain regular tools until a policy is explicitly selected.
export function readWorkflowPolicies(raw: unknown): WorkflowPolicies {
  if (raw == null) return {}
  if (typeof raw !== 'object' || Array.isArray(raw)) throw new Error('Workflow 执行策略需要 JSON 对象')
  const policies: WorkflowPolicies = Object.create(null)
  for (const [id, value] of Object.entries(raw)) {
    if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('Workflow 执行策略无效')
    policies[id] = { ...defaultWorkflowPolicy(), ...value }
  }
  return policies
}

export function workflowPolicySummary(policy?: WorkflowPolicy) {
  return policy ? [modeNames[policy.mode], routingNames[policy.routing]].join(' · ') : '普通工具'
}

export function writeWorkflowPolicies(root: Record<string, unknown>, tools: AgentWorkflowToolConfig[], policies: WorkflowPolicies) {
  const selected: WorkflowPolicies = Object.create(null)
  let required = false
  for (const tool of tools) {
    const policy = policies[tool.workflowId]
    if (!policy) continue
    const name = 'Workflow「' + (tool.workflowName || tool.workflowId) + '」'
    if (!Object.keys(modeNames).includes(policy.mode) || !Object.keys(routingNames).includes(policy.routing)
      || !Object.keys(scopeNames).includes(policy.scope)) throw new Error(name + '的执行策略无效，请重新选择')
    if (!Number.isInteger(policy.maxDecisions) || policy.maxDecisions < 1 || policy.maxDecisions > 20)
      throw new Error(name + '的决策上限应为 1 至 20 的整数')
    if (!Number.isInteger(policy.maxExtraCalls) || policy.maxExtraCalls < 0 || policy.maxExtraCalls > 10)
      throw new Error(name + '的额外调用上限应为 0 至 10 的整数')
    if (policy.routing === 'REQUIRED') {
      if (required) throw new Error('一个智能体只能将一个 Workflow 设为「必须使用」')
      if (tool.enabled === false) throw new Error(name + '已停用，请启用流程或取消「必须使用」')
      required = true
    }
    selected[tool.workflowId] = policy
  }
  if (Object.keys(selected).length) root.workflowPolicies = selected
  else delete root.workflowPolicies
}
