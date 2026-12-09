import { computed, type Ref } from 'vue'
import type { MetricStripItem } from '@/components/common/glassWorkbench'
import type { WorkflowWorkingCopy } from '@/types/workflow'
import {
  formatWorkflowCreationChannelLabel,
  formatWorkflowDefinitionAuthorityLabel,
  formatWorkflowKindLabel,
  formatWorkflowStatusLabel,
} from '@/utils/workflowLabels'

export function workflowInitial(value?: string | null) {
  const cleaned = (value || 'W').trim().replace(/^[\[\]【】()（）「」『』《》〈〉\-_#\s]+/, '')
  return (cleaned || 'W').slice(0, 1).toUpperCase()
}

export function workflowKindKey(value?: string | null) {
  return String(value || 'GENERAL').toUpperCase()
}

export function workflowStatusKey(value?: string | null) {
  return String(value || 'DRAFT').toUpperCase()
}

export function definitionAuthorityKey(value?: string | null) {
  return String(value || 'USER').toUpperCase()
}

export function workflowAvatarClass(type?: string | null) {
  const key = workflowKindKey(type)
  if (key === 'PAGE_ASSISTANT') return 'page-action'
  return 'chat'
}

export function workflowKindTagType(type?: string | null) {
  const key = workflowKindKey(type)
  if (key === 'PAGE_ASSISTANT') return 'success'
  return 'info'
}

export function effectiveWorkflowKind(workflow: WorkflowWorkingCopy) {
  return workflow.workflowKind || 'GENERAL'
}

export function workflowStatusClass(status?: string | null) {
  const key = workflowStatusKey(status)
  if (key === 'ACTIVE') return 'status-active'
  if (key === 'ARCHIVED') return 'status-archived'
  return 'status-draft'
}

export function extractWorkflowErrorMessage(error: unknown, fallback: string) {
  const responseMessage = (error as { response?: { data?: { message?: unknown } } })?.response?.data?.message
  if (typeof responseMessage === 'string' && responseMessage.trim()) return responseMessage.trim()
  if (error instanceof Error && error.message.trim()) return error.message.trim()
  return fallback
}

export function useWorkflowListPresentation(
  workflows: Ref<WorkflowWorkingCopy[]>,
  appliedKeyword: Ref<string>,
) {
  const filteredWorkflows = computed(() => {
    const text = appliedKeyword.value.trim().toLowerCase()
    if (!text) return workflows.value
    return workflows.value.filter((workflow) => [
      workflow.name,
      workflow.keySlug,
      workflow.description,
      workflow.projectCode,
      formatWorkflowKindLabel(effectiveWorkflowKind(workflow)),
      formatWorkflowStatusLabel(workflow.status),
      formatWorkflowDefinitionAuthorityLabel(workflow.definitionAuthority),
      formatWorkflowCreationChannelLabel(workflow.creationChannel),
    ]
      .filter(Boolean)
      .some((value) => String(value).toLowerCase().includes(text)))
  })

  const metricItems = computed<MetricStripItem[]>(() => {
    const total = workflows.value.length
    const activeCount = workflows.value.filter((w) => workflowStatusKey(w.status) === 'ACTIVE').length
    const draftCount = workflows.value.filter((w) => workflowStatusKey(w.status) === 'DRAFT').length
    const pageAssistantCount = workflows.value.filter((w) => workflowKindKey(effectiveWorkflowKind(w)) === 'PAGE_ASSISTANT').length
    const sdkManagedCount = workflows.value.filter((w) => definitionAuthorityKey(w.definitionAuthority) === 'SDK').length
    const projectCount = new Set(workflows.value.map((w) => w.projectCode).filter(Boolean)).size
    const userManagedCount = workflows.value.filter((w) => definitionAuthorityKey(w.definitionAuthority) === 'USER').length
    const raw = [
      {
        label: 'Workflow 总数',
        value: total,
        caption: '可执行图资产',
        delta: projectCount ? `${projectCount} 个项目` : '',
        iconKey: 'workflow-total',
        tone: 'brand' as const,
      },
      {
        label: '已发布数量',
        value: activeCount,
        caption: '可进入运行时',
        delta: draftCount ? `${draftCount} 个草稿` : '',
        iconKey: 'workflow-published',
        tone: 'success' as const,
      },
      {
        label: '页面助手 / SDK 管理',
        value: `${pageAssistantCount} / ${sdkManagedCount}`,
        caption: '业务形态与定义权威',
        delta: pageAssistantCount || sdkManagedCount ? '语义已分维度' : '',
        iconKey: 'workflow-sources',
        tone: 'info' as const,
      },
      {
        label: '用户维护',
        value: userManagedCount,
        caption: 'Studio 与 AI Coding',
        delta: total ? `${Math.max(total - userManagedCount, 0)} 个托管` : '',
        iconKey: 'workflow-manual',
        tone: 'warning' as const,
      },
    ]
    return raw.map((metric) => ({
      key: metric.iconKey,
      label: metric.label,
      value: metric.value,
      hint: [metric.caption, metric.delta].filter(Boolean).join(' · '),
      iconKey: metric.iconKey,
      tone: metric.tone,
    }))
  })

  return {
    filteredWorkflows,
    metricItems,
  }
}
