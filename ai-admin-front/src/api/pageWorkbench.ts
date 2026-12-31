import { controlRequest } from './request'
import type {
  ManualProjectPageRequest,
  PageIntegrationReadiness,
  ProjectPage,
  PublishedPageWorkflow,
} from '@/types/pageWorkbench'

function root(projectCode: string) {
  return `/api/registry/projects/${encodeURIComponent(projectCode)}/page-workbench`
}

export function listWorkbenchPages(projectCode: string, includeArchived = false) {
  return controlRequest.get<ProjectPage[]>(`${root(projectCode)}/pages`, {
    params: { includeArchived },
  })
}

export function createWorkbenchPage(projectCode: string, data: ManualProjectPageRequest) {
  return controlRequest.post<ProjectPage>(`${root(projectCode)}/pages`, data)
}

export function getWorkbenchPageReadiness(projectCode: string, pageId: number) {
  return controlRequest.get<PageIntegrationReadiness>(
    `${root(projectCode)}/pages/${pageId}/readiness`,
  )
}

export interface PageActionWorkflowReference {
  agentId?: string | null
  agentName?: string | null
  agentKeySlug?: string | null
  workflowId: string
  workflowKeySlug?: string | null
  workflowName: string
  workflowProjectCode?: string | null
  workflowStatus?: string | null
  workflowVersionId?: number | null
  workflowVersion?: string | null
  graphSource: 'PUBLISHED' | 'DRAFT' | string
  nodeId: string
  nodeName?: string | null
  projectCode: string
  pageKey: string
  actionKey: string
}

export function listPublishedPageWorkflows(projectCode: string, pageKey?: string) {
  return controlRequest.get<PublishedPageWorkflow[]>(`${root(projectCode)}/published`, {
    params: { pageKey },
  })
}

export function listWorkbenchPageActionReferences(projectCode: string, pageKey: string, actionKey: string) {
  return controlRequest.get<PageActionWorkflowReference[]>(
    `${root(projectCode)}/pages/${encodeURIComponent(pageKey)}/actions/${encodeURIComponent(actionKey)}/references`,
    { errorFeedback: 'local' },
  )
}
