import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { expect, it, vi } from 'vitest'
import InputDefaultPolicy from './InputDefaultPolicy.vue'

const api = vi.hoisted(() => ({ get: vi.fn(), put: vi.fn() }))
vi.mock('@/api/request', () => ({ controlRequest: api }))

it.each(['CAPABILITY','HTTP_API'] as const)('persists only enabled field metadata and the original contract for %s', async sourceKind => {
  const props = { projectCode: 'alpha', sourceKind, sourceRef: sourceKind === 'HTTP_API' ? 'http-api:alpha:demo:' + 'a'.repeat(64) : 'alpha:list', canWrite: true }
  const policy = { ...props, environment: 'demo', revision: 5, contractHash: 'original', fields: [
    { key: 'period', label: '周期', values: ['week','month'], enabled: false, affectsScope: true },
    { key: 'compact', label: '简洁', values: [false,true], enabled: false, affectsScope: false },
  ] }
  api.get.mockResolvedValue({ data: structuredClone(policy) })
  api.put.mockResolvedValue({ data: { ...policy, revision: 6 } })
  const view = mount(InputDefaultPolicy, { props, global: { plugins: [ElementPlus] } })
  const details = view.get('details')
  details.element.open = true
  await details.trigger('toggle')
  await flushPromises()
  expect(api.get).toHaveBeenLastCalledWith('/api/projects/alpha/input-default-policy',
    { params: { sourceKind, sourceRef: props.sourceRef } })
  await view.get('input[type=checkbox]').setValue(true)
  await view.get('button').trigger('click')
  await flushPromises()
  expect(api.put).toHaveBeenLastCalledWith('/api/projects/alpha/input-default-policy',
    { revision: 5, contractHash: 'original', fields: [{ key: 'period', label: '周期', affectsScope: true }] },
    { params: { sourceKind, sourceRef: props.sourceRef } })
  expect(view.text()).toContain('请重新发布')
  await view.setProps({ canWrite: false })
  await flushPromises()
  expect(view.find('button').exists()).toBe(false)
  await view.setProps({ sourceRef: 'alpha:other' })
  await flushPromises()
  expect(view.get('[role=alert]').text()).toContain('来源已变化')
  view.unmount()
})
