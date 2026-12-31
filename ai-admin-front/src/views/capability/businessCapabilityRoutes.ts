import type { LocationQueryRaw } from 'vue-router'

export function methodReviewQuery(projectCode: string, reference?: string | null): LocationQueryRaw {
  const target = reference?.trim()
  // An absent filter would open the whole project. The review panel rejects an empty method scope.
  const prefix = projectCode + ':'
  const changeMethod = projectCode && target?.startsWith(prefix) && target.slice(prefix.length).trim() ? target : ''
  return { tool: 'changes', changes: 'open', changeMethod }
}

export function projectCapabilityWorkspaceLocation(
  project: { id?: number | null; projectCode?: string | null },
  category?: 'BUSINESS_METHOD' | 'HTTP_API',
) {
  const code = project.projectCode?.trim()
  if (!code) {
    return { path: '/registry/projects', query: {} as LocationQueryRaw }
  }
  const query: LocationQueryRaw = { tab: 'capabilities' }
  if (project.id) query.projectId = String(project.id)
  if (category) query.type = category
  return { name: 'ProjectBusinessResources', params: { projectCode: code }, query }
}
