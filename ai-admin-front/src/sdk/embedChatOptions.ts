export interface EmbedChatOptions {
  personalMemoryEnabled: boolean
  selectable: boolean
  models: { id: string; name: string }[]
  defaultModelInstanceId?: string
}

/** The server owns the published model policy. Keep only display data for this embed instance. */
export async function fetchEmbedChatOptions(apiBase: string, token: string, signal: AbortSignal): Promise<EmbedChatOptions> {
  const response = await fetch(`${apiBase.replace(/\/$/, '')}/chat/options`, {
    method: 'GET',
    headers: { Authorization: `Bearer ${token}` },
    cache: 'no-store',
    signal,
  })
  if (!response.ok) throw new Error('Assistant options unavailable')
  const { code, data } = await response.json()
  if (code !== 200 || !data || typeof data !== 'object' || Array.isArray(data)) throw new Error('Invalid assistant options')
  const models: EmbedChatOptions['models'] = []
  const selectable = data.modelSelectionMode === 'LIMITED' || data.modelSelectionMode === 'ALL'
  if (selectable && Array.isArray(data.models)) {
    const seen = new Set<string>()
    for (const item of data.models) {
      if (typeof item?.id !== 'string' || !item.id || item.id.length > 64 || item.id !== item.id.trim() || /\p{Cc}/u.test(item.id)
        || typeof item.name !== 'string' || !item.name.trim() || seen.has(item.id)) continue
      seen.add(item.id)
      models.push({ id: item.id, name: item.name.trim() })
    }
  }
  return {
    personalMemoryEnabled: data.personalMemoryEnabled === true,
    selectable,
    defaultModelInstanceId: models.find(item => item.id === data.defaultModelInstanceId)?.id,
    models,
  }
}
