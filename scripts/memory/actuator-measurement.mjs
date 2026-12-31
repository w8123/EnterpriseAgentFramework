// Actuator returns a separate numeric sample for each statistic. Missing is not zero.
export function measurement(payload, statistic) {
  if (!Array.isArray(payload?.measurements)) return null
  const entries = payload.measurements.filter(item => item?.statistic === statistic)
  if (entries.length !== 1 || !Number.isFinite(entries[0].value)) return null
  return entries[0].value
}

export function gauge(payload) {
  return measurement(payload, 'VALUE')
}
