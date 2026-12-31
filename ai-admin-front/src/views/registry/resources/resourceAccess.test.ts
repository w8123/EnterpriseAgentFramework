import { describe, expect, it } from 'vitest'
import type { BusinessResource, InternalTool, InternalToolAccess, ResourceWorkspace } from '@/api/projectBusinessResources'
import type { ProjectPage } from '@/types/pageWorkbench'
import { displayItemStage, pageStage, projectAccess, releaseIndex } from './resourceAccess'

const workspace: ResourceWorkspace = {
  projectId: 8, projectCode: 'sales', projectName: '订单', canManage: false, modules: [], resources: [],
}
const row: BusinessResource = {
  subjectType: 'BUSINESS_METHOD', subjectId: 4, qualifiedName: 'sales:order.count', title: '订单统计',
  status: 'ACCEPTED', riskLevel: 'READ', sourceAvailability: 'READY', methodEnabled: true,
  referenceModuleKeys: [], primaryModuleKey: null, revision: 0, manual: false,
}
const op: InternalTool = {
  sourceKind: 'CAPABILITY', sourceRef: row.qualifiedName, name: row.title, riskLevel: 'READ',
  version: 'b'.repeat(64), available: true,
}
const grant: InternalToolAccess = {
  projectId: 8, projectCode: 'sales', revision: 1, enabled: true, allowProject: true, pagesEnabled: false,
  writeApprovalRequired: true, applications: [], operations: [op], writeGrants: [],
}
const state = (asset: Partial<BusinessResource> = {}, release: Partial<InternalToolAccess> = {}) =>
  projectAccess({ ...row, ...asset }, releaseIndex(workspace, { ...grant, ...release })).group

describe('供给侧资源开放三态（待处理 / 未开放 / 已开放 + 不可开放独立分离）', () => {
  it('项目开关、来源类型、限定名以及当前版本均须匹配才为已开放', () => {
    expect(state()).toBe('open')
    expect(state({}, { enabled: false })).toBe('closed')
    expect(state({}, { allowProject: false, applications: [{ kind: 'AGENT', id: 'receiver' }] })).toBe('closed')
    expect(state({}, { operations: [{ ...op, sourceRef: 'other:order.count' }] })).toBe('closed')
    expect(state({}, { operations: [{ ...op, available: false }] })).toBe('pending')
    expect(state({ riskLevel: 'WRITE' })).toBe('pending')
    expect(() => releaseIndex(workspace, { ...grant, operations: [op, op] })).toThrow()
  })

  it('未接纳、停用或契约异常统一归入待处理，旧授权不掩盖来源状态', () => {
    for (const sourceAvailability of ['CONTRACT_DRIFT', 'DISABLED', 'SOURCE_UNKNOWN', 'UNACCEPTED', undefined]) {
      expect(state({ sourceAvailability })).toBe('pending')
    }
    for (const status of ['MISSING', 'SOURCE_MISSING', 'REMOVED', 'ARCHIVED', 'DISCOVERED']) {
      expect(state({ status })).toBe('pending')
      expect(state({ sourceAvailability: status })).toBe('pending')
    }
    expect(state({ methodEnabled: false })).toBe('pending')
    expect(state({ methodEnabled: undefined })).toBe('pending')
  })

  it('同名 HTTP API 与业务方法不会互相借用开放范围', () => {
    const api = { subjectType: 'HTTP_API' as const, methodEnabled: null, sourceAvailability: null }
    const release = { operations: [{ ...op, sourceKind: 'HTTP_API' as const }] }
    expect(state(api)).toBe('closed')
    expect(state({}, release)).toBe('closed')
    expect(state(api, release)).toBe('open')
    expect(state({ ...api, status: 'DISCOVERED' }, release)).toBe('pending')
  })

  it('不可逆写入独立为不可开放，不污染未开放列表', () => {
    const irreversible = { riskLevel: 'IRREVERSIBLE' }
    expect(state(irreversible, { operations: [] })).toBe('restricted')
    expect(state(irreversible, { enabled: false })).toBe('restricted')
    expect(state(irreversible, { operations: [{ ...op, riskLevel: 'WRITE' }] })).toBe('restricted')
    expect(state({ ...irreversible, methodEnabled: false })).toBe('pending')
    expect(state({ ...irreversible, sourceAvailability: 'SOURCE_MISSING' })).toBe('pending')
    expect(state({ riskLevel: 'WRITE' }, { operations: [] })).toBe('closed')
  })

  it('页面与页面数据项按同一三态联动归类', () => {
    const pageRow: BusinessResource = {
      subjectType: 'PAGE', subjectId: 12, qualifiedName: 'sales.board', title: '销售看板',
      status: 'ACTIVE', primaryModuleKey: null, referenceModuleKeys: [], revision: 1, manual: false, actionCount: 1,
    }
    const pageDetail = {
      id: 12, projectId: 8, projectCode: 'sales', pageKey: 'sales.board', name: '销售看板',
      lifecycleStatus: 'ACTIVE', sourceType: 'SDK',
      actions: [{ id: 1, actionKey: 'read', title: '读取', status: 'ACTIVE', riskLevel: 'READ' }],
      actionReviewStatuses: { 1: 'PENDING' },
    } as unknown as ProjectPage

    expect(pageStage(pageRow, pageDetail, { revision: 1, enabled: true, allowProject: true, pagesEnabled: true }).group).toBe('pending')
    const approved = { ...pageDetail, actionReviewStatuses: { 1: 'APPROVED' } } as unknown as ProjectPage
    expect(pageStage(pageRow, approved, { revision: 1, enabled: true, allowProject: true, pagesEnabled: false }).group).toBe('closed')
    expect(pageStage(pageRow, approved, { revision: 1, enabled: true, allowProject: true, pagesEnabled: true }).group).toBe('open')

    const capStages = new Map([['BUSINESS_METHOD/sales:order.count', 'open' as const], ['BUSINESS_METHOD/sales:closed', 'closed' as const]])
    expect(displayItemStage({ key: 'k1', title: 't1', purpose: 'VALUE', status: 'PENDING' }, capStages)).toBe('pending')
    expect(displayItemStage({
      key: 'k2', title: 't2', purpose: 'VALUE', status: 'MAPPED',
      bindings: [{ assetKind: 'BUSINESS_METHOD', qualifiedName: 'sales:closed', path: 'data.total' }],
    }, capStages)).toBe('closed')
    expect(displayItemStage({
      key: 'k3', title: 't3', purpose: 'VALUE', status: 'MAPPED',
      bindings: [{ assetKind: 'BUSINESS_METHOD', qualifiedName: 'sales:order.count', path: 'data.total' }],
    }, capStages)).toBe('open')
  })
})
