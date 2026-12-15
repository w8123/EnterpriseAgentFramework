/** 业务索引实体 */
export interface BizIndex {
  id: number
  projectCode?: string | null
  tenantId?: string | null
  indexCode: string
  indexName: string
  sourceSystem: string
  textTemplate: string
  fieldSchema: string
  embeddingModelInstanceId: string
  dimension: number
  remark: string
  agentReferenceEnabled?: boolean
  resolverCapabilityKey?: string | null
  recordCount: number
  createTime: string
  updateTime: string
}

/** 业务索引创建/编辑表单 */
export interface BizIndexForm {
  projectCode?: string
  indexCode: string
  indexName: string
  sourceSystem: string
  textTemplate: string
  fieldSchema: string
  embeddingModelInstanceId?: string
  dimension?: number
  remark?: string
}

/** 索引统计 */
export interface BizIndexStats {
  indexCode: string
  indexName: string
  recordCount: number
  totalVectorCount: number
}

/** 搜索请求 */
export interface BizSearchRequest {
  query: string
  topK?: number
  scoreThreshold?: number
  filters?: Record<string, string[]>
}

/** 搜索结果条目 */
export interface BizSearchItem {
  bizId: string
  bizType: string | null
  score: number
  matchContent: string
  metadata: Record<string, unknown> | null
}

/** 搜索响应 */
export interface BizSearchResponse {
  results: BizSearchItem[]
  total: number
  costMs: number
}
