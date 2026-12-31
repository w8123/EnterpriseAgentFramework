import { ref, type Ref } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { platformSessionId } from '@/auth/platformSession'
import { listPersonalConversations, getPersonalConversation, resumePersonalConversation,
  type ConversationHistory, type PersonalConversation } from '@/api/personalConversations'
import MyConversations from './MyConversations.vue'

vi.mock('@/auth/platformSession', async () => ({ platformSessionId: (await import('vue')).ref('mine') }))
vi.mock('@/api/personalConversations', () => ({
  listPersonalConversations: vi.fn(), getPersonalConversation: vi.fn(), resumePersonalConversation: vi.fn(),
}))
vi.mock('./useMyWorkbench', () => ({
  useMyWorkbench: () => ({
    loading: ref(false), busy: ref(false), selectedCode: ref('erp'),
    systems: ref([{ name: '进销存', code: 'erp' }, { name: '考勤', code: 'oa' }]),
    connections: ref([{ profile: { projectCode: 'erp' }, token: 'private-token' },
      { profile: { projectCode: 'oa' }, token: 'oa-token' }]),
    suggestions: ref([]), selectSystem: vi.fn(), expireConnection: vi.fn(),
  }),
}))
vi.mock('../portal/EmployeeAssistant.vue', () => ({
  default: { props: ['resume'], template: '<div class="resumed" @click="resume(\'fresh\',{aborted:false})">正在续聊</div>' },
}))
vi.mock('./components/WorkbenchAssistant.vue', async () => ({
  default: { name: 'WorkbenchAssistant', props: ['systemName'],
    components: { ConversationComposer: (await import('@/conversation/components/ConversationComposer.vue')).default },
    template: '<div class="fresh">新建于{{ systemName }}<ConversationComposer /></div>' },
}))
vi.mock('@/components/personal-work/ConversationWork.vue', () => ({
  default: { props: ['sessionId'], template: '<div class="linked">{{ sessionId }}</div>' },
}))
vi.mock('@/components/personal-work/WorkHeader.vue', () => ({
  default: { template: '<div><slot name="new-action" /></div>' },
}))
vi.mock('@/conversation/components/ConversationView.vue', () => ({
  default: { props: { snapshot: Object, hideComposer: Boolean },
    template: '<div v-if="hideComposer" class="read">{{ snapshot.messages.map(m => m.blocks[0].text).join("|") }}</div>' },
}))

const item: PersonalConversation = {
  id: 'one', projectCode: 'erp', agentId: 'a', agentName: '业务助手', title: '库存',
  preview: '可用库存', sessionId: 'embed-one', source: 'PORTAL', updatedAt: new Date().toISOString(),
}
const history: ConversationHistory = {
  conversation: item, messages: [{ id: '1', role: 'user', text: '查询库存', createdAt: item.updatedAt }],
  revision: '1.2.3', canResume: true, reason: '',
}
const testSession = platformSessionId as Ref<string>
async function render(path = '/me/conversations') {
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/me/conversations', component: MyConversations }, { path: '/me', component: { template: '<div />' } },
  ] })
  await router.push(path)
  const wrapper = mount(MyConversations, { global: { plugins: [router], stubs: {
    WorkbenchPage: { template: '<main><slot /></main>' },
    LiquidGlassCard: { template: '<article><slot /></article>' },
    LiquidGlassButton: { template: '<button><slot /></button>' },
    LiquidGlassInput: true, LiquidGlassSelect: { name: 'SystemFilter', template: '<div class="system-filter" />' }, ElOption: true,
  } } })
  unmount = () => wrapper.unmount()
  await flushPromises()
  return { wrapper, router }
}
let unmount: () => void
beforeEach(() => {
  vi.resetAllMocks()
  testSession.value = 'mine'
  vi.mocked(listPersonalConversations).mockResolvedValue({ items: [item], available: ['erp'] })
  vi.mocked(getPersonalConversation).mockResolvedValue(history)
})
afterEach(() => unmount?.())

describe('personal conversations', () => {
  it('labels the unfiltered scope and applies the selected project to the list request', async () => {
    const { wrapper, router } = await render()
    expect(wrapper.get('.system-filter').attributes('placeholder')).toBe('全部系统')
    wrapper.getComponent({ name: 'SystemFilter' }).vm.$emit('update:modelValue','erp')
    await flushPromises()
    expect(router.currentRoute.value.query.projectCode).toBe('erp')
    const calls = vi.mocked(listPersonalConversations).mock.calls
    expect(calls[calls.length - 1][0]?.projectCode).toBe('erp')
  })

  it('loads a linked session read-only, and claims it only on explicit continuation', async () => {
    const { wrapper } = await render('/me/conversations?sessionId=embed-one')
    expect(vi.mocked(getPersonalConversation).mock.calls[0][0]).toBe(item.sessionId)
    expect(wrapper.get('.read').text()).toBe('查询库存')
    expect(wrapper.get('.linked').text()).toBe(item.sessionId)
    expect(resumePersonalConversation).not.toHaveBeenCalled()
    await wrapper.get('.history-footer button').trigger('click')
    expect(wrapper.find('.read').exists()).toBe(false)
    await wrapper.get('.resumed').trigger('click')
    expect(resumePersonalConversation).toHaveBeenCalledWith(history, expect.objectContaining({ token: 'private-token' }), 'fresh', expect.anything())
  })

  it('passes search and project parameters, opening a fresh chat for read-only history', async () => {
    vi.mocked(getPersonalConversation).mockResolvedValue({ ...history, canResume: false, reason: '仅回看' })
    const { wrapper, router } = await render('/me/conversations?id=one&projectCode=erp&q=abc')
    expect(vi.mocked(listPersonalConversations).mock.calls[0][0]).toMatchObject({ projectCode: 'erp', q: 'abc' })
    expect(wrapper.text()).toContain('仅回看')
    expect(wrapper.text()).not.toContain('继续对话')
    await wrapper.get('.history-footer button').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ projectCode: 'erp', new: '1' })
    expect(wrapper.get('.fresh').text()).toContain('进销存')
    expect(resumePersonalConversation).not.toHaveBeenCalled()
  })

  it('drops delayed details on navigation and clears the directory on sign-out', async () => {
    let resolve!: (detail: ConversationHistory) => void
    vi.mocked(getPersonalConversation).mockImplementationOnce(() => new Promise(done => { resolve = done }))
    const { wrapper, router } = await render('/me/conversations?id=one')
    await router.push('/me/conversations?id=two')
    resolve(history)
    await flushPromises()
    expect(wrapper.text()).not.toContain('查询库存')
    expect(wrapper.find('.linked').exists()).toBe(false)
    expect(wrapper.text()).toContain('暂时无法打开')
    testSession.value = ''
    await flushPromises()
    expect(wrapper.text()).not.toContain(item.title)
  })

  it('does not start a session without validated project credentials', async () => {
    vi.mocked(listPersonalConversations).mockResolvedValue({ items: [], available: [] })
    const { wrapper } = await render('/me/conversations?projectCode=oa&new=1')
    expect(wrapper.find('.fresh').exists()).toBe(false)
    expect(wrapper.get('.conversation-reader a').attributes('href')).toBe('/me?connectHelp=1')
    expect(getPersonalConversation).not.toHaveBeenCalled()
  })

  it('keeps drafts scoped to a connection and clears them when the platform login changes', async () => {
    vi.mocked(listPersonalConversations).mockResolvedValue({ items: [], available: ['erp', 'oa'] })
    const { wrapper, router } = await render('/me/conversations?projectCode=erp&new=1')
    await wrapper.get('textarea').setValue('采购单草稿')
    const switchTo = async (code: string) => {
      await router.push('/me/conversations?projectCode=' + code + '&new=1')
      await flushPromises()
    }
    await switchTo('oa')
    expect(wrapper.get('textarea').element.value).toBe('')
    await wrapper.get('textarea').setValue('请假草稿')
    await switchTo('erp')
    expect(wrapper.get('textarea').element.value).toBe('采购单草稿')
    testSession.value = 'someone-else'
    await flushPromises()
    expect(wrapper.get('textarea').element.value).toBe('')
  })

  it('prevents changing the active chat during a turn and offers only a copy of a draft on expiry', async () => {
    const { wrapper, router } = await render('/me/conversations?projectCode=erp&new=1')
    const assistant = wrapper.getComponent({ name: 'WorkbenchAssistant' })
    assistant.vm.$emit('busy',true)
    await flushPromises()
    expect(wrapper.get('.conversation-item').attributes('disabled')).toBeDefined()
    await router.push('/me/conversations?id=one')
    expect(router.currentRoute.value.query.new).toBe('1')
    vi.mocked(listPersonalConversations).mockResolvedValue({ items: [], available: [] })
    assistant.vm.$emit('busy',false)
    assistant.vm.$emit('expired','草稿')
    await flushPromises()
    expect(wrapper.find('.fresh').exists()).toBe(false)
    expect(wrapper.get<HTMLTextAreaElement>('#expired-draft').element.value).toBe('草稿')
    expect(wrapper.get('#expired-draft').attributes('readonly')).toBeDefined()
  })

  it('joins older messages only for an unchanged revision', async () => {
    vi.mocked(getPersonalConversation).mockResolvedValueOnce({ ...history, nextBefore: '10' })
      .mockResolvedValueOnce({ ...history, messages: [{ ...history.messages[0], text: '更早问题' }] })
    const { wrapper } = await render('/me/conversations?id=one')
    await wrapper.get('.previous').trigger('click')
    await flushPromises()
    expect(vi.mocked(getPersonalConversation).mock.calls[1][3]).toBe('10')
    expect(wrapper.get('.read').text()).toBe('更早问题|查询库存')
  })
})
