import { controlRequest } from './request'
import { isBusinessMethodCatalogPage, type BusinessMethodInfo, type BusinessMethodListQuery, type BusinessMethodPageResult } from '@/types/businessMethod'
import type { AssetReferences } from '@/types/assetReferences'

export function getBusinessMethods(params?: BusinessMethodListQuery) {
  if (params && ('groupId' in params || 'ungrouped' in params)) throw new Error('不支持该业务分类筛选')
  return controlRequest.get<BusinessMethodPageResult>('/api/business-methods', { params, errorFeedback: 'local' })
}

export function getBusinessMethod(name: string) {
  return controlRequest.get<BusinessMethodInfo>(`/api/business-methods/${encodeURIComponent(name)}`)
}

export function getBusinessMethodReferences(projectCode: string, name: string) {
  return controlRequest.get<AssetReferences>(`/api/capability-review/projects/${encodeURIComponent(projectCode)}/capabilities/${encodeURIComponent(name)}/references`)
}


/** Authoring requires the complete accepted catalog for one explicit project. */
export async function listAllBusinessMethods(projectId: number): Promise<BusinessMethodInfo[]> {
  if (!Number.isSafeInteger(projectId) || projectId <= 0) throw new Error('请先关联 Workflow 所属项目。')
  const records: BusinessMethodInfo[] = []
  const identities = new Set<number>()
  let expectedTotal: number | null = null
  for (let current = 1; current <= 100; current++) {
    const query = { projectId, enabled: true, current, size: 100 }
    const { data } = await getBusinessMethods(query)
    if (!isBusinessMethodCatalogPage(data, query) || (expectedTotal !== null && data.total !== expectedTotal)) {
      throw new Error('业务方法目录响应不完整，请重新加载。')
    }
    expectedTotal = data.total
    for (const method of data.records) {
      if (identities.has(method.assetId)) {
        throw new Error('业务方法目录包含无效或重复的资产身份，请重新加载。')
      }
      identities.add(method.assetId)
      records.push(method)
    }
    if (current >= data.pages) {
      if (records.length !== expectedTotal) throw new Error('业务方法目录未完整加载，请重新加载。')
      return records
    }
  }
  throw new Error('业务方法目录未完整加载，请缩小项目范围后重试。')
}
