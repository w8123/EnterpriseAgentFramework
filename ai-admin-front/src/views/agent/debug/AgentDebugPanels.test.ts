import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import AgentDebugApprovalPanel from './AgentDebugApprovalPanel.vue'
import AgentDebugExecutionPanel from './AgentDebugExecutionPanel.vue'
import type { PendingHumanApproval, StepRecord } from '@/types/agent'

const global = { plugins: [ElementPlus] }

describe('AgentDebugExecutionPanel', () => {
  const steps = [
    { stepId: 's1', name: 'resolve_agent', detail: 'ok', state: 'completed' },
    { stepId: 's2', name: 'workflow', detail: { tool: 'stock' }, state: 'started' },
  ] as StepRecord[]

  it('renders step names and toggles a step detail', async () => {
    const wrapper = mount(AgentDebugExecutionPanel, {
      global,
      props: {
        steps,
        phase: 'running' as const,
        statusText: 'Supervisor 正在执行',
        planCount: 1,
        replanCount: null,
        workflowCallCount: 1,
        stepState: (index: number) => (index === 0 ? 'complete' as const : 'active' as const),
        selectedIndex: -1,
        'onUpdate:selectedIndex': (value: number) => wrapper.setProps({ selectedIndex: value }),
      },
    })
    expect(wrapper.text()).toContain('识别 Agent 范围')
    expect(wrapper.text()).toContain('调用 Workflow')
    expect(wrapper.text()).toContain('1 / —')
    await wrapper.findAll('.execution-step button')[1].trigger('click')
    expect(wrapper.text()).toContain('{"tool":"stock"}')
  })

  it('shows the empty hint before any step arrives', () => {
    const wrapper = mount(AgentDebugExecutionPanel, {
      global,
      props: {
        steps: [], phase: 'idle' as const, statusText: '等待开始调试', planCount: null, replanCount: null,
        workflowCallCount: null, stepState: () => 'pending' as const,
      },
    })
    expect(wrapper.find('.empty-detail').exists()).toBe(true)
  })
})

describe('AgentDebugApprovalPanel', () => {
  const uiRequest = {
    schemaVersion: '1.0', component: 'confirm', type: 'CONFIRM_ACTION', interactionId: 'i1', message: '确认出库',
  }
  const approval: PendingHumanApproval = { interactionId: 'i1', nodeId: 'review', status: 'PENDING', uiRequest }

  it.each(['approve', 'reject', 'cancel'])('forwards one action per renderer %s', action => {
    const wrapper = mount(AgentDebugApprovalPanel, {
      global: { ...global, stubs: { UnifiedInteractionRenderer: true } },
      props: { approvals: [approval], loading: false },
    })
    const renderer = wrapper.getComponent({ name: 'UnifiedInteractionRenderer' })
    const values = { comment: '理由', confirm: action === 'approve' }
    if (action === 'cancel') renderer.vm.$emit('cancel')
    else renderer.vm.$emit('submit', action, values)
    renderer.vm.$emit('action', action, values)
    expect(wrapper.emitted('submit')).toEqual(action === 'cancel' ? undefined : [[approval, action, values]])
    expect(wrapper.emitted('cancel')).toEqual(action === 'cancel' ? [[approval]] : undefined)
    expect(wrapper.emitted('action')).toBeUndefined()
    wrapper.unmount()
  })

  it.each([
    ['确认', 'confirm'], ['拒绝', 'reject'], ['取消', 'cancel'],
  ])('forwards one receipt for the actual %s button', async (label, action) => {
    const wrapper = mount(AgentDebugApprovalPanel, { global, props: { approvals: [approval], loading: false } })
    try {
      const card = wrapper.get('.dynamic-interaction')
      const button = card.findAll('button').find(candidate => candidate.text() === label)!
      await button.trigger('click')
      expect(wrapper.emitted('submit')).toEqual(action === 'cancel'
        ? undefined : [[approval, action, { confirm: action === 'confirm' }]])
      expect(wrapper.emitted('cancel')).toEqual(action === 'cancel' ? [[approval]] : undefined)
      expect(wrapper.emitted('action')).toBeUndefined()
    } finally { wrapper.unmount() }
  })

  it('does not offer actions for an unversioned confirmation request', () => {
    const unversioned = { component: 'confirm', type: 'CONFIRM_ACTION', interactionId: 'i1' }
    const wrapper = mount(AgentDebugApprovalPanel, {
      global, props: { approvals: [{ ...approval, uiRequest: unversioned }], loading: false },
    })
    try {
      expect(wrapper.find('.dynamic-interaction').exists()).toBe(false)
      expect(wrapper.emitted('submit')).toBeUndefined()
      expect(wrapper.emitted('cancel')).toBeUndefined()
    } finally { wrapper.unmount() }
  })

  it('lists approvals and forwards refresh and trace clicks', async () => {
    const approvals = [
      { interactionId: 'i1', title: '确认出库', status: 'PENDING', nodeId: 'approve', traceId: 't1', message: '请确认' },
    ] as PendingHumanApproval[]
    const wrapper = mount(AgentDebugApprovalPanel, { global, props: { approvals, loading: false } })
    expect(wrapper.text()).toContain('确认出库')
    await wrapper.find('.approval-meta button').trigger('click')
    expect(wrapper.emitted('open-trace')?.[0]).toEqual(['t1'])
    await wrapper.find('.approval-toolbar button').trigger('click')
    expect(wrapper.emitted('refresh')).toHaveLength(1)
  })

  it('shows the empty state without approvals', () => {
    const wrapper = mount(AgentDebugApprovalPanel, { global, props: { approvals: [], loading: false } })
    expect(wrapper.text()).toContain('暂无待处理审批')
  })
})
