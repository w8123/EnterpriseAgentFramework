import { controlRequest } from './request'
import type {
  ApiMarketEntryDetail,
  ApiMarketPage,
  ApiMarketSource,
} from '@/types/httpApiMarket'

export function listApiMarketEntries(params?: {
  current?: number
  size?: number
  keyword?: string
  category?: string
  authType?: string
  verificationStatus?: string
  specStatus?: string
  source?: string
  specAvailable?: boolean
}) {
  return controlRequest.get<ApiMarketPage>('/api/api-market/entries', { params, errorFeedback: 'local' })
}

export function getApiMarketEntry(entryKey: string) {
  return controlRequest.get<ApiMarketEntryDetail>(
    `/api/api-market/entries/${encodeURIComponent(entryKey)}`,
    { errorFeedback: 'local' },
  )
}

export function listApiMarketSources() {
  return controlRequest.get<ApiMarketSource[]>('/api/api-market/sources', { errorFeedback: 'local' })
}

import type { MarketApplication, MarketChoice, MarketConnection, MarketConnectionUpdate, MarketGrant } from '@/types/httpApiMarket'

const local = { errorFeedback: 'local' } as const
export function marketApplications() {
  return controlRequest.get<Array<MarketGrant & { name: string }>>('/api/api-market/applications', local)
}
export function marketConnections() {
  return controlRequest.post<MarketConnection[]>('/api/api-market/connections/list', {}, local)
}
export function saveMarketConnection(update: MarketConnectionUpdate) {
  return controlRequest.post<MarketConnection>('/api/api-market/connections/save', update, local)
}
export function marketOptions(app: MarketApplication) {
  return controlRequest.post<MarketChoice[]>('/api/api-market/connections/options', app, local)
}
