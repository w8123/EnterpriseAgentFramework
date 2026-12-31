import { flushPromises, mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import AiCodingWorkTask from './AiCodingWorkTask.vue'
import { sourceTarget } from '@/utils/personalWorkTargets'
import type { PersonalWorkItem } from '@/api/personalWork'

const mocks = vi.hoisted(() => ({ get: vi.fn(), answer: vi.fn() }))
vi.mock('@/api/aiCodingTasks', () => ({ getAiCodingTask: mocks.get, answerAiCodingQuestion: mocks.answer }))
vi.mock('vue-router', () => ({ useRouter: () => ({ replace: vi.fn() }), useRoute: () => ({ query: {} }) }))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  return { platformSessionId: ref('s'), platformSessionUser: ref({ userId: 1,
    permissionGrants: [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'test' }] }) }
})
vi.mock('./AiCodingTaskDetailPanel.vue', () => ({
  default: { props: ['detail'], template: '<button v-if="detail" @click="$emit(\'answer\',detail.task.taskId,\'question\',\'ok\')">{{ detail.task.taskId }}</button>' },
}))

describe('personal task links', () => {
  it('accepts only known routes and scopes the target by project and source reference', () => {
    const item = { kind: 'coding', projectCode: 'x', ref: 't' } as PersonalWorkItem
    expect(sourceTarget(item)).toMatchObject({ name: 'SdkAccessWizard', params: { projectCode: 'x' }, query: { workTask: 't' } })
    expect(sourceTarget({ ...item, kind: 'onboarding' })).toEqual({
      name: 'ProjectResourceOnboarding', params: { projectCode: 'x' }, query: { workBatch: 't' },
    })
    expect(sourceTarget({ ...item, kind: 'retrofit' })).toMatchObject({ query: { record: 't' } })
    expect(sourceTarget({ ...item, kind: 'automation', step: '38' })).toMatchObject({
      name: 'AutomationCenter', query: { projectCode: 'x', workAutomation: 't', workOccurrence: '38' },
    })
    expect(sourceTarget({ ...item, kind: 'automation', step: 'other' })).toBeUndefined()
    expect(sourceTarget({ ...item, kind: 'knowledge', ref: 'dij_42', step: 'kb', projectCode: null })).toMatchObject({
      name: 'KnowledgeDetail', params: { code: 'kb' }, query: { tab: 'files', workJob: 'dij_42' },
    })
    expect(sourceTarget({ ...item, kind: 'delegation', sessionId: 'session' })).toMatchObject({
      name: 'MyConversations', query: { sessionId: 'session' },
    })
    expect(sourceTarget({ ...item, kind: 'delegation' })).toBeUndefined()
    expect(sourceTarget({ ...item, kind: 'unknown' })).toBeUndefined()
    expect(sourceTarget({ ...item, projectCode: null })).toBeUndefined()
  })

  it('shows only the requested task, rechecks after answering and hides a mismatched response', async () => {
    mocks.get.mockResolvedValue({ data: { task: { taskId: 't1', projectCode: 'test' } } })
    const view = mount(AiCodingWorkTask, {
      props: { taskId: 't1', projectCode: 'test' },
      global: { stubs: {
        AppDrawer: { template: '<div><slot/></div>' },
        LiquidGlassNotice: { props: ['title'], template: '<p>{{ title }}</p>' },
      } },
    })
    await flushPromises()
    expect(view.text()).toContain('t1')
    await view.get('button').trigger('click')
    await flushPromises()
    expect(mocks.answer).toHaveBeenCalledWith('t1', 'question', 'ok')
    expect(mocks.get).toHaveBeenCalledTimes(2)
    await view.setProps({ taskId: 't2' })
    await flushPromises()
    expect(view.text()).toContain('不一致')
    expect(view.text()).not.toContain('t1')
    view.unmount()
  })
})
