export type IndexStatus = 'PENDING' | 'ACTIVE' | 'REBUILDING' | 'FAILED'
export type FieldType = 'string' | 'number' | 'date' | 'boolean'

export interface IndexField {
  name: string
  label: string
  type: FieldType
  required: boolean
  semantic: boolean
  keyword: boolean
  filterable: boolean
  weight: number
}

export interface BizIndexForm {
  projectCode: string
  tenantId?: string
  indexCode: string
  indexName: string
  sourceSystem: string
  textTemplate: string
  fieldSchema: string
  embeddingModelInstanceId: string
  rerankModelInstanceId?: string | null
  sdkWriteEnabled: boolean
  sdkSearchEnabled: boolean
  remark?: string
}

export interface BizIndex extends Omit<BizIndexForm, 'projectCode' | 'tenantId'> {
  id: number
  projectId?: number
  projectCode?: string | null
  tenantId?: string | null
  status: IndexStatus
  dimension?: number
  recordCount: number
  createTime: string
  updateTime: string
}

export interface BizIndexStats {
  status: IndexStatus
  rebuildReadyCount: number
  rebuildFailedCount: number
  indexCode: string
  indexName: string
  recordCount: number
  totalVectorCount: number
  readyCount: number
  pendingCount: number
  failedCount: number
  deletedCount: number
  lastSyncAt: string | null
  searchCount: number
  avgCostMs: number | null
}

export interface BizIndexFailure {
  bizId: string
  revision: number
  message: string
}

export type SearchMode = 'HYBRID' | 'EXACT' | 'KEYWORD' | 'VECTOR'
export type FilterOperator = 'EQ' | 'IN' | 'GTE' | 'LTE' | 'GT' | 'LT'
export type FilterValue = string | number | boolean

export interface BizSearchRequest {
  query?: string
  similarBizId?: string
  topK: number
  mode: SearchMode
  scoreThreshold?: number
  conditions?: Array<{ field: string; op: FilterOperator; value: FilterValue | FilterValue[] }>
}

export interface BizSearchItem {
  bizId: string
  sourceVersion?: string
  bizType: string | null
  score: number
  matchContent: string
  matchSource: string
}

export interface BizSearchResponse {
  results: BizSearchItem[]
  total: number
  costMs: number
}
