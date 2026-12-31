import { mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { CATALOG, parseSurface } from '../renderers/a2ui'
import type { UiRequestV1 } from '../core/conversationTypes'
import type { InputHint } from '../renderers/typedInput'
import UnifiedInteractionRenderer from './UnifiedInteractionRenderer.vue'

function form(fields: InputHint[], initial: Record<string, string> = {}): UiRequestV1 {
  const surfaceId = 'aui_0123456789abcdef0123456789abcdef'
  const entries = fields.map(({ key }, i) => ({
    id: 'field' + i, component: 'TextField', label: '条件' + i, value: { '@path': '/values/' + key },
  }))
  const context = Object.fromEntries(fields.map(({ key }, i) => [key, entries[i].value]))
  const components = [
    { id: 'root', component: 'Card', child: 'body' },
    { id: 'body', component: 'Column', children: [...entries.map(f => f.id), 'go', 'stop'] },
    ...entries,
    { id: 'goLabel', component: 'Text', text: '查询' },
    { id: 'go', component: 'Button', variant: 'primary', child: 'goLabel', action: { event: { name: 'submit', context } } },
    { id: 'stopLabel', component: 'Text', text: '取消' },
    { id: 'stop', component: 'Button', child: 'stopLabel', action: { event: { name: 'cancel' } } },
  ]
  return {
    schemaVersion: '1.0', type: 'AGENT_INPUT', component: 'a2ui', interactionId: surfaceId, title: '查询条件',
    behavior: { blocking: true }, extension: {
      a2ui: { messages: [{ version: '1.0', createSurface: { surfaceId, catalogId: CATALOG, components, dataModel: { values: initial } } }] },
      typedInput: { version: '1.0', fields },
    },
  }
}

const render = (request: UiRequestV1) => mount(UnifiedInteractionRenderer, { props: { request } })
function button(wrapper: VueWrapper, label: string) {
  const control = wrapper.findAll('button').find(b => b.attributes('aria-label') === label || b.text() === label)
  if (!control) throw new Error('Missing button ' + label + ' in ' + wrapper.text())
  return control
}
function contextOf(wrapper: VueWrapper) {
  const submit = wrapper.emitted('submit')!
  expect(submit[0][0]).toBe('submit')
  return (submit[0][1] as { a2ui: { action: { context: Record<string, string> } } }).a2ui.action.context
}

describe('typed A2UI Agent inputs', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date(2026, 0, 15, 14))
  })
  afterEach(() => vi.useRealTimers())

  it('picks a month without text input or silently defaulting to this month', async () => {
    const wrapper = render(form([{ key: 'period', kind: 'month', min: '2025-05', max: '2026-09' }]))
    expect(wrapper.findAll('input')).toHaveLength(0)
    expect(button(wrapper, '2026 年 10 月').element.disabled).toBe(true)
    await button(wrapper, '查询').trigger('click')
    expect(wrapper.emitted('submit')).toBeUndefined()
    expect(wrapper.get('[role=alert]').text()).toContain('选择')
    await button(wrapper, '上一年').trigger('click')
    expect(button(wrapper, '上一年').element.disabled).toBe(true)
    await button(wrapper, '2025 年 6 月').trigger('click')
    expect(wrapper.get('[role=status]').text()).toContain('2025 年 6 月')
    await button(wrapper, '查询').trigger('click')
    expect(contextOf(wrapper)).toEqual({ period: '2025-06' })
    const result = { action: 'submit', values: wrapper.emitted('submit')![0][1] as Record<string, unknown> }
    await wrapper.setProps({ state: 'resolved', result })
    expect(wrapper.get('[role=status]').text()).toBe('已选择 · 2025 年 6 月')
    await wrapper.setProps({ state: 'cancelled', result })
    expect(wrapper.text()).toBe('已取消')
    await wrapper.setProps({ state: 'failed', retryable: false, result })
    expect(wrapper.text()).not.toContain('2025')
  })

  it('offers year, quarter, date and familiar shortcuts across a year boundary', async () => {
    const wrapper = render(form([
      { key: 'y', kind: 'year' }, { key: 'q', kind: 'quarter' },
      { key: 'd', kind: 'date' }, { key: 'ym', kind: 'yearOrMonth' },
    ]))
    await button(wrapper, '去年 2025 年').trigger('click')
    await button(wrapper, '上季度 2025 年第 4 季度').trigger('click')
    await wrapper.get('input[type=date]').setValue('2024-02-29')
    await button(wrapper, '选择 2026 全年').trigger('click')
    await button(wrapper, '查询').trigger('click')
    expect(contextOf(wrapper)).toEqual({ y: '2025', q: '2025-Q4', d: '2024-02-29', ym: '2026' })
  })

  it('keeps the original end date for correction and blocks inverted ranges', async () => {
    const wrapper = render(form([
      { key: 'start', kind: 'month', rangeEndKey: 'end' }, { key: 'end', kind: 'month' },
    ], { start: '2025-03', end: '2025-04' }))
    await wrapper.get('button[aria-expanded=false]').trigger('click')
    await button(wrapper, '2025 年 5 月').trigger('click')
    await button(wrapper, '查询').trigger('click')
    expect(wrapper.get('[role=alert]').text()).toContain('不能早于')
    expect(wrapper.emitted('submit')).toBeUndefined()
    expect(button(wrapper, '2025 年 3 月').element.disabled).toBe(true)
    await button(wrapper, '2025 年 6 月').trigger('click')
    await button(wrapper, '查询').trigger('click')
    expect(contextOf(wrapper)).toEqual({ start: '2025-05', end: '2025-06' })
    const result = { action: 'submit', values: wrapper.emitted('submit')![0][1] as Record<string, unknown> }
    await wrapper.setProps({ state: 'resolved', result })
    expect(wrapper.text()).toBe('已选择 · 2025 年 5 月 至 2025 年 6 月')
  })

  it('uses only opaque handles from the pinned candidates across searches and branches', async () => {
    const wrapper = render(form([{ key: 'people', kind: 'multiSelect', minItems: 2, maxItems: 2, options: [
      { label: '设备', group: '东区 / 甲部', value: 'f7ff10212a32' },
      { label: '设备', group: '西区 / 乙部', value: '101f16debbb1' },
      { label: '车间', group: '西区 / 乙部', value: '26018adfc622' },
    ] }]))
    expect(wrapper.html()).not.toContain('f7ff10212a32')
    await button(wrapper, '东区 1 ›').trigger('click')
    await button(wrapper, '甲部 1 ›').trigger('click')
    await button(wrapper, '设备').trigger('click')
    await button(wrapper, '查询').trigger('click')
    expect(wrapper.get('[role=alert]').text()).toContain('至少选择 2 项')
    await wrapper.get('input[type=search]').setValue('模板')
    expect(wrapper.text()).toContain('没有匹配项')
    await wrapper.get('input[type=search]').setValue('西区')
    const west = wrapper.findAll('button').find(b => b.text().startsWith('设备') && b.text().includes('乙部'))
    await west!.trigger('click')
    expect(wrapper.findAll('button').find(b => b.text().startsWith('车间'))!.element.disabled).toBe(true)
    await button(wrapper, '查询').trigger('click')
    const context = contextOf(wrapper)
    expect(context).toEqual({ people: JSON.stringify(['f7ff10212a32', '101f16debbb1']) })
    const result = { action: 'submit', values: wrapper.emitted('submit')![0][1] as Record<string, unknown> }
    await wrapper.setProps({ state: 'resolved', result })
    expect(wrapper.text()).toBe('已选择 · 东区 / 甲部 / 设备、西区 / 乙部 / 设备')
    expect(wrapper.html()).not.toContain('f7ff10212a32')
  })

  it('drops stale values in dependent and optional fields and preserves false', async () => {
    const wrapper = render(form([
      { key: 'enabled', kind: 'boolean' },
      { key: 'scope', kind: 'select', options: [{ value: 'option01', label: '办公区' }] },
      { key: 'detail', kind: 'text', visibleWhen: { key: 'enabled', value: 'true' } },
      { key: 'memo', kind: 'text', visibleWhen: { key: 'scope', value: 'option01' }, required: false },
    ]))
    expect(wrapper.findAll('input')).toHaveLength(0)
    await button(wrapper, '是').trigger('click')
    await wrapper.get('input').setValue('不应提交旧值')
    await button(wrapper, '否').trigger('click')
    await button(wrapper, '办公区').trigger('click')
    expect(wrapper.get('input').element.value).toBe('')
    await button(wrapper, '查询').trigger('click')
    expect(contextOf(wrapper)).toEqual({ enabled: 'false', scope: 'option01', detail: '', memo: '' })
  })

  it('clears stale selections on a replaced candidate list even when a handle was reused', async () => {
    const request = (label: string) => form([{ key: 'team', kind: 'select', options: [{ value: 'alpha', label }] }])
    const wrapper = render(request('原选项'))
    await button(wrapper, '原选项').trigger('click')
    await wrapper.setProps({ request: request('替换后') })
    expect(button(wrapper, '替换后').attributes('aria-pressed')).toBe('false')
    await button(wrapper, '查询').trigger('click')
    expect(wrapper.emitted('submit')).toBeUndefined()
  })

  it('never reprints user text, wire codes or a forged period on a resolved card', async () => {
    const ui = form([
      { key: 'period', kind: 'month' }, { key: 'note', kind: 'text' },
      { key: 'mode', kind: 'select', options: [{ label: '甲类', value: 'choice_1' }] },
    ])
    const receipt = (period: string) => ({ action: 'submit', values: { a2ui: { version: '1.0', action: {
      name: 'submit', surfaceId: ui.interactionId, sourceComponentId: 'go', context: { period, note: '内部备注', mode: 'choice_1' },
    } } } })
    const wrapper = render(ui)
    await wrapper.setProps({ state: 'resolved', result: receipt('2025-03') })
    expect(wrapper.text()).toBe('已选择 · 2025 年 3 月、甲类')
    await wrapper.setProps({ result: receipt('2025-13') })
    expect(wrapper.text()).toBe('已提交')
  })

  it('restores a failed attempt with its selection without echoing it in a receipt', async () => {
    const ui = form([{ key: 'team', kind: 'select', options: [{ value: 'alpha', label: '甲组' }] }])
    const wrapper = render(ui)
    await button(wrapper, '甲组').trigger('click')
    await button(wrapper, '查询').trigger('click')
    const result = { action: 'submit', values: wrapper.emitted('submit')![0][1] as Record<string, unknown> }
    await wrapper.setProps({ state: 'submitting', result })
    expect(wrapper.findAll('button')).toHaveLength(0)
    await wrapper.setProps({ state: 'failed', retryable: true })
    expect(button(wrapper, '甲组').attributes('aria-pressed')).toBe('true')
    await wrapper.setProps({ state: 'resolved' })
    expect(wrapper.text()).not.toContain('alpha')
    expect(wrapper.findAll('button')).toHaveLength(0)
  })

  it('rejects malformed dates, foreign controls, invalid constraints and stale handles', async () => {
    const bad: InputHint[] = [
      { key: 'q', kind: 'month', min: '2025-13' },
      { key: 'q', kind: 'date', max: '2025-02-29' },
      { key: 'q', kind: 'quarter', rangeEndKey: 'secret' },
      { key: 'q', kind: 'select', options: [{ value: 'a', label: '甲' }, { value: 'a', label: '乙' }] },
      { key: 'q', kind: 'select', options: [{ value: 'a', label: '甲' }], visibleWhen: { key: 'q', value: 'a' } },
      { key: 'q', kind: 'multiSelect', minItems: 2, maxItems: 1, options: [{ value: 'a', label: '甲' }] },
    ]
    for (const hint of bad) expect(parseSurface(form([hint]))).toBeNull()
    const wrapper = render(form([{ key: 'team', kind: 'select', options: [{ value: 'ref', label: '甲' }] }], { team: 'tampered' }))
    expect(wrapper.text()).not.toContain('tampered')
    expect(wrapper.findAll('button')).toHaveLength(1)
    await button(wrapper, '取消').trigger('click')
    expect(wrapper.emitted('cancel')).toEqual([[]])
  })
})
