export function nonEmpty(value) {
  return typeof value === 'string' && value.trim() !== ''
}

export function timestamp(value) {
  const parsed = Date.parse(value)
  return Number.isFinite(parsed) ? parsed : null
}

export function recent(value, nowMs, maxAgeDays) {
  const parsed = timestamp(value)
  if (parsed == null || parsed > nowMs + 5 * 60_000) return false
  return nowMs - parsed <= maxAgeDays * 86_400_000
}

export function issueCollector() {
  const issues = []
  return {
    issues,
    add(code, pathName, message) {
      issues.push({ code, path: pathName, message })
    },
  }
}

export function requireEvidence(gate, pathName, collector, nowMs, maxAgeDays) {
  if (gate?.status !== 'PASSED') {
    collector.add('GATE_NOT_PASSED', `${pathName}.status`, 'gate status must be PASSED')
  }
  if (!nonEmpty(gate?.evidenceRef)) {
    collector.add('EVIDENCE_REF_REQUIRED', `${pathName}.evidenceRef`, 'immutable evidence reference is required')
  }
  if (!recent(gate?.observedAt, nowMs, maxAgeDays)) {
    collector.add('EVIDENCE_STALE_OR_INVALID', `${pathName}.observedAt`,
      `evidence must be valid and no older than ${maxAgeDays} days`)
  }
}
