import type { AxiosRequestConfig } from 'axios'
import { controlRequest } from './request'
import type {
  BizIndex,
  BizIndexForm,
  BizIndexStats,
  BizSearchRequest,
  BizSearchResponse,
} from '@/types/bizIndex'

// ==================== 索引管理 ====================

export function getBizIndexList(config?: AxiosRequestConfig) {
  return controlRequest.get<BizIndex[]>('/api/knowledge/biz-index/list', config)
}

export function getBizIndexDetail(indexCode: string) {
  return controlRequest.get<BizIndex>(`/api/knowledge/biz-index/${encodeURIComponent(indexCode)}`)
}

export function createBizIndex(data: BizIndexForm) {
  return controlRequest.post<void>('/api/knowledge/biz-index', data)
}

export function updateBizIndex(indexCode: string, data: BizIndexForm) {
  return controlRequest.put<void>(`/api/knowledge/biz-index/${encodeURIComponent(indexCode)}`, data)
}

export function deleteBizIndex(indexCode: string) {
  return controlRequest.delete<void>(`/api/knowledge/biz-index/${encodeURIComponent(indexCode)}`)
}

export function getBizIndexStats(indexCode: string) {
  return controlRequest.get<BizIndexStats>(`/api/knowledge/biz-index/${encodeURIComponent(indexCode)}/stats`)
}

// ==================== 数据同步 ====================

export function bizIndexRebuild(indexCode: string) {
  return controlRequest.post<void>(`/api/knowledge/biz-index/${encodeURIComponent(indexCode)}/rebuild`, null, {
    timeout: 600000,
  })
}

// ==================== 语义搜索 ====================

export function bizIndexSearch(indexCode: string, data: BizSearchRequest) {
  return controlRequest.post<BizSearchResponse>(`/api/knowledge/biz-index/${encodeURIComponent(indexCode)}/search`, data, {
    timeout: 120000,
  })
}
