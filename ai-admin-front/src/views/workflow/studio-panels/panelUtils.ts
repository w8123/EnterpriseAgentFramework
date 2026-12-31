import { computed, reactive, watch } from 'vue'
import type { StudioFieldSchema } from '@/types/studio'

export function formatMap(mapping?: Record<string, unknown>) {
  if (!mapping || Object.keys(mapping).length === 0) return ''
  return Object.entries(mapping).map(([key, value]) => `${key} = ${formatMapValue(value)}`).join('\n')
}

function formatMapValue(value: unknown) {
  if (value && typeof value === 'object') return JSON.stringify(value)
  return String(value ?? '')
}

export function parseMap(text: string): Record<string, string> {
  const out: Record<string, string> = {}
  for (const rawLine of (text || '').split('\n')) {
    const line = rawLine.trim()
    if (!line || line.startsWith('#')) continue
    const idx = line.indexOf('=')
    if (idx <= 0) continue
    const key = line.slice(0, idx).trim()
    const value = line.slice(idx + 1).trim()
    if (key && value) out[key] = value
  }
  return out
}

// A missing configuration is a view-only default until the first field is edited.
export function useEditableConfig<T extends object>(read: () => T | undefined, write: (value: T) => void, create: () => T) {
  const config = computed(() => read() ?? reactive(create()) as T)
  watch(config, (value, previous) => {
    if (previous === value && !read()) write(value)
  }, { deep: true, flush: 'sync' })
  return config
}

export function addField(fields: StudioFieldSchema[]) {
  fields.push({
    name: `field_${fields.length + 1}`,
    type: 'string',
    required: false,
    source: 'lastOutput',
  })
}
