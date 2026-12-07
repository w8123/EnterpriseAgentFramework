import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import StudioJsonTree from './StudioJsonTree.vue'

describe('StudioJsonTree', () => {
  it('renders nested objects and arrays with type classes and collapsible toggles', async () => {
    const wrapper = mount(StudioJsonTree, {
      props: {
        value: {
          title: '订单查询',
          count: 3,
          ok: true,
          empty: null,
          items: [{ id: 'A1' }],
        },
        rootPath: 'nodeOutput.lookup',
        initialExpandDepth: 1,
      },
    })

    expect(wrapper.text()).toContain('{ 5 项 }')
    expect(wrapper.find('.sjt-value.is-string').text()).toContain('订单查询')
    expect(wrapper.find('.sjt-value.is-number').text()).toBe('3')
    expect(wrapper.find('.sjt-value.is-boolean').text()).toBe('true')
    expect(wrapper.find('.sjt-value.is-null').text()).toBe('null')
    expect(wrapper.text()).toContain('Array(1)')
    // Depth 1 array starts collapsed when initialExpandDepth = 1
    expect(wrapper.text()).not.toContain('A1')

    const arrayToggle = wrapper.findAll('.sjt-toggle').find((btn) => btn.text().includes('Array(1)'))!
    await arrayToggle.trigger('click')
    expect(wrapper.text()).toContain('{ 1 项 }')
  })

  it('truncates long strings and expands on demand', async () => {
    const longText = '测'.repeat(200)
    const wrapper = mount(StudioJsonTree, {
      props: { value: longText, rootPath: 'var.summary' },
    })

    expect(wrapper.find('.sjt-more-btn').text()).toBe('展开')
    expect(wrapper.find('.sjt-value').text().length).toBeLessThan(180)
    await wrapper.find('.sjt-more-btn').trigger('click')
    expect(wrapper.find('.sjt-more-btn').text()).toBe('收起')
    expect(wrapper.find('.sjt-value').text()).toContain(longText)
  })
})
