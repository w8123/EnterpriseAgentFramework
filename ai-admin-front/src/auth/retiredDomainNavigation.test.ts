import { createMemoryHistory, createRouter, type RouteRecordRaw } from 'vue-router'
import { describe, expect, it, vi } from 'vitest'
import { routes } from '@/router'
import { projectCapabilityWorkspaceLocation } from '@/views/capability/businessCapabilityRoutes'

describe('retired domain navigation', () => {
  it.each([
    '/domain',
    '/domain/board',
    '/domain/classifier-test',
    '/tool/retrieval',
    '/business-capabilities',
    '/business-capabilities/java-methods',
    '/business-capabilities/http-apis',
    '/business-methods',
    '/apis',
    '/settings/runtime-user-mappings',
  ])('sends retired %s to the dashboard like an unknown route', path => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    try {
      const router = createRouter({ history: createMemoryHistory(), routes })
      const unknown = router.resolve('/missing-page')
      const retired = router.resolve(path)
      expect(retired.matched).toEqual(unknown.matched)
      expect(retired.name).toBe('NotFound')
      expect(retired.matched[retired.matched.length - 1]?.redirect).toBe('/dashboard')
    } finally {
      warn.mockRestore()
    }
  })

  it('opens a dedicated API market without a project scope or redirect', () => {
    const router = createRouter({ history: createMemoryHistory(), routes })
    const target = router.resolve('/api-market')
    expect(target.name).toBe('ApiMarket')
    expect(target.meta.projectScope).toBeUndefined()
    expect(target.matched[target.matched.length - 1].redirect).toBeUndefined()
  })

  it('keeps the project business resources destination registered and retires context governance and runtime user mappings', () => {
    const router = createRouter({ history: createMemoryHistory(), routes })
    expect(router.resolve('/registry/projects/orders/resources').name).toBe('ProjectBusinessResources')
    expect(router.resolve('/context/governance').name).not.toBe('ContextGovernance')
    expect(router.resolve('/settings/runtime-user-mappings').name).toBe('NotFound')
    expect(router.resolve('/me/memories').name).toBe('MyMemories')
    expect(router.resolve('/compliance/erasure').name).toBe('DataErasure')
  })
})

describe('project capability workspace location', () => {
  function createTestRouter() {
    const stub = (record: RouteRecordRaw): RouteRecordRaw => ({
      ...record,
      ...('component' in record ? { component: { template: '<div />' } } : {}),
      ...(record.children ? { children: record.children.map(stub) } : {}),
    }) as RouteRecordRaw
    return createRouter({ history: createMemoryHistory(), routes: routes.map(stub) })
  }

  it('routes project capability links directly into ProjectBusinessResources', async () => {
    const router = createTestRouter()
    await router.push(projectCapabilityWorkspaceLocation({ id: 7, projectCode: 'orders' }))
    expect(router.currentRoute.value).toMatchObject({
      name: 'ProjectBusinessResources',
      params: { projectCode: 'orders' },
      query: { tab: 'capabilities', projectId: '7' },
      meta: { activeMenu: '/registry/projects', requiredPermissions: ['platform:read'] },
    })

    await router.push(projectCapabilityWorkspaceLocation({ id: 7, projectCode: 'orders' }, 'HTTP_API'))
    expect(router.currentRoute.value).toMatchObject({
      name: 'ProjectBusinessResources',
      params: { projectCode: 'orders' },
      query: { tab: 'capabilities', type: 'HTTP_API', projectId: '7' },
    })

    expect(projectCapabilityWorkspaceLocation({ id: 7 })).toEqual({ path: '/registry/projects', query: {} })
  })
})

it.each(['/me/apps', '/me/work'])('links %s back to the personal workspace', path => {
  const router = createRouter({history:createMemoryHistory(), routes})
  const {meta} = router.resolve(path)
  expect(meta.hideBreadcrumb).not.toBe(true)
  expect(meta.breadcrumb).toEqual([{title:'我的工作台',to:'/me'},{title:meta.title}])
})
