import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import EmployeeAssistant from './EmployeeAssistant.vue'

describe('hosted employee assistant', () => {
  afterEach(() => vi.unstubAllGlobals())
  it('attaches only after a successful explicit claim and restores visible history without resending a turn', async () => {
    const urls: string[] = []
    vi.stubGlobal('fetch', vi.fn(async (url: string) => {
      urls.push(url)
      const data = url.endsWith('/token') ? { token: 'fresh', agentId: 'local', expiresIn: 120, expiresAt: '2030-01-01T00:00:00Z' }
        : { epoch: '1', messages: [{ id: '2', text: '之前的采购单', role: 'user', createdAt: '2026-05-01' }] }
      return new Response(JSON.stringify({ code: 200, data }))
    }))
    const resume = vi.fn(async () => 'origin')
    const page = mount(EmployeeAssistant, { props: { getToken: async () => 'portal', resume } })
    await flushPromises()
    expect(resume).toHaveBeenCalledWith('fresh', expect.anything())
    expect(urls).toEqual(['/api/employee-portal/assistant/token', '/api/embed/chat/options', '/api/embed/chat/sessions/origin/history?limit=100&a2uiVersion=1.0'])
    expect(page.text()).toContain('之前的采购单')
    page.unmount()
  })

  it('does not fall back to a different session on takeover conflict', async () => {
    const request = vi.fn(async (_url: string) => new Response(JSON.stringify({ code: 200, data: { token: 'fresh', agentId: 'local', expiresIn: 120, expiresAt: '2030-01-01T00:00:00Z' } })))
    vi.stubGlobal('fetch', request)
    const page = mount(EmployeeAssistant, { props: {
      getToken: async () => 'portal', resume: async () => { throw new Error('busy') },
    } })
    await flushPromises()
    expect(page.emitted('resumeFailed')).toHaveLength(1)
    expect(request.mock.calls.map(([url]) => url)).toEqual([
      '/api/employee-portal/assistant/token', '/api/embed/chat/options',
    ])
    page.unmount()
  })
  it('isolates each assistant in a new page and requests only the selected grant', async () => {
    const messages: Array<{ pageInstanceId: string; agentId?: string }> = []
    const fetchMock = vi.fn(async (path: string, init?: RequestInit) => {
      if (path.endsWith('/chat/options')) return new Response(JSON.stringify({ code: 200, data: { modelSelectionMode: 'FIXED' } }))
      expect(init?.headers).toMatchObject({ Authorization: 'Bearer portal' })
      const data = path.endsWith('/apps') ? [{ agentId: 'stock', name: '查库存', systems: ['WMS'] }] : (() => {
        const body = JSON.parse(String(init?.body))
        messages.push(body)
        return { token: body.agentId ? 'hosted.signed' : 'local', agentId: body.agentId || 'local', expiresIn: 120, expiresAt: '2030-01-01T00:00:00Z' }
      })()
      return new Response(JSON.stringify({ code: 200, data }))
    })
    vi.stubGlobal('fetch', fetchMock)
    const page = mount(EmployeeAssistant, { props: { getToken: async () => 'portal' } })
    await flushPromises()
    expect(messages).toHaveLength(1)
    expect(messages[0].agentId).toBeUndefined()
    await page.get('select').setValue('stock')
    await flushPromises()
    expect(messages[1].agentId).toBe('stock')
    expect(page.findComponent({ name: 'EmbedOfficeFiles' }).exists()).toBe(false)
    expect(page.text()).toContain('只读查询')
    await page.get('select').setValue('')
    await flushPromises()
    expect(messages[2].agentId).toBeUndefined()
    expect(new Set(messages.map(row => row.pageInstanceId)).size).toBe(3)
    page.unmount()
  })
})
