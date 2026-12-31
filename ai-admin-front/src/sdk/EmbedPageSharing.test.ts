import { mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createEmbedTransport } from '../conversation/transports/createEmbedTransport'
import EmbedPageSharing from './EmbedPageSharing.vue'

describe('page sharing', () => {
  const mountSharing = () => mount(EmbedPageSharing, {
    attachTo: document.body, props: { active: true, disabled: false, locale: 'zh-CN' },
  })
  let ui: ReturnType<typeof mountSharing>
  beforeEach(() => {
    vi.useFakeTimers()
    document.body.innerHTML = `<h1>采购登记</h1>
      <label>供应商<input id="supplier" value="测试供应商"></label>
      <table><thead><tr><th>物资</th><th>手机号</th><th>备注</th></tr></thead>
        <tbody><tr aria-selected="true"><td>桥架</td><td>13800138000</td>
        <td><span data-reachai-private><input value="internal"></span></td></tr></tbody></table>
      <div class="eaf-chat"><button>excluded</button></div>`
    ui = mountSharing()
  })
  afterEach(() => {
    ui.unmount()
    document.body.innerHTML = ''
    vi.useRealTimers()
  })

  async function approve() {
    await ui.get('.sharing-trigger').trigger('click')
    expect(ui.text()).toContain('采购登记')
    expect(ui.text()).not.toContain('测试供应商')
    await ui.findAll('.sharing-options button')[1].trigger('click')
    expect(ui.text()).toContain('测试供应商')
    expect(ui.text()).not.toMatch(/手机号|13800138000|internal|excluded/)
    await ui.get('.sharing-accept').trigger('click')
  }

  it('requires an interactive send and grants only the exact preview for one turn', async () => {
    await approve()
    const sent = ui.vm.take(true, true)
    expect(sent).toMatchObject({ includeDetails: true, boundPage: true, formValues: ['供应商: 测试供应商'],
      selectedRows: ['物资: 桥架'] })
    expect(ui.vm.take(true, true)).not.toHaveProperty('formValues')
    await approve()
    expect(ui.vm.take(false, false)).not.toHaveProperty('formValues')
    expect(ui.vm.take(true, false)).not.toHaveProperty('formValues')
  })

  it('rejects changed, expired, reset or paused previews, without replaying them on resume', async () => {
    await approve()
    const input = document.querySelector<HTMLInputElement>('#supplier')!
    input.value = '另一家'
    expect(ui.vm.take(true, false)).not.toHaveProperty('formValues')
    input.value = '测试供应商'
    await approve()
    await vi.advanceTimersByTimeAsync(120001)
    expect(ui.vm.take(true, false)).not.toHaveProperty('formValues')
    await approve()
    ui.vm.reset()
    expect(ui.vm.take(true, false)).not.toHaveProperty('formValues')
    await approve()
    await ui.get('.sharing-pause').trigger('click')
    expect(ui.vm.take(true, false)).toBeUndefined()
    await ui.get('.sharing-pause').trigger('click')
    expect(ui.vm.take(true, false)).not.toHaveProperty('visibleRows')
    await ui.setProps({ active: false })
    expect(ui.vm.take(true, false)).toBeUndefined()
  })

  it.each([true, false])('captures once and avoids copying reviewed data to a new session (stream=%s)', async preferStream => {
    const bodies: Record<string, unknown>[] = []
    const read = vi.fn(() => ui.vm.take(true, false))
    let session: string | undefined = 'old'
    const transport = createEmbedTransport({
      apiBase: '/api/embed', preferStream, getSessionId: () => session, setSessionId: value => { session = value },
      tokenProvider: () => 'token', getPageObservation: read,
      fetchImpl: async (url, init) => {
        bodies.push(JSON.parse(String(init?.body)))
        if (String(url).endsWith('/sessions')) return Response.json({ code: 200, data: { sessionId: 'new' } })
        if (String(url).includes('/old/')) return new Response(null, { status: 401 })
        return preferStream ? new Response('event: message.completed\ndata: {"answer":"done"}\n\n',
          { headers: { 'content-type': 'text/event-stream' } }) : Response.json({ code: 200, data: { answer: 'done' } })
      },
    })
    await approve()
    const events = []
    for await (const event of transport.startTurn({ message: '看选中行' })) events.push(event.type)
    expect(events[events.length - 1]).toBe('turn.completed')
    expect(read).toHaveBeenCalledTimes(1)
    expect(bodies[0]).toMatchObject({ pageObservation: { includeDetails: true } })
    expect(bodies).toHaveLength(3)
    expect(bodies[1]).not.toHaveProperty('pageObservation')
    expect(bodies[2]).not.toHaveProperty('pageObservation')
  })

  it('reuses one approved sample for a same-session protocol fallback', async () => {
    await approve()
    const read = vi.fn(() => ui.vm.take(true, false))
    const bodies: Record<string, unknown>[] = []
    const transport = createEmbedTransport({
      apiBase: '/api/embed', preferStream: true, getSessionId: () => 'chat', setSessionId: vi.fn(),
      tokenProvider: () => 'token', getPageObservation: read,
      fetchImpl: async (_url, init) => {
        bodies.push(JSON.parse(String(init?.body)))
        return bodies.length === 1 ? new Response(null, { status: 405 }) : Response.json({ code: 200, data: { answer: 'done' } })
      },
    })
    const events = []
    for await (const event of transport.startTurn({ message: '看选中行' })) events.push(event.type)
    expect(events[events.length - 1]).toBe('turn.completed')
    expect(read).toHaveBeenCalledTimes(1)
    expect(bodies[1]).toEqual(bodies[0])
    expect(bodies[1]).toMatchObject({ pageObservation: { selectedRows: ['物资: 桥架'] } })
  })
})
