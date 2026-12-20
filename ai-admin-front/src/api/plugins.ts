import { controlRequest } from './request'

export type ExtensionKind = 'skill' | 'openapi' | 'workflow' | 'mcp' | 'tool' | 'agentTool' | 'messageEvent' | 'page'
export type PluginAction = 'ENABLE' | 'DISABLE' | 'ROLLBACK' | 'UNINSTALL'
export interface Extension {
  id: string
  title: string
  kind: ExtensionKind
  scripts: boolean
  binding?: { name?: string; description?: string; on?: string; tag?: string; containsAny?: string[] } | null
}
export interface PluginManifest {
  id: string
  name: string
  version: string
  description: string
  sha256: string
  extensions: Extension[]
}
export interface Installation {
  manifest: PluginManifest
  revision: string
  enabled: boolean
  previousVersion?: string | null
}
export interface PluginPreview {
  manifest: PluginManifest
  current: Installation | null
}
export interface PluginCatalog {
  canManage: boolean
  items: Installation[]
}
export type MarketEntry = Omit<PluginManifest, 'extensions'>
export interface PluginMarket {
  configured: boolean
  source: string
  expiresAt: string
  items: MarketEntry[]
}
export interface Contribution {
  extension: Extension
  content: Record<string, unknown>
}

const local = { errorFeedback: 'local' } as const
const upload = { ...local, headers: { 'Content-Type': 'multipart/form-data' } }
export function listPlugins() {
  return controlRequest.get<PluginCatalog>('/api/plugins', local)
}
export function listPluginMarket() {
  return controlRequest.get<PluginMarket>('/api/plugins/market', local)
}
export function previewMarketPlugin({ id, sha256 }: MarketEntry) {
  return controlRequest.post<{ source: string; preview: PluginPreview }>('/api/plugins/market/preview', { id, sha256 }, local)
}
export function installMarketPlugin({ manifest, current }: PluginPreview) {
  return controlRequest.post<Installation>('/api/plugins/market/install',
    { id: manifest.id, sha256: manifest.sha256, revision: current?.revision ?? 'new' }, local)
}
export function runPluginTool(item: Installation, key: string, inputs: Record<string, unknown>) {
  return controlRequest.post<{ result: string | number | boolean }>(`/api/plugins/${item.manifest.id}/tools/${key}/run`,
    { revision: item.revision, reviewed: true, inputs }, local)
}
export function runPluginPage(item: Installation, key: string, inputs: Record<string, unknown>) {
  return controlRequest.post<{ result: string | number | boolean }>(`/api/plugins/${item.manifest.id}/pages/${key}/run`,
    { revision: item.revision, reviewed: true, inputs }, local)
}
export function loadContribution(item: Installation, key: string) {
  return controlRequest.get<Contribution>(`/api/plugins/${item.manifest.id}/contributions/${key}`, {
    ...local, params: { revision: item.revision },
  })
}
export function previewPlugin(file: File) {
  const body = new FormData()
  body.append('file', file)
  return controlRequest.post<PluginPreview>('/api/plugins/preview', body, upload)
}
export function installPlugin(file: File, preview: PluginPreview) {
  const body = new FormData()
  body.append('file', file)
  body.append('sha256', preview.manifest.sha256)
  body.append('revision', preview.current?.revision ?? 'new')
  return controlRequest.post<Installation>('/api/plugins/install', body, upload)
}
export function updatePlugin(item: Installation, action: PluginAction) {
  return controlRequest.post<Installation | null>(`/api/plugins/${item.manifest.id}/state`,
    { action, revision: item.revision }, local)
}

export interface PluginRelease {
  id: string
  name: string
  version: string
  sha256: string
  revision: string
  status: 'PENDING' | 'PUBLISHED' | 'REJECTED' | 'WITHDRAWN'
  authorId: number
  reviewerId?: number | null
  updatedAt: string
  note: string
}
export interface ReleaseCatalog {
  canDevelop: boolean
  canManage: boolean
  items: PluginRelease[]
}
export interface PluginDebugResult {
  result: boolean | string | number
  runtime: 'PROCESS'
  elapsedMs: number
  logs: string[]
}
export type ReleaseAction = 'PUBLISH' | 'REJECT' | 'WITHDRAW'
const studio = '/api/plugins/studio'
function draft(file: File, fields: Record<string, string> = {}) {
  const body = new FormData()
  body.append('file', file)
  for (const [name, value] of Object.entries(fields)) body.append(name, value)
  return body
}
export function checkPluginDraft(file: File) {
  return controlRequest.post<PluginManifest>(studio + '/check', draft(file), upload)
}
export function debugPluginDraft(file: File, sha256: string, tool: string, inputs: string) {
  return controlRequest.post<PluginDebugResult>(studio + '/test',
    draft(file, { sha256, tool, inputs, reviewed: 'true' }), upload)
}
export function submitPluginDraft(file: File, sha256: string) {
  return controlRequest.post<PluginRelease>(studio + '/submit', draft(file, { sha256 }), upload)
}
export function listPluginReleases() {
  return controlRequest.get<ReleaseCatalog>(studio + '/releases', local)
}
function releasePath(item: PluginRelease) {
  return studio + '/releases/' + encodeURIComponent(item.id) + '/' + encodeURIComponent(item.version)
}
export function readPluginRelease(item: PluginRelease) {
  return controlRequest.get<{ source: string }>(releasePath(item), { ...local, params: { revision: item.revision } })
}
export function decidePluginRelease(item: PluginRelease, action: ReleaseAction, reviewed: boolean, note: string) {
  return controlRequest.post<PluginRelease>(releasePath(item) + '/review',
    { action, reviewed, note, revision: item.revision, sha256: item.sha256 }, local)
}
