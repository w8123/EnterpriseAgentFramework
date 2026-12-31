import { controlRequest } from './request'
import { employeeSessionHeaders } from './personalConversations'

export interface PersonalWorkItem {
  id: string
  kind: string
  ref: string
  projectCode?: string | null
  title: string
  description: string
  state: 'todo' | 'follow' | 'done'
  status: string
  report: boolean
  exceptional?: boolean
  read: boolean
  revision: string
  updatedAt: number
  delegatedAt?: number | null
  sessionId?: string | null
  step?: string | null
  progress?: { completed: number; total: number } | null
}
export type WorkTab = PersonalWorkItem['state'] | 'report'
export type WorkCounts = Record<WorkTab, number> & { unread: number }
export interface WorkSnapshot {
  counts: WorkCounts
  signals?: WorkSignals | null
  byKind: Record<string, number>
  unavailable: string[]
  preview: Record<WorkTab, PersonalWorkItem[]>
}
export interface WorkQuery { tab?: WorkTab; kind?: string; projectCode?: string; q?: string; sessionId?: string; ref?: string; step?: string; cursor?: string; limit?: number; searchMode?: string; updatedFrom?: number; updatedUntil?: number; delegatedFrom?: number; delegatedUntil?: number }
export interface WorkPage { total?: number; items: PersonalWorkItem[]; nextCursor?: string | null; unavailable: string[]; projectCodes: string[]; unreadVersion?: string | null }
export interface WorkEvent { status: string; time: number }
const root = '/api/me/work'
const local = () => ({ errorFeedback: 'local' as const, headers: employeeSessionHeaders() })
export const getWorkSummary = (signal?: AbortSignal) => controlRequest.get<WorkSnapshot>(root + '/summary', { ...local(), signal })
export const listPersonalWork = (params: WorkQuery, signal?: AbortSignal) => controlRequest.get<WorkPage>(root + '/items', { ...local(), params, signal })
export const getWorkDetail = (id: string, signal?: AbortSignal) => controlRequest.get<{ item: PersonalWorkItem; events: WorkEvent[] }>(root + '/items/' + encodeURIComponent(id), { ...local(), signal })
export const readWork = (items: Pick<PersonalWorkItem, 'id' | 'revision'>[], unreadVersion?: string) => controlRequest.post(root + '/read-state', { unreadVersion, items: items.map(({ id, revision }) => ({ id, revision })) }, local())

export interface WorkSignals {
  count: number
  dailyCount: number
  day: string
  watchExceptions: boolean
  latest: { id: string; key: string; time: number; urgent: boolean }[]
}
export interface ReportSettings {
  mode: 'milestones' | 'completed' | 'daily'
  immediateExceptions: boolean
  quiet: boolean
  projects: string[]
  version: number
}
export type BriefPeriod = 'today' | 'yesterday' | 'week'
export interface WorkDigest {
  range: { period: BriefPeriod; from: string; through: string; zone: string; since: number; until: number }
  focused: boolean
  projectCount: number
  changed: number
  finished: number
  exceptions: number
  counts: WorkCounts
  preview: Record<WorkTab | 'changed', PersonalWorkItem[]>
  attention: PersonalWorkItem[]
  unavailable: string[]
}
export interface BriefModel { id: string; name: string }
export interface BriefSuggestion { generated: boolean; advice?: string; order: WorkTab[]; reason?: string }
export const getReportSettings = (signal?: AbortSignal) =>
  controlRequest.get<{ settings:ReportSettings; availableProjects:string[]; unavailable:string[] }>(root + '/report-preferences', { ...local(), signal })
export const saveReportSettings = (settings: ReportSettings, signal?: AbortSignal) =>
  controlRequest.put<ReportSettings>(root + '/report-preferences', settings, { ...local(), signal })
export const getWorkBrief = (period: BriefPeriod, focused: boolean, signal?: AbortSignal) =>
  controlRequest.get<WorkDigest>(root + '/brief', { ...local(), params:{ period, focused }, signal })
export const getBriefModels = (signal?: AbortSignal) =>
  controlRequest.get<BriefModel[]>(root + '/brief/models', { ...local(), signal })
export const generateWorkBrief = (period: BriefPeriod, focused: boolean, modelInstanceId: string, signal?: AbortSignal) =>
  controlRequest.post<{ digest:WorkDigest; suggestion:BriefSuggestion }>(root + '/brief/generate',
    { period, focused, modelInstanceId }, { ...local(), timeout:25000, signal })
