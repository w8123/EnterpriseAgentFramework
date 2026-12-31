import type { MemoryControlsApi } from '@/types/memory'

export function memoryControls(send: <T>(path: string, method: string, body?: unknown) => Promise<T>): MemoryControlsApi {
  return {
    preferences: () => send('/preferences', 'GET'),
    configure: value => send('/preferences', 'PUT', value),
    decide: (id, confirm) => send(`/proposals/${encodeURIComponent(id)}`, 'POST', { confirm }),
    preview: () => send('/erase-preview', 'GET'),
    defaults: () => send('/input-defaults', 'GET'),
    setDefault: value => send('/input-defaults', 'PUT', value),
    removeDefault: (id, revision) => send(`/input-defaults/${id}?revision=${revision}`, 'DELETE'),
  }
}
