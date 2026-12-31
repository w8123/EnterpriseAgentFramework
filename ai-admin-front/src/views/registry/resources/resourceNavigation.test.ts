import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { routes } from '@/router'
import type { ProjectPage } from '@/types/pageWorkbench'
import PageWorkbenchDebugPanel from '../components/page-workbench/PageWorkbenchDebugPanel.vue'

const catalog = vi.hoisted(() => ({ listPageActionCatalog: vi.fn(), debugPageActionCatalog: vi.fn() }))
vi.mock('@/api/embedOps', () => catalog)

describe('page links and reported action identities', () => {
  it('keeps ProjectBusinessResources as the sole project page owner', () => {
    const children = routes.find(route => route.path === '/')!.children!
    const owner = children.find(route => route.name === 'ProjectBusinessResources')
    expect(owner).toBeDefined()
    expect(owner?.path).toBe('registry/projects/:projectCode/resources')
    expect(owner?.meta?.compactSidebar).toBe(true)
    expect(owner?.meta?.mobileSupported).toBe(true)
    for (const retiredSuffix of ['/page-assistant', '/page-actions', '/page-actions/sessions']) {
      const legacy = children.find(route => route.path.endsWith(retiredSuffix))
      expect(legacy).toBeUndefined()
    }
  })

  it('rejects ambiguous or wrong-project matches before dispatching a debug action', async () => {
    const registered = { id: 88, actionKey: 'filter', projectCode: 'warehouse', pageKey: 'list', status: 'ACTIVE' }
    catalog.listPageActionCatalog.mockResolvedValueOnce({ data: [{ ...registered, projectCode: 'other' }] })
      .mockResolvedValueOnce({ data: [registered, { ...registered, id: 89 }] })
    const page = { pageKey: 'list', id: 6, name: '清单', projectCode: 'warehouse',
      actions: [{ id: 1, title: '筛选', actionKey: 'filter', sampleArgs: {} }] } as unknown as ProjectPage
    const wrapper = mount(PageWorkbenchDebugPanel, { props: { page }, global: { plugins: [ElementPlus] } })
    try {
      for (const label of ['执行调试', '重新执行']) {
        await wrapper.findAll('button').find(button => button.text() === label)!.trigger('click')
        await flushPromises()
        expect(wrapper.text()).toContain('无法唯一确认当前页面已启用的 filter')
        expect(catalog.debugPageActionCatalog).not.toHaveBeenCalled()
      }
    } finally { wrapper.unmount() }
  })
})
