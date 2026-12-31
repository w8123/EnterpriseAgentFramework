import type { CapabilityChangePage, PendingMethodChange } from '@/types/registry'

export function pendingMethodsFor(projectCode: string, page: CapabilityChangePage) {
  const rows = page.pendingMethods
  if (!Array.isArray(rows) || rows.length !== page.pending || rows.some(row =>
    !Number.isSafeInteger(row.id) || row.id < 1 || !row.qualifiedName?.startsWith(projectCode + ':')
    || !['ADDED', 'CHANGED', 'DELETED'].includes(row.changeType) || !Array.isArray(row.fields))) {
    throw new Error('待确认方法与当前项目不一致，请重新读取。')
  }
  return rows
}

export function methodChangeLabel(change: PendingMethodChange) {
  if (change.changeType === 'ADDED') return '新增待确认'
  if (change.changeType === 'DELETED') return '下线待确认'
  const fields = change.fields
  if (fields.includes('sideEffect')) return '读写行为变化'
  if (fields.includes('parameters') || fields.includes('requestBodyType')) return '参数变化'
  if (fields.includes('responseType')) return '返回结构变化'
  if (fields.includes('enabled')) return '启用状态变化'
  if (fields.some(field => ['endpointPath', 'baseUrl', 'contextPath', 'httpMethod'].includes(field))) return '调用地址或方式变化'
  if (fields.length && fields.every(field => ['title', 'description'].includes(field))) return '说明变化'
  return '定义变化'
}
