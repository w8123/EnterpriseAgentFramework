import type { ProjectInstance } from '@/types/registry'

export interface MethodRevisionPin {
  label: string
  reference: string
  revision: string
}

interface ToolReference {
  name?: string
  qualifiedName?: string
  toolName?: string
  ref?: string | ToolReference
}

function configuredReference(config: ToolReference | undefined, depth = 0): string | undefined {
  if (!config || depth > 4) return
  const ref = config.ref
  return config.qualifiedName || (typeof ref === 'string' ? ref : ref?.qualifiedName || ref?.name || configuredReference(ref, depth + 1))
    || config.toolName
}

export function declaredMethodPins(graphJson: string): MethodRevisionPin[] {
  let graph
  try { graph = JSON.parse(graphJson) } catch { return [] }
  if (!Array.isArray(graph?.nodes)) return []
  return graph.nodes.flatMap((node: { type?: string; id?: string; ref?: ToolReference;
    config?: ToolReference & { implementationRevision?: string; toolConfig?: ToolReference } } | null) => {
    const revision = node?.config?.implementationRevision
    const reference = node?.ref?.qualifiedName || node?.ref?.name || configuredReference(node?.config) || configuredReference(node?.config?.toolConfig)
    return typeof node?.type === 'string' && node.type.toUpperCase().trim() === 'TOOL' && typeof revision === 'string'
      && revision && typeof reference === 'string' && reference && !reference.startsWith('http-api:')
      ? [{ label: node.id || reference, reference, revision }] : []
  })
}

export function onlineRevisionReports(instances: ProjectInstance[], projectId: number, projectCode: string) {
  if (!Array.isArray(instances) || instances.some(row => row?.projectId !== projectId || row.projectCode !== projectCode))
    throw new Error('实例所属项目不匹配')
  return instances.filter(row => row.status === 'ONLINE').map(row => {
    let report: unknown
    try { report = JSON.parse(row.metadataJson || '{}')?.methodRevisions } catch { return null }
    if (!report || typeof report !== 'object' || Array.isArray(report)) return null
    const revisions = new Map<string, string>()
    for (const [name, revision] of Object.entries(report)) {
      if (typeof revision !== 'string' || !/^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$/.test(revision)) return null
      revisions.set(name, revision)
    }
    return revisions
  })
}

export function countMethodRevisions(reports: Array<Map<string, string> | null>, projectCode: string, pin: MethodRevisionPin) {
  const prefix = projectCode + ':'
  const name = pin.reference.startsWith(prefix) ? pin.reference.slice(prefix.length) : pin.reference
  let matching = 0
  let unknown = 0
  const observed = new Set<string | undefined>()
  for (const report of reports) {
    if (!report || name.includes(':')) { unknown++; continue }
    const revision = report.get(name)
    observed.add(revision)
    if (revision === pin.revision) matching++
  }
  return { matching, other: reports.length - matching - unknown, unknown, total: reports.length, mixed: observed.size > 1 }
}
