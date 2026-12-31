import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { reactive } from 'vue'
import ElementPlus from 'element-plus'
import AgentDebug from './AgentDebug.vue'

const loadVersions = vi.hoisted(() => vi.fn())
const route = reactive({ params: { id: 'agent' }, query: { config: '' } })
vi.mock('vue-router', () => ({
  useRoute: () => route,
  useRouter: () => ({ push: vi.fn() }),
}))
vi.mock('@/api/workflow', () => ({
  getAgent: async () => ({ data: { name: '测试' } }),
  getAgentDraftEditContext: loadVersions,
}))
vi.mock('@/api/agent', () => ({ listPendingHumanApprovals: async () => ({ data: [] }) }))
vi.mock('@/composables/useSandboxOptions', () => ({ hasGlobalPlatformPermission: () => false }))

const draft = { id: 11, status: 'DRAFT', versionNo: 3, agentId: 'agent' }
const active = { id: 10, status: 'ACTIVE', versionNo: 2, agentId: 'agent' }
const request = vi.fn(async (_url: string, _init: RequestInit) => new Response(null, { status: 400 }))
const prompts = () => request.mock.calls
  .filter(([, init]) => init.method === 'POST')
  .map(([, init]) => JSON.parse(String(init.body)))

function openDebug(embedded: boolean) {
  return mount(AgentDebug, {
    props: { embedded },
    global: {
      plugins: [ElementPlus],
      stubs: {
        PageHeader: { template: '<div><slot name="tags"/></div>' },
        ConversationView: { template: '<div><slot name="composer"/><button class="retry" @click="$emit(\'retry\')"/></div>' },
        AgentDebugExecutionPanel: true, AgentDebugTraceDrawer: true, AgentDebugApprovalPanel: true,
      },
    },
  })
}

enableAutoUnmount(afterEach)
beforeEach(() => {
  route.params.id = 'agent'
  route.query.config = ''
  loadVersions.mockReset()
  request.mockReset()
  vi.stubGlobal('fetch', request)
})
afterEach(() => vi.unstubAllGlobals())

describe('AgentDebug version pinning', () => {
  it.each([true, false])('keeps the prompt while loading and sends only after a draft is available (embedded=%s)', async (embedded) => {
    let resolve!: (result: unknown) => void
    loadVersions.mockReturnValueOnce(new Promise(done => { resolve = done }))
    const view = openDebug(embedded)
    const input = view.get<HTMLTextAreaElement>('textarea')
    await input.setValue('  测试草稿  ')
    expect(view.get<HTMLButtonElement>('.send-button').element.disabled).toBe(true)
    await input.trigger('keydown', { key: 'Enter', ctrlKey: true })
    await input.trigger('keydown', { key: 'Enter', metaKey: true })
    await view.get('form.chat-input').trigger('submit')
    await flushPromises()
    expect(request).not.toHaveBeenCalled()
    expect(input.element.value.trim()).toBe('测试草稿')

    resolve({ data: { base: draft, active: null } })
    await flushPromises()
    expect(view.get<HTMLButtonElement>('.send-button').element.disabled).toBe(false)
    await input.trigger('keydown', { key: 'Enter', ctrlKey: true })
    await flushPromises()
    expect(prompts()).toEqual([expect.objectContaining({ message: '测试草稿', debugConfigVersionId: draft.id })])
  })

  it('waits for the old session to clear before submitting with the new version', async () => {
    loadVersions.mockResolvedValueOnce({ data: { base: draft, active } })
    let finishClear!: (response: Response) => void
    request.mockResolvedValueOnce(new Response(
      'event: execution.completed\ndata: {"answer":"ok","sessionId":"draft-session"}\n\n',
      { headers: { 'Content-Type': 'text/event-stream' } },
    )).mockReturnValueOnce(new Promise<Response>(done => { finishClear = done }))
    const view = openDebug(true)
    await flushPromises()
    const input = view.get('textarea')
    await input.setValue('草稿')
    await view.get('form.chat-input').trigger('submit')
    await flushPromises()
    const target = view.getComponent({ name: 'ElRadioGroup' })
    target.vm.$emit('update:modelValue', 'active')
    target.vm.$emit('change', 'active')
    await flushPromises()
    expect(request.mock.calls.map(([, init]) => init.method)).toEqual(['POST', 'DELETE'])
    await input.setValue('线上')
    await input.trigger('keydown', { key: 'Enter', metaKey: true })
    expect(prompts()).toHaveLength(1)
    finishClear(new Response(null, { status: 204 }))
    await flushPromises()
    await input.trigger('keydown', { key: 'Enter', metaKey: true })
    await flushPromises()
    expect(prompts().map(p => p.debugConfigVersionId)).toEqual([draft.id, active.id])
    expect(prompts()[1]).not.toHaveProperty('sessionId')
  })

  it.each([
    { base: null, active: null },
    { base: { ...draft, id: undefined }, active: null },
    { base: { ...draft, id: 0 }, active: null },
    { base: { ...draft, status: 'ARCHIVED' }, active: null },
    null,
  ])('does not start an unpinned standalone turn after an empty, invalid or failed response %#', async (data) => {
    if (data) loadVersions.mockResolvedValueOnce({ data })
    else loadVersions.mockRejectedValueOnce(new Error('版本加载失败'))
    const view = openDebug(false)
    await flushPromises()
    const input = view.get('textarea')
    await input.setValue('测试')
    await input.trigger('keydown', { key: 'Enter', metaKey: true })
    await view.get('form.chat-input').trigger('submit')
    await flushPromises()
    expect(request).not.toHaveBeenCalled()
    expect(view.get<HTMLButtonElement>('.send-button').element.disabled).toBe(true)
  })

  it.each([
    { base: active, config: '', expected: active.id },
    { base: draft, config: '', expected: draft.id },
    { base: draft, config: 'active', expected: active.id },
  ])('pins the selected version for normal submissions and retries %#', async ({ base, config, expected }) => {
    route.query.config = config
    loadVersions.mockResolvedValueOnce({ data: { base, active } })
    const view = openDebug(false)
    await flushPromises()
    const input = view.get('textarea')
    await input.setValue('测试')
    await view.get('form.chat-input').trigger('submit')
    await flushPromises()
    await view.get('.retry').trigger('click')
    await flushPromises()
    expect(prompts().map(p => p.debugConfigVersionId)).toEqual([expected, expected])

    route.params.id = 'other'
    await view.get('.retry').trigger('click')
    await input.setValue('等待新版本')
    await input.trigger('keydown', { key: 'Enter', ctrlKey: true })
    await flushPromises()
    expect(prompts()).toHaveLength(2)
  })
})

it('never attaches current metadata to an earlier user turn without a current trace', async () => {
  loadVersions.mockResolvedValue({ data: { active } })
  const wrapper = openDebug(false)
  await flushPromises()
  const vm = wrapper.vm as unknown as {
    activeTraceId: string; latestTraceId: string; rawResponseMode: string
    syncShellFromSnapshot: (state: unknown) => void
  }
  const previous = { role: 'assistant', metadata: { traceId: 'old', answer: 'old' } }
  const messages = [previous, { role: 'user' }]
  vm.activeTraceId = 'old'
  vm.syncShellFromSnapshot({ messages })
  expect(vm.latestTraceId).toBe('')
  vm.syncShellFromSnapshot({ messages: [...messages, { role: 'assistant', metadata: { answer: 'new', metadata: { planCount: 1 } } }] })
  expect(vm.rawResponseMode).toBe('empty')
  vm.syncShellFromSnapshot({ messages: [...messages, { role: 'assistant', metadata: { answer: 'new', traceId: 'current', metadata: { planCount: 1 } } }] })
  expect(vm.rawResponseMode).toBe('mismatch')
  vm.activeTraceId = 'current'
  expect(vm.rawResponseMode).toBe('show')
})
