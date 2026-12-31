export type ApiMarketPublicationStatus = 'DRAFT' | 'PUBLISHED' | 'SUSPENDED' | 'DEPRECATED' | string
export type ApiMarketVerificationStatus = 'UNVERIFIED' | 'VERIFIED' | 'STALE' | 'FAILED' | string
export type ApiMarketSpecStatus = 'NONE' | 'VALID' | 'INVALID' | 'CHANGED' | string

export interface ApiMarketProvider {
  id: number
  providerKey: string
  name: string
  homepageUrl?: string | null
  logoUrl?: string | null
  verified: boolean
  status: string
}

export interface ApiMarketSource {
  id: number
  sourceKey: string
  name: string
  sourceType: string
  sourceUrl?: string | null
  homepageUrl?: string | null
  description?: string | null
  syncStrategy?: string | null
  trustLevel?: string | null
  status: string
  lastSyncedAt?: string | null
  entryCount: number
}

export interface ApiMarketEntrySummary {
  id: number
  entryKey: string
  title: string
  summary: string
  categoryCode: string
  tags: string[]
  authType: string
  pricingType: string
  httpsSupported: boolean
  corsPolicy?: string | null
  publicationStatus: ApiMarketPublicationStatus
  verificationStatus: ApiMarketVerificationStatus
  specStatus: ApiMarketSpecStatus
  featured: boolean
  popularityScore: number
  lastVerifiedAt?: string | null
  provider?: ApiMarketProvider | null
  source?: ApiMarketSource | null
}

export interface ApiMarketOperation {
  id: number
  operationKey: string
  operationId?: string | null
  title: string
  description?: string | null
  httpMethod: string
  path: string
  sideEffect: string
  authRequired: boolean
  requestSchema?: Record<string, unknown> | null
  responseSchema?: Record<string, unknown> | null
  responseContentType?: string | null
  responseStatus?: number | null
  exampleParams: Record<string, unknown>
  status: string
}

export interface ApiMarketVersion {
  id: number
  versionKey: string
  baseUrl: string
  openapiUrl?: string | null
  specHash?: string | null
  publicationStatus: ApiMarketPublicationStatus
  publishedAt?: string | null
  deprecatedAt?: string | null
  operations: ApiMarketOperation[]
}

export interface ApiMarketEntryDetail {
  entry: ApiMarketEntrySummary
  description?: string | null
  docsUrl?: string | null
  termsUrl?: string | null
  sourceEntryKey?: string | null
  sourceCategory?: string | null
  versions: ApiMarketVersion[]
  verifications: ApiMarketVerification[]
}

export interface ApiMarketVerification {
  id: number
  versionId?: number | null
  verificationType: string
  status: ApiMarketVerificationStatus
  httpStatus?: number | null
  latencyMs?: number | null
  checkedUrl?: string | null
  evidenceSummary?: string | null
  checkedAt: string
}

export interface ApiMarketPage {
  records: ApiMarketEntrySummary[]
  total: number
  current: number
  size: number
  pages: number
}

export interface MarketApplication {
  appKind: 'AGENT' | 'WORKFLOW'
  appId: string
}
export interface MarketGrant {
  appKind: MarketApplication['appKind'] | 'PROJECT' | 'ALL_AGENTS'
  appId: string
}
export type MarketPreset = Partial<Record<'pathParams' | 'queryParams', Record<string, unknown>>>
export interface MarketBinding {
  connectionId: number
  connectionRevision: number
  operationId: number
  sourceRevision: string
}
export interface MarketChoice extends MarketBinding {
  versionId: number
  entryId: number
  name: string
  environment: string
  purpose: string
  cost: string
  title: string
  origin: string
  parameters: unknown
  fixedAgentParams?: MarketPreset
}
export interface MarketConnection extends MarketChoice {
  revision: number
  enabled: boolean
  grants: MarketGrant[]
  bindings?: Array<MarketApplication & { state: 'DRAFT' | 'ACTIVE'; versionId: number | null; nodeId: string | null }>

}
export interface MarketConnectionUpdate extends Pick<MarketConnection, 'name' | 'environment' | 'purpose' | 'cost' | 'enabled' | 'operationId' | 'grants' | 'fixedAgentParams'> {
  id?: number
  expectedRevision?: number
}
