import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { nextTick } from 'vue'
import type { UiRequestV1 } from '../core/conversationTypes'
import { resultComponents, resultView } from '../renderers/resultView'
import type { EafResultComponent } from '../../sdk/eafChat'
import A2uiResultView from './A2uiResultView.vue'

const table = { headers: ['小组', '时长'], numeric: [false, true], rows: [['东组', '5'], ['西组', '7']], total: undefined }
const local = { type: 'component', key: 'team.duration' }
function render(raw: object, factory?: EafResultComponent, agent = false) {
  const request: UiRequestV1 = {
    schemaVersion: '1.0', interactionId: 'display', type: agent ? 'AGENT_DISPLAY' : 'PRESENT_OUTPUT',
    component: agent ? 'a2ui' : 'table', title: '小组工时', data: { hidden: 'not projected' },
    extension: agent ? { resultView: raw } : { interactionType: 'PRESENT_OUTPUT', renderSchema: { resultView: raw } },
  }
  return mount(A2uiResultView, { props: { request, table },
    global: { provide: { [resultComponents as symbol]: new Map(factory ? [['team.duration', factory]] : []) } } })
}

describe('local result views', () => {
  it('isolates the host component, passes only a read-only projection and disposes it', async () => {
    const release = vi.fn()
    const factory = vi.fn<EafResultComponent>((target, data) => {
      target.textContent = data.rows[1].join(' · ')
      return release
    })
    const first = render(local, factory)
    await nextTick()
    await nextTick()
    expect(first.text()).toContain('西组 · 7')
    expect(first.find('table').exists()).toBe(false)
    const data = factory.mock.calls[0][1]
    expect(Object.keys(data).sort()).toEqual(['headers', 'rows', 'title'])
    expect(Object.isFrozen(data.rows[0])).toBe(true)
    expect(render(local).find('table').exists()).toBe(true)
    expect(render(local, factory, true).find('table').exists()).toBe(true)
    await first.get('.reachai-result-toggle').trigger('click')
    expect(first.findAll('tbody tr')).toHaveLength(2)
    expect(factory).toHaveBeenCalledTimes(1)
    first.unmount()
    expect(release).toHaveBeenCalledOnce()
  })

  it('uses the portable table for invalid keys, invalid indices and host errors', async () => {
    const bad = render(local, () => { throw new Error('not available') })
    await nextTick()
    expect(bad.find('table').exists()).toBe(true)
    expect(bad.find('.reachai-result-toggle').exists()).toBe(false)
    expect(resultView({ type: 'component', key: 'https://example.invalid/' })).toBeUndefined()
    expect(resultView({ ...local, url: 'x' })).toBeUndefined()
    expect(resultView({ type: 'bar', labelIndex: 0, valueIndex: 2 }, 2)).toBeUndefined()
    expect(resultView({ type: 'line', labelIndex: 0, valueIndex: 0 })).toBeUndefined()
  })

  it.each([true, false])('switches between a requested chart and the full table for either origin (%s)', async agent => {
    const wrapper = render({ type: 'bar', labelIndex: 0, valueIndex: 1 }, undefined, agent)
    expect(wrapper.find('figure.reachai-chart').exists()).toBe(true)
    await wrapper.get('.reachai-results__views button').trigger('click')
    expect(wrapper.findAll('tbody tr')).toHaveLength(2)
  })
})

it('denies chart switching on incompatible measures, even with an explicit hint', () => {
  const request: UiRequestV1 = { schemaVersion: '1.0', interactionId: 'test', type: 'AGENT_DISPLAY', component: 'a2ui',
    extension: { chartDisabled: true, resultView: { type: 'bar', labelIndex: 0, valueIndex: 1 } } }
  const wrapper = mount(A2uiResultView, { props: { request, table } })
  expect(wrapper.find('table').exists()).toBe(true)
  expect(wrapper.find('.reachai-results__views, figure').exists()).toBe(false)
})

it('uses negotiated host controls on ordinary reads and switches portable slips back to the table', async () => {
  const host = vi.fn<EafResultComponent>(target => { target.textContent = '本地业务组件' })
  const wrapper = render(local, host, true)
  const request = wrapper.props('request')
  await wrapper.setProps({ request: { ...request, extension: { resultView: local, resultCatalog: 'urn:reachai:result-view:1' } } })
  await nextTick()
  expect(wrapper.text()).toContain('本地业务组件')
  const slip = render({ type: 'document' }, undefined, true)
  expect(slip.findAll('dl')).toHaveLength(2)
  expect(slip.findAll('dd').map(n => n.text())).toEqual(['东组','5','西组','7'])
  await slip.get('button').trigger('click')
  expect(slip.findAll('tbody tr')).toHaveLength(2)
})
