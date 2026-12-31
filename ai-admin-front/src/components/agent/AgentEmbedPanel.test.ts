import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElSelect } from 'element-plus'
import { expect, it, vi } from 'vitest'
import { getEmbedReadiness, updateEmbedCredentialPolicy } from '@/api/embedOps'
import AgentEmbedPanel from './AgentEmbedPanel.vue'

vi.mock('@/api/embedOps', () => ({
  listEmbedCredentialPolicies: vi.fn().mockResolvedValue({
    data: [
      { id: 1, projectCode: 'a', status: 'ACTIVE', allowedAgentIdsJson: '["other","agent-1"]',
        allowedOriginsJson: '["https://example.test"]' },
      { id: 2, projectCode: 'b', status: 'ACTIVE', allowedAgentIdsJson: '["orders-bot"]' },
    ],
  }),
  updateEmbedCredentialPolicy: vi.fn().mockResolvedValue({}),
  listEmbedSessions: vi.fn().mockResolvedValue({ data: [] }),
  getEmbedReadiness: vi.fn().mockResolvedValue({ data: { ready: true, checks: [] } }),
}))

it('uses the selected project’s exact identifier for readiness and both snippet fields', async () => {
  const panel = mount(AgentEmbedPanel, {
    global: { plugins: [ElementPlus], stubs: { AppDialog: true, RouterLink: true } },
    props: { agentId: 'agent-1', agentKeySlug: 'orders-bot', canManage: false },
  })
  try {
    await flushPromises()
    for (const [projectCode, agentId] of [['a', 'agent-1'], ['b', 'orders-bot']]) {
      await panel.getComponent(ElSelect).setValue(projectCode)
      expect(panel.find('.agent-embed__results').exists()).toBe(false)
      await panel.get('.agent-embed__check button').trigger('click')
      await flushPromises()
      expect(getEmbedReadiness).toHaveBeenLastCalledWith({ projectCode, agentId, origin: 'https://example.test' })
      expect(panel.get('pre').text().split(`agentId: '${agentId}'`)).toHaveLength(3)
      expect(panel.find('.agent-embed__results').exists()).toBe(true)
    }
  } finally {
    panel.unmount()
  }
})

it('updates only this Agent and sends a snapshot to detect concurrent project changes', async () => {
  const panel = mount(AgentEmbedPanel, {
    global: { plugins: [ElementPlus], stubs: { AppDialog: { template: '<div><slot/><slot name="footer"/></div>' }, RouterLink: true } },
    props: { agentId: 'agent-1', agentKeySlug: 'orders-bot', canManage: true },
  })
  try {
    await flushPromises()
    const vm = panel.vm as any
    vm.openEdit(vm.policies.find((item: { id: number }) => item.id === 1))
    vm.allow = false
    await vm.saveEdit()
    expect(updateEmbedCredentialPolicy).toHaveBeenCalledWith(1, {
      expected: expect.objectContaining({ id: 1, projectCode: 'a' }),
      agentChange: { agentId: 'agent-1', keySlug: 'orders-bot', allow: false },
    })
  } finally { panel.unmount() }
})

it('supports editing origins in place and one-click authorization from readiness check', async () => {
  vi.mocked(getEmbedReadiness).mockClear().mockResolvedValueOnce({
    data: {
      projectCode: 'b',
      agentId: 'orders-bot',
      origin: 'https://mall.example.com',
      ready: false,
      checks: [
        { key: 'credential', ok: true, message: '凭据正常' },
        { key: 'origin', ok: false, message: '来源不在白名单内' },
        { key: 'agentAllowed', ok: true, message: 'Agent 已允许' },
      ],
    },
  } as any).mockResolvedValueOnce({
    data: { projectCode: 'b', agentId: 'orders-bot', origin: 'https://mall.example.com', ready: true, checks: [] },
  } as any)

  const panel = mount(AgentEmbedPanel, {
    global: { plugins: [ElementPlus], stubs: { AppDialog: { template: '<div><slot/><slot name="footer"/></div>' }, RouterLink: true } },
    props: { agentId: 'agent-1', agentKeySlug: 'orders-bot', canManage: true },
  })
  try {
    await flushPromises()
    await panel.getComponent(ElSelect).setValue('b')
    await panel.get('.agent-embed__check-origin input').setValue('https://mall.example.com/admin')
    await panel.get('.agent-embed__check button').trigger('click')
    await flushPromises()
    const quickBtn = panel.findAll('button').find(btn => btn.text().includes('一键放行此域名并授权当前 Agent'))
    expect(quickBtn).toBeDefined()
    await quickBtn!.trigger('click')
    await flushPromises()
    expect(updateEmbedCredentialPolicy).toHaveBeenLastCalledWith(2, {
      expected: expect.objectContaining({ id: 2, projectCode: 'b' }),
      allowedOrigins: ['https://mall.example.com'],
      allowedAgentIds: ['orders-bot'],
      tokenTtlSeconds: 600,
      status: 'ACTIVE',
    })
    expect(getEmbedReadiness).toHaveBeenCalledTimes(2)
    expect(getEmbedReadiness).toHaveBeenLastCalledWith({ projectCode: 'b', agentId: 'orders-bot', origin: 'https://mall.example.com/admin' })
    expect(panel.get('.agent-embed__result-summary').text()).toContain('打开这个 Agent')
    vi.mocked(getEmbedReadiness).mockResolvedValueOnce({
      data: { origin: 'https://mall.example.com', ready: false, checks: [{ key: 'origin', ok: false }] },
    } as any)
    await panel.get('.agent-embed__check button').trigger('click')
    await flushPromises()
    expect(panel.get('.agent-embed__result-summary button').classes()).not.toContain('is-loading')
  } finally { panel.unmount() }
})
