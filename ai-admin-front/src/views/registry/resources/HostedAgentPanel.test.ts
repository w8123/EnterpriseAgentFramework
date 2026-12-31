import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessageBox } from 'element-plus'
import HostedAgentPanel from '@/components/agent/HostedAgentPanel.vue'
import { LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'

const api = vi.hoisted(() => ({ load: vi.fn(), propose: vi.fn(), decide: vi.fn(), people: vi.fn() }))
vi.mock('@/api/hostGrants', () => ({ loadHostGrants: api.load, proposeHostGrant: api.propose, decideHostGrant: api.decide }))
vi.mock('@/api/resourceAccess', () => ({ listGrantCandidates: api.people }))
vi.mock('@/auth/platformSession', async () => ({ platformSessionId: (await import('vue')).ref('session') }))

const policy = {
  id: 'a'.repeat(32), agentId: 'stock', status: 'PENDING', proposedBy: 4, projectCode: 'hr', versionId: 12,
  channel: 'EMBED', origin: 'https://hr.example', audience: [7], systems: ['WMS'],
}
describe('hosted agent approvals', () => {
  beforeEach(() => {
    api.load.mockResolvedValue({ data: [policy] })
    api.people.mockResolvedValue({ data: [{ subjectType: 'USER', subjectId: 7, subjectName: 'Alice' }] })
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as Awaited<ReturnType<typeof ElMessageBox.confirm>>)
  })
  afterEach(() => { vi.clearAllMocks(); vi.restoreAllMocks() })

  it('sends only the explicitly chosen audience, release and system subset from the application', async () => {
    const panel = mount(HostedAgentPanel, { props: { agentId: 'stock', versionId: 12,
      config: JSON.stringify({ businessDiscovery: { sourceVersion: 2, systems: [{ projectCode: 'ERP' }, { projectCode: 'WMS' }] } }) },
      global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(api.load).toHaveBeenCalledWith('stock', '')
    expect(panel.text()).not.toContain('批准使用')
    const inputs = panel.findAllComponents(LiquidGlassInput)
    inputs[0].vm.$emit('update:modelValue', 'hr')
    inputs[1].vm.$emit('update:modelValue', 'https://hr.example')
    panel.findAllComponents(LiquidGlassSelect)[1].vm.$emit('update:modelValue', [7])
    await panel.findAll('input[type=checkbox]')[1].setValue(true)
    await panel.findAll('button').find(b => b.text().includes('提交给宿主确认'))!.trigger('click')
    await flushPromises()
    expect(api.propose).toHaveBeenCalledWith('stock', {
      projectCode: 'hr', versionId: 12, channel: 'EMBED', origin: 'https://hr.example', audience: [7], systems: ['WMS'],
    })
    expect(api.decide).not.toHaveBeenCalled()
    panel.unmount()
  })

  it('offers a form-only grant without silently adding query access or enabling portal writes', async () => {
    const panel = mount(HostedAgentPanel, { props: { agentId: 'stock', versionId: 12,
      config: JSON.stringify({ businessDiscovery: { sourceVersion: 2, writeRequests: [{ projectCode: 'ERP' }] } }) },
      global: { plugins: [ElementPlus] } })
    await flushPromises()
    const inputs = panel.findAllComponents(LiquidGlassInput)
    inputs[0].vm.$emit('update:modelValue', 'hr')
    inputs[1].vm.$emit('update:modelValue', 'https://hr.example')
    const selectors = panel.findAllComponents(LiquidGlassSelect)
    selectors[1].vm.$emit('update:modelValue', [7])
    const submit = () => panel.findAll('button').find(b => b.text().includes('提交给宿主确认'))!
    await flushPromises()
    expect(submit().attributes('disabled')).toBeDefined()
    await panel.get('input[type=checkbox]').setValue(true)
    await submit().trigger('click')
    await flushPromises()
    expect(api.propose).toHaveBeenCalledWith('stock', {
      projectCode: 'hr', versionId: 12, channel: 'EMBED', origin: 'https://hr.example', audience: [7], systems: [], writeSystems: ['ERP'],
    })
    selectors[0].vm.$emit('update:modelValue', 'PORTAL')
    await flushPromises()
    expect(panel.find('input[type=checkbox]').exists()).toBe(false)
    expect(submit().attributes('disabled')).toBeDefined()
    panel.unmount()
  })

  it('requires confirmation before the host grants access and never lists application-side candidates', async () => {
    const panel = mount(HostedAgentPanel, { props: { projectCode: 'hr' }, global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(api.load).toHaveBeenCalledWith('', 'hr')
    expect(api.people).not.toHaveBeenCalled()
    expect(panel.text()).toContain('版本 ID 12')
    const approve = panel.findAll('button').find(b => b.text().includes('批准使用'))!
    vi.mocked(ElMessageBox.confirm).mockRejectedValueOnce('cancel')
    await approve.trigger('click')
    await flushPromises()
    expect(api.decide).not.toHaveBeenCalled()
    await approve.trigger('click')
    await flushPromises()
    expect(api.decide).toHaveBeenCalledWith('', 'hr', policy.id, 'APPROVE')
    panel.unmount()
  })
})
