import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import WorkflowApprovalDialog from './WorkflowApprovalDialog.vue'

const api = vi.hoisted(() => ({ list: vi.fn(), decide: vi.fn() }))
vi.mock('@/auth/platformSession', () => ({ platformSessionUser: { value: { userId: 7 } } }))
vi.mock('@/api/workflowApprovals', () => ({
  listWorkflowApprovals: api.list, decideWorkflowApproval: api.decide,
  WORKFLOW_APPROVAL_STATUS_LABEL: { PENDING: '待审批', REJECTED: '已拒绝' },
}))
vi.mock('element-plus', () => ({ ElMessage: { success: vi.fn(), error: vi.fn() } }))
vi.mock('@/components/common/AppDialog.vue', () => ({
  default: { props: ['modelValue'], template: '<section v-if="modelValue"><slot/><slot name="footer"/></section>' },
}))
vi.mock('@/components/common/liquid-glass', () => ({
  LiquidGlassButton: { template: '<button><slot /></button>' },
}))

const row = { interactionId: 'old', status: 'PENDING', sessionStatus: 'WAITING_USER', assignedToMe: true, title: '采购申请' }
const dialog = (focusInteractionId?: string) => mount(WorkflowApprovalDialog, {
  props: { focusInteractionId }, global: { stubs: { ElTag: true, ElInput: true } },
})
beforeEach(() => {
  vi.resetAllMocks()
  api.decide.mockResolvedValue({})
})

describe('工作流审批', () => {
  it('uses the exact signed-in interaction and requires a second explicit click before rejection', async () => {
    api.list.mockResolvedValue({ data: { items: [row, { ...row, interactionId: 'other', title: '无关记录' }] } })
    const wrapper = dialog('old')
    await flushPromises()
    expect(api.list).toHaveBeenCalledWith('pending', 'old', undefined)
    expect(wrapper.text()).not.toContain('无关记录')
    await wrapper.findAll('button').find(b => b.text() === '拒绝')!.trigger('click')
    expect(api.decide).not.toHaveBeenCalled()
    await wrapper.findAll('button').find(b => b.text() === '确认拒绝')!.trigger('click')
    await flushPromises()
    expect(api.decide).toHaveBeenCalledWith('old', 'reject', '')
    expect(wrapper.emitted('changed')).toHaveLength(1)
    expect(wrapper.emitted('close')).toHaveLength(1)
    wrapper.unmount()
  })

  it('does not offer approval for self-run, newly unassigned or processed requests', async () => {
    for (const data of [{ ...row, selfRun: true }, { ...row, assignedToMe: false }, { ...row, status: 'REJECTED' }]) {
      api.list.mockResolvedValue({ data: { items: [data] } })
      const wrapper = dialog('old')
      await flushPromises()
      expect(wrapper.findAll('button')).toHaveLength(0)
      wrapper.unmount()
    }
  })

  it('uses the separate paged all-approvals scope for administrator decisions', async () => {
    api.list.mockResolvedValueOnce({ data: { items: [{ ...row, assignedToMe: false }], cursor: 'page2' } })
      .mockResolvedValueOnce({ data: { items: [{ ...row, interactionId: 'two', title: '下一页' }] } })
    const wrapper = dialog()
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '加载更多')!.trigger('click')
    await flushPromises()
    expect(api.list).toHaveBeenLastCalledWith('all', undefined, 'page2')
    expect(wrapper.text()).toContain('下一页')
    await wrapper.findAll('button').find(b => b.text() === '批准')!.trigger('click')
    expect(wrapper.text()).toContain('代为处理')
    expect(api.decide).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})
