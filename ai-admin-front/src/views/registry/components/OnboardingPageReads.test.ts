import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { describe, it, expect, vi } from 'vitest'
import OnboardingPageReads from './OnboardingPageReads.vue'
import type { OnboardingModuleCard } from '@/api/projectOnboardingCheckpoint'

const api = vi.hoisted(() => ({ previewPageActionEffect: vi.fn(), approvePageActionEffect: vi.fn() }))
vi.mock('@/api/pageActionEffectReview', () => api)

describe('所选模块的页面操作审核', () => {
  it('隔离未选模块、写入、曾审核及不支持的操作，字段被编辑后需要重新确认', async () => {
    const pages = [{ pageKey: 'list', title: '列表', actions: [
      ...['query', 'revoked', 'unsupported'].map(actionKey => ({ actionKey, riskLevel: 'READ', targetAlias: '商品' })),
      { actionKey: 'save', riskLevel: 'WRITE' }, { actionKey: 'confirm', riskLevel: 'READ', confirmRequired: true },
    ] }]
    api.previewPageActionEffect.mockImplementation(async (projectCode, pageKey, actionKey) => ({ data: {
      projectCode, pageKey, actionKey, catalogHash: 'hash', implementationVersion: 'v2',
      readReviewSupported: actionKey !== 'unsupported', currentRevision: actionKey === 'revoked' ? 2 : 0,
      inputSchema: { properties: { keyword: { title: '关键字' } } },
    } }))
    const wrapper = mount(OnboardingPageReads, {
      props: { projectCode: 'shop', modules: [{ selected: true, pages }, { selected: false, pages }] as unknown as OnboardingModuleCard[] },
      global: { plugins: [ElementPlus], stubs: {
        AppDialog: { props: ['modelValue'], template: '<div v-if="modelValue"><slot/><slot name="footer"/></div>' },
        LiquidGlassButton: { template: '<button><slot/></button>' },
      } },
    })
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(api.previewPageActionEffect).toHaveBeenCalledTimes(3)
    expect(wrapper.findAll('article')).toHaveLength(1)
    const consent = wrapper.findAll('[type=checkbox]')[1]
    const submit = wrapper.findAll('button')[2]
    expect(submit.attributes('disabled')).toBeDefined()
    await consent.setValue(true)
    await wrapper.get('article .el-input__inner').setValue('商品列表')
    await flushPromises()
    expect(submit.attributes('disabled')).toBeDefined()
    await consent.setValue(true)
    await submit.trigger('click')
    await flushPromises()
    expect(api.approvePageActionEffect).toHaveBeenCalledTimes(1)
    expect(api.approvePageActionEffect).toHaveBeenCalledWith('shop', 'list', 'query', {
      expectedRevision: 0, expectedCatalogHash: 'hash', implementationVersion: 'v2', targetAlias: '商品列表',
      effect: 'PAGE_READ', fieldLabels: { keyword: '关键字' }, responsibilityAccepted: true,
    })
    wrapper.unmount()
  })
})
