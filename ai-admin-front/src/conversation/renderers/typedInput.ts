/** Optional, local controls for the existing string-valued Agent input action. */
export type PeriodKind = 'year' | 'quarter' | 'month' | 'yearOrMonth' | 'date'
export interface InputOption { value: string; label: string; group?: string }
export interface InputHint {
  key: string
  kind: PeriodKind | 'text' | 'boolean' | 'select' | 'multiSelect'
  required?: boolean
  min?: string
  max?: string
  rangeEndKey?: string
  rangeStartKey?: string
  minItems?: number
  maxItems?: number
  options?: InputOption[]
  visibleWhen?: { key: string; value: string }
}
type Values = Record<string, string>
export type InputHints = Record<string, InputHint>
const periods: PeriodKind[] = ['year', 'month', 'date', 'quarter', 'yearOrMonth']

function check(ok: unknown): asserts ok {
  if (!ok) throw new Error('Invalid A2UI input binding')
}

function object(value: unknown, keys: string[]): asserts value is Record<string, unknown> {
  check(value && typeof value === 'object' && !Array.isArray(value) && Object.keys(value).every(k => keys.includes(k)))
}

function isLabel(value: unknown) {
  return typeof value === 'string' && value.trim().length > 0 && value.length <= 256
}

export function validPeriod(kind: InputHint['kind'], value: string) {
  if (!/^\d{4}/.test(value) || value.startsWith('0000')) return false
  if (kind === 'year' || (kind === 'yearOrMonth' && value.length === 4)) return value.length === 4
  if (kind === 'quarter') return /^\d{4}-Q[1-4]$/.test(value)
  if (kind === 'month' || kind === 'yearOrMonth') return /^\d{4}-(0[1-9]|1[0-2])$/.test(value)
  if (kind !== 'date' || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false
  const time = new Date(value + 'T00:00:00Z')
  return Number.isFinite(time.getTime()) && time.toISOString().startsWith(value)
}

export function withinBounds(hint: InputHint, value: string) {
  return (!hint.min || value >= hint.min) && (!hint.max || value <= hint.max)
}

export function formatPeriod(value: string) {
  const [y, m, d] = value.split('-')
  if (!m) return y + ' 年'
  if (m.startsWith('Q')) return y + ' 年第 ' + m[1] + ' 季度'
  return y + ' 年 ' + Number(m) + ' 月' + (d ? ' ' + Number(d) + ' 日' : '')
}

// Derive display text on a resolved turn only. Never use free text or option
// handles as fallback labels, and never persist an additional copy of values.
export function selectionSummary(hints: InputHints, values: Values, choiceLabel?: string) {
  const parts: string[] = choiceLabel ? [choiceLabel] : []
  for (const hint of Object.values(hints)) {
    const value = values[hint.key]
    if (!visibleInput(hint, values) || !value) continue
    if (periods.includes(hint.kind as PeriodKind) && validValue(hint, value)) {
      if (hint.rangeStartKey && values[hint.rangeStartKey]) continue
      const end = hint.rangeEndKey && values[hint.rangeEndKey]
      parts.push(end && validPeriod(hint.kind, end) ? formatPeriod(value) + ' 至 ' + formatPeriod(end) : formatPeriod(value))
    } else if (hint.kind === 'select' || hint.kind === 'multiSelect') {
      for (const ref of selectedOptions(hint, value)) {
        const opt = hint.options?.find(option => option.value === ref)
        if (opt && opt.label !== ref) parts.push(opt.group ? opt.group + ' / ' + opt.label : opt.label)
      }
    }
  }
  return parts.length > 3 ? parts.slice(0, 3).join('、') + ' 等 ' + parts.length + ' 项' : parts.join('、')
}

function isOption(hint: InputHint, value: string) {
  return hint.kind === 'boolean' ? value === 'true' || value === 'false'
    : hint.options?.some(opt => opt.value === value)
}

export function selectedOptions(hint: InputHint, raw: string): string[] {
  if (!raw) return []
  if (hint.kind !== 'multiSelect') return isOption(hint, raw) ? [raw] : []
  try {
    const values = JSON.parse(raw)
    if (Array.isArray(values) && values.length <= (hint.maxItems ?? 24)
      && new Set(values).size === values.length && values.every(v => isOption(hint, v))) return values
  } catch { /* Malformed or stale selections are never echoed back. */ }
  return []
}

function validValue(hint: InputHint, value: string) {
  switch (hint.kind) {
    case 'boolean': case 'select': return isOption(hint, value)
    case 'multiSelect': return selectedOptions(hint, value).length >= (hint.minItems ?? 1)
    case 'text': return !!value.trim()
    default: return validPeriod(hint.kind, value) && withinBounds(hint, value)
  }
}

export function parseInputHints(raw: unknown, fields: Values): InputHints {
  object(raw, ['version', 'fields'])
  check(raw.version === '1.0' && Array.isArray(raw.fields) && raw.fields.length && raw.fields.length <= Object.keys(fields).length)
  const hints: InputHints = Object.create(null)
  for (const item of raw.fields) {
    object(item, ['key', 'kind', 'min', 'max', 'rangeEndKey', 'options', 'minItems', 'maxItems', 'required', 'visibleWhen'])
    const { key, kind, options, min, max, minItems, maxItems, rangeEndKey, visibleWhen } = item
    check(typeof key === 'string' && Object.prototype.hasOwnProperty.call(fields, key) && !hints[key])
    check(typeof kind === 'string' && [...periods, 'text', 'boolean', 'select', 'multiSelect'].includes(kind))
    check(item.required === undefined || typeof item.required === 'boolean')
    if (visibleWhen !== undefined) {
      object(visibleWhen, ['key', 'value'])
      check(typeof visibleWhen.key === 'string' && typeof visibleWhen.value === 'string')
    }
    if (kind === 'select' || kind === 'multiSelect') {
      check(Array.isArray(options) && options.length >= 1 && options.length <= 100)
      const refs = new Set<string>()
      for (const opt of options) {
        object(opt, ['label', 'value', 'group'])
        check(typeof opt.value === 'string' && /^[\w-]{1,32}$/.test(opt.value) && !refs.has(opt.value))
        check(isLabel(opt.label) && (opt.group === undefined || isLabel(opt.group)))
        refs.add(opt.value)
      }
    } else check(options === undefined)
    if (kind === 'multiSelect') {
      const limit = (n: unknown) => Number.isInteger(n) && Number(n) >= 1 && Number(n) <= 24
      check(minItems === undefined || limit(minItems))
      check(maxItems === undefined || limit(maxItems))
      check(Number(minItems ?? 1) <= Math.min(Number(maxItems ?? 24), (options as InputOption[]).length))
    } else check(minItems === undefined && maxItems === undefined)
    if (periods.includes(kind as PeriodKind)) {
      for (const limit of [min, max]) check(limit === undefined || typeof limit === 'string' && validPeriod(kind as PeriodKind, limit))
      check(!min || !max || min <= max)
      check(rangeEndKey === undefined || typeof rangeEndKey === 'string' && key !== rangeEndKey)
    } else check(min === undefined && max === undefined && rangeEndKey === undefined)
    const hint = hints[key] = { ...item } as unknown as InputHint
    check(!fields[key] || validValue(hint, fields[key]))
  }
  for (const hint of Object.values(hints)) {
    if (hint.rangeEndKey) {
      const end = hints[hint.rangeEndKey]
      check(end && end.kind === hint.kind && !end.rangeEndKey && !end.rangeStartKey && !hint.rangeStartKey)
      end.rangeStartKey = hint.key
    }
    // Conditions only refer to another visible, fixed-choice field. No expressions.
    if (hint.visibleWhen) {
      const parent = hints[hint.visibleWhen.key]
      check(parent && !parent.visibleWhen && (parent.kind === 'select' || parent.kind === 'boolean')
        && isOption(parent, hint.visibleWhen.value))
    }
  }
  return hints
}

export function visibleInput(hint: InputHint, values: Values) {
  const rule = hint.visibleWhen
  return !rule || values[rule.key] === rule.value
}

export function clearHiddenInputs(hints: InputHints | undefined, values: Values) {
  for (const hint of Object.values(hints ?? {})) {
    if (!visibleInput(hint, values)) values[hint.key] = ''
  }
}

export function invalidInput(keys: string[], values: Values, hints?: InputHints) {
  return keys.find(key => {
    const hint = hints?.[key]
    const value = values[key]
    if (!hint) return !value?.trim()
    if (!visibleInput(hint, values)) return value !== ''
    if (!value) return hint.required !== false
    if (!validValue(hint, value)) return true
    const start = hint.rangeStartKey && values[hint.rangeStartKey]
    return !!start && (start > value || start.length !== value.length)
  })
}
