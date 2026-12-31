import { describe, expect, it, vi } from 'vitest'
import { assignBusinessResources, getBusinessResources, saveBusinessModule, type BusinessResource, type ResourceWorkspace } from '@/api/projectBusinessResources'
import type { ProjectPage } from '@/types/pageWorkbench'
import { UNASSIGNED, assignmentChanged, belongsToPage, isCurrentResource, linkedCapability, inModule, matchesKeywords, pageState,
  planAssignments, resolveBusinessPageOpenUrl, resourceId, resourceStatus, workspaceMatches } from './resourceModel'

const request = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn(), put: vi.fn() }))
vi.mock('@/api/request', () => ({ controlRequest: request }))

const resource: BusinessResource = {
  subjectType: 'PAGE', subjectId: 5, qualifiedName: 'app.orders', title: '订单', routePattern: '/orders',
  status: 'ACTIVE', primaryModuleKey: 'm1', referenceModuleKeys: ['m2'], legacyModuleName: '同名旧模块',
  legacyModuleKey: 'm3', manual: true, revision: 4,
}
const method: BusinessResource = { ...resource, subjectType: 'BUSINESS_METHOD', qualifiedName: 'p:orders',
  primaryModuleKey: null, referenceModuleKeys: ['m1'] }
const workspace: ResourceWorkspace = { projectId: 9, projectCode: 'p', projectName: '项目', modules: [],
  resources: [resource, method], canManage: false }
const page = { id: 5, pageKey: 'app.orders', lifecycleStatus: 'ACTIVE', sourceType: 'SDK', actions: [
  { actionKey: 'readTable', title: '读取列表', status: 'ACTIVE', allowedAgentIds: ['abc'] },
  { actionKey: 'changeFilter', title: '筛选', status: 'INACTIVE' },
] } as ProjectPage

describe('module ownership and catalog identity', () => {
  it('treats pages as active regardless of capability status names while filtering removed capabilities', () => {
    const removed = { ...method, status: 'REMOVED' }
    expect(isCurrentResource(resource)).toBe(true)
    expect(isCurrentResource({ ...resource, status: 'REMOVED' })).toBe(true)
    expect(isCurrentResource(method)).toBe(true)
    expect(isCurrentResource(removed)).toBe(false)
  })

  it('distinguishes an unaccepted or changed HTTP contract from an accepted asset', () => {
    const api = { ...method, subjectType: 'HTTP_API' as const }
    expect(resourceStatus({ ...api, status: 'DISCOVERED' })).toBe('契约待接纳')
    expect(resourceStatus({ ...api, status: 'CONTRACT_DRIFT' })).toBe('契约已变化')
    expect(resourceStatus({ ...api, status: 'SOURCE_UNCONFIRMED' })).toBe('来源待确认')
    expect(resourceStatus({ ...method, status: 'REMOVED' })).toBe('已移除')
  })

  it('keeps typed ids separate and never infers an owner from the legacy module', () => {
    expect(resourceId(resource)).not.toBe(resourceId(method))
    expect(inModule(resource, 'm2')).toBe(true)
    expect(inModule(resource, 'm2', true)).toBe(false)
    expect(inModule(resource, 'm3')).toBe(false)
    expect(inModule(method, UNASSIGNED)).toBe(true)
    expect(inModule(method, 'm1')).toBe(true)
    expect(workspaceMatches(workspace, 'p', 9)).toBe(true)
    expect(workspaceMatches(workspace, 'other')).toBe(false)
    expect(workspaceMatches(workspace, 'p', 8)).toBe(false)
    expect(workspaceMatches({ ...workspace, resources: [resource, resource] }, 'p')).toBe(false)
    expect(belongsToPage(resource, { ...page, pageKey: 'another' })).toBe(false)
    expect(belongsToPage(method, page)).toBe(false)
  })

  it('joins route and action filters on one action and separates catalog status from verification', () => {
    expect(matchesKeywords(resource, page, '/orders readtable')).toBe(true)
    expect(matchesKeywords(resource, page, '/orders', 'abc', 'ACTIVE')).toBe(true)
    expect(matchesKeywords(resource, page, '/orders', 'change', 'ACTIVE')).toBe(false)
    expect(matchesKeywords(resource, page, 'readTable changeFilter')).toBe(false)
    expect(pageState(resource, page)).toBe('待验证')
    expect(pageState(resource, { ...page, actions: [], sourceType: 'AI_SCAN' })).toBe('仅扫描')
    expect(pageState(resource, { ...page, lastVerifiedAt: '2026-01-01' })).toBe('待验证')
    const active = page.actions.find(item => item.status === 'ACTIVE')!
    for (const [state, label] of [['SUCCESS', '验证成功'], ['FAILED', '验证失败'], ['EXPIRED', '验证已过期'], ['UNKNOWN', '验证状态未知']] as const) {
      expect(pageState(resource, { ...page, actions: [active], actionVerifications: { [active.id]: { state } } })).toBe(label)
    }
    expect(pageState(resource)).toBe('待核对')
  })

  it('excludes self references and preserves distinct revisions and prior references in a batch', () => {
    const rows = [method, { ...method, subjectId: 8, primaryModuleKey: 'm2', referenceModuleKeys: ['m3'], revision: 8 }]
    const changes = planAssignments(rows, undefined, ['m1', 'm2'], 'add')
    expect(changes).toEqual([
      { subjectType: 'BUSINESS_METHOD', subjectId: 5, primaryModuleKey: null, referenceModuleKeys: ['m1', 'm2'], expectedRevision: 4 },
      { subjectType: 'BUSINESS_METHOD', subjectId: 8, primaryModuleKey: 'm2', referenceModuleKeys: ['m3', 'm1'], expectedRevision: 8 },
    ])
    expect(planAssignments([resource], 'm2', undefined)[0].referenceModuleKeys).toEqual([])
    expect(planAssignments([resource], null, ['m2'], 'remove')[0].primaryModuleKey).toBeNull()
    expect(assignmentChanged(resource, planAssignments([resource], undefined, undefined)[0])).toBe(false)
    expect(resource.referenceModuleKeys).toEqual(['m2'])
  })

  it('resolves only the exact typed asset within the selected scope', () => {
    const api = { ...method, subjectType: 'HTTP_API' as const }
    const rows = [method, api]
    const query = { methodDetail: 'p:orders', methodAssetId: '5' }
    expect(linkedCapability(rows, query)).toBe(method)
    expect(linkedCapability(rows, { apiDetail: '5' })).toBe(api)
    expect(linkedCapability([api], query)).toBeUndefined()
    expect(linkedCapability(rows, { ...query, methodAssetId: '6' })).toBeUndefined()
    expect(linkedCapability(rows, { ...query, apiDetail: '5' })).toBeUndefined()
    expect(linkedCapability(rows, { apiDetail: ['5', '6'] })).toBeUndefined()
  })

  it('uses project-scoped routes, passes expected revisions and synthesizes business page open URLs', () => {
    const root = '/api/registry/projects/shop%2Ftest/business-resources'
    const fields = { name: '新模块', description: '说明' }
    const items = planAssignments([resource], 'm2', [])
    getBusinessResources('shop/test')
    saveBusinessModule('shop/test', fields)
    saveBusinessModule('shop/test', fields, { moduleKey: 'm1', name: '原名', status: 'ACTIVE', revision: 7 })
    assignBusinessResources('shop/test', items)
    expect(request.get).toHaveBeenCalledWith(root, { errorFeedback: 'local' })
    expect(request.post).toHaveBeenCalledWith(root + '/modules', fields, expect.anything())
    expect(request.put).toHaveBeenCalledWith(root + '/modules/m1', { ...fields, expectedRevision: 7, status: 'ACTIVE' }, expect.anything())
    expect(request.put).toHaveBeenCalledWith(root + '/assignments', { items }, expect.anything())
    expect(resolveBusinessPageOpenUrl({ businessPageUrl: 'https://mall.example.com/custom', routePattern: '/orders' }, 'https://host.example.com', 'https://proj.example.com'))
      .toBe('https://mall.example.com/custom')
    expect(resolveBusinessPageOpenUrl({ businessPageUrl: null, routePattern: '/orders' }, null, 'https://proj.example.com/index.html'))
      .toBe('https://proj.example.com/orders')
  })
})
