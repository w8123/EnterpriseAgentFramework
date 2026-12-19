import { defineComponent, ref, type Ref } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { platformSessionUser } from '@/auth/platformSession'
import { clearWorkflowApprovalCount, refreshWorkflowApprovalCount, useWorkflowApprovalCount } from './useWorkflowApprovalCount'

const requests = vi.hoisted(() => ({ workflow: vi.fn(), personal: vi.fn() }))
vi.mock('@/api/workflowApprovals', () => ({ countWorkflowApprovals: requests.workflow }))
vi.mock('@/api/platformAiApprovals', () => ({ countPlatformAiApprovals: requests.personal }))
vi.mock('@/auth/platformSession', () => ({ platformSessionUser: ref(null) }))

const view = defineComponent({
  setup: useWorkflowApprovalCount,
  template: '<span>{{ count }} / {{ sidebarCount }}</span>',
})
const session = platformSessionUser as Ref<typeof platformSessionUser.value>
function asUser(userId: number) {
  session.value = { userId, username: 'demo', roles: ['DEVELOPER'], permissions: ['agent:read'], permissionGrants: [] }
}
describe('personal approval badge', () => {
  beforeEach(() => {
    asUser(17)
    requests.workflow.mockResolvedValue({ data: { count: 2 } })
    requests.personal.mockResolvedValue({ data: { count: 1 } })
  })
  afterEach(() => {
    clearWorkflowApprovalCount()
    vi.resetAllMocks()
  })
  it('adds AI requests only to the sidebar and keeps independent counts on partial failure', async () => {
    const wrapper = mount(view)
    try {
      await flushPromises()
      expect(wrapper.text()).toBe('2 / 3')
      requests.personal.mockResolvedValueOnce({ data: { count: 0 } })
      requests.workflow.mockRejectedValueOnce(new Error('offline'))
      await refreshWorkflowApprovalCount()
      expect(wrapper.text()).toBe('2 / 2')
    } finally { wrapper.unmount() }
  })
  it('discards a late personal response after the account changes', async () => {
    let complete!: (value: unknown) => void
    requests.personal.mockReturnValueOnce(new Promise(resolve => { complete = resolve }))
    const wrapper = mount(view)
    try {
      asUser(18)
      await flushPromises()
      complete({ data: { count: 21 } })
      await flushPromises()
      expect(wrapper.text()).toBe('2 / 3')
    } finally { wrapper.unmount() }
  })
})
