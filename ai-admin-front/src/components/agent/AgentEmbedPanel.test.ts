import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElSelect } from 'element-plus'
import { expect, it, vi } from 'vitest'
import { getEmbedReadiness } from '@/api/embedOps'
import AgentEmbedPanel from './AgentEmbedPanel.vue'

vi.mock('@/api/embedOps', () => ({
  listEmbedCredentialPolicies: vi.fn().mockResolvedValue({
    data: [
      { id: 1, projectCode: 'a', status: 'ACTIVE', allowedAgentIdsJson: '["other","agent-1"]',
        allowedOriginsJson: '["https://example.test"]' },
      { id: 2, projectCode: 'b', status: 'ACTIVE', allowedAgentIdsJson: '["orders-bot"]' },
    ],
  }),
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
