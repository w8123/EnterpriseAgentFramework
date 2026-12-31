import type { OnboardingModuleReport, ProjectOnboardingCheckpointView } from '@/api/projectOnboardingCheckpoint'

type Kind = 'read' | 'write' | 'unknown'

const skipped = (status?: string) => ['EXCLUDED', 'SKIP', 'SKIPPED', 'REMOVED'].includes(status?.toUpperCase() ?? '')

export function classify(effect?: string): Kind {
  switch (effect?.toUpperCase()) {
    case 'READ': case 'READ_ONLY': case 'NONE': return 'read'
    case 'WRITE': case 'IDEMPOTENT_WRITE': case 'IRREVERSIBLE': return 'write'
    default: return 'unknown'
  }
}

export function publishedMethods(checkpoint: ProjectOnboardingCheckpointView) {
  const excluded = new Set((checkpoint.excludedItems ?? []).map(e => e.target))
  for (const risk of checkpoint.pendingRiskItems ?? []) {
    if (risk.resolution !== 'KEEP_WITH_APPROVAL') excluded.add(risk.itemKey)
  }
  const statuses = new Map<string, Map<string, Set<string>>>()
  for (const row of checkpoint.coverage?.items ?? []) {
    if (!row.capability) continue
    if (!statuses.has(row.moduleKey)) statuses.set(row.moduleKey, new Map())
    const methods = statuses.get(row.moduleKey)!
    if (!methods.has(row.capability)) methods.set(row.capability, new Set())
    methods.get(row.capability)!.add(row.status)
  }
  return (checkpoint.modules ?? [])
    .filter(m => m.status === 'OPENED' || (m.selected && !skipped(m.status)))
    .map(module => {
      const coverage = statuses.get(module.moduleKey)
      const methods = (module.capabilities ?? []).filter(cap => {
        if (!cap.name || skipped(cap.status) || excluded.has(cap.name) ||
          excluded.has(checkpoint.project.projectCode + ':' + cap.name)) return false
        const states = coverage?.get(cap.name)
      return states?.has('PUBLISHED')
      }).map(cap => ({ name: cap.name, title: cap.title, kind: classify(cap.sideEffect) }))
      return { module, methods }
    })
}

export function moduleReport(checkpoint: ProjectOnboardingCheckpointView): OnboardingModuleReport | undefined {
  const report = checkpoint.reportSummary ?? checkpoint.moduleReport
  return Array.isArray(report?.modules) ? report : undefined
}
