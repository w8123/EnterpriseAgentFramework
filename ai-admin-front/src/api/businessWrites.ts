import { controlRequest } from './request'
import type { WritePolicy, WriteChannel } from '@/utils/businessWritePolicy'

interface Source { projectId: number; projectCode: string; sourceKind: string; sourceRef: string; version: string }
export interface WriteOption extends Source { name: string; inputSchema: string; policy: WritePolicy; condition?: string | null }
export interface WriteStep extends Source { arguments: Record<string, unknown> }
interface Receipt { status: string; code: string; runId?: string; traceId?: string; businessRef?: string }
export interface WritePlan {
  id: string; userId: number; agentId: string; version: string; state: string; revision: number
  updated: number; expiresAt: number
  nextAction?: 'SUBMIT' | 'CONFIRM' | 'EXECUTE' | 'DIRECT' | null
  channel: WriteChannel
  steps: Array<Omit<WriteStep, 'projectId' | 'arguments'> & {
    index: number; name: string; arguments?: Record<string, unknown>; status: string; executionId?: string; receipt?: Receipt; policy: WritePolicy; condition?: string | null
  }>
  history: Array<{ time: number; actor: number; action: string; index?: number; attempt?: string; evidence?: string; receipt?: Receipt }>
}

const base = '/api/me/business-writes'
const local = { errorFeedback: 'local' as const, timeout: 180000 }
export const writeCatalog = (agentId: string) =>
  controlRequest.get<{ version: string; options: WriteOption[] }>(base + '/options', { ...local, params: { agentId } })
export const writePlans = (offset: number, projectCode?: string) =>
  controlRequest.get<WritePlan[]>(base, { ...local, params: { offset, projectCode } })
export const writeDetail = (id: string, projectCode?: string) =>
  controlRequest.get<WritePlan>(base + '/' + encodeURIComponent(id), { ...local, params: { projectCode } })
export const previewWrites = (requestId: string, agentId: string, version: string, steps: WriteStep[]) =>
  controlRequest.post<WritePlan>(base, { requestId, agentId, version, steps }, local)
export const decideWrites = (plan: WritePlan, action: string, index?: number, evidence?: string) =>
  controlRequest.post<WritePlan>(base + '/' + encodeURIComponent(plan.id) + '/actions',
    { revision: plan.revision, action, index, evidence }, local)
