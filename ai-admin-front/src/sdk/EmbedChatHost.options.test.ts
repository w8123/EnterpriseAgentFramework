import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import EmbedChatHost from './EmbedChatHost.vue'
import { createEafChat } from './eafChat'
import { createEafPageBridge } from './eafPageBridge'

const base = '/gateway/embed'
const selector = '[data-reachai-part="model-selector"]'
const more = '[data-reachai-part="more-button"]'
const skip = '[data-reachai-part="menu-skip-memory"]'
const options = {
  personalMemoryEnabled: true, modelSelectionMode: 'LIMITED', defaultModelInstanceId: 'a',
  models: [{ id: 'a', name: '通用模型' }, { id: 'b', name: '图文模型' }],
}

function response(data: unknown, status = 200) {
  return new Response(JSON.stringify({ code: status, data }), { status })
}

function api(discover: () => Response | Promise<Response>, reply = () => response({ answer: '已完成' })) {
  const messages: Record<string, unknown>[] = []
  const request = vi.fn(async (path: string, init: RequestInit) => {
    if (path.endsWith('/chat/options')) return discover()
    if (path.endsWith('/chat/sessions')) return response({ sessionId: 'session' })
    if (path.endsWith('/context/clear')) return new Response(null, { status: 204 })
    if (/\/messages(\/stream)?$/.test(path)) {
      messages.push(JSON.parse(String(init.body)))
      return reply()
    }
    return new Response(null, { status: 404 })
  })
  vi.stubGlobal('fetch', request)
  return { messages, request }
}

function mountHost(tokenProvider: () => string | { token: string; expiresIn: number } = () => 'employee', preferStream = false) {
  return mount(EmbedChatHost, { props: {
    apiBase: base, tokenProvider, preferStream, memoryPanel: false, aiToolPanel: false,
    bridge: createEafPageBridge({ route: '/' }),
  } })
}

describe('Published conversation options', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('offers the one-turn memory option in the shell menu before session creation, independently of the memory panel', async () => {
    const { request } = api(() => response(options))
    const root = document.createElement('div')
    document.body.appendChild(root)
    const chat = await createEafChat({
      mount: root, agentId: 'agent', tokenProvider: () => 'employee',
      memories: false, aiTools: false, shortcuts: false, initialOpen: true,
    })
    try {
      await flushPromises()
      expect(request.mock.calls.map(([url]) => url)).toEqual(['/api/embed/chat/options'])
      expect(request.mock.calls[0][1]).toMatchObject({ method: 'GET', headers: { Authorization: 'Bearer employee' }, cache: 'no-store' })
      expect(chat.sessionId).toBeNull()
      expect(root.querySelector('[data-reachai-part="composer"]')?.textContent).not.toContain('不用个人记忆')
      const trigger = root.querySelector<HTMLButtonElement>(more)!
      expect(trigger.hidden).toBe(false)
      trigger.click()
      await flushPromises()
      const item = root.querySelector<HTMLButtonElement>(skip)!
      expect(item.getAttribute('aria-checked')).toBe('false')
      expect(document.activeElement).toBe(item)
      expect(root.querySelector('[data-reachai-part="menu-memories"]')).toBeNull()
      item.click()
      await flushPromises()
      expect(document.activeElement).toBe(trigger)
      expect(root.querySelector('[data-reachai-part="skip-memory-active"]')).toBeTruthy()
    } finally {
      chat.destroy()
      root.remove()
    }
  })

  it.each(['fixed', 'not-found', 'invalid', 'unavailable'])('keeps model selection hidden with %s and allows ordinary questions', async mode => {
    const { messages } = api(() => {
      if (mode === 'unavailable') throw new TypeError('offline')
      if (mode === 'invalid') return new Response('<html/>')
      if (mode === 'not-found') return new Response(null, { status: 404 })
      return response({ ...options, modelSelectionMode: 'FIXED', personalMemoryEnabled: false })
    })
    const host = mountHost()
    await flushPromises()
    expect(host.find(selector).exists()).toBe(false)
    expect(host.find(more).exists()).toBe(false)
    await host.vm.sendMessage('新问题')
    if (mode !== 'fixed') expect(host.text()).toContain('助手选项暂不可用')
    expect(messages[0]).not.toHaveProperty('modelInstanceId')
    expect(host.find(more).exists()).toBe(true)
    host.unmount()
  })

  it('persists a selection only in the current session, retries with original turn settings, resets on clear', async () => {
    let failed = false
    const { messages } = api(() => response(options), () => {
      if (failed) return response({ sessionId: 'session', answer: '完成' })
      failed = true
      return new Response(null, { status: 400 })
    })
    const host = mountHost()
    await flushPromises()
    const select = host.get<HTMLSelectElement>(selector)
    expect(select.element.value).toBe('a')
    await select.setValue('b')
    await host.get(more).trigger('click')
    await host.get(skip).trigger('click')
    const view = host.getComponent({ name: 'ConversationView' })
    view.vm.$emit('send', '问题')
    await flushPromises()
    await select.setValue('a')
    view.vm.$emit('retry')
    await flushPromises()
    await host.vm.sendMessage('下一轮')
    expect(messages.map(m => [m.message, m.modelInstanceId, m.skipMemory])).toEqual([
      ['问题', 'b', true], ['问题', 'b', true], ['下一轮', 'a', undefined],
    ])
    await select.setValue('b')
    await host.vm.sendMessage('继续')
    await host.vm.sendMessage('沿用')
    expect(messages.slice(-2).map(m => m.modelInstanceId)).toEqual(['b', 'b'])
    await host.vm.clearContext()
    expect(select.element.value).toBe('a')
    host.unmount()
  })

  it('requires an explicit selection when the default is missing, even after refreshing an empty list', async () => {
    let available = false
    const { messages } = api(() => response({
      ...options, defaultModelInstanceId: null, models: available ? options.models : [],
    }))
    const host = mountHost()
    await flushPromises()
    expect(host.text()).toContain('没有可用模型')
    await expect(host.vm.sendMessage('问题')).rejects.toThrow('没有可用模型')
    available = true
    await host.get('[role="status"] button').trigger('click')
    await flushPromises()
    expect(host.get<HTMLSelectElement>(selector).element.value).toBe('')
    expect(host.get<HTMLTextAreaElement>('textarea').element.disabled).toBe(true)
    await expect(host.vm.sendMessage('问题')).rejects.toThrow('选择可用模型')
    expect(messages).toHaveLength(0)
    await host.get(selector).setValue('b')
    await host.vm.sendMessage('明示选择')
    expect(messages[0].modelInstanceId).toBe('b')
    host.unmount()
  })

  it('holds a draft on token renewal when the requested model has been withdrawn', async () => {
    let old = true
    const { messages, request } = api(() => response(old ? options : { ...options, models: [options.models[0]] }))
    const host = mountHost(() => old ? { token: 'old', expiresIn: 10 } : { token: 'renewed', expiresIn: 360 })
    await flushPromises()
    await host.get(selector).setValue('b')
    old = false
    host.getComponent({ name: 'ConversationView' }).vm.$emit('send', '原问题')
    await flushPromises()
    expect(request.mock.calls.map(([, init]) => new Headers(init.headers).get('Authorization'))).toEqual([
      'Bearer old', 'Bearer renewed',
    ])
    expect(host.text()).toContain('可用模型已变化')
    expect(host.get<HTMLTextAreaElement>('textarea').element.value).toBe('原问题')
    expect(messages).toHaveLength(0)
    expect(host.get<HTMLSelectElement>(selector).element.value).toBe('a')
    host.unmount()
  })

  it('navigates the checkbox and clear action with the keyboard and restores trigger focus', async () => {
    api(() => response(options))
    const host = mount(EmbedChatHost, { attachTo: document.body, props: {
      apiBase: base, tokenProvider: () => 'employee', preferStream: false,
      bridge: createEafPageBridge({ route: '/' }), memoryPanel: false, aiToolPanel: false,
    } })
    await host.vm.sendMessage('问题')
    await host.get(more).trigger('click')
    await flushPromises()
    const menu = host.get('[role="menu"]')
    expect(document.activeElement).toBe(host.get(skip).element)
    await menu.trigger('keydown', { key: 'End' })
    expect(document.activeElement).toBe(host.get('[data-reachai-part="menu-clear-context"]').element)
    await menu.trigger('keydown', { key: 'ArrowDown' })
    expect(document.activeElement).toBe(host.get(skip).element)
    await menu.trigger('keydown', { key: 'Escape' })
    await flushPromises()
    expect(document.activeElement).toBe(host.get(more).element)
    host.unmount()
  })

  it('supports all-model selection for read-only hosted agents without exposing memory controls', async () => {
    const { messages } = api(() => response({
      ...options, modelSelectionMode: 'ALL', models: [...options.models, { id: 'a', name: '重复' }, { id: '', name: '无效' }],
    }))
    const host = mountHost(() => 'hosted.employee')
    await flushPromises()
    expect(host.find(more).exists()).toBe(false)
    expect(host.findAll('option')).toHaveLength(2)
    await host.get(selector).setValue('b')
    await host.vm.sendMessage('查一下')
    expect(messages[0].modelInstanceId).toBe('b')
    expect(host.find(more).exists()).toBe(false)
    host.unmount()
    const next = mountHost(() => 'hosted.another')
    await flushPromises()
    expect(next.get<HTMLSelectElement>(selector).element.value).toBe('a')
    next.unmount()
  })

  it('preserves opaque server model ids and rejects untrimmed, oversized and control-bearing entries', async () => {
    const id = '本地/图文 模型@1'.padEnd(64, 'a')
    const { messages } = api(() => response({
      ...options, defaultModelInstanceId: id,
      models: [id, ' trailing ', 'prefix ', 'a\u008fb', 'a\nb', id + 'y'].map(value => ({ id: value, name: '图文' })),
    }))
    const host = mountHost()
    await flushPromises()
    expect(host.findAll('option')).toHaveLength(1)
    expect(host.get<HTMLSelectElement>(selector).element.value).toBe(id)
    await host.vm.sendMessage('确认')
    expect(messages[0].modelInstanceId).toBe(id)
    host.unmount()
  })

  it('locks the model while a turn is running or awaiting an action', async () => {
    const { messages } = api(() => response(options), () => response({ answer: '', uiRequest: {
      schemaVersion: '1.0', component: 'confirm', interactionId: 'step', type: 'CONFIRM_ACTION', behavior: { blocking: true },
    } }))
    const host = mountHost()
    await flushPromises()
    const select = host.get<HTMLSelectElement>(selector)
    const pending = host.vm.sendMessage('办理')
    await host.vm.$nextTick()
    expect(select.element.disabled).toBe(true)
    await pending
    expect(messages).toHaveLength(1)
    expect(select.element.disabled).toBe(true)
    host.unmount()
  })

  it.each([true, false])('refreshes revoked models without replaying the question (stream=%s)', async useStream => {
    let revoked = false
    const { messages } = api(() => response(revoked ? { ...options, models: [options.models[0]] } : options), () => {
      revoked = true
      if (!useStream) return response({ metadata: { code: 'AGENT_MODEL_UNAVAILABLE' } }, 422)
      return new Response('event: error\ndata: {"code":"AGENT_MODEL_UNAVAILABLE","message":"模型已停用"}\n\n',
        { headers: { 'Content-Type': 'text/event-stream' } })
    })
    const host = mountHost(() => 'employee', useStream)
    await flushPromises()
    await host.get(selector).setValue('b')
    await expect(host.vm.sendMessage('询问')).rejects.toThrow()
    await flushPromises()
    expect(host.get<HTMLSelectElement>(selector).element.value).toBe('a')
    expect(host.findAll('option')).toHaveLength(1)
    expect(host.findAll('[role="alert"]')).toHaveLength(1)
    expect(host.get('[role="alert"]').text()).toContain('模型')
    host.getComponent({ name: 'ConversationView' }).vm.$emit('retry')
    await flushPromises()
    expect(messages).toHaveLength(1)
    host.unmount()
  })

  it('ignores late options from previous credentials and a discarded instance', async () => {
    let resolve!: (response: Response) => void
    let old = true
    const { request } = api(() => old ? new Promise<Response>(done => { resolve = done }) : response({
      ...options, models: [options.models[1]], defaultModelInstanceId: 'b', personalMemoryEnabled: false,
    }))
    const host = mountHost(() => old ? 'old' : 'new')
    await flushPromises()
    old = false
    await host.vm.refreshToken('retry')
    resolve(response(options))
    await flushPromises()
    expect(request.mock.calls[0][1].signal?.aborted).toBe(true)
    expect(host.findAll('option')).toHaveLength(1)
    expect(host.get<HTMLSelectElement>(selector).element.value).toBe('b')
    expect(host.find(more).exists()).toBe(false)
    old = true
    await host.vm.refreshToken('retry')
    host.unmount()
    expect(request.mock.calls[request.mock.calls.length - 1][1].signal?.aborted).toBe(true)
    resolve(response(options))
  })
})
