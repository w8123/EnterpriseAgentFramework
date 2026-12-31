import { describe, expect, it } from 'vitest'
import { applySurfaceDelta, parseSurface, surfaceSubmission } from '../renderers/a2ui'
import { conversationReducer, initialConversationState } from '../core/conversationReducer'
import { mount } from '@vue/test-utils'
import type { UiRequestV1 } from '../core/conversationTypes'
import UnifiedInteractionRenderer from './UnifiedInteractionRenderer.vue'
import ConversationMessageItem from './ConversationMessageItem.vue'

const surfaceId = 'aui_0123456789abcdef0123456789abcdef'
const catalogId = 'https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json'
const title = '核对选择'
const root = { id: 'root', component: 'Card', child: 'body' }
const heading = { id: 'heading', component: 'Text', text: title }
const label = { id: 'label', component: 'Text', text: '继续' }
const cancelLabel = { id: 'cancelLabel', component: 'Text', text: '取消' }
const value = { '@path': '/values/name' }
const entry = { id: 'entry', component: 'TextField', value, label: '名称' }
const button = { id: 'ok', component: 'Button', child: 'label', variant: 'primary',
  action: { event: { name: 'submit', context: { name: value } } } }
const cancel = { id: 'cancel', component: 'Button', child: 'cancelLabel', variant: 'borderless',
  action: { event: { name: 'cancel', context: {} } } }
const column = { id: 'body', component: 'Column', children: ['heading', 'entry', 'buttons'] }
const row = { id: 'buttons', component: 'Row', children: ['ok', 'cancel'] }
const form = [root, heading, column, entry, row, button, label, cancel, cancelLabel]

function request(components: object[], input = true, updates: object[] = []): UiRequestV1 {
  return {
    component: 'a2ui', schemaVersion: '1.0', title, message: title,
    type: input ? 'AGENT_INPUT' : 'AGENT_DISPLAY', interactionId: surfaceId, behavior: { blocking: input },
    extension: { a2ui: { messages: [
      { version: '1.0', createSurface: { surfaceId, catalogId, components, dataModel: { values: { name: '预填' } } } },
      ...updates.map(message => ({ version: '1.0', ...message })),
    ] } },
  }
}

describe('A2UI Basic Catalog surfaces', () => {
  it('renders one prompt across history, header, fallback and component text, returns the edited value as an action', async () => {
    const ui = request(form)
    const wrapper = mount(ConversationMessageItem, { props: { message: {
      id: 'assistant', role: 'assistant', status: 'completed', createdAt: '',
      blocks: [
        { id: 'a', type: 'text', text: title },
        { id: 'b', type: 'interaction', request: ui, state: 'waiting' },
      ],
    } } })
    expect(wrapper.text().split(title)).toHaveLength(2)
    const field = wrapper.get('input')
    expect(field.element.value).toEqual('预填')
    const submit = wrapper.get('button.is-primary')
    await field.setValue('   ')
    await submit.trigger('click')
    expect(field.attributes('aria-invalid')).toBe('true')
    expect(wrapper.emitted('interaction-submit')).toBeUndefined()
    await field.setValue('新名称')
    await submit.trigger('click')
    expect(wrapper.emitted('interaction-submit')).toEqual([[surfaceId, 'submit', {
      a2ui: { version: '1.0', action: {
        name: 'submit', surfaceId, sourceComponentId: 'ok', timestamp: expect.any(String), context: { name: '新名称' },
      } },
    }]])
    expect(JSON.stringify(ui)).not.toContain('新名称')
  })

  it('uses only confirmed labels and replaces the entire prompt with a receipt', async () => {
    const ui = request([root, { ...column, children: ['ok', 'cancel'] }, {
      ...button, action: { event: { name: 'submit', context: { choiceRef: 'choice-A' } } },
    }, label, cancel, cancelLabel])
    ui.message = '请先选择一项'
    ui.missing = ['item']
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request: ui } })
    await wrapper.get('button.is-primary').trigger('click')
    await wrapper.get('button.is-borderless').trigger('click')
    expect(wrapper.emitted('submit')).toEqual([
      ['submit', { a2ui: { version: '1.0', action: {
        name: 'submit', surfaceId, sourceComponentId: 'ok', timestamp: expect.any(String), context: { choiceRef: 'choice-A' },
      } } }],
      ['cancel', { a2ui: { version: '1.0', action: {
        name: 'cancel', surfaceId, sourceComponentId: 'cancel', timestamp: expect.any(String), context: {},
      } } }],
    ])
    const result = { action: 'submit', values: wrapper.emitted('submit')![0][1] as Record<string, unknown> }
    await wrapper.setProps({ state: 'submitting', result })
    expect(wrapper.text()).toBe('提交中…')
    expect(wrapper.find('button,input').exists()).toBe(false)
    await wrapper.setProps({ state: 'failed', retryable: true })
    expect(wrapper.text()).not.toContain('已选择')
    expect(wrapper.findAll('button').map(button => button.element.disabled)).toEqual([false, false])
    await wrapper.setProps({ state: 'resolved' })
    expect(wrapper.find('button,input,[data-surface-id],header').exists()).toBe(false)
    expect(wrapper.get('[role="status"]').text()).toBe('已选择 · 继续')
    expect(wrapper.text()).toBe('已选择 · 继续')
    expect(wrapper.html()).not.toContain('choice-A')
    await wrapper.setProps({ result: { action: 'submit', values: {
      a2ui: { version: '1.0', action: { name: 'submit', surfaceId, sourceComponentId: 'ok', context: { choiceRef: 'forged' } } },
    } } })
    expect(wrapper.text()).toBe('已提交')
    await wrapper.setProps({ state: 'cancelled', result })
    expect(wrapper.text()).toBe('已取消')
    expect(wrapper.find('button').exists()).toBe(false)
  })

  it('keeps edits on retry and only shows a field count after a successful submission', async () => {
    const ui = request(form)
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request: ui } })
    await wrapper.get('input').setValue('第一次输入')
    await wrapper.get('button.is-primary').trigger('click')
    const result = { action: 'submit', values: wrapper.emitted('submit')![0][1] as Record<string, unknown> }
    await wrapper.setProps({ state: 'submitting', result })
    expect(wrapper.text()).toBe('提交中…')
    expect(wrapper.find('input,button').exists()).toBe(false)
    await wrapper.setProps({ state: 'failed', request: request(form), errorMessage: '请修正名称', retryable: true })
    expect(wrapper.get('[role="alert"]').text()).toBe('请修正名称')
    expect(wrapper.get('input').element.value).toBe('第一次输入')
    expect(wrapper.findAll('button').map(button => button.element.disabled)).toEqual([false, false])
    await wrapper.get('input').setValue('修正后的输入')
    await wrapper.get('button.is-primary').trigger('click')
    const corrected = { action: 'submit', values: wrapper.emitted('submit')![1][1] as Record<string, unknown> }
    expect(corrected.values).toMatchObject({ a2ui: { action: { context: { name: '修正后的输入' } } } })
    await wrapper.setProps({ state: 'resolved', result: corrected })
    expect(wrapper.text()).toBe('已填写 · 1 项')
    expect(wrapper.find('input,button,[role="alert"]').exists()).toBe(false)
    expect(wrapper.html()).not.toContain('修正后的输入')
    expect(wrapper.html()).not.toContain('预填')
    await wrapper.setProps({ state: 'submitting', result: { action: 'cancel' } })
    expect(wrapper.text()).toBe('正在取消…')
    await wrapper.setProps({ state: 'cancelled' })
    expect(wrapper.text()).toBe('已取消')
    expect(wrapper.find('input,button').exists()).toBe(false)
  })

  it('restores failed input only for its own surface and never reopens terminal entries', async () => {
    const submission = (id: string) => ({ action: 'submit', values: { a2ui: {
      version: '1.0', action: { name: 'submit', surfaceId: id, sourceComponentId: 'ok', context: { name: '用户输入' } },
    } } })
    const ui = request(form)
    const wrapper = mount(UnifiedInteractionRenderer, { props: {
      request: ui, state: 'failed', retryable: true, result: submission(surfaceId),
    } })
    expect(wrapper.get('input').element.value).toBe('用户输入')
    await wrapper.setProps({ state: 'expired' })
    expect(wrapper.text()).toBe('已过期')
    expect(wrapper.find('button,input').exists()).toBe(false)
    await wrapper.setProps({ state: 'failed', retryable: false, errorMessage: '本次输入已失效' })
    expect(wrapper.text()).toBe('本次输入已失效')
    expect(wrapper.find('button,input').exists()).toBe(false)
    await wrapper.setProps({ state: 'failed', retryable: true, result: submission('other') })
    expect(wrapper.get('input').element.value).toBe('预填')
    await wrapper.setProps({ state: 'resolved', result: undefined })
    expect(wrapper.text()).toBe('已提交')
    expect(wrapper.find('button,input').exists()).toBe(false)
  })

  it('omits the stale prompt when a completed interaction is restored alongside matching assistant text', () => {
    const ui = request(form)
    const wrapper = mount(ConversationMessageItem, { props: { message: {
      id: 'restored', role: 'assistant', status: 'completed', createdAt: '',
      blocks: [
        { id: 'a', type: 'text', text: title },
        { id: 'b', type: 'interaction', request: ui, state: 'cancelled' },
      ],
    } } })
    expect(wrapper.text()).toContain('已取消')
    expect(wrapper.text()).not.toContain(title)
    expect(wrapper.find('button.surface-button,input').exists()).toBe(false)
  })

  it('applies component and data updates to one display, treating strings as plain text and removing a deleted surface', async () => {
    const components = [root, { ...column, children: ['item', 'divider'] }, { id: 'divider', component: 'Divider' },
      { id: 'item', component: 'Text', text: '旧内容' }]
    const ui = request(components, false, [
      { updateComponents: { surfaceId, components: [{ id: 'item', component: 'Text', text: { '@path': '/result/title' } }] } },
      { updateDataModel: { surfaceId, path: '/result', value: { title: '<script>仅文本</script>' } } },
    ])
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request: ui, state: 'resolved' } })
    expect(wrapper.text()).toContain('<script>仅文本</script>')
    expect(wrapper.find('hr').exists()).toBe(true)
    expect(wrapper.find('script,button,input').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('已提交')
    expect(wrapper.text()).not.toContain('旧内容')
    await wrapper.setProps({ request: request(components, false, [{ deleteSurface: { surfaceId } }]) })
    expect(wrapper.find('[data-surface-id]').exists()).toBe(false)
  })

  it.each([
    { ...entry, component: 'Script' },
    { ...entry, value: { '@path': '/values/constructor' } },
    { ...entry, value: { '@path': '/other/name' } },
    { ...entry, component: 'Column', children: ['entry'] },
    { ...entry, onClick: 'unexpected' },
    { ...button, action: { event: { name: 'execute', context: {} } } },
    { ...button, action: { event: { name: 'submit', context: { hidden: { '@path': '/values/hidden' } } } } },
  ])('rejects unsupported input %# without allowing submission or losing cancellation', async bad => {
    const ui = request(form.map(item => item.id === bad.id ? bad : item))
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request: ui } })
    expect(wrapper.text()).toContain(title)
    expect(wrapper.text()).not.toContain('按原始值提交')
    expect(wrapper.findAll('button')).toHaveLength(1)
    await wrapper.get('button').trigger('click')
    expect(wrapper.emitted('cancel')).toEqual([[]])
    expect(wrapper.emitted('submit')).toBeUndefined()
  })

  it('rejects wrong catalog, cross-surface updates, duplicate IDs and write controls in a display', async () => {
    const ui = request(form)
    const { messages } = ui.extension!.a2ui as { messages: { createSurface: { catalogId: string } }[] }
    messages[0].createSurface.catalogId = 'https://invalid.example'
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request: ui } })
    expect(wrapper.find('input').exists()).toBe(false)
    for (const invalid of [
      request(form, true, [{ updateDataModel: { surfaceId: 'other', path: '/', value: {} } }]),
      request([...form, button]),
      request(form, false),
    ]) {
      await wrapper.setProps({ request: invalid })
      expect(wrapper.find('[data-surface-id]').exists()).toBe(false)
    }
    expect(wrapper.find('button').exists()).toBe(false)
    await wrapper.setProps({ request: { ...request(form), behavior: { blocking: false } }, state: 'resolved' })
    expect(wrapper.text()).not.toContain('已提交')
    expect(wrapper.find('button,input').exists()).toBe(false)
  })
})

describe('read continuation', () => {
  it('binds both the selected reference and each visible field to the original event', async () => {
    const option = { ...button, action: { event: { name: 'submit', context: { name: value, choiceRef: 'a' } } } }
    const input = request(form.map(n => n === button ? option : n))
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request: input } })
    await wrapper.get('input').setValue('12')
    await wrapper.get('.is-primary').trigger('click')
    const [action, values] = wrapper.emitted('submit')![0] as [string, Record<string, unknown>]
    expect(action).toBe('submit')
    expect(values).toMatchObject({ a2ui: { action: { name: 'submit', context: { choiceRef: 'a', name: '12' } } } })
    expect(surfaceSubmission(parseSurface(input), { action, values })).toEqual({ choiceLabel: '继续', fields: { name: '12' } })
  })

  it('applies cross-turn updates once, rejects gaps, and closes the prior input without mutating it', () => {
    const input = request(form)
    const display: UiRequestV1 = { ...request([], false), interactionId: 'view_2', extension: {} }
    const delta = { surfaceId, baseRevision: 1, revision: 2, messages: [
      { version: '1.0', updateDataModel: { surfaceId, path: '/read', value: { name: '东区' } } },
      { version: '1.0', updateComponents: { surfaceId, components: [
        { ...column, children: ['item'] }, { id: 'item', component: 'Text', text: { '@path': '/read/name' } },
      ] } },
    ] }
    const updated = applySurfaceDelta(input, delta, display)
    expect(updated && updated !== 'deleted' && parseSurface(updated)).toMatchObject({
      id: surfaceId, content: { children: [{ component: 'Text', text: '东区' }] },
    })
    for (const invalid of [{ ...delta, baseRevision: 0 }, { ...delta, revision: 4 }, { ...delta, surfaceId: 'other' }]) {
      expect(applySurfaceDelta(input, invalid, display)).toBeUndefined()
    }
    const remove = { ...delta, messages: [{ version: '1.0', deleteSurface: { surfaceId } }] }
    expect(applySurfaceDelta(input, remove)).toBe('deleted')
    const initial = conversationReducer(initialConversationState('s'), { type: 'add_interaction', request: input })
    const snapshot = JSON.stringify(initial)
    const reply = { ...display, extension: { surfaceDelta: delta } }
    const next = conversationReducer(initial, { type: 'start_assistant_message', id: 'new' })
    const once = conversationReducer(next, { type: 'add_interaction', request: reply, state: 'resolved' })
    const done = conversationReducer(once, { type: 'complete_turn', uiRequest: reply })
    const blocks = done.messages.flatMap(m => m.blocks).filter(b => b.type === 'interaction')
    expect(blocks).toHaveLength(2)
    expect(blocks[0].state).toBe('resolved')
    expect(blocks[1].request.extension?.surfaceRevision).toBe(2)
    expect(JSON.stringify(initial)).toBe(snapshot)
    const stale = conversationReducer(done, { type: 'add_interaction', state: 'resolved',
      request: { ...reply, interactionId: 'late', extension: { surfaceDelta: { ...delta, revision: 1 } } } })
    expect(stale.messages.flatMap(m => m.blocks).filter(b => b.type === 'interaction')).toHaveLength(2)
    const ended = conversationReducer(initial, { type: 'complete_turn', metadata: { surfaceDelta: remove } })
    expect(ended.messages[0].blocks[0]).toMatchObject({ state: 'cancelled' })
  })
})

it('lets the input method consume Enter before the surface handles normal keys', () => {
  const w = mount(UnifiedInteractionRenderer, { props: { request: request(form) } })
  const field = w.get('input')
  const enter = (isComposing: boolean) => new KeyboardEvent('keydown', { key: 'Enter', cancelable: true, bubbles: true, isComposing })
  expect(field.element.dispatchEvent(enter(true))).toBe(true)
  expect(field.element.dispatchEvent(enter(false))).toBe(false)
  expect(w.emitted('submit')).toBeUndefined()
  w.unmount()
})
