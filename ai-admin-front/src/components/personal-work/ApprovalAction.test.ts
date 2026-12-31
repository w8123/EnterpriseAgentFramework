import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import type { PersonalWorkItem } from '@/api/personalWork'
import ApprovalAction from './ApprovalAction.vue'

vi.mock('./PlatformApprovalDialog.vue', () => ({ default: { name: 'PlatformApprovalDialog', props: ['id'], template: '<p />' } }))
vi.mock('./McpApprovalDialog.vue', () => ({ default: { name: 'McpApprovalDialog', props: ['id'], template: '<p />' } }))
vi.mock('./WorkflowApprovalDialog.vue', () => ({ default: {
  name: 'WorkflowApprovalDialog', props: ['focusInteractionId'], template: '<p />',
} }))
vi.mock('./BusinessWriteDialog.vue', () => ({ default: {
  name: 'BusinessWriteDialog', props: ['planId', 'review', 'projectCode', 'step'], template: '<p />',
} }))
vi.mock('@/components/common/AppDialog.vue', () => ({ default: { template: '<section><slot /></section>' } }))

const work = (item: Partial<PersonalWorkItem>) => mount(ApprovalAction, { props: { item: {
  kind: 'platform', id: 'work', ref: '72', status: '待处理', state: 'todo', title: '审批', description: '',
  report: false, read: true, revision: '3', updatedAt: 1, ...item,
} } })

describe('工作详情中的审批入口', () => {
  it.each([
    ['workflow', 'WorkflowApprovalDialog', { focusInteractionId: '72' }],
    ['platform', 'PlatformApprovalDialog', { id: '72' }],
    ['mcp', 'McpApprovalDialog', { id: 72 }],
    ['review', 'BusinessWriteDialog', { planId: '72', review: true, projectCode: 'erp', step: '0' }],
    ['business', 'BusinessWriteDialog', { planId: '72', review: false, projectCode: undefined, step: undefined }],
  ] as const)('opens one domain dialog for %s and forwards changes', (kind, name, args) => {
    const wrapper = work({ kind, projectCode: 'erp', step: '0' })
    const action = wrapper.getComponent({ name })
    expect(action.props()).toMatchObject(args)
    action.vm.$emit('changed')
    action.vm.$emit('close')
    expect(wrapper.emitted('changed')).toHaveLength(1)
    expect(wrapper.emitted('close')).toHaveLength(1)
    wrapper.unmount()
  })

  it('does not send employee follow-ups through the management API or guess missing review scope', () => {
    for (const item of [{ kind: 'mcp', state: 'follow' }, { kind: 'review', projectCode: 'erp' },
      { kind: 'review', step: '0' }, { kind: 'platform', state: 'done' }, { kind: 'mcp', ref: 'invalid' }] as const) {
      const wrapper = work(item)
      expect(wrapper.text()).toContain('当前无需处理')
      wrapper.unmount()
    }
  })
})
