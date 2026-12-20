import { describe, expect, it } from 'vitest'
import {
  filterSidebarMenu,
  resolveActiveMenu,
  resolveOpenGroups,
  sidebarMenu,
} from './sidebarMenu'

describe('sidebarMenu information architecture', () => {
  it('restores functional groups without reviving the retired laboratory', () => {
    const groups = sidebarMenu
      .filter((entry) => entry.kind === 'group')
      .map((entry) => entry.label)

    expect(groups).toEqual([
      '智能化改造',
      'AI 资产',
      '运行与治理',
      '平台资源',
    ])
  })

  it('does not expose duplicate navigation targets', () => {
    const targets = sidebarMenu.flatMap((entry) => {
      if (entry.kind === 'group') return []
      return entry.children?.map((child) => child.index) ?? [entry.index]
    })

    expect(new Set(targets).size).toBe(targets.length)
  })

  it('keeps runtime user mappings after retiring domain, context governance and 实验室', () => {
    const targets = sidebarMenu.flatMap((entry) => (
      entry.kind === 'item' ? [entry.index, ...(entry.children ?? []).map(child => child.index)] : []
    ))

    expect(targets.some(path => path === '/domain' || path.startsWith('/domain/'))).toBe(false)
    expect(targets.some(path => path.startsWith('/context/'))).toBe(false)
    expect(targets).toEqual(expect.arrayContaining(['/settings/runtime-user-mappings']))
    expect(targets).not.toContain('/diagnostics-group')
    expect(targets).not.toContain('/tool/retrieval')
  })

  it('keeps only 知识库 for knowledge; file upload, retrieval test and biz index live elsewhere', () => {
    const targets = sidebarMenu.flatMap((entry) => (
      entry.kind === 'item' ? [entry.index, ...(entry.children ?? []).map(child => child.index)] : []
    ))

    expect(targets).toContain('/knowledge')
    expect(targets).not.toContain('/knowledge/import')
    expect(targets).not.toContain('/retrieval')
    expect(targets).not.toContain('/biz-index')
  })

  it('does not expose a generic Tool catalog as a product asset', () => {
    const items = sidebarMenu.flatMap((entry) => {
      if (entry.kind === 'group') return []
      return [{ index: entry.index, label: entry.label }, ...(entry.children ?? [])]
    })

    expect(items).not.toContainEqual({ index: '/tool', label: '工具目录' })
  })

  it('restores integration navigation and direct Agent access', () => {
    const integration = sidebarMenu.find((entry) => (
      entry.kind === 'item' && entry.index === '/integration-group'
    ))

    expect(integration?.kind).toBe('item')
    if (integration?.kind !== 'item') return
    expect(integration.children).toEqual([
      { index: '/api-market', label: 'API 市场', requiredPermissions: ['platform:read'] },
      { index: '/plugins', label: '插件中心', requiredPermissions: ['platform:read'] },
      { index: '/mcp-hub', label: 'MCP 开放', requiredPermissions: ['mcp-hub:read'] },
      { index: '/a2a-hub', label: 'A2A 互联中心', requiredPermissions: ['a2a-hub:read'] },
    ])
    const agent = sidebarMenu.find(entry => entry.kind === 'item' && entry.index === '/agent')
    expect(agent?.kind === 'item' ? agent.children : 'missing').toBeUndefined()
  })

  it('filters functional sections by permissions and hides empty groups', () => {
    const visible = filterSidebarMenu(sidebarMenu, ['platform:read', 'platform:write', 'capability:invoke'])
    const groups = visible.filter((entry) => entry.kind === 'group').map((entry) => entry.label)

    expect(groups).toEqual(['智能化改造', 'AI 资产'])
    expect(filterSidebarMenu(sidebarMenu, []).map(entry => entry.label)).toEqual(['智能化改造', '概览'])
  })

  it('exposes one business capability workbench, with source changes owned by projects', () => {
    const assets = sidebarMenu.filter(entry => entry.kind === 'item' && ['/business-capabilities', '/business-methods', '/apis'].includes(entry.index))
    expect(assets.map(entry => entry.kind === 'item' ? entry.index : '')).toEqual(['/business-capabilities'])
    for (const entry of assets) {
      if (entry.kind !== 'item') continue
      expect(entry.children).toBeUndefined()
      expect(entry.label).toBe('业务能力')
      expect(entry.requiredPermissions).toEqual(['platform:read'])
    }
    const paths = sidebarMenu.flatMap(entry => entry.kind === 'item' ? [entry.index, ...(entry.children || []).map(child => child.index)] : [])
    expect(paths.some(path => path.startsWith('/capability'))).toBe(false)
  })

  it('shares identity navigation while filtering each child independently', () => {
    const visible = filterSidebarMenu(sidebarMenu, ['platform:read', 'tool-acl:read'])
    const endUsers = visible.find((entry) => (
      entry.kind === 'item' && entry.index === '/identity-group'
    ))

    expect(endUsers?.kind).toBe('item')
    if (endUsers?.kind !== 'item') return
    expect(endUsers.children?.map((child) => child.index)).toEqual([
      '/settings/tool-acl',
    ])
    expect(visibleTargets(['platform:read', 'tool-acl:read'])).not.toContain('/settings/platform-users')
    expect(visible.some((entry) => entry.kind === 'item' && entry.index === '/compliance-group')).toBe(false)
  })

  it('shows business user governance only with its dedicated permission', () => {
    const visible = filterSidebarMenu(sidebarMenu, ['identity:business-user:read'])
    const endUsers = visible.find((entry) => (
      entry.kind === 'item' && entry.index === '/identity-group'
    ))

    expect(endUsers?.kind).toBe('item')
    if (endUsers?.kind !== 'item') return
    expect(endUsers.children?.map((child) => child.index)).toEqual(['/settings/business-users'])
    expect(visibleTargets(['identity:business-user:read'])).not.toContain('/settings/platform-users')
  })

  it('shows one run center entry to anyone who can open one of its tabs', () => {
    expect(visibleTargets(['platform:read'])).not.toContain('/run-center')
    expect(visibleTargets(['automation:read'])).not.toContain('/run-center')
    expect(visibleTargets(['agent:evaluate'])).toContain('/run-center')
    const runCenter = sidebarMenu.find(entry => entry.kind === 'item' && entry.index === '/run-center')
    expect(runCenter?.kind === 'item' ? runCenter.children : 'missing').toBeUndefined()
  })

  it('separates Build assets from RunOps navigation permissions', () => {
    const builder = visibleTargets(['agent:read', 'workflow:read'])
    const operator = visibleTargets(['runops:read'])

    expect(builder).toContain('/agent')
    expect(builder).not.toContain('/run-center')
    expect(operator).not.toContain('/agent')
    expect(operator).toContain('/run-center')
  })

  it('shows automation as a separate operations entry with its own permission', () => {
    expect(visibleTargets(['automation:read'])).toContain('/automations')
    expect(visibleTargets(['runops:read', 'agent:evaluate'])).not.toContain('/automations')
    const automation = sidebarMenu.find(entry => entry.kind === 'item' && entry.index === '/automations')
    expect(automation?.kind === 'item' ? automation.children : 'missing').toBeUndefined()
    const operations = sidebarMenu.findIndex(entry => entry.kind === 'group' && entry.label === '运行与治理')
    const administration = sidebarMenu.findIndex(entry => entry.kind === 'group' && entry.label === '平台资源')
    expect(sidebarMenu.indexOf(automation!)).toBeGreaterThan(operations)
    expect(sidebarMenu.indexOf(automation!)).toBeLessThan(administration)
  })
})

function visibleTargets(permissions: string[]): string[] {
  return filterSidebarMenu(sidebarMenu, permissions).flatMap((entry) => (
    entry.kind === 'item' ? [entry.index, ...(entry.children ?? []).map((child) => child.index)] : []
  ))
}

describe('resolveActiveMenu', () => {
  it.each([
    ['/knowledge/demo', '/knowledge'],
    ['/biz-index/orders', '/registry/projects'],
    ['/skill-market', '/skills'],
    ['/business-capabilities/java-methods', '/business-capabilities'],
    ['/business-capabilities/http-apis', '/business-capabilities'],
    ['/business-capabilities/http-apis/17', '/business-capabilities'],
    ['/business-methods', '/business-capabilities'],
    ['/apis/17', '/business-capabilities'],
    ['/model', '/model/instances'],
    ['/automations', '/automations'],
    ['/automations/demo', '/automations'],
    ['/evolution', '/evolution'],
    ['/runops/automations', '/automations'],
    ['/runops/trace-1', '/run-center'],
    ['/runops/evals/agent-1', '/run-center'],
  ])('maps %s to %s', (path, expected) => {
    expect(resolveActiveMenu(path)).toBe(expected)
  })

  it('prioritizes the route metadata override', () => {
    expect(resolveActiveMenu('/unmapped/detail', '/agent')).toBe('/agent')
  })
})

describe('resolveOpenGroups', () => {
  it.each([
    ['/api-market', ['/integration-group']],
    ['/plugins', ['/integration-group']],
    ['/api-market/17', ['/integration-group']],
    ['/business-methods', []],
    ['/registry/projects/orders', []],
    ['/settings/tool-acl', ['/identity-group']],
    ['/settings/business-users', ['/identity-group']],
    ['/me/memories', []],
    ['/compliance/erasure', ['/compliance-group']],
    ['/mcp-hub/call-logs', ['/integration-group']],
    ['/model/playground', ['/model-group']],
    ['/a2a-hub/overview', ['/integration-group']],
    ['/agent/demo/edit', []],
    ['/tool/retrieval', []],
    ['/settings/runtime-user-mappings', ['/identity-group']],
    ['/domain', []],
    ['/domain/board', []],
    ['/domain/classifier-test', []],
  ])('opens the owning group for %s', (path, expected) => {
    expect(resolveOpenGroups(path)).toEqual(expected)
  })

  it('does not open a submenu for direct primary navigation', () => {
    expect(resolveOpenGroups('/workflows')).toEqual([])
    expect(resolveOpenGroups('/skill-market')).toEqual([])
  })
})
