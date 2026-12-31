import { modelRequest } from './request'
import type {
  ModelChatRequest,
  ModelChatResponse,
  ModelDiscoveryResult,
  ModelProviderAccount,
  ModelProviderAccountRequest,
  ProviderAccountInstancesRequest,
  ProviderAccountInstancesResult,
  ProviderModelsResult,
  ModelCatalogStatus,
  ModelCatalogSettingsRequest,
  ModelCatalogManualSyncResponse,
  ModelInstance,
  ModelInstanceDraftTestRequest,
  ModelInstanceListParams,
  ModelInstanceTestResult,
  ModelInstanceUpdateRequest,
  ModelTemplate,
  ModelTemplateListParams,
  ModelType,
} from '@/types/model'

export function modelChat(data: ModelChatRequest) {
  return modelRequest.post<ModelChatResponse>('/chat', data)
}

export function getModelTemplates(params?: ModelTemplateListParams) {
  return modelRequest.get<ModelTemplate[]>('/templates', { params })
}

export function getModelCatalogStatus() {
  return modelRequest.get<ModelCatalogStatus>('/catalog/status')
}

export function updateModelCatalogSettings(data: ModelCatalogSettingsRequest) {
  return modelRequest.put<ModelCatalogStatus>('/catalog/settings', data)
}

export function triggerModelCatalogSync() {
  return modelRequest.post<ModelCatalogManualSyncResponse>('/catalog/sync')
}

export function getModelInstances(params?: ModelInstanceListParams) {
  return modelRequest.get<ModelInstance[]>('/instances', { params })
}

export function registerModelAccess(id: string) {
  return modelRequest.post<ModelInstance>('/instances/' + encodeURIComponent(id) + '/resource-access')
}

export function getModelInstance(id: string) {
  return modelRequest.get<ModelInstance>(`/instances/${id}`)
}

export function updateModelInstance(id: string, data: ModelInstanceUpdateRequest) {
  return modelRequest.put<ModelInstance>(`/instances/${id}`, data)
}

export function testModelInstanceDraft(data: ModelInstanceDraftTestRequest) {
  return modelRequest.post<ModelInstanceTestResult>('/instances/test-draft', data)
}

/** 用草稿或已保存实例的连接配置，实时列出供应商当前可用的模型 */
export function discoverUpstreamModels(data: ModelInstanceDraftTestRequest) {
  return modelRequest.post<ModelDiscoveryResult>('/instances/discover-models', data)
}

export function testModelInstance(id: string) {
  return modelRequest.post<ModelInstanceTestResult>(`/instances/${id}/test`)
}

export function testModelWithSavedConnection(id: string, data: { modelType: ModelType; modelName: string }) {
  return modelRequest.post<ModelInstanceTestResult>(`/instances/${encodeURIComponent(id)}/test-connection-model`, data)
}

export function createModelWithSavedConnection(id: string, data: { name: string; modelType: ModelType; modelName: string }) {
  return modelRequest.post<ModelInstance>(`/instances/${encodeURIComponent(id)}/connection-models`, data)
}

export function archiveModelInstance(id: string) {
  return modelRequest.post<ModelInstance>(`/instances/${id}/archive`)
}

const PROVIDER_ACCOUNTS = '/instances/provider-accounts'

export function getProviderAccounts(provider?: string) {
  return modelRequest.get<ModelProviderAccount[]>(PROVIDER_ACCOUNTS, { params: { provider } })
}

export function createProviderAccount(data: ModelProviderAccountRequest) {
  return modelRequest.post<ModelProviderAccount>(PROVIDER_ACCOUNTS, data)
}

export function updateProviderAccount(id: string, data: ModelProviderAccountRequest) {
  return modelRequest.put<ModelProviderAccount>(`${PROVIDER_ACCOUNTS}/${id}`, data)
}

/** 不保存，用填写的地址和 Key 试取厂商模型列表 */
export function discoverProviderModelsDraft(data: ModelProviderAccountRequest) {
  return modelRequest.post<ProviderModelsResult>(`${PROVIDER_ACCOUNTS}/discover`, data)
}

export function getProviderAccountModels(id: string) {
  return modelRequest.post<ProviderModelsResult>(`${PROVIDER_ACCOUNTS}/${id}/models`)
}

export function createProviderAccountInstances(id: string, data: ProviderAccountInstancesRequest) {
  return modelRequest.post<ProviderAccountInstancesResult>(`${PROVIDER_ACCOUNTS}/${id}/instances`, data)
}

export interface ModelInstancePrice {
  modelInstanceId: string
  inputPricePerMillion: number | null
  outputPricePerMillion: number | null
  currency: 'CNY' | 'USD'
  updatedAt: string | null
}

/** 模型价格（每百万 Token），只用于「AI 使用情况」估算费用。 */
export function getModelInstancePrice(id: string) {
  return modelRequest.get<ModelInstancePrice>(`/instances/${id}/price`)
}

export function saveModelInstancePrice(
  id: string,
  data: { inputPricePerMillion: number | null; outputPricePerMillion: number | null; currency: string },
) {
  return modelRequest.put<ModelInstancePrice>(`/instances/${id}/price`, data)
}
