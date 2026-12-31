import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { adaptAgentStreamEvent, expandAgentAdapted } from '../core/adapters/adaptAgentStreamEvent'
import { adaptEmbedEvent, expandEmbedAdapted } from '../core/adapters/adaptEmbedEvent'
import { createEmbedTransport } from '../transports/createEmbedTransport'
import { adaptWorkflowSessionViewToSnapshot } from '../core/adapters/adaptWorkflowSessionView'
import { conversationReducer, initialConversationState } from '../core/conversationReducer'
import { createConversationController } from '../core/createConversationController'
import { createEvent } from '../core/conversationEvents'
import type { UiRequestV1 } from '../core/conversationTypes'
import ConversationMessageItem from './ConversationMessageItem.vue'
import UnifiedInteractionRenderer from './UnifiedInteractionRenderer.vue'
import A2uiSurface from './A2uiSurface.vue'

const interactionId = 'wfi_0123456789abcdef0123456789abcdef'
const catalogId = 'https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json'
const title = '核对资料'
const actions = [{ action: 'submit', label: '继续' }, { action: 'cancel', label: '退出' }]
const pending = {
  success: false,
  metadata: { code: 'RUNTIME_GRAPH_INTERACTION_WAITING', interactionId, interactionPending: true },
}
const button = (id: string, text: string, context: object) => [
  { id: id + 'Text', component: 'Text', text },
  { id, component: 'Button', child: id + 'Text', variant: id === 'cancel' ? 'borderless' : id === 'submit' ? 'primary' : 'default',
    action: { event: { name: id === 'cancel' ? 'cancel' : 'submit', context } } },
]

function project(type: string, component: string, children: string[], nodes: object[], dataModel: object): UiRequestV1 {
  const components = [
    { id: 'root', component: 'Card', child: 'body' },
    { id: 'body', component: 'Column', children: ['heading', ...children] },
    { id: 'heading', component: 'Text', variant: 'body', text: title },
    ...nodes,
  ]
  return {
    schemaVersion: '1.0', interactionId, type, component, title, message: '检查后再继续',
    presentation: { mode: 'card_only' }, behavior: { blocking: type !== 'PRESENT_OUTPUT' },
    actions: type === 'PRESENT_OUTPUT' ? [] : actions,
    extension: { interactionType: type, a2ui: { messages: [
      { version: '1.0', createSurface: { surfaceId: interactionId, catalogId, components, dataModel } },
    ] } },
  }
}

function form(): UiRequestV1 {
  const fields = [
    { key: 'name', type: 'string', label: '名称', required: true, placeholder: '请填名称' },
    { key: 'qty', type: 'integer', label: '数量', required: true },
    { key: 'price', type: 'number', label: '价格' },
    { key: 'note', type: 'text', label: '备注' },
  ]
  const controls = fields.map(({ key, label }, i) => ({
    id: 'field' + (i + 1), component: 'TextField', label, value: { '@path': '/values/' + key },
  }))
  const bindings = Object.fromEntries(fields.map(({ key }, i) => [key, controls[i].value]))
  const request = project('COLLECT_INPUT', 'form', [...controls.map(c => c.id), 'submit', 'cancel'], [
    ...controls, ...button('submit', '继续', bindings), ...button('cancel', '退出', {}),
  ], { values: { name: '甲', qty: '0', price: '', note: '' } })
  return { ...request, fields, prefilled: { name: '甲', qty: 0 } }
}

function choice(ref = 'choice2'): UiRequestV1 {
  const request = project('USER_CHOICE', 'choice', ['choice1', 'choice2', 'cancel'], [
    ...button('choice1', '本月', { choiceRef: 'choice1' }), ...button('choice2', '上月', { choiceRef: ref }),
    ...button('cancel', '退出', {}),
  ], {})
  return { ...request, options: [{ label: '本月', value: 0 }, { label: '上月', value: false, route: 'last' }] }
}

function table(): UiRequestV1 {
  const request = project('PRESENT_OUTPUT', 'table', ['tableHead', 'row0'], [
    { id: 'tableHead', component: 'Row', children: ['head0', 'head1'] },
    { id: 'head0', component: 'Text', text: '名称' }, { id: 'head1', component: 'Text', text: '数量' },
    { id: 'row0', component: 'Row', children: ['cell0_0', 'cell0_1'] },
    { id: 'cell0_0', component: 'Text', text: { '@path': '/cell0_0' } },
    { id: 'cell0_1', component: 'Text', text: { '@path': '/cell0_1' } },
  ], { cell0_0: '甲', cell0_1: '0' })
  const schema = { columns: [{ key: 'name', label: '名称' }, { field: 'qty', title: '数量' }] }
  return { ...request, schema, extension: { ...request.extension, renderSchema: schema },
    data: [{ name: '甲', qty: 0, hidden: '不应显示' }], summary: { mode: 'display' } }
}

describe('Workflow projections in the shared conversation renderer', () => {
  it.each(['Agent SSE', 'Embed SSE', 'JSON', 'Workflow restore'])('uses original choice and cancellation events in %s', async source => {
    const payload = { answer: '替代文本', uiRequest: choice() }
    let snapshot = initialConversationState()
    if (source === 'Workflow restore') snapshot = adaptWorkflowSessionViewToSnapshot({ status: 'SUSPENDED', ...payload })
    else if (source === 'JSON') {
      const transport = createEmbedTransport({
        apiBase: '/embed', preferStream: false, tokenProvider: () => 'token',
        getSessionId: () => 'session', setSessionId: () => {},
        fetchImpl: async () => Response.json({ code: 200, data: payload }),
      })
      const controller = createConversationController({ transport })
      await controller.send('选择')
      snapshot = controller.getState()
      controller.dispose()
    } else {
      const events = source === 'Agent SSE' ? expandAgentAdapted(adaptAgentStreamEvent('execution.completed', { ...payload, ...pending }))
        : expandEmbedAdapted(adaptEmbedEvent('message.completed', payload))
      for (const event of events) snapshot = conversationReducer(snapshot, { type: 'apply_event', event })
    }
    expect(snapshot.turnStatus).toBe('waiting')
    const wrapper = mount(ConversationMessageItem, { props: { message: snapshot.messages.find(message => message.role === 'assistant')! } })
    expect(wrapper.findAll('[data-surface-id]')).toHaveLength(1)
    expect(wrapper.text()).not.toContain(payload.answer)
    expect(wrapper.text().split(title)).toHaveLength(2)
    const buttons = wrapper.findAll('.surface-button')
    expect(buttons.map(button => button.text())).toEqual(['本月', '上月', '退出'])
    await buttons[1].trigger('click')
    expect(buttons[1].attributes('aria-pressed')).toBe('true')
    await buttons[0].trigger('click')
    expect(wrapper.emitted('interaction-submit')).toEqual([
      [interactionId, 'choose', { value: false }], [interactionId, 'choose', { value: 0 }],
    ])
    await buttons[2].trigger('click')
    expect(wrapper.emitted('interaction-cancel')).toEqual([[interactionId]])
  })

  it('only treats a matching pending Workflow request as resumable on an unsuccessful Agent completion', () => {
    const uiRequest = form()
    const types = (request: UiRequestV1, metadata = pending.metadata) =>
      [...expandAgentAdapted(adaptAgentStreamEvent('execution.completed', { success: false, metadata, uiRequest: request }))]
        .map(event => event.type)
    expect(types(uiRequest)).toEqual(['ui.requested', 'turn.waiting'])
    expect(types({ ...uiRequest, extension: { interactionType: uiRequest.type } })).toEqual(['ui.requested', 'turn.waiting'])
    expect(types(uiRequest, { ...pending.metadata, interactionId: 'wrong' })).toEqual(['turn.failed'])
    expect(types(uiRequest, { ...pending.metadata, interactionPending: false })).toEqual(['turn.failed'])
    expect(types(uiRequest, { ...pending.metadata, code: 'MODEL_FAILED' })).toEqual(['turn.failed'])
    expect(types({ ...uiRequest, behavior: { blocking: false } })).toEqual(['turn.failed'])
    expect(types(table())).toEqual(['turn.failed'])
  })

  it('honors legacy required, optional, numeric and prefill semantics through retry and remount', async () => {
    const request = form()
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request } })
    const card = wrapper.get('form[data-surface-id]')
    const [name, qty, price, note] = card.findAll('input')
    expect(name.element.value).toBe('甲')
    expect(name.attributes('placeholder')).toBe('请填名称')
    expect(qty.element.value).toBe('0')
    expect(qty.attributes('step')).toBe('1')
    expect(price.element.required).toBe(false)
    expect(note.element.required).toBe(false)
    expect(card.get('[type=submit]').text()).toBe('继续')
    await name.setValue(' ')
    await card.trigger('submit')
    expect(name.attributes('aria-invalid')).toBe('true')
    expect(wrapper.get('[role=alert]').text()).toContain('名称')
    await name.setValue('乙')
    await qty.setValue('1.5')
    await card.trigger('submit')
    expect(wrapper.get('[role=alert]').text()).toContain('整数')
    expect(wrapper.emitted('submit')).toBeUndefined()
    await qty.setValue('3')
    await card.trigger('submit')
    const values = { name: '乙', qty: 3, price: null, note: '' }
    expect(wrapper.emitted('submit')).toEqual([['submit', values]])
    expect(wrapper.emitted('action')).toBeUndefined()
    expect(request.prefilled).toEqual({ name: '甲', qty: 0 })
    const result = { action: 'submit', values }
    await wrapper.setProps({ state: 'submitting', result })
    expect(wrapper.text()).toBe('提交中…')
    expect(wrapper.find('input,button').exists()).toBe(false)
    await wrapper.setProps({ request: form(), state: 'failed', errorMessage: '请修正内容', retryable: true })
    expect(card.get('input').element.value).toBe('乙')
    expect(card.get('input').element.disabled).toBe(false)
    await card.findAll('input')[2].setValue('2.5')
    await card.trigger('submit')
    expect(wrapper.emitted('submit')?.[1]).toEqual(['submit', { ...values, price: 2.5 }])
    await card.get('button.is-borderless').trigger('click')
    expect(wrapper.emitted('cancel')).toEqual([[]])
    await wrapper.setProps({ state: 'resolved', result })
    expect(wrapper.text()).toBe('已填写 · 2 项')
    expect(wrapper.find('form,button,input,header').exists()).toBe(false)
    const restored = mount(UnifiedInteractionRenderer, { props: { request, state: 'failed', result, retryable: true } })
    expect(restored.get('input').element.value).toBe('乙')
    await restored.setProps({ state: 'expired' })
    expect(restored.emitted('submit')).toBeUndefined()
    expect(restored.text()).toBe('已过期')
    expect(restored.find('form,button,input').exists()).toBe(false)
  })

  it('replaces the complete choice prompt and buttons with a validated receipt', async () => {
    const result = { action: 'choose', values: { value: false } }
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request: choice(), state: 'resolved', result } })
    expect(wrapper.text()).toBe('已选择 · 上月')
    expect(wrapper.find('form,button,input,header').exists()).toBe(false)
    await wrapper.setProps({ result: { action: 'choose', values: { value: 'unknown' } } })
    expect(wrapper.text()).toBe('已提交')
    await wrapper.setProps({ state: 'cancelled' })
    expect(wrapper.text()).toBe('已取消')
  })

  it('reopens only the submitted step on same-id Workflow validation failure and sends no false receipt', async () => {
    const sessionId = 's1'
    const events: string[] = []
    let submits = 0
    const controller = createConversationController({
      initialSessionId: sessionId,
      onPublicEvent: event => events.push(event.type),
      transport: {
        kind: 'agent-debug',
        capabilities: { eventStreaming: true, tokenStreaming: false, abort: false, restore: false, structuredInitialInput: false, pageActions: false },
        async *startTurn() {
          yield* expandAgentAdapted(adaptAgentStreamEvent('execution.completed', { ...pending, sessionId, uiRequest: form() }))
        },
        async *resumeInteraction() {
          if (++submits === 1) {
            yield createEvent('ui.requested', { uiRequest: form() }, { sessionId })
            yield createEvent('turn.waiting', { uiRequest: form(), metadata: { ...pending.metadata, validationErrors: ['invalid'] } }, { sessionId })
          } else yield createEvent('turn.completed', { answer: '完成' }, { sessionId })
        },
        dispose() {},
      },
    })
    await controller.send('填写')
    await controller.submitInteraction(interactionId, 'submit', { name: '乙', qty: 2 })
    expect(controller.getState().messages).toHaveLength(2)
    const message = controller.getState().messages[1]
    expect(message.blocks[0]).toMatchObject({ type: 'interaction', state: 'failed', retryable: true })
    expect(events).not.toContain('interaction.submitted')
    const wrapper = mount(ConversationMessageItem, { props: { message } })
    expect(wrapper.get('input').element.value).toBe('乙')
    await controller.submitInteraction(interactionId, 'submit', { name: '丙', qty: 2 })
    expect(controller.getState().messages[1].blocks[0]).toMatchObject({ state: 'resolved' })
    expect(events.filter(event => event === 'interaction.submitted')).toHaveLength(1)
    await controller.submitInteraction(interactionId, 'submit', { name: '重复提交' })
    expect(submits).toBe(2)
    controller.dispose()
  })

  it('keeps the original workflow request and only the declared columns for a one-row table', () => {
    const request = table()
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request, state: 'resolved' } })
    expect(wrapper.getComponent(A2uiSurface).props('request')).toEqual(request)
    expect(wrapper.get('.reachai-results').findAll('td').map(cell => cell.text())).toEqual(['甲', '0'])
    expect(wrapper.text()).not.toContain('不应显示')
    expect(wrapper.text()).not.toContain('已提交')
    expect(wrapper.find('.reachai-interaction__table').exists()).toBe(false)
  })

  it('renders a detail projection with business values, excluding the display mode marker', () => {
    const request = project('PRESENT_OUTPUT', 'detail', ['row0'], [
      { id: 'row0', component: 'Text', text: { '@path': '/row0' } },
    ], { row0: '名称　甲\n有效　false' })
    request.summary = { mode: 'display' }
    request.data = { 名称: '甲', 有效: false }
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request } })
    expect(wrapper.get('.surface-text').text()).toBe('名称　甲\n有效　false')
    expect(wrapper.text()).not.toContain('display')
  })

  it('retains every row of the original table and avoids mounting a host view on inconsistent data', () => {
    const request = table()
    request.data = [{ name: '甲', qty: 0 }, { name: '乙', qty: 5 }]
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request } })
    expect(wrapper.find('[data-surface-id]').exists()).toBe(false)
    expect(wrapper.findAll('.reachai-interaction__table td').map(cell => cell.text())).toEqual(['甲', '0', '乙', '5'])
  })

  it('falls back to the full legacy controls on unsafe or incompatible projections', async () => {
    const request = form()
    const broken = JSON.parse(JSON.stringify(request).replace(catalogId, 'https://example.org/forged'))
    for (const invalid of [
      broken, { ...request, interactionId: 'other' }, { ...request, type: 'REVIEW_EDIT' },
      { ...request, prefilled: { name: '已更新', qty: 0 } },
      { ...request, extension: { ...request.extension, rendererKey: 'host' } },
      { ...request, actions: [{ action: 'submit', label: '继续' }] },
      { ...request, fields: request.fields?.map(field => ({ ...field, type: 'file' })) },
    ]) {
      const wrapper = mount(UnifiedInteractionRenderer, { props: { request: invalid } })
      expect(wrapper.find('[data-surface-id]').exists()).toBe(false)
      expect(wrapper.findAll('.reachai-interaction__field')).toHaveLength(4)
    }
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request: choice('choice1') } })
    expect(wrapper.findAll('[type=radio]')).toHaveLength(2)
    await wrapper.setProps({ request: { ...choice(), component: 'multi_select' } })
    expect(wrapper.findAll('[type=checkbox]')).toHaveLength(2)
    await wrapper.setProps({ request: { ...request, type: 'CONFIRM_ACTION', component: 'confirm' } })
    expect(wrapper.get('.reachai-interaction__confirm').text()).toContain('拒绝')
    expect(wrapper.find('[data-surface-id]').exists()).toBe(false)
  })
})

it('shares controlled fields on review while keeping file data and workflow keys outside the catalog', async () => {
  const fields = [
    { key: 'enabled', type: 'boolean', label: '启用' }, { key: 'day', type: 'date', label: '日期' },
    { key: 'areas', type: 'multi_select', label: '区域', options: [{ label: '北', value: 'N' }, { label: '南', value: 'S' }] },
    { key: 'doc', type: 'file', label: '附件' },
  ]
  const { boundForm } = await import('../renderers/boundCatalog')
  const snapshot = boundForm('review', fields, { doc: 'private-file', areas: ['S'] })
  expect(JSON.stringify(snapshot)).not.toContain('private-file')
  expect(snapshot.createSurface.dataModel.values.field2).toEqual(['option1'])
  const wrapper = mount(UnifiedInteractionRenderer, { props: { request: {
    schemaVersion: '1.0', interactionId: 'review', type: 'REVIEW_EDIT', component: 'form', fields, behavior: { blocking: true },
  } } })
  await wrapper.get('input[type=checkbox]').setValue(true)
  await wrapper.get('input[type=date]').setValue('2026-12-24')
  await wrapper.get('select').setValue(['N','S'])
  expect(wrapper.find('input[type=file]').exists()).toBe(true)
  await wrapper.get('form').trigger('submit')
  expect(wrapper.emitted('submit')?.[0]).toMatchObject(['submit', { enabled: true, day: '2026-12-24', areas: ['N','S'] }])
})

it('keeps visible multiple selections aligned with the payload on prefill, edit and retry', async () => {
  const request: UiRequestV1 = {
    schemaVersion: '1.0', interactionId: 'areas', type: 'REVIEW_EDIT', component: 'form', behavior: { blocking: true },
    fields: [{ key: 'areas', type: 'multi_select', label: '区域', options: [
      { label: '北', value: 'N' }, { label: '南', value: 'S' }, { label: '西', value: 'W' },
    ] }], prefilled: { areas: ['N', 'S'] },
  }
  const wrapper = mount(UnifiedInteractionRenderer, { props: { request } })
  const select = wrapper.get('select')
  const visible = () => Array.from(select.element.options).filter(opt => opt.selected).map(opt => opt.value)
  expect(visible()).toEqual(['N', 'S'])
  await select.setValue(['N', 'W'])
  expect(visible()).toEqual(['N', 'W'])
  await wrapper.get('form').trigger('submit')
  expect(wrapper.emitted('submit')?.[0]).toMatchObject(['submit', { areas: visible() }])
  await wrapper.setProps({ request: { ...request, prefilled: { areas: ['S', 'W'] } } })
  expect(visible()).toEqual(['S', 'W'])
  await wrapper.setProps({ request: { ...request, prefilled: { areas: [] } } })
  expect(visible()).toEqual([])
})
