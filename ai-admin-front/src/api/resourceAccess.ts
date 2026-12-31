import { controlRequest } from './request'
import type { ApplicationKind, ResourceKind } from '@/auth/independentResources'

export interface GrantSubject {
  subjectType: 'USER' | 'TEAM' | 'AGENT' | 'WORKFLOW'
  subjectId: number | string
  subjectName: string
}
export interface ResourceGrant extends GrantSubject {
  actions: string[]
  expiresAt?: string | null
}
export interface ResourcePolicy {
  kind: ResourceKind
  id: string
  revision: number
  ownerUserId: number
  ownerName: string
  canTransfer: boolean
  availableActions: string[]
  grants: ResourceGrant[]
}
export interface ResourceRef { id: string; title: string }
export interface ResourceImpact extends ResourceRef { kind: ResourceKind }
export interface SubjectImpacts { resources: ResourceImpact[]; truncated: boolean }

export interface ResourceUseInspection {
  allowed: boolean
  sources: string[]
  dependencies: Array<{
    appKind: ApplicationKind
    appId: string
    kind: ResourceKind
    id: string
    depth: number
    expiresAt?: string | null
    externalQuery: boolean
  }>
  truncated: boolean
}

const path = '/api/platform/resource-access'
const endpoint = (kind: ResourceKind, id: string) => path + '/' + kind + '/' + encodeURIComponent(id)
const local = { errorFeedback: 'local' as const }
export function listManagedResources(kind: ResourceKind) {
  return controlRequest.get<ResourceRef[]>(path, { ...local, params: { kind } })
}
export function getSubjectImpacts(subjectType: 'USER' | 'TEAM', subjectId: number) {
  return controlRequest.get<SubjectImpacts>(path + '/impacts', { ...local, params: { subjectType, subjectId } })
}
export function transferResource(policy: ResourcePolicy, nextOwnerUserId: number, reason: string) {
  const { kind, id, revision, ownerUserId } = policy
  return sendTransfer(kind, id, { revision, ownerUserId, nextOwnerUserId, reason })
}
function sendTransfer(kind: ResourceKind, id: string, body: Pick<ResourcePolicy, 'revision' | 'ownerUserId'> & {
  nextOwnerUserId: number; reason: string
}) {
  return controlRequest.post<ResourcePolicy>(endpoint(kind, id) + '/transfer', body, local)
}
export function getResourcePolicy(kind: ResourceKind, id: string) {
  return controlRequest.get<ResourcePolicy>(endpoint(kind, id), local)
}
export function listGrantCandidates(kind: ResourceKind, id: string, q: string) {
  return controlRequest.get<GrantSubject[]>(endpoint(kind, id) + '/candidates', { ...local, params: { q } })
}
export function getResourceUseInspection(kind: ApplicationKind, id: string, userId: number) {
  return controlRequest.get<ResourceUseInspection>(endpoint(kind, id) + '/inspection', { ...local, params: { userId } })
}
export function updateResourcePolicy(policy: ResourcePolicy, preview: boolean) {
  const body = {
    revision: policy.revision,
    grants: policy.grants.map(({ subjectType, subjectId, actions, expiresAt }) => ({
      subjectType, subjectId, actions: actions.slice(), expiresAt: expiresAt || null,
    })),
  }
  return sendPolicy(policy.kind, policy.id, preview, body)
}

function sendPolicy(kind: ResourceKind, id: string, preview: boolean, body: { revision: number; grants: Omit<ResourceGrant, 'subjectName'>[] }) {
  return preview ? controlRequest.post<ResourcePolicy>(endpoint(kind, id) + '/preview', body, local)
    : controlRequest.put<ResourcePolicy>(endpoint(kind, id), body, local)
}
