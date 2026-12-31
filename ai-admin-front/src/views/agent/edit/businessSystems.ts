import type { BusinessSystem } from '@/api/agentBusinessCatalog'
import { discoveryConfig, emptyScope, validBusinessSources, newBusinessDiscovery, type BusinessScope } from './businessDiscovery'

export interface MountedBusinessSystem extends Omit<BusinessSystem, 'name'> {
  scope: BusinessScope
}

export const MAX_BUSINESS_SYSTEMS = 8

export function newSystem({ projectId, projectCode }: BusinessSystem): MountedBusinessSystem {
  return { projectId, projectCode, scope: { ...emptyScope(projectCode), mode: 'CUSTOM', follow: 'READ' } }
}

export function readSystems(value: unknown): MountedBusinessSystem[] {
  if (value === undefined) return []
  if (!Array.isArray(value) || value.length > MAX_BUSINESS_SYSTEMS) throw new Error('Agent 最多挂载 8 个业务系统')
  const ids = new Set<number>()
  const codes = new Set<string>()
  return value.map(row => {
    const { projectId, projectCode, scope: raw } = row ?? {}
    if (!Number.isSafeInteger(projectId) || projectId <= 0 || typeof projectCode !== 'string'
      || !projectCode.trim() || projectCode !== projectCode.trim() || ids.has(projectId) || codes.has(projectCode.toLowerCase()))
      throw new Error('业务系统标识无效或重复，请重新核对挂载范围')
    ids.add(projectId)
    codes.add(projectCode.toLowerCase())
    const scope = discoveryConfig(JSON.stringify({ businessDiscovery: { scope: raw } }))?.settings.scope
    if (!scope || scope.projectCode !== projectCode || scope.follow !== 'READ'
      || (scope.mode === 'ALL' && scope.exclude.length)
      || Object.values(scope.modules).some(value => value !== 'READ') || Object.keys(scope.writes ?? {}).length
      || [...scope.include, ...scope.exclude].some(key => !/^(CAPABILITY|HTTP_API):.+/.test(key)))
      throw new Error('业务系统 ' + projectCode + ' 的范围无效，仅允许本系统的只读接口和正式业务模块')
    const excluded = new Set(scope.exclude)
    if (scope.include.some(key => excluded.has(key))) throw new Error('同一操作不能同时选中与排除')
    const { mode, follow, modules, include, exclude, pins } = scope
    return { projectId, projectCode, scope: { projectCode, mode, follow, modules, include, exclude, ...(pins ? { pins } : {}) } }
  })
}

export interface WriteRequest {
  projectId: number
  projectCode: string
  sourceKind: 'CAPABILITY' | 'HTTP_API'
  sourceRef: string
}

export function readWrites(value: unknown): WriteRequest[] {
  if (value === undefined) return []
  if (!Array.isArray(value)) throw new Error('请核对写入声明')
  const keys = new Set<string>()
  return value.map(item => {
    const { projectId, projectCode, sourceKind, sourceRef } = item ?? {}
    const key = JSON.stringify([projectCode, sourceKind, sourceRef])
    if (!Number.isSafeInteger(projectId) || projectId < 1 || typeof projectCode !== 'string' || !projectCode.trim()
      || projectCode !== projectCode.trim() || !['CAPABILITY', 'HTTP_API'].includes(sourceKind)
      || typeof sourceRef !== 'string' || !sourceRef.trim() || sourceRef !== sourceRef.trim()
      || Object.keys(item).length !== 4 || keys.has(key)) throw new Error('请核对写入声明，来源和操作不应重复')
    keys.add(key)
    return { projectId, projectCode, sourceKind, sourceRef }
  })
}

export function writeSystems(root: Record<string, unknown>, systems: MountedBusinessSystem[], project = false) {
  const current = root.businessDiscovery as Record<string, unknown> | undefined
  if (!systems.length && !readWrites(current?.writeRequests).length && !project) {
    delete root.businessDiscovery
    return
  }
  const next: Record<string, unknown> = project ? { ...current } : {
    ...newBusinessDiscovery, ...current, interfaces: true, pages: false, actions: false,
  }
  if (systems.length) next.systems = readSystems(systems)
  else delete next.systems
  next.sourceVersion = 2
  if (!project) next.ownerEnabled = false
  root.businessDiscovery = next
}

export function prepareBusinessDraft(root: Record<string, unknown>, owner?: { code: string; enabled: boolean }) {
  const settings = root.businessDiscovery as Record<string, unknown> | undefined
  if (settings !== undefined && (!settings || typeof settings !== 'object' || Array.isArray(settings)
    || !validBusinessSources(settings)))
    throw new Error('请检查扩展配置中的业务能力范围')
  if (!owner && settings?.scope) throw new Error('独立应用不能启用所属项目范围，请按系统挂载')
  const systems = readSystems(settings?.systems)
  const writes = readWrites(settings?.writeRequests)
  if (!owner && (systems.length || writes.length) && settings?.ownerEnabled !== false)
    throw new Error('独立应用不能启用所属项目能力')
  if (owner && [...systems, ...writes].some(s => s.projectCode.toLowerCase() === owner.code.toLowerCase()))
    throw new Error('所属项目不能重复关联，请在所属项目中选择操作')
  for (const system of systems) delete system.scope.pins
  const linked = !!(systems.length || writes.length)
  if (owner && !linked && !settings?.sourceVersion) return false
  writeSystems(root, systems, !!owner)
  const next = root.businessDiscovery as Record<string, unknown> | undefined
  if (next && owner) next.ownerEnabled = owner.enabled
  return linked
}
