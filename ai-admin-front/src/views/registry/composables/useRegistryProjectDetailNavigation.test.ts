import { afterEach, describe, expect, it } from 'vitest'
import { defineComponent, ref } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import type { ScanProject } from '@/types/scanProject'
import { useRegistryProjectDetailNavigation } from './useRegistryProjectDetailNavigation'

let wrapper: ReturnType<typeof mount> | undefined
afterEach(() => wrapper?.unmount())

describe('project workspace capability navigation', () => {
  it('navigates cleanly to project resources, retrofit records, workflows, and project members', async () => {
    const project = ref<ScanProject | null>({ id: 7, projectCode: 'orders' } as ScanProject)
    const projectCode = ref('orders')
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/projects/:projectCode', component: { template: '<div />' } },
        { path: '/projects/:projectCode/resources', name: 'ProjectBusinessResources', component: { template: '<div />' } },
        { path: '/projects/:projectCode/retrofit-records', name: 'ProjectRetrofitRecords', component: { template: '<div />' } },
        { path: '/projects/:projectCode/sdk-access', name: 'SdkAccessWizard', component: { template: '<div />' } },
        { path: '/workflows', name: 'WorkflowList', component: { template: '<div />' } },
        { path: '/biz-index', name: 'BizIndexList', component: { template: '<div />' } },
        { path: '/settings/project-members', component: { template: '<div />' } },
        { path: '/agent', component: { template: '<div />' } },
      ],
    })
    await router.push('/projects/orders')
    await router.isReady()
    let navigation!: ReturnType<typeof useRegistryProjectDetailNavigation>
    wrapper = mount(
      defineComponent({
        setup() {
          navigation = useRegistryProjectDetailNavigation({ project, projectCode })
          return () => null
        },
      }),
      { global: { plugins: [router] } },
    )
    await flushPromises()

    navigation.goBusinessResources()
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/projects/orders/resources')

    navigation.goBizIndexes()
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/biz-index?projectCode=orders')

    await router.push('/projects/7')
    projectCode.value = '7'
    navigation.goBusinessResources('changes')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/projects/7')
    navigation.goBizIndexes()
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/projects/7')
    project.value = { id: 8, projectCode: '7' } as ScanProject
    navigation.goBusinessResources('changes')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/projects/7/resources?tab=capabilities&tool=changes')
    project.value = { id: 7, projectCode: 'orders' } as ScanProject
    await router.push('/projects/other')
    projectCode.value = 'other'
    navigation.goBusinessResources('changes')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/projects/other')
    navigation.goBizIndexes()
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/projects/other')
    projectCode.value = 'orders'

    navigation.goCapabilityRetrofit()
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/projects/orders/retrofit-records')

    navigation.goProjectMembers()
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/settings/project-members')
    expect(router.currentRoute.value.query).toEqual({ projectCode: 'orders' })
  })
})
