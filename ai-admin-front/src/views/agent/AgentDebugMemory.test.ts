import { afterEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import AgentDebug from './AgentDebug.vue'

vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { id: 'agent' }, query: {} }),
  useRouter: () => ({ push: vi.fn() }),
}))
vi.mock('@/api/workflow', () => ({
  getAgent: async () => ({ data: { name: '测试' } }),
  getAgentDraftEditContext: async () => ({
    data: { base: { status: 'DRAFT', id: 9, memory: { personalMemoryRead: true } }, active: null },
  }),
}))
vi.mock('@/api/agent', () => ({ listPendingHumanApprovals: async () => ({ data: [] }) }))
vi.mock('@/composables/useSandboxOptions', () => ({ hasGlobalPlatformPermission: () => false }))
afterEach(() => vi.unstubAllGlobals())

it('requires per-turn debug consent and keeps the original choice on retry', async () => {
  const sent: Record<string, unknown>[] = []
  vi.stubGlobal('fetch', async (_url: string, init: RequestInit) => {
    sent.push(JSON.parse(String(init.body)))
    return new Response(null, { status: 400 })
  })
  const view = mount(AgentDebug, {
    props: { embedded: true },
    global: {
      plugins: [ElementPlus],
      stubs: {
        ConversationView: { template: '<div><slot name="composer"/><button class="retry" @click="$emit(\'retry\')"/></div>' },
        AgentDebugExecutionPanel: true, AgentDebugTraceDrawer: true, AgentDebugApprovalPanel: true,
      },
    },
  })
  try {
    await flushPromises()
    const consent = view.get<HTMLInputElement>('.input-actions input[type="checkbox"]')
    const send = async (message: string) => {
      await view.get('textarea').setValue(message)
      await view.get('form.chat-input').trigger('submit')
      await flushPromises()
    }
    expect(consent.element.checked).toBe(false)
    await send('正常调试')
    await consent.setValue(true)
    await send('允许记忆')
    expect(consent.element.checked).toBe(false)
    await view.get('.retry').trigger('click')
    await flushPromises()
    await send('下一轮')
    expect(sent.map(row => [row.message, row.usePersonalMemory])).toEqual([
      ['正常调试', undefined], ['允许记忆', true], ['允许记忆', true], ['下一轮', undefined],
    ])
  } finally {
    view.unmount()
  }
})
