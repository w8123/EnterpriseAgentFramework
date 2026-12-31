import { controlRequest } from './request'

export interface HostProposal {
  projectCode: string
  versionId: number
  channel: 'EMBED' | 'PORTAL'
  origin: string
  audience: number[]
  systems: string[]
  writeSystems?: string[]
}
export interface HostGrant extends HostProposal {
  id: string
  agentId: string
  status: 'PENDING' | 'ACTIVE' | 'REVOKED'
  proposedBy: number
  approvedBy?: number
}

const local = { errorFeedback: 'local' as const }
const app = (id: string) => '/api/agents/' + encodeURIComponent(id) + '/host-grants'
const host = (code: string) => '/api/registry/projects/' + encodeURIComponent(code) + '/host-grants'
export function loadHostGrants(agent: string, project: string) {
  return controlRequest.get<HostGrant[]>(agent ? app(agent) : host(project), local)
}
export function proposeHostGrant(agent: string, body: HostProposal) {
  return controlRequest.post<HostGrant>(app(agent), body, local)
}
export function decideHostGrant(agent: string, project: string, id: string, action: 'APPROVE' | 'REVOKE') {
  return agent ? controlRequest.post<HostGrant>(app(agent) + '/' + encodeURIComponent(id) + '/revoke', {}, local)
    : controlRequest.post<HostGrant>(host(project) + '/' + encodeURIComponent(id) + '/decision', { action }, local)
}
