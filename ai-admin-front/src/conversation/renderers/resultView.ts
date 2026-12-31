import type { InjectionKey } from 'vue'
import type { EafResultComponent } from '../../sdk/eafChat'

export type ResultView =
  | { type: 'bar' | 'line'; labelIndex: number; valueIndex: number }
  | { type: 'component'; key: string }
  | { type: 'document' }

// Per application, never a global registry. Only trusted host code supplies renderers.
export const resultComponents: InjectionKey<ReadonlyMap<string, EafResultComponent>> = Symbol('resultComponents')

export function validResultKey(value: unknown): value is string {
  return typeof value === 'string' && value.length <= 80
    && /^[a-zA-Z][a-zA-Z0-9_-]*(?:\.[a-zA-Z][a-zA-Z0-9_-]*)+$/.test(value)
}

export function resultView(raw: unknown, width = 6): ResultView | undefined {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return
  const { type, key, labelIndex, valueIndex } = raw as Record<string, unknown>
  if (type === 'document' && Object.keys(raw).length === 1) return { type }
  if (type === 'component' && validResultKey(key) && Object.keys(raw).length === 2) return { type, key }
  const column = (i: unknown): i is number =>
    typeof i === 'number' && Number.isInteger(i) && i >= 0 && i < Math.min(width, 6)
  if ((type === 'bar' || type === 'line') && column(labelIndex) && column(valueIndex)
      && labelIndex !== valueIndex && Object.keys(raw).length === 3) return { type, labelIndex, valueIndex }
}
