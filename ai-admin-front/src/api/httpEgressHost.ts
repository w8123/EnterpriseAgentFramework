import { controlRequest } from './request'

/** 内网地址白名单：平台管理员允许 ReachAI 调用的内网主机（可选限定端口与业务系统）。 */
export interface HttpEgressHost {
  id: number
  host: string
  /** 0 或空表示不限端口（始终拦截 ReachAI 自身内部端口）；1-65535 限定单个端口 */
  port?: number | null
  /** 空表示全局可用；非空仅限该业务系统使用 */
  projectCode?: string | null
  note?: string | null
  createdBy?: string | null
  createdAt?: string | null
}

export interface HttpEgressHostList {
  hosts: HttpEgressHost[]
  /** 服务器配置里已经整体放开内网 */
  allowPrivateNetworks: boolean
  /** 服务器配置里写死放行的主机 */
  environmentHosts: string[]
}

export interface AddHttpEgressHostOptions {
  port?: number | null
  projectCode?: string | null
}

const ROOT = '/api/platform/http-egress-hosts'

export function listHttpEgressHosts() {
  return controlRequest.get<HttpEgressHostList>(ROOT, { errorFeedback: 'local' })
}

export function addHttpEgressHost(host: string, note?: string, options?: AddHttpEgressHostOptions) {
  const payload: Record<string, unknown> = { host, note: note || null }
  if (options?.port && options.port > 0) {
    payload.port = options.port
  }
  if (options?.projectCode?.trim()) {
    payload.projectCode = options.projectCode.trim()
  }
  return controlRequest.post<HttpEgressHost>(ROOT, payload, { errorFeedback: 'local' })
}

export function removeHttpEgressHost(id: number) {
  return controlRequest.delete(`${ROOT}/${id}`, { errorFeedback: 'local' })
}
