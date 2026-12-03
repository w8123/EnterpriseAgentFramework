import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import MethodRevisionCoverage from './MethodRevisionCoverage.vue'
import { declaredMethodPins } from '../methodRevisionCoverage'

const list = vi.hoisted(() => vi.fn())
vi.mock('@/api/registry', () => ({ listRegistryProjectInstances: list }))
vi.mock('@/auth/platformSession', async () => ({ platformSessionId: (await import('vue')).ref('session') }))
const pins = declaredMethodPins(JSON.stringify({ nodes: [
  { id: 'quote', type: 'TOOL', ref: { qualifiedName: 'orders:quote' }, config: { implementationRevision: 'v2' } },
  { id: 'legacy', type: 'TOOL', ref: { qualifiedName: 'orders:legacy' }, config: {} },
] }))
const instance = (instanceId: string, revisions?: object, status = 'ONLINE') =>
  ({ projectId: 7, projectCode: 'orders', instanceId, status, metadataJson: JSON.stringify({ methodRevisions: revisions }) })
const render = () => mount(MethodRevisionCoverage, { props: { projectId: 7, projectCode: 'orders', pins },
  global: { stubs: { LiquidGlassButton: { template: '<button><slot /></button>' } } } })

describe('project method revision coverage', () => {
  beforeEach(() => list.mockReset())
  it('resolves SDK and nested native graph references without treating HTTP operations as methods', () => {
    const method = { id: 'q', type: 'tool', config: { implementationRevision: 'v1', toolConfig: { ref: { name: 'quote' } } } }
    expect(declaredMethodPins(JSON.stringify({ nodes: [method, {
      ...method, ref: { qualifiedName: 'http-api:health' },
    }] }))).toEqual([{ label: 'q', reference: 'quote', revision: 'v1' }])
  })
  it('counts each fresh observation and distinguishes missing routes, mixed revisions and old hosts', async () => {
    list.mockResolvedValue({ data: [instance('a', { quote: 'v1' }), instance('b', { quote: 'v2' }),
      instance('c'), instance('d', {}), instance('e', { quote: 'v2' }, 'STALE')] })
    const view = render()
    await flushPromises()
    expect(list).toHaveBeenCalledWith('orders', true)
    expect(view.text()).toContain('匹配 1/4 · 无对应修订 2 · 未知 1')
    expect(view.text()).toContain('多修订混部')
    expect(view.text()).not.toContain('legacy')
    list.mockResolvedValueOnce({ data: [] })
    await view.get('button').trigger('click')
    await flushPromises()
    expect(view.text()).toContain('匹配 0/0')
    expect(view.text()).not.toContain('多修订混部')
    view.unmount()
  })

  it('clears previous evidence on refresh errors and rejects out-of-scope or invalid reports', async () => {
    list.mockResolvedValueOnce({ data: [instance('a', { quote: {} })] })
    const view = render()
    await flushPromises()
    expect(view.text()).toContain('匹配 0/1 · 无对应修订 0 · 未知 1')
    list.mockResolvedValueOnce({ data: [{ ...instance('a', { quote: 'v2' }), projectId: 8 }] })
    await view.get('button').trigger('click')
    await flushPromises()
    expect(view.text()).toContain('修订覆盖未知')
    expect(view.text()).not.toContain('匹配')
    list.mockRejectedValueOnce(new Error('offline'))
    await view.get('button').trigger('click')
    await flushPromises()
    expect(view.text()).toContain('修订覆盖未知')
    view.unmount()
  })
})
