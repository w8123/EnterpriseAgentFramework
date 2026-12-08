import { controlRequest } from './request'
import type {
  PersonalMemory,
  PersonalMemoryApi,
  PersonalMemoryEraseAllResult,
  PersonalMemoryGroup,
  PersonalMemoryLayerView,
  PersonalMemoryPage,
  PersonalMemoryRememberResult,
  PersonalMemoryTree,
  SharedPersonalMemoryApi,
} from '@/types/memory'

const ROOT = '/api/me/memories'

/** 我的 · 我的记忆, for the signed-in console user. */
export const myMemoryApi: PersonalMemoryApi = {
  tree: async () => (await controlRequest.get<PersonalMemoryTree>(`${ROOT}/tree`)).data,
  list: async params => (await controlRequest.get<PersonalMemoryPage>(ROOT, { params })).data,
  remember: async data => (await controlRequest.post<PersonalMemoryRememberResult>(ROOT, data)).data,
  update: async (id, data) => (await controlRequest.put<PersonalMemory>(`${ROOT}/${id}`, data)).data,
  forget: async id => (await controlRequest.delete(`${ROOT}/${id}`)).data,
  eraseAll: async data => (await controlRequest.post<PersonalMemoryEraseAllResult>(`${ROOT}/erase-all`, data)).data,
  createGroup: async data => (await controlRequest.post<PersonalMemoryGroup>(`${ROOT}/groups`, data)).data,
  updateGroup: async (id, data) => (await controlRequest.put<PersonalMemoryGroup>(`${ROOT}/groups/${id}`, data)).data,
  deleteGroup: async id => (await controlRequest.delete(`${ROOT}/groups/${id}`)).data,
  addProject: async projectCode =>
    (await controlRequest.post<PersonalMemoryLayerView>(`${ROOT}/projects`, { projectCode })).data,
  exportJson: async () => (await controlRequest.get(`${ROOT}/export`, { responseType: 'blob' })).data as Blob,
}

/**
 * The same calls for the employee personal page, which signs requests with its portal token and
 * receives `{ code, message, data }` envelopes.
 */
function portalMemoryTransport(getToken: () => Promise<string> | string, apiBase: string, resource = '/memories') {
  async function headers(hasBody: boolean): Promise<Record<string, string>> {
    const token = await getToken()
    return {
      ...(hasBody ? { 'Content-Type': 'application/json' } : {}),
      Authorization: `Bearer ${token}`,
    }
  }
  async function readEnvelope<T>(response: Response): Promise<T> {
    const payload = await response.json().catch(() => ({}))
    if (!response.ok || (payload.code && payload.code !== 200 && payload.code !== 0)) {
      throw new Error(payload.message || '操作失败，请稍后重试')
    }
    return payload.data as T
  }
  return {
    get: async <T>(path: string): Promise<T> => readEnvelope(await fetch(`${apiBase}${resource}${path}`, {
      method: 'GET',
      headers: await headers(false),
    })),
    post: async <T>(path: string, body?: unknown, cache?: RequestCache): Promise<T> => {
      const serialized = body === undefined ? undefined : JSON.stringify(body)
      const extra: RequestInit = {}
      if (cache !== undefined) extra.cache = cache
      if (serialized !== undefined) extra.body = serialized
      return readEnvelope(await fetch(`${apiBase}${resource}${path}`, {
        ...extra,
        method: 'POST',
        headers: await headers(Boolean(serialized)),
      }))
    },
    put: async <T>(path: string, body: unknown): Promise<T> => {
      const serialized = JSON.stringify(body)
      return readEnvelope(await fetch(`${apiBase}${resource}${path}`, {
        method: 'PUT',
        body: serialized,
        headers: await headers(Boolean(serialized)),
      }))
    },
    del: async <T>(path: string): Promise<T> => readEnvelope(await fetch(`${apiBase}${resource}${path}`, {
      method: 'DELETE',
      headers: await headers(false),
    })),
  }
}

export function portalMemoryIdentityApi(getToken: () => Promise<string> | string, apiBase = '/api/employee-portal') {
  const transport = portalMemoryTransport(getToken, apiBase, '/memory-identities')
  return {
    issue: () => transport.post<{ code: string; expiresAt: string }>('/challenges', undefined, 'no-store'),
    confirm: (code: string) => transport.post<number>('/confirm', { code }),
    revoke: (linkId: number) => transport.del<boolean>(`/${linkId}`),
  }
}

export function portalMemoryApi(getToken: () => Promise<string> | string, apiBase = '/api/employee-portal'): PersonalMemoryApi {
  const transport = portalMemoryTransport(getToken, apiBase)
  return {
    tree: () => transport.get('/tree'),
    list: (params) => {
      const query = new URLSearchParams()
      Object.entries(params).forEach(([key, value]) => {
        if (value !== undefined && value !== null && value !== '') query.set(key, String(value))
      })
      return transport.get(`?${query}`)
    },
    remember: data => transport.post('', data),
    update: (id, data) => transport.put(`/${id}`, data),
    forget: id => transport.del(`/${id}`),
    eraseAll: data => transport.post('/erase-all', data),
    createGroup: data => transport.post('/groups', data),
    updateGroup: (id, data) => transport.put(`/groups/${id}`, data),
    deleteGroup: id => transport.del(`/groups/${id}`),
    addProject: projectCode => transport.post('/projects', { projectCode }),
  }
}

export function portalSharedMemoryApi(getToken: () => Promise<string> | string, apiBase = '/api/employee-portal'): SharedPersonalMemoryApi {
  const transport = portalMemoryTransport(getToken, apiBase)
  return {
    systems: () => transport.get('/shared-links'),
    list: (linkId, params) => {
      const query = new URLSearchParams()
      Object.entries(params).forEach(([key, value]) => {
        if (value !== undefined && value !== null && value !== '') query.set(key, String(value))
      })
      return transport.get(`/shared-links/${linkId}?${query}`)
    },
    update: (linkId, id, data) => transport.put(`/shared-links/${linkId}/${id}`, data),
    forget: (linkId, id) => transport.del(`/shared-links/${linkId}/${id}`),
  }
}
