import { memoryControls } from '@/components/memory/memoryControls'
import { controlRequest } from './request'
import { readEmployeePortalResult } from './employeePortal'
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

function requireRevision(revision: string | undefined): string {
  if (typeof revision !== 'string' || !revision.trim()) throw new Error('缺少记忆修订号，请刷新后重试')
  return revision
}

function revisioned<T extends { expectedRevision: string }>(data: T) {
  requireRevision(data.expectedRevision)
  return data
}

function revisionQuery(revision: string) {
  return '?expectedRevision=' + encodeURIComponent(requireRevision(revision))
}

/** 我的 · 我的记忆, for the signed-in console user. */
export const myMemoryApi: PersonalMemoryApi = {
  controls: memoryControls(async <T>(path: string, method: string, body?: unknown) =>
    (await controlRequest.request<T>({ url: ROOT + path, method, data: body })).data),
  tree: async () => (await controlRequest.get<PersonalMemoryTree>(`${ROOT}/tree`)).data,
  list: async params => (await controlRequest.get<PersonalMemoryPage>(ROOT, { params })).data,
  remember: async data => (await controlRequest.post<PersonalMemoryRememberResult>(ROOT, data)).data,
  update: async (id, data) => (await controlRequest.put<PersonalMemory>(`${ROOT}/${id}`, revisioned(data))).data,
  forget: async (id, expectedRevision) => (await controlRequest.delete(`${ROOT}/${id}`, { params: { expectedRevision: requireRevision(expectedRevision) } })).data,
  eraseAll: async data => (await controlRequest.post<PersonalMemoryEraseAllResult>(`${ROOT}/erase-all`, data)).data,
  createGroup: async data => (await controlRequest.post<PersonalMemoryGroup>(`${ROOT}/groups`, data)).data,
  updateGroup: async (id, data) => (await controlRequest.put<PersonalMemoryGroup>(`${ROOT}/groups/${id}`, revisioned(data))).data,
  deleteGroup: async (id, expectedRevision) => (await controlRequest.delete(`${ROOT}/groups/${id}`, { params: { expectedRevision: requireRevision(expectedRevision) } })).data,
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
  function readEnvelope<T>(response: Response) {
    return readEmployeePortalResult<T>(response, '操作失败，请稍后重试')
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
    controls: memoryControls((path, method, data) => method === 'GET' ? transport.get(path)
      : method === 'POST' ? transport.post(path, data)
        : method === 'PUT' ? transport.put(path, data) : transport.del(path)),
    tree: () => transport.get('/tree'),
    list: (params) => {
      const query = new URLSearchParams()
      Object.entries(params).forEach(([key, value]) => {
        if (value !== undefined && value !== null && value !== '') query.set(key, String(value))
      })
      return transport.get(`?${query}`)
    },
    remember: data => transport.post('', data),
    update: async (id, data) => transport.put(`/${id}`, revisioned(data)),
    forget: async (id, expectedRevision) => transport.del(`/${id}${revisionQuery(expectedRevision)}`),
    eraseAll: data => transport.post('/erase-all', data),
    createGroup: data => transport.post('/groups', data),
    updateGroup: async (id, data) => transport.put(`/groups/${id}`, revisioned(data)),
    deleteGroup: async (id, expectedRevision) => transport.del(`/groups/${id}${revisionQuery(expectedRevision)}`),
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
    update: async (linkId, id, data) => transport.put(`/shared-links/${linkId}/${id}`, revisioned(data)),
    forget: async (linkId, id, expectedRevision) => transport.del(`/shared-links/${linkId}/${id}${revisionQuery(expectedRevision)}`),
  }
}
