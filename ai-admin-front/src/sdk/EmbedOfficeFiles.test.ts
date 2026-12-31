import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createEmbedTransport } from '../conversation/transports/createEmbedTransport'
import EmbedOfficeFiles from './EmbedOfficeFiles.vue'

const makeArtifact = (id: string, name: string) => ({
  id, name, size: 512, kind: 'UPLOAD' as const, version: 1,
  createdAt: 1700000000000, expiresAt: 1700086400000, inputIds: [],
})
const jsonResponse = (data: unknown) =>
  new Response(JSON.stringify({ code: 200, data }), { status: 200, headers: { 'Content-Type': 'application/json' } })
const baseProps = () => ({
  apiBase: 'https://api.test', sessionId: 'sess-1', disabled: false, refresh: 0,
  ensureSession: vi.fn(async () => 'sess-1'), resolveToken: vi.fn(async () => 'tok-1'),
})
const findToggle = (wrapper: Pick<VueWrapper, 'findAll'>) =>
  wrapper.findAll('button').find((button) => button.text().includes('办公文件'))!

describe('EmbedOfficeFiles', () => {
  let fetchMock = vi.fn(async (_input: RequestInfo | URL, _init?: RequestInit) => jsonResponse([]))
  beforeEach(() => {
    fetchMock = vi.fn(async (_input: RequestInfo | URL, _init?: RequestInit) => jsonResponse([]))
    vi.stubGlobal('fetch', fetchMock)
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('does not access server on mount and respects disabled prop', async () => {
    const props = { ...baseProps(), sessionId: '', disabled: true }
    const wrapper = mount(EmbedOfficeFiles, { props })
    await flushPromises()
    const toggle = findToggle(wrapper)
    expect(toggle.element.matches(':disabled')).toBe(true)
    await toggle.trigger('click')
    await flushPromises()
    expect(fetchMock).not.toHaveBeenCalled()
    expect(props.ensureSession).not.toHaveBeenCalled()
  })

  it('opens via button, lists files, without attaching previous files', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse([makeArtifact('file-1', 'report.xlsx')]))
    const wrapper = mount(EmbedOfficeFiles, { props: baseProps() })
    expect(fetchMock).not.toHaveBeenCalled()
    await findToggle(wrapper).trigger('click')
    await flushPromises()
    const [input, init] = fetchMock.mock.calls[0]
    const request = new Request(input, init)
    expect(request.url).toBe('https://api.test/chat/sessions/sess-1/files')
    expect(request.headers.get('authorization')).toBe('Bearer tok-1')
    expect(wrapper.text()).toContain('report.xlsx')
    expect(wrapper.emitted('select')?.slice(-1)[0]).toEqual([[]])
  })

  it('toggles file selection via checkboxes', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse([makeArtifact('file-1', 'one.xlsx'), makeArtifact('file-2', 'two.docx')]))
    const wrapper = mount(EmbedOfficeFiles, { props: baseProps() })
    await findToggle(wrapper).trigger('click')
    await flushPromises()
    const boxes = wrapper.findAll('input[type="checkbox"]')
    expect((boxes[0].element as HTMLInputElement).checked).toBe(false)
    await boxes[1].setValue(true)
    expect(wrapper.emitted('select')?.slice(-1)[0]).toEqual([['file-2']])
  })

  it('refreshes files from server while open', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse([])).mockResolvedValueOnce(jsonResponse([makeArtifact('file-2', 'output.pdf')]))
    const wrapper = mount(EmbedOfficeFiles, { props: baseProps() })
    await findToggle(wrapper).trigger('click')
    await flushPromises()
    expect(wrapper.emitted('select')?.slice(-1)[0]).toEqual([[]])
    await wrapper.setProps({ refresh: 1 })
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('output.pdf')
  })
})

describe('Office file message binding', () => {
  it.each([true, false])('sends only selected ids for stream=%s', async (preferStream) => {
    const payloads: Record<string, unknown>[] = []
    let selection: string[] | undefined
    const transport = createEmbedTransport({
      apiBase: '/api/embed', preferStream, getSessionId: () => 'chat', setSessionId: vi.fn(),
      tokenProvider: () => 'token', getOfficeFileIds: () => selection,
      fetchImpl: async (_url, init) => {
        payloads.push(JSON.parse(String(init?.body)))
        return preferStream ? new Response('event: message.completed\ndata: {"answer":"done"}\n\n', {
          headers: { 'content-type': 'text/event-stream' },
        }) : jsonResponse({ answer: 'ok' })
      },
    })
    for (const ids of [undefined, [], ['file-1']]) {
      selection = ids
      const events = []
      for await (const event of transport.startTurn({ message: 'report' })) events.push(event)
      expect(events[events.length - 1]?.type).toBe('turn.completed')
    }
    expect(payloads[0]).not.toHaveProperty('officeFileIds')
    const a2uiCapabilities = { catalogs: ['https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json', 'urn:reachai:typed-input:1'] }
    expect(payloads[1]).toEqual({ message: 'report', officeFileIds: [], a2uiVersion: '1.0', a2uiCapabilities })
    expect(payloads[2]).toEqual({ message: 'report', officeFileIds: ['file-1'], a2uiVersion: '1.0', a2uiCapabilities })
  })
})

describe('EmbedOfficeFiles sharing, inbox, and scheduled reports', () => {
  const baseUrl = 'https://api.test/chat/sessions/sess-1/files'
  const labels = { share: /^(?!.*同事分享).*分享/s, confirm: /确认|确定|同意|发送/, receive: /接收|导入|加入|存入/, dismiss: /忽略|移除|删除|清除|丢弃|拒绝|不再显示/ }
  let state = { files: [makeArtifact('file-1', 'budget.xlsx')], inbox: [makeArtifact('inbox-2', 'ignore.pdf'), makeArtifact('inbox-1', 'shared.docx')], reports: [makeArtifact('report-1', 'stale.csv')] }
  let calls: { method: string; url: string; auth: string | null; body: unknown }[] = []
  const findButton = (wrapper: VueWrapper, matcher: string | RegExp) => wrapper.findAll('button, [role="tab"]').find((button) => (typeof matcher === 'string' ? button.text().includes(matcher) : matcher.test(button.text())))
  const clickButton = async (wrapper: VueWrapper, matcher: string | RegExp) => {
    await findButton(wrapper, matcher)!.trigger('click')
    await flushPromises()
  }
  beforeEach(() => {
    state = { files: [makeArtifact('file-1', 'budget.xlsx')], inbox: [makeArtifact('inbox-2', 'ignore.pdf'), makeArtifact('inbox-1', 'shared.docx')], reports: [makeArtifact('report-1', 'stale.csv')] }
    calls = []
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const request = new Request(input, init)
      calls.push({ method: request.method, url: request.url, auth: request.headers.get('authorization'), body: JSON.parse((await request.text()) || 'null') })
      if (request.method === 'GET') return jsonResponse(request.url.endsWith('/inbox') ? state.inbox : request.url.endsWith('/reports') ? state.reports : state.files)
      if (request.url.endsWith('/receive')) state.files = [...state.files, request.url.includes('/inbox/') ? makeArtifact('copy-1', 'shared.docx') : makeArtifact('copy-2', 'daily.xlsx')]
      state.inbox = state.inbox.filter((item) => !request.url.includes(`/inbox/${item.id}`))
      state.reports = state.reports.filter((item) => !request.url.includes(`/reports/${item.id}`))
      return jsonResponse(request.url.endsWith('/receive') ? state.files[state.files.length - 1] : true)
    }))
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })
  it('requires explicit share consent and external employee id without public urls', async () => {
    const wrapper = mount(EmbedOfficeFiles, { props: baseProps() })
    await findToggle(wrapper).trigger('click')
    await flushPromises()
    await clickButton(wrapper, labels.share)
    expect(calls.some((call) => call.url.endsWith('/share'))).toBe(false)
    const recipientInput = wrapper.get('input.office-share-input')
    const sharePrompt = `${wrapper.text()} ${recipientInput.attributes('placeholder') ?? ''} ${recipientInput.attributes('aria-label') ?? ''}`
    expect(sharePrompt).toMatch(/24|副本|撤回/)
    expect(sharePrompt).toMatch(/外部|员工|工号|ID/i)
    await recipientInput.setValue('emp-ext-7')
    await clickButton(wrapper, labels.confirm)
    expect(wrapper.get('[role="status"]').text()).toContain('已发送副本给 emp-ext-7')
    expect(calls).toContainEqual({ method: 'POST', url: `${baseUrl}/file-1/share`, auth: 'Bearer tok-1', body: { recipientId: 'emp-ext-7' } })
    expect(wrapper.text()).not.toMatch(/https?:\/\//)
  })
  it('manages explicit inbox receive, scheduled reports refresh and receive, and dismiss', async () => {
    const wrapper = mount(EmbedOfficeFiles, { props: baseProps() })
    await findToggle(wrapper).trigger('click')
    await flushPromises()
    expect(wrapper.text()).not.toContain('shared.docx')
    await clickButton(wrapper, '同事分享')
    expect(wrapper.text()).toContain('shared.docx')
    expect(calls.some((call) => call.url.includes('/receive'))).toBe(false)
    expect(wrapper.emitted('select')?.slice(-1)[0]).toEqual([[]])
    await clickButton(wrapper, labels.dismiss)
    expect(wrapper.text()).not.toContain('ignore.pdf')
    await clickButton(wrapper, labels.receive)
    expect(wrapper.get('[role="status"]').text()).toContain('已接收')
    await clickButton(wrapper, '当前对话')
    expect(wrapper.text()).toContain('shared.docx')
    await clickButton(wrapper, '定时报表')
    expect(wrapper.text()).toContain('stale.csv')
    await clickButton(wrapper, labels.dismiss)
    expect(wrapper.text()).not.toContain('stale.csv')
    state.reports = [makeArtifact('report-2', 'daily.xlsx')]
    const countBeforeRefresh = calls.length
    await wrapper.setProps({ refresh: 1 })
    await flushPromises()
    expect(calls.length).toBeGreaterThan(countBeforeRefresh)
    expect(wrapper.text()).toContain('daily.xlsx')
    await clickButton(wrapper, labels.receive)
    expect(wrapper.get('[role="status"]').text()).toContain('已接收')
    await clickButton(wrapper, '当前对话')
    expect(wrapper.text()).toContain('daily.xlsx')
    expect(wrapper.text()).not.toContain('stale.csv')
    for (const [method, path] of [['GET', '/inbox'], ['DELETE', '/inbox/inbox-2'], ['POST', '/inbox/inbox-1/receive'], ['GET', '/reports'], ['DELETE', '/reports/report-1'], ['POST', '/reports/report-2/receive']] as const)
      expect(calls).toContainEqual(expect.objectContaining({ method, url: `${baseUrl}${path}`, auth: 'Bearer tok-1' }))
  })
})
