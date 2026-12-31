import { controlRequest } from './request'
import type {
  BizIndex, BizIndexFailure, BizIndexForm, BizIndexStats, BizSearchRequest, BizSearchResponse,
} from '@/types/bizIndex'

const root = '/api/knowledge/biz-index'
const path = (code: string) => `${root}/${encodeURIComponent(code)}`
const local = { errorFeedback: 'local' } as const

export function getBizIndexList() {
  return controlRequest.get<BizIndex[]>(`${root}/list`, local)
}

export function getBizIndexDetail(indexCode: string) {
  return controlRequest.get<BizIndex>(path(indexCode), local)
}

export function createBizIndex(data: BizIndexForm) {
  return controlRequest.post<void>(root, data, local)
}

export function updateBizIndex(indexCode: string, data: BizIndexForm & {
  expectedSdkWriteEnabled: boolean
  expectedSdkSearchEnabled: boolean
}) {
  return controlRequest.put<void>(path(indexCode), data, local)
}

export function deleteBizIndex(indexCode: string) {
  return controlRequest.delete<void>(path(indexCode), local)
}

export function getBizIndexStats(indexCode: string) {
  return controlRequest.get<BizIndexStats>(`${path(indexCode)}/stats`, local)
}

export function getBizIndexFailures(indexCode: string) {
  return controlRequest.get<BizIndexFailure[]>(`${path(indexCode)}/failures`, local)
}

export function retryBizIndex(indexCode: string, bizIds: string[]) {
  return controlRequest.post<{ accepted: number }>(`${path(indexCode)}/retry`, { bizIds }, local)
}

export function bizIndexRebuild(indexCode: string) {
  return controlRequest.post<void>(`${path(indexCode)}/rebuild`, null, { ...local, timeout: 600000 })
}

export function bizIndexSearch(indexCode: string, data: BizSearchRequest) {
  return controlRequest.post<BizSearchResponse>(`${path(indexCode)}/search`, data, { ...local, timeout: 120000 })
}
