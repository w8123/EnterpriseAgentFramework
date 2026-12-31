import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest'
import { createEafChat as createEafChatWithShortcuts } from './eafChat'
import { createEafPageBridge } from './eafPageBridge'

// These facade tests script each transport request. Option discovery has its own integration tests.
vi.mock('./embedChatOptions', () => ({ fetchEmbedChatOptions: async () => null }))

function sse(chunks: string[]) {
  const encoder = new TextEncoder()
  return new Response(new ReadableStream({
    start(controller) {
      for (const chunk of chunks) controller.enqueue(encoder.encode(chunk))
      controller.close()
    },
  }), {
    status: 200,
    headers: { 'Content-Type': 'text/event-stream' },
  })
}

function sessionResponse(sessionId = 'sess-1') {
  return new Response(JSON.stringify({ code: 200, data: { sessionId } }), { status: 200 })
}

function pageActionClaimResponse(requestId: string, actionKey: string) {
  return new Response(JSON.stringify({ code: 200, data: { claimed: true, status: 'EXECUTING', requestId, actionKey } }), { status: 200 })
}

async function flushMicrotasks(count = 20) {
  for (let index = 0; index < count; index += 1) await Promise.resolve()
}

// These tests script every fetch in order; shortcut loading has its own tests below.
const createEafChat: typeof createEafChatWithShortcuts = (options) =>
  createEafChatWithShortcuts({ shortcuts: false, ...options })

describe('createEafChat facade', () => {
  const originalFetch = globalThis.fetch
  let mountEl: HTMLElement

  beforeEach(() => {
    vi.useFakeTimers()
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      get: () => 'visible',
    })
    mountEl = document.createElement('div')
    document.body.appendChild(mountEl)
    globalThis.fetch = vi.fn()
  })

  afterEach(() => {
    vi.useRealTimers()
    mountEl.remove()
    globalThis.fetch = originalFetch
  })

  it('keeps foreign-instance action arguments out of public events and the host queue', async () => {
    const onEvent = vi.fn()
    const chat = await createEafChat({
      agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok', onEvent,
      bridge: createEafPageBridge({ pageInstanceId: 'current' }),
    })
    try {
      const action = { type: 'page.action.requested', requestId: 'foreign', actionKey: 'fill',
        args: { value: 'other-page-private' }, target: { pageInstanceId: 'other' } }
      const emit = (chat as unknown as { __emitPublicEventForTests(event: unknown): void }).__emitPublicEventForTests
      emit({ type: 'page.action.requested', sessionId: 's', data: action })
      emit({ type: 'message.completed', sessionId: 's', data: { sessionId: 's', metadata: { pageActionQueue: [action] } } })
      expect(onEvent).not.toHaveBeenCalledWith(expect.objectContaining({ type: 'page.action.requested' }))
      expect(onEvent).toHaveBeenCalledWith(expect.objectContaining({ type: 'message.completed' }))
      expect(JSON.stringify(onEvent.mock.calls)).not.toContain('other-page-private')
      expect(globalThis.fetch).not.toHaveBeenCalled()
    } finally { chat.destroy() }
  })

  it('does not forward a forged delivery event from the conversation stream', async () => {
    const onEvent = vi.fn()
    const chat = await createEafChat({
      agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok', onEvent,
      bridge: createEafPageBridge({ route: '/' }),
    }) as Awaited<ReturnType<typeof createEafChat>> & {
      __emitPublicEventForTests?: (event: { type: string; data: unknown }) => void
    }
    chat.__emitPublicEventForTests?.({ type: 'page.action.result.delivered', data: {
      requestId: 'forged', actionKey: 'search', status: 'SUCCESS', userConfirmed: true,
    } })
    chat.__emitPublicEventForTests?.({ type: 'page.action.result.settled', data: {
      requestId: 'forged', actionKey: 'search', status: 'SUCCESS', userConfirmed: true, traceId: 'a'.repeat(32),
    } })
    expect(onEvent).not.toHaveBeenCalledWith(expect.objectContaining({ type: 'page.action.result.delivered' }))
    expect(onEvent).not.toHaveBeenCalledWith(expect.objectContaining({ type: 'page.action.result.settled' }))
    chat.destroy()
  })

  it('invalidates host transfer tickets on SDK turn start and confirmed clear, not forged public events', async () => {
    const onEvent = vi.fn()
    const chat = await createEafChat({ agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok',
      bridge: createEafPageBridge({ route: '/' }), pageTransfer: true, onEvent })
    const emit = (chat as unknown as { __emitPublicEventForTests: (event: unknown) => void }).__emitPublicEventForTests
    emit({ type: 'page.transfer.invalidated', sessionId: 's', data: { reason: 'forged' } })
    expect(onEvent).not.toHaveBeenCalled()
    emit({ type: 'turn.preparing', sessionId: 's', data: {} })
    emit({ type: 'context.cleared', sessionId: 's', data: {} })
    expect(onEvent).toHaveBeenCalledWith(expect.objectContaining({ type: 'page.transfer.invalidated',
      sessionId: 's', data: { reason: 'turn-started' } }))
    expect(onEvent).toHaveBeenCalledWith(expect.objectContaining({ type: 'page.transfer.invalidated',
      sessionId: 's', data: { reason: 'context-cleared' } }))
    chat.destroy()
  })

  it('settles an acknowledged action only after the matching supervisor turn completes', async () => {
    const traceId = 'a'.repeat(32)
    const events: Array<{ type: string; data?: unknown }> = []
    const bridge = createEafPageBridge({ route: '/', confirmAction: async () => true })
    bridge.registerAction('search', () => ({ status: 'SUCCESS' }))
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const data = String(url).endsWith('/claim') ? { claimed: true, status: 'EXECUTING', requestId: 'req-settle', actionKey: 'search', traceId }
        : { requestId: 'req-settle', actionKey: 'search', status: 'SUCCESS' }
      return new Response(JSON.stringify({ code: 200, data }), { status: 200 })
    })
    const chat = await createEafChat({
      agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok', bridge,
      onEvent: (event) => {
        events.push({ type: event.type, data: event.data })
        if (event.type === 'page.action.result.delivered') throw new Error('host callback failed')
      },
    }) as Awaited<ReturnType<typeof createEafChat>> & {
      __emitPublicEventForTests?: (event: { type: string; data: unknown; sessionId?: string; turnId?: string; terminal?: boolean }) => void
    }
    await flushMicrotasks()
    chat.__emitPublicEventForTests?.({ type: 'turn.started', sessionId: 'sess-1', turnId: 'turn-1', data: {} })
    chat.__emitPublicEventForTests?.({ type: 'page.action.requested', sessionId: 'sess-1', data: {
      type: 'page.action.requested', requestId: 'req-settle', actionKey: 'search', confirm: true,
      metadata: { traceId },
    } })
    await flushMicrotasks(50)
    expect(events.filter((event) => event.type === 'page.action.result.delivered')).toHaveLength(1)
    expect(events.filter((event) => event.type === 'page.action.result.settled')).toHaveLength(0)
    chat.__emitPublicEventForTests?.({ type: 'message.completed', sessionId: 'sess-1', turnId: 'turn-1', terminal: false,
      data: { sessionId: 'sess-1', metadata: { traceId, code: 'SUPERVISOR_COMPLETED' } } })
    await flushMicrotasks()
    expect(events.filter((event) => event.type === 'page.action.result.settled')).toHaveLength(0)
    chat.__emitPublicEventForTests?.({ type: 'message.completed', sessionId: 'sess-1', turnId: 'turn-1', terminal: true,
      data: { sessionId: 'sess-1', metadata: { traceId, code: 'SUPERVISOR_COMPLETED' } } })
    await flushMicrotasks()
    expect(events.filter((event) => event.type === 'page.action.result.settled')).toEqual([{
      type: 'page.action.result.settled', data: {
        requestId: 'req-settle', actionKey: 'search', status: 'SUCCESS', userConfirmed: true, traceId,
      },
    }])
    chat.destroy()
  })

  it('correlates real completion-stream metadata with the Control claim and result ACK', async () => {
    const traceId = 'b'.repeat(32)
    const events: Array<{ type: string; data?: unknown }> = []
    const bridge = createEafPageBridge({ route: '/', confirmAction: async () => true })
    bridge.registerAction('search', () => ({ status: 'SUCCESS' }))
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.endsWith('/chat/sessions')) return sessionResponse('sess-real')
      if (path.includes('/messages/stream')) return sse([
        `event: message.completed\ndata: ${JSON.stringify({ sessionId: 'sess-real', answer: 'ok', metadata: {
          code: 'SUPERVISOR_COMPLETED', traceId, pageActionQueue: [{
            type: 'page.action.requested', requestId: 'req-real', actionKey: 'search', confirm: true, metadata: { traceId },
          }],
        } })}\n\n`,
      ])
      if (path.endsWith('/claim')) return new Response(JSON.stringify({ code: 200, data: {
        claimed: true, status: 'EXECUTING', requestId: 'req-real', actionKey: 'search', traceId,
      } }), { status: 200 })
      if (path.endsWith('/result')) return new Response(JSON.stringify({ code: 200, data: {
        requestId: 'req-real', actionKey: 'search', status: 'SUCCESS',
      } }), { status: 200 })
      return new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 })
    })
    const chat = await createEafChat({ agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok', bridge,
      onEvent: (event) => events.push({ type: event.type, data: event.data }) })
    await chat.send('search')
    await flushMicrotasks(60)
    expect(events.filter((event) => event.type === 'page.action.result.settled')).toEqual([{
      type: 'page.action.result.settled', data: {
        requestId: 'req-real', actionKey: 'search', status: 'SUCCESS', userConfirmed: true, traceId,
      },
    }])
    chat.destroy()
  })

  it('suppresses a queued settlement when a newer turn starts before its callback', async () => {
    const traceId = 'c'.repeat(32)
    const events: Array<{ type: string }> = []
    const bridge = createEafPageBridge({ route: '/', confirmAction: async () => true })
    bridge.registerAction('search', () => ({ status: 'SUCCESS' }))
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => new Response(JSON.stringify({ code: 200, data:
      String(url).endsWith('/claim')
        ? { claimed: true, status: 'EXECUTING', requestId: 'old', actionKey: 'search', traceId }
        : { requestId: 'old', actionKey: 'search', status: 'SUCCESS' },
    }), { status: 200 }))
    const chat = await createEafChat({ agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok', bridge,
      onEvent: (event) => events.push({ type: event.type }) }) as Awaited<ReturnType<typeof createEafChat>> & {
      __emitPublicEventForTests?: (event: { type: string; data: unknown; sessionId?: string; turnId?: string; terminal?: boolean }) => void
    }
    await flushMicrotasks()
    chat.__emitPublicEventForTests?.({ type: 'turn.started', sessionId: 'sess', turnId: 'old-turn', data: {} })
    chat.__emitPublicEventForTests?.({ type: 'page.action.requested', sessionId: 'sess', data: {
      type: 'page.action.requested', requestId: 'old', actionKey: 'search', confirm: true, metadata: { traceId },
    } })
    await flushMicrotasks(50)
    chat.__emitPublicEventForTests?.({ type: 'message.completed', sessionId: 'sess', turnId: 'old-turn', terminal: true,
      data: { sessionId: 'sess', metadata: { traceId, code: 'SUPERVISOR_COMPLETED' } } })
    chat.__emitPublicEventForTests?.({ type: 'turn.preparing', sessionId: 'sess', data: {} })
    await flushMicrotasks()
    expect(events.filter((event) => event.type === 'page.action.result.settled')).toHaveLength(0)
    chat.destroy()
  })

  it('opens AI connections from the header overflow (···) menu and restores focus on Escape', async () => {
    ;(globalThis.fetch as any).mockImplementation(async () => new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 }))
    const chat = await createEafChat({
      agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok',
      bridge: createEafPageBridge({ route: '/' }),
    })
    await flushMicrotasks()
    const moreBtn = mountEl.querySelector<HTMLButtonElement>('.eaf-chat__more')!
    expect(moreBtn.disabled).toBe(false)
    expect(moreBtn.hidden).toBe(false)
    expect(moreBtn.getAttribute('aria-expanded')).toBe('false')
    moreBtn.focus()
    moreBtn.click()
    await flushMicrotasks()
    expect(moreBtn.getAttribute('aria-expanded')).toBe('true')
    const aiToolItem = mountEl.querySelector<HTMLButtonElement>('[data-reachai-part="menu-ai-tools"]')!
    expect(aiToolItem).toBeTruthy()
    expect(aiToolItem.textContent).toContain('在我的 AI 工具中使用')
    aiToolItem.click()
    await flushMicrotasks()
    expect(mountEl.querySelector('[data-reachai-part="more-menu"]')).toBeNull()
    const panel = mountEl.querySelector<HTMLElement>('.eaf-aitool')!
    expect(panel).toBeTruthy()
    expect(document.activeElement).toBe(panel)
    panel.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await flushMicrotasks()
    expect(mountEl.querySelector('.eaf-aitool')).toBeNull()
    expect(document.activeElement).toBe(moreBtn)
    chat.destroy()
  })

  it('omits the AI tool menu item when aiTools is disabled and hides more button when no items exist yet', async () => {
    const chat = await createEafChat({
      agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok', aiTools: false,
      bridge: createEafPageBridge({ route: '/' }),
    })
    await flushMicrotasks()
    const moreBtn = mountEl.querySelector<HTMLButtonElement>('.eaf-chat__more')!
    expect(moreBtn.hidden).toBe(false)
    moreBtn.click()
    await flushMicrotasks()
    expect(mountEl.querySelector('[data-reachai-part="menu-ai-tools"]')).toBeNull()
    expect(mountEl.querySelector('[data-reachai-part="menu-memories"]')).toBeTruthy()
    chat.destroy()

    mountEl.innerHTML = ''
    const minimalChat = await createEafChat({
      agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok', aiTools: false, memories: false,
      bridge: createEafPageBridge({ route: '/' }),
    })
    await flushMicrotasks()
    expect(mountEl.querySelector<HTMLButtonElement>('.eaf-chat__more')?.hidden).toBe(true)
    minimalChat.destroy()
  })

  it('supports host-owned custom triggers via launcher: false, client.isOpen(), and onOpenChange', async () => {
    const openStates: boolean[] = []
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      position: 'bottom-right',
      initialOpen: false,
      launcher: false,
      onOpenChange: (open) => openStates.push(open),
      bridge: createEafPageBridge({ route: '/' }),
    })
    await flushMicrotasks()
    const root = mountEl.querySelector<HTMLElement>('.eaf-chat')!
    const launcherWrap = root.querySelector<HTMLElement>('.eaf-chat__launcher-wrap')!
    expect(root.dataset.launcherVariant).toBe('none')
    expect(chat.isOpen()).toBe(false)
    expect(launcherWrap.hidden).toBe(true)

    chat.open()
    expect(chat.isOpen()).toBe(true)
    expect(root.dataset.open).toBe('true')
    expect(openStates).toEqual([true])

    root.querySelector<HTMLButtonElement>('.eaf-chat__minimize')!.click()
    expect(chat.isOpen()).toBe(false)
    expect(root.dataset.open).toBe('false')
    expect(launcherWrap.hidden).toBe(true)
    expect(openStates).toEqual([true, false])
    chat.destroy()
  })

  it('exposes context clear using the current authenticated session', async () => {
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      if (String(url).endsWith('/chat/sessions')) return sessionResponse('sess-clear')
      if (String(url).endsWith('/context/clear')) return new Response(null, { status: 204 })
      return sse(['event: message.completed\ndata: {"sessionId":"sess-clear","answer":"ok","metadata":{}}\n\n'])
    })
    const chat = await createEafChat({
      agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok',
      bridge: createEafPageBridge({ route: '/' }),
    })
    await chat.send('hello')
    await chat.clearContext()
    const call = (globalThis.fetch as any).mock.calls.find(([url]: [string]) => String(url).endsWith('/context/clear'))
    expect(call[0]).toContain('/chat/sessions/sess-clear/context/clear')
    expect(call[1]).toMatchObject({ method: 'POST', headers: { Authorization: 'Bearer tok' } })
    chat.destroy()
  })

  it('mounts the launcher before the initial tokenProvider settles', async () => {
    let resolveToken: ((token: string) => void) | undefined
    const tokenProvider = vi.fn(() => new Promise<string>((resolve) => {
      resolveToken = resolve
    }))

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider,
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      position: 'bottom-right',
      initialOpen: false,
    })

    await flushMicrotasks()
    const root = mountEl.querySelector('.eaf-chat') as HTMLElement
    const status = root.querySelector('.eaf-chat__connection-status') as HTMLElement
    expect(root).toBeTruthy()
    expect(root.dataset.authState).toBe('loading')
    expect(status.hidden).toBe(false)
    expect(globalThis.fetch).not.toHaveBeenCalled()

    resolveToken?.('tok')
    await flushMicrotasks()
    expect(root.dataset.authState).toBe('ready')
    expect(status.hidden).toBe(true)
    chat.destroy()
  })

  it('passes the SDK page identity to tokenProvider and reuses it for session creation', async () => {
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(sessionResponse('sess-page-identity'))
      .mockResolvedValueOnce(sse([
        'event: message.completed\ndata: {"sessionId":"sess-page-identity","answer":"ok","metadata":{}}\n\n',
      ]))
    const tokenProvider = vi.fn(() => 'tok')
    const bridge = createEafPageBridge({
      pageInstanceId: 'page-exact-001',
      route: '/teams/current',
    })

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider,
      apiBase: 'http://localhost/embed',
      bridge,
      page: {
        pageKey: 'teamArchive.list',
        origin: 'https://business.example.com',
      },
    })
    await flushMicrotasks()

    expect(tokenProvider).toHaveBeenCalledWith(expect.objectContaining({
      reason: 'initial',
      attempt: 1,
      pageKey: 'teamArchive.list',
      pageInstanceId: 'page-exact-001',
      route: '/teams/current',
      origin: 'https://business.example.com',
    }))

    await chat.send('hello')
    const sessionInit = (globalThis.fetch as any).mock.calls[0][1] as RequestInit
    expect(JSON.parse(String(sessionInit.body))).toEqual(expect.objectContaining({
      pageKey: 'teamArchive.list',
      pageInstanceId: 'page-exact-001',
      route: '/teams/current',
    }))
    chat.destroy()
  })

  it.each([
    { code: 0, data: {} },
    { code: 200, data: { source: 'SDK', page: { pageKey: 'erp.stock' }, actions: [] } },
    { source: 'SDK', page: { pageKey: 'other' }, actions: [] },
    { source: 'SDK', page: { pageKey: 'erp.stock' } },
    { source: 'SDK', page: { pageKey: 'erp.stock' }, actions: [null] },
  ])('rejects a malformed or unrelated page registration receipt %#', async payload => {
    const chat = await createEafChat({
      agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok-page',
      pageRegistry: { registerOnStart: false }, page: { pageKey: 'erp.stock' },
    })
    try {
      await flushMicrotasks()
      vi.mocked(globalThis.fetch).mockResolvedValueOnce(Response.json(payload))
      await expect(chat.registerPageCatalog()).rejects.toThrow('Page catalog registration failed')
    } finally { chat.destroy() }
  })

  it('waits for the current token on manual registration without creating a session', async () => {
    let release!: (value: string) => void
    const provider = vi.fn(() => new Promise<string>(resolve => { release = resolve }))
    vi.mocked(globalThis.fetch).mockResolvedValueOnce(Response.json({
      source: 'SDK', page: { pageKey: 'erp.stock' }, actions: [],
    }))
    const chat = await createEafChat({
      agentId: 'agent-1', mount: mountEl, tokenProvider: provider,
      pageRegistry: { registerOnStart: false }, page: { pageKey: 'erp.stock' },
    })
    try {
      const pending = chat.registerPageCatalog()
      await flushMicrotasks()
      expect(globalThis.fetch).not.toHaveBeenCalled()
      release('current-page')
      await pending
      expect(provider).toHaveBeenCalledTimes(1)
      expect(globalThis.fetch).toHaveBeenCalledExactlyOnceWith(expect.stringMatching(/\/pages\/register$/), expect.objectContaining({
        headers: expect.objectContaining({ Authorization: 'Bearer current-page' }),
      }))
      expect(chat.sessionId).toBeNull()
    } finally { chat.destroy() }
  })

  it('registers the page catalog with the embed token instead of a project secret', async () => {
    ;(globalThis.fetch as any).mockResolvedValue(Response.json({ source: 'SDK', page: { pageKey: 'erp.stock' }, actions: [] }))
    const bridge = createEafPageBridge({ pageInstanceId: 'page-1', route: '/erp/stock' })

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok-page',
      apiBase: 'https://reachai.example.com',
      bridge,
      pageRegistry: {},
      page: { pageKey: 'erp.stock', name: '库存', origin: 'https://forged.example.com' },
    })
    await flushMicrotasks()
    await vi.advanceTimersByTimeAsync(0)
    await flushMicrotasks()

    const call = (globalThis.fetch as any).mock.calls.find((args: unknown[]) =>
      String(args[0]).endsWith('/pages/register'))
    expect(call?.[0]).toBe('https://reachai.example.com/api/embed/pages/register')
    const init = call?.[1] as RequestInit
    const headers = init.headers as Record<string, string>
    expect(headers.Authorization).toBe('Bearer tok-page')
    expect(Object.keys(headers).some((name) => name.startsWith('X-ReachAI'))).toBe(false)
    const body = JSON.parse(String(init.body))
    expect(body).toEqual(expect.objectContaining({ pageKey: 'erp.stock', replaceActions: true }))
    expect(body).not.toHaveProperty('pageInstanceId')
    expect(body.origin).toBeUndefined()
    chat.destroy()
  })

  it('keeps the dynamic launcher and conversation panel mutually exclusive', async () => {
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      position: 'bottom-right',
      initialOpen: false,
    })
    await flushMicrotasks()

    const root = mountEl.querySelector<HTMLElement>('.eaf-chat')!
    const panel = root.querySelector<HTMLElement>('.eaf-chat__panel')!
    const launcherWrap = root.querySelector<HTMLElement>('.eaf-chat__launcher-wrap')!
    const launcher = root.querySelector<HTMLButtonElement>('.eaf-chat__launcher')!
    const minimize = root.querySelector<HTMLButtonElement>('.eaf-chat__minimize')!

    expect(root.classList.contains('eaf-chat--closed')).toBe(true)
    expect(panel.hidden).toBe(true)
    expect(launcherWrap.hidden).toBe(false)
    expect(root.dataset.launcherState).toBe('idle')

    launcher.click()
    expect(root.classList.contains('eaf-chat--closed')).toBe(false)
    expect(panel.hidden).toBe(false)
    expect(launcherWrap.hidden).toBe(true)

    minimize.click()
    expect(panel.hidden).toBe(true)
    expect(launcherWrap.hidden).toBe(false)

    chat.open()
    expect(panel.hidden).toBe(false)
    expect(launcherWrap.hidden).toBe(true)
    chat.close()
    expect(panel.hidden).toBe(true)
    expect(launcherWrap.hidden).toBe(false)
    chat.destroy()
  })

  it('supports keyboard resizing from the floating panel anchor', async () => {
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      position: 'bottom-right',
    })
    await flushMicrotasks()

    const root = mountEl.querySelector<HTMLElement>('.eaf-chat')!
    const panel = root.querySelector<HTMLElement>('.eaf-chat__panel')!
    const resizeHandle = root.querySelector<HTMLButtonElement>('.eaf-chat__resize-handle')!
    vi.spyOn(panel, 'getBoundingClientRect').mockImplementation(() => {
      const width = Number.parseFloat(root.style.getPropertyValue('--reachai-chat-user-width')) || 380
      const height = Number.parseFloat(root.style.getPropertyValue('--reachai-chat-user-height')) || 560
      return { width, height, top: 0, right: width, bottom: height, left: 0, x: 0, y: 0, toJSON: () => ({}) }
    })

    expect(resizeHandle.dataset.resizeAnchor).toBe('north-west')
    resizeHandle.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowLeft', bubbles: true }))
    resizeHandle.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowUp', bubbles: true }))

    expect(root.style.getPropertyValue('--reachai-chat-user-width')).toBe('396px')
    expect(root.style.getPropertyValue('--reachai-chat-user-height')).toBe('576px')
    expect(resizeHandle.getAttribute('aria-label')).toBe('调整对话框大小，当前 396 × 576')
    chat.destroy()
  })

  it('drags the floating panel from its header and keeps it inside the viewport', async () => {
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      position: 'bottom-right',
    })
    await flushMicrotasks()

    const root = mountEl.querySelector<HTMLElement>('.eaf-chat')!
    const panel = root.querySelector<HTMLElement>('.eaf-chat__panel')!
    const header = root.querySelector<HTMLElement>('.eaf-chat__header')!
    const minimize = root.querySelector<HTMLButtonElement>('.eaf-chat__minimize')!
    const width = 380
    const height = 560
    const initialLeft = window.innerWidth - width - 16
    const initialTop = window.innerHeight - height - 16
    vi.spyOn(panel, 'getBoundingClientRect').mockImplementation(() => {
      const customLeft = Number.parseFloat(panel.style.left)
      const customTop = Number.parseFloat(panel.style.top)
      const left = Number.isFinite(customLeft) ? customLeft : initialLeft
      const top = Number.isFinite(customTop) ? customTop : initialTop
      return { width, height, top, right: left + width, bottom: top + height, left, x: left, y: top, toJSON: () => ({}) }
    })

    const pointerId = 17
    const startX = initialLeft + 120
    const startY = initialTop + 24
    header.dispatchEvent(new PointerEvent('pointerdown', {
      bubbles: true,
      button: 0,
      clientX: startX,
      clientY: startY,
      isPrimary: true,
      pointerId,
    }))
    window.dispatchEvent(new PointerEvent('pointermove', {
      clientX: startX - 240,
      clientY: startY - 100,
      isPrimary: true,
      pointerId,
    }))
    window.dispatchEvent(new PointerEvent('pointerup', { isPrimary: true, pointerId }))

    expect(panel.style.left).toBe(`${Math.round(initialLeft - 240)}px`)
    expect(panel.style.top).toBe(`${Math.round(initialTop - 100)}px`)
    expect(panel.style.right).toBe('auto')
    expect(panel.style.bottom).toBe('auto')
    expect(root.classList.contains('eaf-chat--user-positioned')).toBe(true)
    expect(root.classList.contains('eaf-chat--panel-dragging')).toBe(false)

    const settledLeft = panel.style.left
    const settledTop = panel.style.top
    minimize.dispatchEvent(new PointerEvent('pointerdown', {
      bubbles: true,
      button: 0,
      clientX: 10,
      clientY: 10,
      isPrimary: true,
      pointerId: 18,
    }))
    window.dispatchEvent(new PointerEvent('pointermove', {
      clientX: 200,
      clientY: 200,
      isPrimary: true,
      pointerId: 18,
    }))
    expect(panel.style.left).toBe(settledLeft)
    expect(panel.style.top).toBe(settledTop)

    header.dispatchEvent(new PointerEvent('pointerdown', {
      bubbles: true,
      button: 0,
      clientX: 100,
      clientY: 100,
      isPrimary: true,
      pointerId: 19,
    }))
    window.dispatchEvent(new PointerEvent('pointermove', {
      clientX: -2000,
      clientY: -2000,
      isPrimary: true,
      pointerId: 19,
    }))
    window.dispatchEvent(new PointerEvent('pointerup', { isPrimary: true, pointerId: 19 }))
    expect(panel.style.left).toBe('12px')
    expect(panel.style.top).toBe('12px')
    chat.destroy()
  })

  it('marks a completed background response unread until the launcher opens', async () => {
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(sessionResponse('sess-unread'))
      .mockResolvedValueOnce(sse([
        'event: message.completed\ndata: {"sessionId":"sess-unread","answer":"ok","metadata":{}}\n\n',
      ]))
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      position: 'bottom-right',
      initialOpen: false,
    })
    await flushMicrotasks()

    const root = mountEl.querySelector<HTMLElement>('.eaf-chat')!
    await chat.send('hello')
    expect(root.dataset.launcherState).toBe('unread')

    root.querySelector<HTMLButtonElement>('.eaf-chat__launcher')!.click()
    expect(root.dataset.launcherState).toBe('idle')
    chat.destroy()
  })

  it.each([
    ['empty token', () => '', 'TOKEN_PROVIDER_EMPTY'],
    ['broker 401', () => Promise.reject(Object.assign(new Error('broker unauthorized'), { status: 401 })), 'TOKEN_PROVIDER_UNAUTHORIZED'],
    ['broker 502', () => Promise.reject(Object.assign(new Error('bad gateway'), { status: 502 })), 'TOKEN_PROVIDER_UNAVAILABLE'],
    ['network failure', () => Promise.reject(new TypeError('Failed to fetch')), 'TOKEN_PROVIDER_NETWORK_ERROR'],
    ['Axios 503', () => Promise.reject(Object.assign(new Error('Request failed with status code 503'), { code: 'ERR_BAD_RESPONSE', response: { status: 503 } })), 'TOKEN_PROVIDER_UNAVAILABLE'],
    ['Axios network error', () => Promise.reject(Object.assign(new Error('Network Error'), { code: 'ERR_NETWORK' })), 'TOKEN_PROVIDER_NETWORK_ERROR'],
    ['Axios 403', () => Promise.reject(Object.assign(new Error('Request failed with status code 403'), { code: 'ERR_BAD_REQUEST', response: { status: 403 } })), 'TOKEN_PROVIDER_FORBIDDEN'],
  ])('keeps the launcher visible and recovers after %s', async (_label, firstResult, expectedCode) => {
    const errors: string[] = []
    const provider = vi.fn()
      .mockImplementationOnce(firstResult)
      .mockResolvedValueOnce('tok-recovered')

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: provider,
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      onError: (error) => errors.push(error.code || ''),
    })
    await flushMicrotasks()

    const root = mountEl.querySelector('.eaf-chat') as HTMLElement
    expect(root).toBeTruthy()
    expect(root.dataset.authState).toBe('error')
    expect(errors).toContain(expectedCode)
    if (_label === 'Axios 403') expect(root.textContent).toContain('当前页面无法访问该助手')
    if (_label === 'Axios network error') expect(root.textContent).toContain('网络连接失败')
    if (_label === 'Axios 503') expect(root.textContent).toContain('ReachAI 暂时不可用')
    const retry = root.querySelector<HTMLButtonElement>('.eaf-chat-auth button')!
    expect(retry).toBeTruthy()
    retry.click()
    await flushMicrotasks()

    expect(provider).toHaveBeenCalledTimes(2)
    expect(root.dataset.authState).toBe('ready')
    expect(root.querySelector('.eaf-chat-auth')).toBeNull()
    chat.destroy()
  })

  it('times out tokenProvider without hiding the launcher', async () => {
    const errors: string[] = []
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => new Promise<string>(() => undefined),
      tokenTimeoutMs: 100,
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      onError: (error) => errors.push(error.code || ''),
    })
    await flushMicrotasks()

    const root = mountEl.querySelector('.eaf-chat') as HTMLElement
    expect(root.dataset.authState).toBe('loading')
    await vi.advanceTimersByTimeAsync(101)
    await flushMicrotasks()
    expect(root.dataset.authState).toBe('error')
    expect(errors).toContain('TOKEN_PROVIDER_TIMEOUT')
    chat.destroy()
  })

  it('refreshes a near-expiry token before creating the first session', async () => {
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(sessionResponse('sess-expiring'))
      .mockResolvedValueOnce(sse([
        'event: message.delta\ndata: {"text":"ok"}\n\n',
        'event: message.completed\ndata: {"sessionId":"sess-expiring","answer":"ok"}\n\n',
      ]))
    const reasons: string[] = []
    const provider = vi.fn((context?: { reason?: string }) => {
      reasons.push(context?.reason || '')
      return reasons.length === 1
        ? { token: 'tok-near-expiry', expiresIn: 10 }
        : { token: 'tok-fresh', expiresIn: 600 }
    })
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: provider,
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
    })
    await flushMicrotasks()

    await chat.send('hello')

    expect(reasons).toEqual(['initial', 'expiring'])
    const sessionInit = (globalThis.fetch as any).mock.calls[0][1] as RequestInit
    expect((sessionInit.headers as Record<string, string>).Authorization).toBe('Bearer tok-fresh')
    chat.destroy()
  })

  it('does not run a claimed page action after the host has been destroyed', async () => {
    let resolveClaim!: (response: Response) => void
    const handler = vi.fn()
    const bridge = createEafPageBridge({ route: '/', pageInstanceId: 'page-one' })
    bridge.registerAction('refresh', handler)
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.endsWith('/chat/sessions')) return sessionResponse('session-one')
      if (path.includes('/messages/stream')) return sse([
        'event: message.completed\ndata: {"sessionId":"session-one","answer":"ok","metadata":{"pageActionQueue":[{"type":"page.action.requested","requestId":"claim-on-logout","actionKey":"refresh"}]}}\n\n',
      ])
      if (path.endsWith('/claim')) return new Promise<Response>((resolve) => { resolveClaim = resolve })
      if (path.includes('/page-actions/pending')) return new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 })
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })
    const chat = await createEafChat({ agentId: 'agent-1', mount: mountEl,
      tokenProvider: () => 'tok', apiBase: 'http://localhost/embed', bridge })
    await flushMicrotasks()
    const sending = chat.send('hello')
    await vi.waitFor(() => expect(resolveClaim).toBeTypeOf('function'))
    chat.destroy()
    resolveClaim(pageActionClaimResponse('claim-on-logout', 'refresh'))
    await sending.catch(() => undefined)
    await flushMicrotasks()
    expect(handler).not.toHaveBeenCalled()
  })

  it('does not create session while idle for 2 seconds', async () => {
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
    })
    await vi.advanceTimersByTimeAsync(2000)
    expect(globalThis.fetch).not.toHaveBeenCalled()
    chat.destroy()
  })

  it('chat.send executes metadata.pageActionQueue exactly once', async () => {
    const events: Array<{ type: string; data?: unknown }> = []
    let bridgeCalls = 0
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/chat/sessions') && !path.includes('/messages') && !path.includes('/page-actions')) {
        return sessionResponse('sess-1')
      }
      if (path.includes('/messages/stream')) {
        return sse([
          'event: message.delta\ndata: {"text":"Hi"}\n\n',
          'event: message.completed\ndata: {"sessionId":"sess-1","answer":"Hi","intentType":"CHAT","metadata":{"pageActionQueue":[{"type":"page.action.requested","requestId":"pa-1","actionKey":"refresh"}]},"uiRequest":null}\n\n',
        ])
      }
      if (path.includes('/page-actions/pending')) {
        return new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 })
      }
      if (path.includes('/page-actions/pa-1/claim')) {
        return pageActionClaimResponse('pa-1', 'refresh')
      }
      if (path.includes('/page-actions/pa-1/result')) {
        return new Response(JSON.stringify({ code: 200, data: { requestId: 'pa-1', actionKey: 'refresh', status: 'SUCCESS' } }), { status: 200 })
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })

    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => {
      bridgeCalls += 1
      return { status: 'SUCCESS', data: { refreshed: true } }
    }, { title: 'Refresh' })

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
      stream: true,
      onEvent: (event) => events.push({ type: event.type, data: event.data }),
    })

    const response = await chat.send('hello')
    await flushMicrotasks()
    expect(response.sessionId).toBe('sess-1')
    expect(response.answer).toBe('Hi')
    expect(response.metadata).toEqual({
      pageActionQueue: [{ type: 'page.action.requested', requestId: 'pa-1', actionKey: 'refresh' }],
    })
    expect((response.metadata as any)?.metadata).toBeUndefined()

    expect(events.filter((e) => e.type === 'page.action.requested')).toHaveLength(1)
    expect(events.filter((e) => e.type === 'page.action.result.delivered')).toEqual([{
      type: 'page.action.result.delivered',
      data: { requestId: 'pa-1', actionKey: 'refresh', status: 'SUCCESS', userConfirmed: false },
    }])
    expect(bridgeCalls).toBe(1)
    const resultPosts = (globalThis.fetch as any).mock.calls.filter((c: unknown[]) =>
      String(c[0]).includes('/page-actions/pa-1/result'),
    )
    expect(resultPosts).toHaveLength(1)
    expect(String(resultPosts[0][0])).toContain('/chat/sessions/sess-1/')
    chat.destroy()
  })

  it('UI composer send executes pageActionQueue without calling chat.send', async () => {
    const events: Array<{ type: string }> = []
    let bridgeCalls = 0
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(sessionResponse('sess-ui-pa'))
      .mockResolvedValueOnce(sse([
        'event: message.delta\ndata: {"text":"UI"}\n\n',
        'event: message.completed\ndata: {"sessionId":"sess-ui-pa","answer":"UI","metadata":{"pageActionQueue":[{"type":"page.action.requested","requestId":"pa-ui","actionKey":"refresh"}]}}\n\n',
      ]))
      .mockResolvedValueOnce(pageActionClaimResponse('pa-ui', 'refresh'))
      .mockResolvedValueOnce(new Response(JSON.stringify({ code: 200, data: { requestId: 'pa-ui', actionKey: 'refresh', status: 'SUCCESS' } }), { status: 200 }))

    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => {
      bridgeCalls += 1
      return { status: 'SUCCESS', data: {} }
    }, { title: 'Refresh' })

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
      onEvent: (event) => events.push({ type: event.type }),
    })

    const sendSpy = vi.spyOn(chat, 'send')
    const textarea = mountEl.querySelector('textarea') as HTMLTextAreaElement
    await vi.waitFor(() => expect(textarea.disabled).toBe(false))
    const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')?.set
    setter?.call(textarea, 'from-ui')
    textarea.dispatchEvent(new Event('input', { bubbles: true }))
    const form = mountEl.querySelector('form.reachai-composer') as HTMLFormElement
    form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }))
    await vi.advanceTimersByTimeAsync(100)
    for (let i = 0; i < 20; i += 1) await Promise.resolve()
    await vi.advanceTimersByTimeAsync(50)

    expect(sendSpy).not.toHaveBeenCalled()
    expect(events.filter((e) => e.type === 'message.completed')).toHaveLength(1)
    expect(events.filter((e) => e.type === 'page.action.requested')).toHaveLength(1)
    expect(bridgeCalls).toBe(1)
    const resultPosts = (globalThis.fetch as any).mock.calls.filter((c: unknown[]) =>
      String(c[0]).includes('/page-actions/pa-ui/result'),
    )
    expect(resultPosts).toHaveLength(1)
    sendSpy.mockRestore()
    chat.destroy()
  })

  it('wires the visible conversation retry button to the failed UI message', async () => {
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(new Response(null, { status: 502 }))
      .mockResolvedValueOnce(sessionResponse('sess-retry-ui'))
      .mockResolvedValueOnce(sse([
        'event: message.delta\ndata: {"text":"Recovered"}\n\n',
        'event: message.completed\ndata: {"sessionId":"sess-retry-ui","answer":"Recovered"}\n\n',
      ]))

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
    })
    await flushMicrotasks()

    const textarea = mountEl.querySelector('textarea') as HTMLTextAreaElement
    const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')?.set
    setter?.call(textarea, 'retry-me')
    textarea.dispatchEvent(new Event('input', { bubbles: true }))
    const form = mountEl.querySelector('form.reachai-composer') as HTMLFormElement
    form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }))
    await flushMicrotasks(40)

    const retry = mountEl.querySelector<HTMLButtonElement>('.reachai-conversation__error button')!
    expect(retry).toBeTruthy()
    retry.click()
    await flushMicrotasks(50)

    expect(globalThis.fetch).toHaveBeenCalledTimes(3)
    expect(mountEl.querySelector('.reachai-conversation__error')).toBeNull()
    expect(mountEl.textContent).toContain('Recovered')
    chat.destroy()
  })

  it('invalidates in-flight source-page actions as soon as rebinding begins', async () => {
    let releaseClaim!: (value: Response) => void
    let releaseRebind!: (value: Response) => void
    const claim = new Promise<Response>((resolve) => { releaseClaim = resolve })
    const rebind = new Promise<Response>((resolve) => { releaseRebind = resolve })
    const ok = (data: unknown) => new Response(JSON.stringify({ code: 200, data }), { status: 200 })
    const oldHandler = vi.fn()
    const oldBridge = createEafPageBridge({ route: '/source', pageInstanceId: 'source-instance', onNavigate: () => {} })
    const newBridge = createEafPageBridge({ route: '/target', pageInstanceId: 'target-instance' })
    const polls = vi.fn()
    newBridge.registerAction('search', async () => ({}))
    oldBridge.registerAction('change', oldHandler)
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/old-action/claim')) return claim
      if (path.includes('/page-actions/pending')) {
        polls()
        return ok([])
      }
      if (path.endsWith('/page-bridge/rebind-v2')) return rebind
      if (path.endsWith('/chat/sessions')) return sessionResponse('sess-page-race')
      if (path.endsWith('/messages/stream')) return sse([
        'event: message.completed\ndata: {"sessionId":"sess-page-race","answer":"ok"}\n\n',
      ])
      if (path.endsWith('/claim')) return pageActionClaimResponse('nav-race', '__reachai.navigate')
      return ok({})
    })
    const chat = await createEafChat({
      agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed', bridge: oldBridge,
      page: { pageKey: 'source', routePattern: '/source' },
    })
    await chat.send('hello')
    const emit = (chat as unknown as { __emitPublicEventForTests: (event: unknown) => void }).__emitPublicEventForTests
    emit({ type: 'page.action.requested', sessionId: 'sess-page-race', data: {
      type: 'page.action.requested', requestId: 'old-action', actionKey: 'change',
      target: { pageInstanceId: 'source-instance' },
    } })
    await flushMicrotasks(30)
    emit({ type: 'page.action.requested', sessionId: 'sess-page-race', data: {
      type: 'page.action.requested', requestId: 'nav-race', actionKey: '__reachai.navigate',
      target: { pageInstanceId: 'source-instance' }, metadata: { pageKey: 'target', route: '/target' },
    } })
    await flushMicrotasks(40)
    const binding = chat.rebindPage({ bridge: newBridge, page: { pageKey: 'target', routePattern: '/target' } })
    await flushMicrotasks(30)
    await vi.advanceTimersByTimeAsync(1000)
    expect(polls).not.toHaveBeenCalled()
    releaseClaim(pageActionClaimResponse('old-action', 'change'))
    await flushMicrotasks(40)
    expect(oldHandler).not.toHaveBeenCalled()
    const resultCall = (globalThis.fetch as any).mock.calls.find((args: unknown[]) => String(args[0]).includes('/old-action/result'))
    expect(JSON.parse(String(resultCall?.[1]?.body))).toMatchObject({ status: 'ACTION_NOT_FOUND' })
    releaseRebind(ok({ sessionId: 'sess-page-race', pageKey: 'target', pageInstanceId: 'target-instance', route: '/target' }))
    await binding
    await vi.advanceTimersByTimeAsync(1000)
    expect(polls).toHaveBeenCalledTimes(1)
    chat.destroy()
  })

  it('resumes page navigation through the authenticated target binding before polling', async () => {
    const bridge = createEafPageBridge({ route: '/target', pageInstanceId: 'target-instance' })
    const handler = vi.fn()
    bridge.registerAction('fill', handler)
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      if (String(url).endsWith('/page-bridge/rebind-v2')) return new Response(JSON.stringify({ code: 200, data: {
        sessionId: 'sess-resume', pageKey: 'target', pageInstanceId: 'target-instance', route: '/target',
      } }), { status: 200 })
      if (String(url).includes('/history?')) return new Response(JSON.stringify({ code: 200, data: {
        epoch: '7', messages: [{ id: '1', role: 'user', text: '之前的问题', createdAt: '2026-01-01T00:00:00' }], nextBeforeId: null,
      } }), { status: 200 })
      if (String(url).endsWith('/page-bridge/navigations/nav-1/interaction')) return new Response(JSON.stringify({ code: 200, data: {
        navigationRequestId: 'nav-1', interactionId: `wfi_${'b'.repeat(32)}`,
      } }), { status: 200 })
      if (String(url).endsWith('/submit/stream')) return sse([
        'event: message.completed\ndata: {"sessionId":"sess-resume","answer":"已恢复"}\n\n',
      ])
      return new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 })
    })
    const chat = await createEafChat({
      agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'target-token',
      apiBase: 'http://localhost/embed', bridge, page: { pageKey: 'target', routePattern: '/target' },
      pageRegistry: { registerOnStart: false },
    })
    await chat.resumePageNavigation(
      { bridge, page: { pageKey: 'target', routePattern: '/target' } },
      { sessionId: 'sess-resume', requestId: 'nav-1' },
    )
    expect(chat.sessionId).toBe('sess-resume')
    expect(mountEl.textContent).toContain('之前的问题')
    expect(handler).not.toHaveBeenCalled()
    expect(globalThis.fetch).toHaveBeenCalledWith(expect.stringContaining('/page-bridge/rebind-v2'),
      expect.objectContaining({ headers: expect.objectContaining({ Authorization: 'Bearer target-token' }) }))
    chat.destroy()
  })

  it('emits document navigation readiness only after the confirmed ACK and matching persisted wait', async () => {
    const traceId = 'a'.repeat(32)
    const onEvent = vi.fn((event: { type: string }) => {
      if (event.type === 'page.action.result.delivered') throw new Error('host callback failed')
    })
    const bridge = createEafPageBridge({ route: '/source', pageInstanceId: 'source-instance',
      documentNavigation: true, onNavigate: () => {}, confirmAction: async () => true })
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      if (String(url).endsWith('/claim')) return new Response(JSON.stringify({ code: 200, data: {
        claimed: true, status: 'EXECUTING', requestId: 'nav-1', actionKey: '__reachai.navigate', traceId,
      } }), { status: 200 })
      if (String(url).endsWith('/result')) return new Response(JSON.stringify({ code: 200, data: {
        requestId: 'nav-1', actionKey: '__reachai.navigate', status: 'SUCCESS',
      } }), { status: 200 })
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })
    const chat = await createEafChat({ agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed', bridge, page: { pageKey: 'source', routePattern: '/source' },
      pageRegistry: { registerOnStart: false }, onEvent })
    const emit = (chat as unknown as { __emitPublicEventForTests: (event: unknown) => void }).__emitPublicEventForTests
    emit({ type: 'turn.preparing', sessionId: 'sess-1', data: {} })
    emit({ type: 'turn.started', sessionId: 'sess-1', turnId: 'turn-1', data: {} })
    emit({ type: 'page.action.requested', sessionId: 'sess-1', data: {
      protocolVersion: '1.0', type: 'page.action.requested', requestId: 'nav-1', actionKey: '__reachai.navigate',
      confirm: true, target: { pageInstanceId: 'source-instance' }, metadata: { traceId, pageKey: 'target', route: '/target' },
    } })
    await flushMicrotasks(60)
    expect(onEvent).not.toHaveBeenCalledWith(expect.objectContaining({ type: 'page.navigation.ready' }))
    emit({ type: 'message.completed', terminal: false, sessionId: 'sess-1', turnId: 'turn-1', data: {
      sessionId: 'sess-1', metadata: { code: 'RUNTIME_GRAPH_INTERACTION_WAITING', traceId },
      uiRequest: { interactionId: `wfi_${'b'.repeat(32)}`, extension: {
        documentNavigation: { version: 1, navigationRequestId: 'nav-1' },
      } },
    } })
    await flushMicrotasks(30)
    expect(onEvent).toHaveBeenCalledWith(expect.objectContaining({ type: 'page.navigation.ready', sessionId: 'sess-1',
      data: expect.objectContaining({ requestId: 'nav-1', traceId }) }))
    chat.destroy()
  })

  it('cancels a rejected document navigation after the wait frame even while the original stream stays open', async () => {
    const traceId = 'a'.repeat(32)
    const interactionId = `wfi_${'b'.repeat(32)}`
    let closeOriginal!: () => void
    const bridge = createEafPageBridge({ route: '/source', pageInstanceId: 'source-instance',
      documentNavigation: true, onNavigate: () => {}, confirmAction: async () => false })
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      if (String(url).endsWith('/chat/sessions')) return sessionResponse('sess-cancel')
      if (String(url).endsWith('/messages/stream')) {
        const frames = [
          `event: page.action.requested\ndata: ${JSON.stringify({ type: 'page.action.requested', protocolVersion: '1.0', requestId: 'nav-1', actionKey: '__reachai.navigate', confirm: true, target: { pageInstanceId: 'source-instance' }, metadata: { traceId, pageKey: 'target', route: '/target' } })}\n\n`,
          `event: message.completed\ndata: ${JSON.stringify({ sessionId: 'sess-cancel', metadata: { code: 'RUNTIME_GRAPH_INTERACTION_WAITING', traceId }, uiRequest: { schemaVersion: '1.0', interactionId, type: 'CONFIRM_ACTION', component: 'confirm', behavior: { blocking: true }, extension: { documentNavigation: { version: 1, navigationRequestId: 'nav-1' } } } })}\n\n`,
        ]
        return new Response(new ReadableStream({ start(controller) {
          const encoder = new TextEncoder()
          frames.forEach(frame => controller.enqueue(encoder.encode(frame)))
          closeOriginal = () => controller.close()
        } }), { status: 200, headers: { 'content-type': 'text/event-stream' } })
      }
      if (String(url).endsWith('/result')) return new Response(JSON.stringify({ code: 200, data: {
        requestId: 'nav-1', actionKey: '__reachai.navigate', status: 'USER_CANCELLED',
      } }), { status: 200 })
      if (String(url).endsWith('/cancelled-interaction')) return new Response(JSON.stringify({ code: 200, data: {
        navigationRequestId: 'nav-1', interactionId,
      } }), { status: 200 })
      if (String(url).endsWith('/submit/stream')) return sse([
        'event: message.completed\ndata: {"sessionId":"sess-cancel","metadata":{"code":"RUNTIME_GRAPH_CANCELLED"}}\n\n',
      ])
      return new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 })
    })
    const chat = await createEafChat({ agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed', bridge, page: { pageKey: 'source', routePattern: '/source' },
      pageRegistry: { registerOnStart: false } })
    const send = chat.send('去个人中心')
    await flushMicrotasks(160)
    await send
    await vi.advanceTimersByTimeAsync(1)
    await flushMicrotasks(100)
    const calls = (globalThis.fetch as any).mock.calls as Array<[string, RequestInit]>
    const submit = calls.filter(([url]) => String(url).endsWith('/submit/stream'))
    expect(submit).toHaveLength(1)
    expect(JSON.parse(String(submit[0][1].body))).toMatchObject({ action: 'cancel' })
    closeOriginal()
    chat.destroy()
  })

  it('restores ordinary page transfers only after target authentication and server confirmation', async () => {
    const bridge = createEafPageBridge({ route: '/target', pageInstanceId: 'target-instance' })
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      if (String(url).endsWith('/page-transfers/claim')) return new Response(JSON.stringify({ code: 200, data: {
        sessionId: 'sess-transfer', pageKey: 'target', pageInstanceId: 'target-instance', route: '/target',
      } }), { status: 200 })
      if (String(url).includes('/history?')) return new Response(JSON.stringify({ code: 200, data: {
        epoch: '7', messages: [{ id: '1', role: 'user', text: '保留的问题', createdAt: '2026-01-01T00:00:00' }], nextBeforeId: null,
      } }), { status: 200 })
      return new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 })
    })
    const chat = await createEafChat({ agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'target-token',
      apiBase: 'http://localhost/embed', bridge, page: { pageKey: 'target', routePattern: '/target' },
      pageRegistry: { registerOnStart: false } })
    await chat.resumePageTransfer({ sessionId: 'sess-transfer', transferTicket: 'A'.repeat(43) })
    expect(chat.sessionId).toBe('sess-transfer')
    expect(mountEl.textContent).toContain('保留的问题')
    expect(globalThis.fetch).toHaveBeenCalledWith(expect.stringContaining('/page-transfers/claim'),
      expect.objectContaining({ headers: expect.objectContaining({ Authorization: 'Bearer target-token' }) }))
    chat.destroy()
  })

  it.each(['HTTP_API_WORKFLOW_RESULT_UNCONFIRMED', 'SUPERVISOR_PLAN_INCOMPLETE', 'UNRECOGNIZED_RUNTIME_ERROR'])(
    'does not offer retry for potentially executed operations: %s', async (code) => {
      ;(globalThis.fetch as any)
        .mockResolvedValueOnce(sessionResponse('sess-uncertain'))
        .mockResolvedValueOnce(sse([
          `event: error\ndata: ${JSON.stringify({ code, message: '请先核对业务记录' })}\n\n`,
        ]))
      const chat = await createEafChat({
        agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok',
        apiBase: 'http://localhost/embed', bridge: createEafPageBridge({ route: '/' }),
      })
      await flushMicrotasks()
      const textarea = mountEl.querySelector('textarea') as HTMLTextAreaElement
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')?.set?.call(textarea, 'test')
      textarea.dispatchEvent(new Event('input', { bubbles: true }))
      mountEl.querySelector<HTMLFormElement>('form.reachai-composer')!
        .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }))
      await flushMicrotasks(40)
      expect(mountEl.textContent).toContain('请先核对业务记录')
      expect(mountEl.querySelector('.reachai-conversation__error button')).toBeNull()
      expect(mountEl.querySelector('.reachai-block__error button')).toBeNull()
      chat.destroy()
    },
  )

  it('completion and pending poll share requestId exactly-once semantics', async () => {
    const events: string[] = []
    let bridgeCalls = 0
    const pageAction = {
      type: 'page.action.requested',
      requestId: 'pa-race',
      actionKey: 'refresh',
    }
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/chat/sessions') && !path.includes('/messages') && !path.includes('/page-actions')) {
        return sessionResponse('sess-race')
      }
      if (path.includes('/messages/stream')) {
        return sse([
          `event: message.completed\ndata: ${JSON.stringify({
            sessionId: 'sess-race',
            answer: 'ok',
            metadata: { pageActionQueue: [pageAction] },
          })}\n\n`,
        ])
      }
      if (path.includes('/page-actions/pending')) {
        return new Response(JSON.stringify({ code: 200, data: [pageAction] }), { status: 200 })
      }
      if (path.includes('/page-actions/pa-race/claim')) {
        return pageActionClaimResponse('pa-race', 'refresh')
      }
      if (path.includes('/page-actions/pa-race/result')) {
        return new Response(JSON.stringify({ code: 200, data: { requestId: 'pa-race', actionKey: 'refresh', status: 'SUCCESS' } }), { status: 200 })
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })

    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => {
      bridgeCalls += 1
      await new Promise((r) => setTimeout(r, 40))
      return { status: 'SUCCESS', data: {} }
    }, { title: 'Refresh' })

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
      onEvent: (event) => events.push(event.type),
    })

    const sendPromise = chat.send('race')
    await vi.advanceTimersByTimeAsync(500)
    for (let i = 0; i < 30; i += 1) await Promise.resolve()
    await sendPromise
    await vi.advanceTimersByTimeAsync(600)
    for (let i = 0; i < 20; i += 1) await Promise.resolve()

    expect(events.filter((t) => t === 'page.action.requested')).toHaveLength(1)
    expect(bridgeCalls).toBe(1)
    const resultPosts = (globalThis.fetch as any).mock.calls.filter((c: unknown[]) =>
      String(c[0]).includes('/page-actions/pa-race/result'),
    )
    expect(resultPosts).toHaveLength(1)
    chat.destroy()
  })

  it('page action failure reports onError without unhandled rejection', async () => {
    const errors: string[] = []
    const unhandled: unknown[] = []
    const onUnhandled = (event: PromiseRejectionEvent) => {
      unhandled.push(event.reason)
      event.preventDefault()
    }
    window.addEventListener('unhandledrejection', onUnhandled)

    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(sessionResponse('sess-err'))
      .mockResolvedValueOnce(sse([
        'event: message.completed\ndata: {"sessionId":"sess-err","answer":"x","metadata":{"pageActionQueue":[{"type":"page.action.requested","requestId":"pa-err","actionKey":"boom"}]}}\n\n',
      ]))
      .mockResolvedValueOnce(pageActionClaimResponse('pa-err', 'boom'))
      .mockResolvedValueOnce(new Response(JSON.stringify({ code: 200, data: { requestId: 'pa-err', actionKey: 'boom', status: 'FAILED' } }), { status: 200 }))

    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('boom', async () => {
      throw new Error('bridge exploded')
    }, { title: 'Boom' })

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
      onError: (error) => errors.push(error.message),
    })

    await chat.send('err')
    await vi.advanceTimersByTimeAsync(50)
    for (let i = 0; i < 10; i += 1) await Promise.resolve()

    expect(errors.some((m) => m.includes('bridge exploded'))).toBe(true)
    expect(unhandled).toHaveLength(0)
    window.removeEventListener('unhandledrejection', onUnhandled)
    chat.destroy()
  })

  it('UI composer send and chat.send share the same full public event sequence', async () => {
    type PublicEvent = { type: string; data?: unknown }
    const uiRequest = {
      schemaVersion: '1.0',
      interactionId: 'ix-full',
      component: 'confirm',
      message: '确认？',
    }
    const pageAction = {
      type: 'page.action.requested',
      requestId: 'pa-full',
      actionKey: 'refresh',
    }

    function normalizeSequence(events: PublicEvent[]) {
      return events.map((event) => {
        if (event.type === 'message.delta') {
          return { type: 'message.delta', text: String((event.data as { text?: string })?.text || '') }
        }
        if (event.type === 'ui.requested') {
          const ui = (event.data as { uiRequest?: { interactionId?: string } })?.uiRequest
          return { type: 'ui.requested', interactionId: ui?.interactionId }
        }
        if (event.type === 'page.action.requested') {
          const data = event.data as { requestId?: string; actionKey?: string }
          return {
            type: 'page.action.requested',
            requestId: data.requestId,
            actionKey: data.actionKey,
          }
        }
        if (event.type === 'message.completed') {
          const data = event.data as { answer?: string }
          return { type: 'message.completed', answer: data.answer }
        }
        return { type: event.type }
      })
    }

    function mockFullScenario(sessionId: string) {
      ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
        const path = String(url)
        if (path.includes('/chat/sessions') && !path.includes('/messages') && !path.includes('/page-actions')) {
          return sessionResponse(sessionId)
        }
        if (path.includes('/messages/stream')) {
          return sse([
            'event: message.delta\ndata: {"text":"请确认"}\n\n',
            `event: ui.requested\ndata: ${JSON.stringify({ uiRequest })}\n\n`,
            `event: message.completed\ndata: ${JSON.stringify({
              sessionId,
              answer: '请确认',
              metadata: { pageActionQueue: [pageAction] },
            })}\n\n`,
          ])
        }
        if (path.includes('/page-actions/pending')) {
          return new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 })
        }
        if (path.includes('/page-actions/pa-full/claim')) {
          return pageActionClaimResponse('pa-full', 'refresh')
        }
        if (path.includes('/page-actions/pa-full/result')) {
          return new Response(JSON.stringify({ code: 200, data: { requestId: 'pa-full', actionKey: 'refresh', status: 'SUCCESS' } }), { status: 200 })
        }
        return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
      })
    }

    const expected = [
      { type: 'message.delta', text: '请确认' },
      { type: 'ui.requested', interactionId: 'ix-full' },
      { type: 'page.action.requested', requestId: 'pa-full', actionKey: 'refresh' },
      { type: 'message.completed', answer: '请确认' },
      { type: 'page.action.result.delivered' },
    ]

    const apiEvents: PublicEvent[] = []
    mockFullScenario('sess-full-api')
    const bridgeApi = createEafPageBridge({ route: '/' })
    bridgeApi.registerAction('refresh', async () => ({ status: 'SUCCESS', data: {} }), { title: 'Refresh' })
    const chatApi = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: bridgeApi,
      onEvent: (event) => apiEvents.push({ type: event.type, data: event.data }),
    })
    await chatApi.send('from-api')
    await flushMicrotasks(40)
    const apiSequence = normalizeSequence(apiEvents)
    expect(apiSequence).toEqual(expected)
    expect(apiSequence.filter((e) => e.type === 'page.action.requested')).toHaveLength(1)
    expect(apiSequence.filter((e) => e.type === 'message.completed')).toHaveLength(1)
    const paIdx = apiSequence.findIndex((e) => e.type === 'page.action.requested')
    const doneIdx = apiSequence.findIndex((e) => e.type === 'message.completed')
    expect(paIdx).toBeGreaterThan(-1)
    expect(paIdx).toBeLessThan(doneIdx)
    chatApi.destroy()

    const uiEvents: PublicEvent[] = []
    const uiMount = document.createElement('div')
    document.body.appendChild(uiMount)
    mockFullScenario('sess-full-ui')
    const bridgeUi = createEafPageBridge({ route: '/' })
    bridgeUi.registerAction('refresh', async () => ({ status: 'SUCCESS', data: {} }), { title: 'Refresh' })
    const chatUi = await createEafChat({
      agentId: 'agent-1',
      mount: uiMount,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: bridgeUi,
      onEvent: (event) => uiEvents.push({ type: event.type, data: event.data }),
    })
    const textarea = uiMount.querySelector('textarea') as HTMLTextAreaElement
    await vi.waitFor(() => expect(textarea.disabled).toBe(false))
    const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')?.set
    setter?.call(textarea, 'from-ui')
    textarea.dispatchEvent(new Event('input', { bubbles: true }))
    await Promise.resolve()
    const form = uiMount.querySelector('form.reachai-composer') as HTMLFormElement
    form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }))
    await vi.advanceTimersByTimeAsync(100)
    for (let i = 0; i < 30; i += 1) await Promise.resolve()

    const uiSequence = normalizeSequence(uiEvents)
    expect(uiSequence).toEqual(expected)
    expect(uiSequence).toEqual(apiSequence)

    chatUi.destroy()
    uiMount.remove()
  })

  it('renders card-only output without duplicated answer text and re-enables the composer', async () => {
    const uiRequest = {
      schemaVersion: '1.0',
      interactionId: 'output-list-1',
      type: 'PRESENT_OUTPUT',
      component: 'list_card',
      title: '查询结果',
      data: { total: 1, records: [{ id: '1', name: '结果一' }] },
      behavior: { blocking: false, acknowledge: false },
      presentation: { mode: 'card_only' },
    }
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(sessionResponse('sess-output-list'))
      .mockResolvedValueOnce(sse([
        'event: message.delta\ndata: {"text":"查询完成"}\n\n',
        `event: ui.requested\ndata: ${JSON.stringify({ uiRequest })}\n\n`,
        `event: message.completed\ndata: ${JSON.stringify({
          sessionId: 'sess-output-list',
          answer: '查询完成',
          uiRequest,
          metadata: {},
        })}\n\n`,
      ]))

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
    })

    await chat.send('查询')
    await flushMicrotasks()

    const textarea = mountEl.querySelector('textarea') as HTMLTextAreaElement
    expect(mountEl.textContent).toContain('查询结果')
    expect(mountEl.textContent).not.toContain('查询完成')
    expect(textarea.disabled).toBe(false)
    chat.destroy()
  })

  it('same requestId from SSE, completion queue and pending poll fires once', async () => {
    const events: string[] = []
    let bridgeCalls = 0
    let bridgeTriggeredBy: string | null = null
    const pageAction = {
      type: 'page.action.requested',
      requestId: 'pa-triple',
      actionKey: 'refresh',
    }
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/chat/sessions') && !path.includes('/messages') && !path.includes('/page-actions')) {
        return sessionResponse('sess-triple')
      }
      if (path.includes('/messages/stream')) {
        return sse([
          `event: page.action.requested\ndata: ${JSON.stringify(pageAction)}\n\n`,
          `event: message.completed\ndata: ${JSON.stringify({
            sessionId: 'sess-triple',
            answer: 'ok',
            metadata: { pageActionQueue: [pageAction] },
          })}\n\n`,
        ])
      }
      if (path.includes('/page-actions/pending')) {
        return new Response(JSON.stringify({ code: 200, data: [pageAction] }), { status: 200 })
      }
      if (path.includes('/page-actions/pa-triple/claim')) {
        return pageActionClaimResponse('pa-triple', 'refresh')
      }
      if (path.includes('/page-actions/pa-triple/result')) {
        return new Response(JSON.stringify({ code: 200, data: { requestId: 'pa-triple', actionKey: 'refresh', status: 'SUCCESS' } }), { status: 200 })
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })

    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => {
      bridgeCalls += 1
      if (!bridgeTriggeredBy) bridgeTriggeredBy = 'first-bridge-call'
      await new Promise((r) => setTimeout(r, 20))
      return { status: 'SUCCESS', data: {} }
    }, { title: 'Refresh' })

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
      onEvent: (event) => events.push(event.type),
    })
    await chat.send('triple')
    await vi.advanceTimersByTimeAsync(600)
    for (let i = 0; i < 20; i += 1) await Promise.resolve()

    expect(events.filter((t) => t === 'page.action.requested')).toHaveLength(1)
    expect(bridgeCalls).toBe(1)
    expect(bridgeTriggeredBy).toBe('first-bridge-call')
    const resultPosts = (globalThis.fetch as any).mock.calls.filter((c: unknown[]) =>
      String(c[0]).includes('/page-actions/pa-triple/result'),
    )
    expect(resultPosts).toHaveLength(1)
    const paIdx = events.indexOf('page.action.requested')
    const doneIdx = events.indexOf('message.completed')
    expect(paIdx).toBeGreaterThan(-1)
    expect(paIdx).toBeLessThan(doneIdx)
    chat.destroy()
  })

  it('SSE-only page.action executes Bridge without completion queue or pending', async () => {
    const events: string[] = []
    let bridgeCalls = 0
    const pageAction = {
      type: 'page.action.requested',
      requestId: 'pa-sse-only',
      actionKey: 'refresh',
    }
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/chat/sessions') && !path.includes('/messages') && !path.includes('/page-actions')) {
        return sessionResponse('sess-sse-only')
      }
      if (path.includes('/messages/stream')) {
        return sse([
          'event: message.delta\ndata: {"text":"正在刷新"}\n\n',
          `event: page.action.requested\ndata: ${JSON.stringify(pageAction)}\n\n`,
          'event: message.completed\ndata: {"sessionId":"sess-sse-only","answer":"已刷新","metadata":{}}\n\n',
        ])
      }
      if (path.includes('/page-actions/pending')) {
        return new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 })
      }
      if (path.includes('/page-actions/pa-sse-only/claim')) {
        return pageActionClaimResponse('pa-sse-only', 'refresh')
      }
      if (path.includes('/page-actions/pa-sse-only/result')) {
        return new Response(JSON.stringify({ code: 200, data: { requestId: 'pa-sse-only', actionKey: 'refresh', status: 'SUCCESS' } }), { status: 200 })
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })

    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => {
      bridgeCalls += 1
      return { status: 'SUCCESS', data: { refreshed: true } }
    }, { title: 'Refresh' })

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
      onEvent: (event) => events.push(event.type),
    })
    await chat.send('sse-only')
    for (let i = 0; i < 15; i += 1) await Promise.resolve()

    expect(events.filter((t) => t === 'page.action.requested')).toHaveLength(1)
    expect(bridgeCalls).toBe(1)
    const resultPosts = (globalThis.fetch as any).mock.calls.filter((c: unknown[]) =>
      String(c[0]).includes('/page-actions/pa-sse-only/result'),
    )
    expect(resultPosts).toHaveLength(1)
    expect(events.indexOf('page.action.requested')).toBeLessThan(events.indexOf('message.completed'))
    expect(events).toContain('message.delta')
    chat.destroy()
  })

  it('completion-only pageActionQueue executes without independent SSE page.action', async () => {
    const events: string[] = []
    let bridgeCalls = 0
    const pageAction = {
      type: 'page.action.requested',
      requestId: 'pa-completion-only',
      actionKey: 'refresh',
    }
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/chat/sessions') && !path.includes('/messages') && !path.includes('/page-actions')) {
        return sessionResponse('sess-co')
      }
      if (path.includes('/messages/stream')) {
        return sse([
          'event: message.delta\ndata: {"text":"ok"}\n\n',
          `event: message.completed\ndata: ${JSON.stringify({
            sessionId: 'sess-co',
            answer: 'ok',
            metadata: { pageActionQueue: [pageAction] },
          })}\n\n`,
        ])
      }
      if (path.includes('/page-actions/pending')) {
        return new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 })
      }
      if (path.includes('/page-actions/pa-completion-only/claim')) {
        return pageActionClaimResponse('pa-completion-only', 'refresh')
      }
      if (path.includes('/page-actions/pa-completion-only/result')) {
        return new Response(JSON.stringify({ code: 200, data: { requestId: 'pa-completion-only', actionKey: 'refresh', status: 'SUCCESS' } }), { status: 200 })
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })

    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => {
      bridgeCalls += 1
      return { status: 'SUCCESS', data: {} }
    }, { title: 'Refresh' })

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
      onEvent: (event) => events.push(event.type),
    })
    await chat.send('completion-only')
    for (let i = 0; i < 15; i += 1) await Promise.resolve()

    expect(events.filter((t) => t === 'page.action.requested')).toHaveLength(1)
    expect(bridgeCalls).toBe(1)
    expect(events.indexOf('page.action.requested')).toBeLessThan(events.indexOf('message.completed'))
    expect((globalThis.fetch as any).mock.calls.filter((c: unknown[]) =>
      String(c[0]).includes('/page-actions/pa-completion-only/result'),
    )).toHaveLength(1)
    chat.destroy()
  })

  it('pending-only page action executes without SSE or completion queue', async () => {
    const events: string[] = []
    let bridgeCalls = 0
    const pageAction = {
      type: 'page.action.requested',
      requestId: 'pa-pending-only',
      actionKey: 'refresh',
    }
    let sessionCreated = 0
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/chat/sessions') && !path.includes('/messages') && !path.includes('/page-actions')) {
        sessionCreated += 1
        return sessionResponse('sess-pending')
      }
      if (path.includes('/messages/stream')) {
        return sse([
          'event: message.delta\ndata: {"text":"hi"}\n\n',
          'event: message.completed\ndata: {"sessionId":"sess-pending","answer":"hi","metadata":{}}\n\n',
        ])
      }
      if (path.includes('/page-actions/pending')) {
        return new Response(JSON.stringify({ code: 200, data: [pageAction] }), { status: 200 })
      }
      if (path.includes('/page-actions/pa-pending-only/claim')) {
        return pageActionClaimResponse('pa-pending-only', 'refresh')
      }
      if (path.includes('/page-actions/pa-pending-only/result')) {
        return new Response(JSON.stringify({ code: 200, data: { requestId: 'pa-pending-only', actionKey: 'refresh', status: 'SUCCESS' } }), { status: 200 })
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })

    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => {
      bridgeCalls += 1
      return { status: 'SUCCESS', data: {} }
    }, { title: 'Refresh' })

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
      onEvent: (event) => events.push(event.type),
    })
    await chat.send('pending-only')
    const createsAfterSend = sessionCreated
    await vi.advanceTimersByTimeAsync(600)
    for (let i = 0; i < 20; i += 1) await Promise.resolve()

    expect(events.filter((t) => t === 'page.action.requested')).toHaveLength(1)
    expect(bridgeCalls).toBe(1)
    expect(sessionCreated).toBe(createsAfterSend)
    expect((globalThis.fetch as any).mock.calls.filter((c: unknown[]) =>
      String(c[0]).includes('/page-actions/pa-pending-only/result'),
    )).toHaveLength(1)
    chat.destroy()
  })

  it('SSE page.action without sessionId reports onError and does not create session or call Bridge', async () => {
    const errors: string[] = []
    let bridgeCalls = 0
    let sessionCreates = 0
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      if (String(url).includes('/chat/sessions') && !String(url).includes('/messages') && !String(url).includes('/page-actions')) {
        sessionCreates += 1
        return sessionResponse('should-not')
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })

    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => {
      bridgeCalls += 1
      return { status: 'SUCCESS', data: {} }
    }, { title: 'Refresh' })

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
      onError: (error) => errors.push(error.message),
    }) as Awaited<ReturnType<typeof createEafChat>> & {
      __emitPublicEventForTests?: (event: { type: string; data: unknown; sessionId?: string }) => void
    }

    expect(chat.__emitPublicEventForTests).toBeTypeOf('function')
    chat.__emitPublicEventForTests?.({
      type: 'page.action.requested',
      data: {
        type: 'page.action.requested',
        requestId: 'pa-no-sess',
        actionKey: 'refresh',
      },
      // 故意不提供 sessionId，且尚未创建会话
    })
    for (let i = 0; i < 10; i += 1) await Promise.resolve()

    expect(errors.some((m) => m.includes('active embed session'))).toBe(true)
    expect(bridgeCalls).toBe(0)
    expect(sessionCreates).toBe(0)
    expect((globalThis.fetch as any).mock.calls.filter((c: unknown[]) =>
      String(c[0]).includes('/page-actions/'),
    )).toHaveLength(0)
    chat.destroy()
  })

  it('emits two message.completed for two turns with identical answers', async () => {
    const completed: Array<{ answer?: string; turnId?: string }> = []
    let streamRounds = 0
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/chat/sessions') && !path.includes('/messages') && !path.includes('/page-actions')) {
        return sessionResponse('sess-dup')
      }
      if (path.includes('/messages/stream')) {
        streamRounds += 1
        return sse([
          'event: message.delta\ndata: {"text":"操作成功"}\n\n',
          'event: message.completed\ndata: {"sessionId":"sess-dup","answer":"操作成功","metadata":{}}\n\n',
        ])
      }
      if (path.includes('/page-actions/pending')) {
        return new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 })
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      onEvent: (event) => {
        if (event.type === 'message.completed') {
          const data = event.data as { answer?: string; turnId?: string }
          completed.push({ answer: data.answer, turnId: data.turnId })
        }
      },
    })

    const first = await chat.send('first')
    const second = await chat.send('second')
    expect(streamRounds).toBe(2)
    expect(first.answer).toBe('操作成功')
    expect(second.answer).toBe('操作成功')
    expect(completed).toHaveLength(2)
    expect(completed[0].answer).toBe('操作成功')
    expect(completed[1].answer).toBe('操作成功')
    expect(completed[0].turnId).toBeTruthy()
    expect(completed[1].turnId).toBeTruthy()
    expect(completed[0].turnId).not.toBe(completed[1].turnId)
    chat.destroy()
  })

  it('keeps two identical message.delta fragments in one turn', async () => {
    const deltas: string[] = []
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(sessionResponse('sess-delta'))
      .mockResolvedValueOnce(sse([
        'event: message.delta\ndata: {"text":"同"}\n\n',
        'event: message.delta\ndata: {"text":"同"}\n\n',
        'event: message.completed\ndata: {"sessionId":"sess-delta","answer":"同同","metadata":{}}\n\n',
      ]))

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      onEvent: (event) => {
        if (event.type === 'message.delta') {
          deltas.push(String((event.data as { text?: string }).text || ''))
        }
      },
    })
    await chat.send('d')
    expect(deltas).toEqual(['同', '同'])
    chat.destroy()
  })

  it('interaction cancel posts action=cancel without session cancel; card becomes cancelled', async () => {
    const fetchMock = globalThis.fetch as any
    fetchMock
      .mockResolvedValueOnce(sessionResponse('sess-c'))
      .mockResolvedValueOnce(sse([
        'event: ui.requested\ndata: {"uiRequest":{"schemaVersion":"1.0","interactionId":"ix-c","component":"confirm","message":"?"}}\n\n',
        'event: message.completed\ndata: {"sessionId":"sess-c","answer":"need","uiRequest":{"schemaVersion":"1.0","interactionId":"ix-c","component":"confirm","message":"?"},"metadata":{}}\n\n',
      ]))

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
    })
    await chat.send('need confirm')

    let abortSeen = false
    let cancelPosts = 0
    fetchMock.mockImplementation(async (url: string, init?: RequestInit) => {
      const path = String(url)
      if (init?.signal) {
        init.signal.addEventListener('abort', () => { abortSeen = true })
      }
      if (path.includes('/interactions/') && path.includes('/submit')) {
        cancelPosts += 1
        const body = JSON.parse(String(init?.body || '{}'))
        expect(body.action).toBe('cancel')
        await new Promise((r) => setTimeout(r, 30))
        expect(abortSeen).toBe(false)
        if (path.includes('/stream')) {
          return sse([
            'event: message.completed\ndata: {"sessionId":"sess-c","answer":"cancelled","metadata":{}}\n\n',
          ])
        }
        return new Response(JSON.stringify({
          code: 200, data: { sessionId: 'sess-c', answer: 'cancelled', metadata: {} },
        }), { status: 200 })
      }
      if (path.includes('/cancel') || (init?.method === 'DELETE' && path.includes('/sessions/'))) {
        throw new Error('session cancel must not be called for interaction cancel')
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })

    const cancelBtn = Array.from(mountEl.querySelectorAll('button')).find((b) =>
      (b.textContent || '').includes('取消'),
    ) as HTMLButtonElement
    expect(cancelBtn).toBeTruthy()
    cancelBtn.click()
    await vi.advanceTimersByTimeAsync(80)
    for (let i = 0; i < 15; i += 1) await Promise.resolve()

    expect(abortSeen).toBe(false)
    expect(cancelPosts).toBe(1)
    const card = mountEl.querySelector('.reachai-interaction--cancelled')
    expect(card).toBeTruthy()

    chat.destroy()
  })

  it('interaction cancel failure marks card failed', async () => {
    const fetchMock = globalThis.fetch as any
    fetchMock
      .mockResolvedValueOnce(sessionResponse('sess-cf'))
      .mockResolvedValueOnce(sse([
        'event: ui.requested\ndata: {"uiRequest":{"schemaVersion":"1.0","interactionId":"ix-cf","component":"confirm","message":"?"}}\n\n',
        'event: message.completed\ndata: {"sessionId":"sess-cf","answer":"need","uiRequest":{"schemaVersion":"1.0","interactionId":"ix-cf","component":"confirm","message":"?"},"metadata":{}}\n\n',
      ]))

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
    })
    await chat.send('need confirm')

    let submitRequests = 0
    fetchMock.mockImplementation(async (url: string) => {
      if (String(url).includes('/interactions/') && String(url).includes('/submit')) {
        submitRequests += 1
        return new Response(JSON.stringify({ message: 'reject cancel' }), { status: 500 })
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })

    const cancelBtn = Array.from(mountEl.querySelectorAll('button')).find((b) =>
      (b.textContent || '').includes('取消'),
    ) as HTMLButtonElement
    cancelBtn.click()
    await vi.advanceTimersByTimeAsync(80)
    for (let i = 0; i < 15; i += 1) await Promise.resolve()

    const failedCard = mountEl.querySelector('.reachai-interaction--failed')!
    expect(failedCard).toBeTruthy()
    expect(failedCard.textContent).toContain('请先核对业务记录')
    expect(Array.from(failedCard.querySelectorAll('button')).every((button) => button.disabled)).toBe(true)
    expect(Array.from(failedCard.querySelectorAll('button')).some((button) => button.textContent?.includes('重试'))).toBe(false)
    expect(submitRequests).toBe(1)
    chat.destroy()
  })

  it('destroy rejects in-flight send with AbortError and clears poller', async () => {
    const events: string[] = []
    let streamResolve: ((value: Response) => void) | undefined
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(sessionResponse('sess-abort'))
      .mockImplementationOnce(() => new Promise<Response>((resolve) => {
        streamResolve = resolve
      }))

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      onEvent: (event) => events.push(event.type),
    })

    const pending = chat.send('hanging')
    await vi.advanceTimersByTimeAsync(20)
    for (let i = 0; i < 10; i += 1) await Promise.resolve()

    chat.destroy()
    await expect(pending).rejects.toMatchObject({ name: 'AbortError' })

    const callsAfterDestroy = (globalThis.fetch as any).mock.calls.length
    if (streamResolve) {
      streamResolve(sse([
        'event: message.completed\ndata: {"sessionId":"sess-abort","answer":"late","metadata":{}}\n\n',
      ]))
    }
    await vi.advanceTimersByTimeAsync(2000)
    for (let i = 0; i < 10; i += 1) await Promise.resolve()
    expect((globalThis.fetch as any).mock.calls.length).toBe(callsAfterDestroy)
    expect(events.filter((t) => t === 'message.completed')).toHaveLength(0)
  })

  it('local thinking placeholder does not emit synthetic public message.started', async () => {
    const events: string[] = []
    let releaseStream!: (value: Response) => void
    const streamGate = new Promise<Response>((resolve) => {
      releaseStream = resolve
    })
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(sessionResponse('sess-think'))
      .mockImplementationOnce(() => streamGate)

    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      stream: true,
      onEvent: (event) => events.push(event.type),
    })

    const pending = chat.send('hello')
    await vi.advanceTimersByTimeAsync(20)
    for (let i = 0; i < 20; i += 1) await Promise.resolve()

    const thinking = mountEl.querySelector('.reachai-message--thinking')
    expect(thinking).toBeTruthy()
    expect(thinking?.textContent || '').toContain('思考中')
    expect(events).not.toContain('message.started')

    releaseStream(sse([
      'event: message.delta\ndata: {"text":"Hi"}\n\n',
      'event: message.completed\ndata: {"sessionId":"sess-think","answer":"Hi","metadata":{}}\n\n',
    ]))
    const response = await pending
    expect(response.answer).toBe('Hi')
    expect(events).not.toContain('message.started')
    expect(events.filter((t) => t === 'message.delta')).toHaveLength(1)
    expect(events.filter((t) => t === 'message.completed')).toHaveLength(1)
    expect(mountEl.querySelectorAll('.reachai-message--assistant').length).toBe(1)
    chat.destroy()
  })

  it('maps theme.primaryColor onto shared reachai chat tokens without nesting', async () => {
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      theme: { primaryColor: '#7c3aed', brandName: 'ReachAI' },
    })
    const root = mountEl.querySelector('.eaf-chat') as HTMLElement
    expect(root).toBeTruthy()
    expect(root.style.getPropertyValue('--reachai-chat-primary')).toBe('#7c3aed')
    expect(root.style.getPropertyValue('--reachai-chat-spectrum-anchor')).toBe('#7c3aed')
    expect(root.style.getPropertyValue('--reachai-chat-primary-rgb')).toBe('124 58 237')
    expect(root.getAttribute('style') || '').not.toMatch(/--reachai-chat-primary--/)
    expect(root.querySelector('.eaf-chat__brand')?.textContent).toBe('ReachAI')
    chat.destroy()
  })

  it('applies official theme.preset and lets primaryColor override it', async () => {
    const presetChat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      theme: { preset: 'metro-green', brandName: 'ReachAI' },
    })
    const presetRoot = mountEl.querySelector('.eaf-chat') as HTMLElement
    expect(presetRoot.style.getPropertyValue('--reachai-chat-primary')).toBe('#0b7a59')
    expect(presetRoot.style.getPropertyValue('--reachai-chat-primary-rgb')).toBe('11 122 89')
    expect(presetRoot.dataset.chatPreset).toBe('metro-green')
    presetChat.destroy()
    mountEl.innerHTML = ''

    const overrideChat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      theme: { preset: 'metro-green', primaryColor: '#1d4ed8', brandName: 'ReachAI' },
    })
    const overrideRoot = mountEl.querySelector('.eaf-chat') as HTMLElement
    expect(overrideRoot.style.getPropertyValue('--reachai-chat-primary')).toBe('#1d4ed8')
    expect(overrideRoot.style.getPropertyValue('--reachai-chat-primary-rgb')).toBe('29 78 216')
    overrideChat.destroy()
  })

  it('defaults to tech-purple when theme is omitted', async () => {
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
    })
    const root = mountEl.querySelector('.eaf-chat') as HTMLElement
    expect(root.style.getPropertyValue('--reachai-chat-primary')).toBe('#6366f1')
    expect(root.dataset.chatPreset).toBe('tech-purple')
    chat.destroy()
  })

  function pendingFetchCalls() {
    return (globalThis.fetch as any).mock.calls.filter((c: unknown[]) =>
      String(c[0]).includes('/page-actions/pending'),
    )
  }

  function mockEmptyPendingTransport(sessionId: string) {
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/chat/sessions') && !path.includes('/messages') && !path.includes('/page-actions')) {
        return sessionResponse(sessionId)
      }
      if (path.includes('/messages/stream')) {
        return sse([
          'event: message.delta\ndata: {"text":"ok"}\n\n',
          `event: message.completed\ndata: {"sessionId":"${sessionId}","answer":"ok","metadata":{}}\n\n`,
        ])
      }
      if (path.includes('/page-actions/pending')) {
        return new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 })
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })
  }

  function setDocumentVisibility(state: 'visible' | 'hidden') {
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      get: () => state,
    })
    document.dispatchEvent(new Event('visibilitychange'))
  }

  it('starts pending polling during the first UI turn as soon as its session exists', async () => {
    const encoder = new TextEncoder()
    let streamController: ReadableStreamDefaultController<Uint8Array> | undefined
    let streamCompleted = false
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/chat/sessions') && !path.includes('/messages') && !path.includes('/page-actions')) {
        return sessionResponse('sess-first-ui-turn')
      }
      if (path.includes('/messages/stream')) {
        return new Response(new ReadableStream<Uint8Array>({
          start(controller) {
            streamController = controller
          },
        }), {
          status: 200,
          headers: { 'Content-Type': 'text/event-stream' },
        })
      }
      if (path.includes('/page-actions/pending')) {
        expect(streamCompleted).toBe(false)
        return new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 })
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })

    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => ({ status: 'SUCCESS', data: {} }), { title: 'Refresh' })
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
    })
    await flushMicrotasks()

    const textarea = mountEl.querySelector('textarea') as HTMLTextAreaElement
    const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')?.set
    setter?.call(textarea, 'first UI turn')
    textarea.dispatchEvent(new Event('input', { bubbles: true }))
    await flushMicrotasks()
    const form = mountEl.querySelector('form.reachai-composer') as HTMLFormElement
    form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }))

    await flushMicrotasks(40)
    await vi.advanceTimersByTimeAsync(0)
    await flushMicrotasks(20)
    expect(pendingFetchCalls().length).toBeGreaterThanOrEqual(1)
    expect(streamController).toBeTruthy()

    streamCompleted = true
    streamController?.enqueue(encoder.encode(
      'event: message.completed\ndata: {"sessionId":"sess-first-ui-turn","answer":"ok","metadata":{}}\n\n',
    ))
    streamController?.close()
    await flushMicrotasks(30)
    chat.destroy()
  })

  it('does not poll pending without a session for 60 seconds', async () => {
    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => ({ status: 'SUCCESS', data: {} }), { title: 'Refresh' })
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
    })
    await vi.advanceTimersByTimeAsync(60_000)
    expect(pendingFetchCalls()).toHaveLength(0)
    chat.destroy()
  })

  it('does not poll pending without registered page actions even after session', async () => {
    mockEmptyPendingTransport('sess-no-action')
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
    })
    await chat.send('hello')
    await vi.advanceTimersByTimeAsync(60_000)
    expect(pendingFetchCalls()).toHaveLength(0)
    chat.destroy()
  })

  it('receives and confirms pending navigation when the page has no ordinary actions', async () => {
    const navigate = vi.fn(async () => undefined)
    const confirmAction = vi.fn(async () => true)
    const navigation = {
      type: 'page.action.requested', requestId: 'nav-only', actionKey: '__reachai.navigate',
      confirm: true, target: { pageInstanceId: 'source-instance' },
      metadata: { pageKey: 'orders', route: '/orders' },
    }
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/page-actions/pending')) return new Response(JSON.stringify({ code: 200, data: [navigation] }), { status: 200 })
      if (path.includes('/page-actions/nav-only/claim')) return pageActionClaimResponse('nav-only', '__reachai.navigate')
      if (path.includes('/page-actions/nav-only/result')) return new Response(JSON.stringify({ code: 200, data: { requestId: 'nav-only', actionKey: '__reachai.navigate', status: 'SUCCESS' } }), { status: 200 })
      if (path.includes('/messages/stream')) return sse([
        'event: message.completed\ndata: {"sessionId":"sess-nav","answer":"ok","metadata":{}}\n\n',
      ])
      if (path.includes('/chat/sessions')) return sessionResponse('sess-nav')
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })
    const bridge = createEafPageBridge({
      route: '/', pageInstanceId: 'source-instance', onNavigate: navigate, confirmAction,
    })
    const chat = await createEafChat({
      agentId: 'agent-1', mount: mountEl, tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed', bridge,
    })
    await chat.send('hello')
    await vi.advanceTimersByTimeAsync(0)
    await flushMicrotasks(30)
    expect(pendingFetchCalls().length).toBeGreaterThanOrEqual(1)
    expect(confirmAction).toHaveBeenCalledTimes(1)
    expect(navigate).toHaveBeenCalledTimes(1)
    expect(navigate).toHaveBeenCalledWith(expect.objectContaining({ targetPageKey: 'orders', route: '/orders' }))
    expect((globalThis.fetch as any).mock.calls.some((call: unknown[]) => String(call[0]).includes('/nav-only/claim'))).toBe(true)
    chat.destroy()
  })

  it('starts pending poll immediately after the first action is registered with a session', async () => {
    mockEmptyPendingTransport('sess-first-action')
    const bridge = createEafPageBridge({ route: '/' })
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
    })
    await chat.send('hello')
    expect(pendingFetchCalls()).toHaveLength(0)

    bridge.registerAction('refresh', async () => ({ status: 'SUCCESS', data: {} }), { title: 'Refresh' })
    await vi.advanceTimersByTimeAsync(0)
    for (let i = 0; i < 10; i += 1) await Promise.resolve()
    expect(pendingFetchCalls().length).toBeGreaterThanOrEqual(1)
    chat.destroy()
  })

  it('stops pending poll after the last action is unregistered', async () => {
    mockEmptyPendingTransport('sess-unreg')
    const bridge = createEafPageBridge({ route: '/' })
    const unregister = bridge.registerAction('refresh', async () => ({ status: 'SUCCESS', data: {} }), { title: 'Refresh' })
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
    })
    await chat.send('hello')
    await vi.advanceTimersByTimeAsync(0)
    for (let i = 0; i < 10; i += 1) await Promise.resolve()
    const beforeStop = pendingFetchCalls().length
    expect(beforeStop).toBeGreaterThanOrEqual(1)

    unregister()
    await vi.advanceTimersByTimeAsync(30_000)
    expect(pendingFetchCalls().length).toBe(beforeStop)
    chat.destroy()
  })

  it('caps visible idle pending polls to at most 12 in 60 seconds', async () => {
    mockEmptyPendingTransport('sess-cap')
    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => ({ status: 'SUCCESS', data: {} }), { title: 'Refresh' })
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
    })
    await chat.send('hello')
    await vi.advanceTimersByTimeAsync(60_000)
    for (let i = 0; i < 20; i += 1) await Promise.resolve()
    const count = pendingFetchCalls().length
    expect(count).toBeGreaterThan(0)
    expect(count).toBeLessThanOrEqual(12)
    expect(count).toBeLessThan(120)
    chat.destroy()
  })

  it('pauses pending polls while hidden and compensates on visible', async () => {
    mockEmptyPendingTransport('sess-vis')
    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => ({ status: 'SUCCESS', data: {} }), { title: 'Refresh' })
    setDocumentVisibility('visible')
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
    })
    await chat.send('hello')
    await vi.advanceTimersByTimeAsync(0)
    for (let i = 0; i < 10; i += 1) await Promise.resolve()
    const afterActive = pendingFetchCalls().length
    expect(afterActive).toBeGreaterThanOrEqual(1)

    setDocumentVisibility('hidden')
    await vi.advanceTimersByTimeAsync(60_000)
    for (let i = 0; i < 10; i += 1) await Promise.resolve()
    expect(pendingFetchCalls().length).toBe(afterActive)

    setDocumentVisibility('visible')
    await vi.advanceTimersByTimeAsync(0)
    for (let i = 0; i < 10; i += 1) await Promise.resolve()
    expect(pendingFetchCalls().length).toBe(afterActive + 1)
    setDocumentVisibility('visible')
    chat.destroy()
  })

  it('backs off pending poll errors instead of retrying every 500ms', async () => {
    const errors: string[] = []
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/chat/sessions') && !path.includes('/messages') && !path.includes('/page-actions')) {
        return sessionResponse('sess-backoff')
      }
      if (path.includes('/messages/stream')) {
        return sse([
          'event: message.completed\ndata: {"sessionId":"sess-backoff","answer":"ok","metadata":{}}\n\n',
        ])
      }
      if (path.includes('/page-actions/pending')) {
        return new Response(JSON.stringify({ message: 'pending down' }), { status: 500 })
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })
    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => ({ status: 'SUCCESS', data: {} }), { title: 'Refresh' })
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
      onError: (error) => errors.push(error.message),
    })
    await chat.send('hello')
    await vi.advanceTimersByTimeAsync(60_000)
    for (let i = 0; i < 20; i += 1) await Promise.resolve()
    expect(pendingFetchCalls().length).toBeLessThanOrEqual(5)
    expect(errors.filter((m) => m.includes('pending down') || m.includes('500')).length).toBeLessThanOrEqual(5)
    chat.destroy()
  })

  it('never overlaps pending GETs and coalesces activity into one rerun', async () => {
    let releasePending!: (value: Response) => void
    let pendingStarts = 0
    ;(globalThis.fetch as any).mockImplementation(async (url: string) => {
      const path = String(url)
      if (path.includes('/chat/sessions') && !path.includes('/messages') && !path.includes('/page-actions')) {
        return sessionResponse('sess-overlap')
      }
      if (path.includes('/messages/stream')) {
        return sse([
          'event: message.completed\ndata: {"sessionId":"sess-overlap","answer":"ok","metadata":{}}\n\n',
        ])
      }
      if (path.includes('/page-actions/pending')) {
        pendingStarts += 1
        return new Promise<Response>((resolve) => {
          releasePending = resolve
        })
      }
      return new Response(JSON.stringify({ code: 200, data: {} }), { status: 200 })
    })
    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => ({ status: 'SUCCESS', data: {} }), { title: 'Refresh' })
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
    })
    await chat.send('hello')
    await vi.advanceTimersByTimeAsync(0)
    for (let i = 0; i < 15; i += 1) await Promise.resolve()
    expect(pendingStarts).toBe(1)

    chat.open()
    chat.open()
    setDocumentVisibility('hidden')
    setDocumentVisibility('visible')
    await vi.advanceTimersByTimeAsync(3_000)
    expect(pendingStarts).toBe(1)

    releasePending(new Response(JSON.stringify({ code: 200, data: [] }), { status: 200 }))
    await Promise.resolve()
    await vi.advanceTimersByTimeAsync(0)
    for (let i = 0; i < 15; i += 1) await Promise.resolve()
    expect(pendingStarts).toBe(2)
    chat.destroy()
  })

  it('destroy stops pending polls completely', async () => {
    mockEmptyPendingTransport('sess-destroy-poll')
    const bridge = createEafPageBridge({ route: '/' })
    bridge.registerAction('refresh', async () => ({ status: 'SUCCESS', data: {} }), { title: 'Refresh' })
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge,
    })
    await chat.send('hello')
    await vi.advanceTimersByTimeAsync(0)
    for (let i = 0; i < 10; i += 1) await Promise.resolve()
    const beforeDestroy = pendingFetchCalls().length
    chat.destroy()
    await vi.advanceTimersByTimeAsync(60_000)
    expect(pendingFetchCalls().length).toBe(beforeDestroy)
  })

  it('applies extended theme overrides, exposes stable data-reachai-part hooks, and sanitizes unsafe inputs', async () => {
    const chat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      pageAwareness: true,
      theme: {
        preset: 'metro-green',
        brandName: '青铁智慧运营助手',
        brandSubtitle: '本人身份执行 · 实时数据直连',
        brandLogoUrl: '/assets/qingtie-logo.svg',
        launcherVariant: 'pill',
        headerBackground: '#ffffff',
        headerTextColor: '#0f172a',
        panelRadius: 8,
        cardRadius: '10px',
        width: 400,
        height: '600px',
        offsetX: 20,
        panelOffsetY: 0,
        launcherOffsetY: '5rem',
        zIndex: 99999,
      },
    })
    await flushMicrotasks()

    const root = mountEl.querySelector<HTMLElement>('.eaf-chat')!
    expect(root.dataset.launcherVariant).toBe('pill')
    expect(root.dataset.headerTone).toBe('light')
    expect(root.style.getPropertyValue('--reachai-chat-header-bg')).toBe('#ffffff')
    expect(root.style.getPropertyValue('--reachai-chat-header-text')).toBe('#0f172a')
    expect(root.style.getPropertyValue('--reachai-chat-panel-radius')).toBe('8px')
    expect(root.style.getPropertyValue('--reachai-chat-card-radius')).toBe('10px')
    expect(root.style.getPropertyValue('--reachai-chat-width')).toBe('400px')
    expect(root.style.getPropertyValue('--reachai-chat-height')).toBe('600px')
    expect(root.style.getPropertyValue('--reachai-chat-offset-x')).toBe('20px')
    expect(root.style.getPropertyValue('--reachai-chat-panel-offset-y')).toBe('0px')
    expect(root.style.getPropertyValue('--reachai-chat-launcher-offset-y')).toBe('5rem')
    expect(root.style.getPropertyValue('--reachai-chat-z-index')).toBe('99999')

    expect(root.querySelector('[data-reachai-part="brand-title"]')?.textContent).toBe('青铁智慧运营助手')
    expect(root.querySelector('[data-reachai-part="brand-subtitle"]')?.textContent).toBe('本人身份执行 · 实时数据直连')
    expect(root.querySelector<HTMLImageElement>('[data-reachai-part="brand-logo"] img')?.getAttribute('src')).toBe('/assets/qingtie-logo.svg')

    for (const part of [
      'root',
      'panel',
      'header',
      'brand',
      'brand-logo',
      'brand-title',
      'header-actions',
      'minimize-button',
      'launcher',
      'status-bar',
      'page-sharing',
      'welcome',
      'conversation',
      'message-list',
      'composer',
      'office-files',
    ]) {
      expect(root.querySelector(`[data-reachai-part="${part}"]`) ?? (root.dataset.reachaiPart === part ? root : null)).toBeTruthy()
    }
    chat.destroy()
    mountEl.innerHTML = ''

    // Rejects unsafe URL / CSS injection and keeps unset geometry vars clean for parent CSS inheritance
    const guardedChat = await createEafChat({
      agentId: 'agent-1',
      mount: mountEl,
      tokenProvider: () => 'tok',
      apiBase: 'http://localhost/embed',
      bridge: createEafPageBridge({ route: '/' }),
      theme: {
        brandName: 'ReachAI',
        brandLogoUrl: 'javascript:alert(1)',
        headerBackground: 'red; position: fixed',
        panelRadius: '12px; color: red',
        panelOffsetY: '-100px',
        launcherOffsetY: '0;display:none',
      },
    })
    await flushMicrotasks()
    const guardedRoot = mountEl.querySelector<HTMLElement>('.eaf-chat')!
    expect(guardedRoot.dataset.launcherVariant).toBe('badge')
    expect(guardedRoot.querySelector('[data-reachai-part="brand-logo"] img')).toBeNull()
    expect(guardedRoot.querySelector('[data-reachai-part="brand-logo"] svg')).toBeTruthy()
    expect(guardedRoot.style.getPropertyValue('--reachai-chat-header-bg')).toBe('')
    expect(guardedRoot.style.getPropertyValue('--reachai-chat-panel-radius')).toBe('')
    expect(guardedRoot.style.getPropertyValue('--reachai-chat-panel-offset-y')).toBe('')
    expect(guardedRoot.style.getPropertyValue('--reachai-chat-launcher-offset-y')).toBe('')
    guardedChat.destroy()
  })
})
