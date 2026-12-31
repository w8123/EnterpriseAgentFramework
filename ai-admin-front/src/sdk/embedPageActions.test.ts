import { afterEach, describe, expect, it, vi } from 'vitest'
import { createEafPageBridge } from './eafPageBridge'
import {
  dispatchPageActionExactlyOnce,
  pollPendingPageActions,
} from './embedPageActions'

describe('dispatchPageActionExactlyOnce', () => {
  afterEach(() => { delete (window as any).__REACHAI_PAGE_BRIDGE__ })

  describe.each(['registered', 'window'])('%s bridge results', (kind) => {
    async function dispatch(value: unknown) {
      const handler = vi.fn(() => {
        if (value instanceof Error) throw value
        return value
      })
      const bridge = createEafPageBridge({ confirmAction: () => true })
      if (kind === 'registered') bridge.registerAction('search', handler)
      else (window as any).__REACHAI_PAGE_BRIDGE__ = { execute: handler }
      const onError = vi.fn()
      const onDelivered = vi.fn()
      const fetchImpl = vi.fn(async (url: RequestInfo | URL, init?: RequestInit) => {
        const data = String(url).endsWith('/claim') ? { claimed: true, status: 'EXECUTING', requestId: 'req', actionKey: 'search' } : JSON.parse(String(init?.body))
        return new Response(JSON.stringify({ code: 200, data }), { status: 200 })
      })
      const options = {
        request: { type: 'page.action.requested', requestId: 'req', actionKey: 'search',
          confirm: true, metadata: { pageKey: 'orders' } },
        bridge, sessionId: 's', apiBase: '/api/embed', token: 'token',
        handledPageActions: new Set<string>(), inFlightPageActions: new Map<string, Promise<void>>(),
        pendingPageActionResults: new Map(), fetchImpl, onError, onDelivered,
      }
      await Promise.all([dispatchPageActionExactlyOnce(options), dispatchPageActionExactlyOnce(options)])
      expect(handler).toHaveBeenCalledTimes(1)
      expect(fetchImpl).toHaveBeenCalledTimes(2)
      expect(fetchImpl.mock.calls[0][0]).toMatch(/\/claim$/)
      expect(fetchImpl.mock.calls[1][0]).toMatch(/\/result$/)
      const result = JSON.parse(String(fetchImpl.mock.calls[1][1]?.body))
      expect(onDelivered).toHaveBeenCalledExactlyOnceWith({
        requestId: 'req', actionKey: 'search', status: result.status, userConfirmed: true,
      })
      return { result, onError }
    }

    it.each([
      { status: 'WARN' }, { status: 'ERROR', message: 'old' }, { status: 'CANCELLED' },
      { status: 'UNRECOGNIZED' }, { status: 'unknown', data: { private: true } },
      { status: null, error: 'failed' }, { status: '  ', message: 'empty' }, { status: 0, data: {} },
      { type: 'page.action.result', requestId: 'foreign' },
    ])('rejects an invalid explicit receipt %#', async (value) => {
      const { result, onError } = await dispatch(value)
      expect(result).toMatchObject({ status: 'FAILED', error: 'Invalid page action status' })
      expect(result).not.toHaveProperty('data')
      expect(onError).toHaveBeenCalledTimes(1)
    })

    it.each([
      { orderId: 7, status: 'PAID' }, { orderId: 8, status: 'CANCELLED' },
      { orderId: 9, status: 0 }, { data: { status: 'PENDING' } },
    ])('keeps plain business records intact %#', async (value) => {
      const { result, onError } = await dispatch(value)
      expect(result).toMatchObject({ status: 'SUCCESS', data: value })
      expect(onError).not.toHaveBeenCalled()
    })

    it.each(['SUCCESS', 'NO_DATA', 'PRECONDITION_FAILED', 'USER_CANCELLED'])(
      'delivers canonical status %s and leaves nested data alone', async (status) => {
        const data = { status: 'ERROR', message: 'business record' }
        const { result, onError } = await dispatch({ status: ' ' + status.toLowerCase(), data })
        expect(result).toMatchObject({ status, data })
        expect(onError).not.toHaveBeenCalled()
      },
    )

    it.each(['FAILED', 'TIMEOUT', 'ACTION_NOT_FOUND', 'FORBIDDEN'])(
      'preserves %s and reports its error', async (status) => {
        const { result, onError } = await dispatch({ status, error: { message: 'Failed to execute' } })
        expect(result).toMatchObject({ status, error: 'Failed to execute' })
        expect(onError).toHaveBeenCalledTimes(1)
      },
    )

    it('keeps confirmation evidence when the handler throws after claiming', async () => {
      const { result, onError } = await dispatch(new Error('Failed to execute'))
      expect(result).toMatchObject({ status: 'FAILED', error: 'Failed to execute', userConfirmed: true })
      expect(onError).toHaveBeenCalledTimes(1)
    })
  })

  it('emits a minimal delivery event only after the matching server acknowledgement', async () => {
    let finish!: (response: Response) => void
    let resultStarted!: () => void
    const posted = new Promise<void>((resolve) => { resultStarted = resolve })
    const response = new Promise<Response>((resolve) => { finish = resolve })
    const ok = (data: unknown) => new Response(JSON.stringify({ code: 200, data }), {
      status: 200, headers: { 'Content-Type': 'application/json' },
    })
    const fetchImpl = vi.fn(async (url: RequestInfo | URL) => {
      if (String(url).endsWith('/claim')) return ok({ claimed: true, status: 'EXECUTING', requestId: 'req-ack', actionKey: 'search' })
      resultStarted()
      return response
    })
    const bridge = createEafPageBridge({ confirmAction: async () => true })
    bridge.registerAction('search', () => ({ status: 'SUCCESS', data: { keyword: 'private' } }))
    const onDelivered = vi.fn()
    const options = {
      request: { type: 'page.action.requested', requestId: 'req-ack', actionKey: 'search', confirm: true },
      bridge, sessionId: 'session-1', apiBase: '/api/embed', token: 'secret-token',
      handledPageActions: new Set<string>(), inFlightPageActions: new Map<string, Promise<void>>(),
      pendingPageActionResults: new Map(), fetchImpl, onDelivered,
    }
    const pending = dispatchPageActionExactlyOnce(options)
    await posted
    expect(onDelivered).not.toHaveBeenCalled()
    finish(ok({ requestId: 'req-ack', actionKey: 'search', status: 'SUCCESS' }))
    await pending
    expect(onDelivered).toHaveBeenCalledExactlyOnceWith({
      requestId: 'req-ack', actionKey: 'search', status: 'SUCCESS', userConfirmed: true,
    })
    await dispatchPageActionExactlyOnce(options)
    expect(onDelivered).toHaveBeenCalledTimes(1)
  })

  it.each([true, false])('settles a terminal conflict without replay or delivery (immediate=%s)', async immediate => {
    const handler = vi.fn(() => ({ status: 'SUCCESS' as const }))
    const bridge = createEafPageBridge()
    bridge.registerAction('search', handler)
    const onDelivered = vi.fn(), onError = vi.fn()
    const fetchImpl = vi.fn(async (url: RequestInfo | URL) => {
      if (String(url).endsWith('/claim')) return Response.json({ code: 200, data: {
        requestId: 'conflict', actionKey: 'search', claimed: true, status: 'EXECUTING',
      } })
      return Response.json({ code: 409, message: 'terminal conflict' }, { status: 409 })
    })
    const options = {
      request: { type: 'page.action.requested' as const, requestId: 'conflict', actionKey: 'search' },
      bridge, sessionId: 's', apiBase: '/api/embed', token: 'token', fetchImpl, onDelivered, onError,
      handledPageActions: new Set<string>(), inFlightPageActions: new Map(), pendingPageActionResults: new Map(),
    }
    if (!immediate) {
      options.handledPageActions.add('conflict')
      options.pendingPageActionResults.set('conflict', { ...options.request, type: 'page.action.result', status: 'SUCCESS' })
    }
    await dispatchPageActionExactlyOnce(options)
    await dispatchPageActionExactlyOnce(options)
    expect(handler).toHaveBeenCalledTimes(immediate ? 1 : 0)
    expect(fetchImpl).toHaveBeenCalledTimes(immediate ? 2 : 1)
    expect(options.handledPageActions.has('conflict')).toBe(true)
    expect(options.pendingPageActionResults.size).toBe(0)
    expect(onError).toHaveBeenCalledTimes(1)
    expect(onDelivered).not.toHaveBeenCalled()
  })

  it('does not navigate when the source page changed during a delayed claim', async () => {
    let current = true
    let finish!: (response: Response) => void
    let started!: () => void
    const ready = new Promise<void>(resolve => { started = resolve })
    const navigate = vi.fn()
    const bridge = createEafPageBridge({ pageInstanceId: 'source', onNavigate: navigate, confirmAction: () => true })
    const request = { type: 'page.action.requested' as const, requestId: 'nav', actionKey: '__reachai.navigate',
      target: { pageInstanceId: 'source' }, metadata: { pageKey: 'target', route: '/target' }, confirm: true }
    const fetchImpl = vi.fn(async (url: RequestInfo | URL, init?: RequestInit) => {
      if (String(url).endsWith('/claim')) {
        started()
        return new Promise<Response>(resolve => { finish = resolve })
      }
      return Response.json({ code: 200, data: JSON.parse(String(init?.body)) })
    })
    const work = dispatchPageActionExactlyOnce({
      request, bridge, sessionId: 's', apiBase: '/api/embed', token: 'token', fetchImpl,
      handledPageActions: new Set(), inFlightPageActions: new Map(), isCurrentPage: () => current,
    })
    await ready
    current = false
    finish(Response.json({ code: 200, data: { requestId: 'nav', actionKey: '__reachai.navigate', claimed: true, status: 'EXECUTING' } }))
    await work
    expect(navigate).not.toHaveBeenCalled()
    expect(fetchImpl).toHaveBeenCalledTimes(2)
    expect(JSON.parse(String(fetchImpl.mock.calls[1][1]?.body))).toMatchObject({ status: 'ACTION_NOT_FOUND' })
  })

  it.each(['failure', 'malformed', 'mismatch', 'bad-key', 'bad-status', 'bad-code'])(
    'retains the result until its exact receipt after %s, never repeating execution', async kind => {
      const handler = vi.fn(() => ({ status: 'SUCCESS' as const }))
      const bridge = createEafPageBridge({ confirmAction: async () => true })
      bridge.registerAction('search', handler)
      const receipt = { requestId: 'req', actionKey: 'search', status: 'SUCCESS' }
      let attempts = 0
      const fetchImpl = vi.fn(async (url: RequestInfo | URL, _init?: RequestInit) => {
        if (String(url).endsWith('/claim')) return Response.json({ code: 200, data: {
          claimed: true, requestId: 'req', actionKey: 'search', status: 'EXECUTING',
        } })
        if (++attempts === 3) return Response.json({ code: 200, data: receipt })
        if (kind === 'failure') return Response.json({ code: 500, message: 'failed' })
        if (kind === 'malformed') return new Response('not json', { status: 200 })
        return Response.json({ code: kind === 'bad-code' ? 0 : 200, data: {
          ...receipt,
          ...(kind === 'mismatch' ? { requestId: 'other' } : {}),
          ...(kind === 'bad-key' ? { actionKey: 'other' } : {}),
          ...(kind === 'bad-status' ? { status: 'FAILED' } : {}),
        } })
      })
      const onDelivered = vi.fn(), onError = vi.fn()
      const options = {
        request: { type: 'page.action.requested' as const, requestId: 'req', actionKey: 'search', confirm: true },
        bridge, sessionId: 's', apiBase: '/api/embed', token: 'token',
        handledPageActions: new Set<string>(), inFlightPageActions: new Map(), pendingPageActionResults: new Map(),
        fetchImpl, onDelivered, onError,
      }
      for (let i = 1; i <= 2; i++) {
        await dispatchPageActionExactlyOnce(options)
        expect(options.pendingPageActionResults.get('req')).toMatchObject(receipt)
        expect(onDelivered).not.toHaveBeenCalled()
        expect(onError).toHaveBeenCalledTimes(i)
      }
      await Promise.all([dispatchPageActionExactlyOnce(options), dispatchPageActionExactlyOnce(options)])
      expect(handler).toHaveBeenCalledTimes(1)
      expect(fetchImpl.mock.calls.filter(([url]) => String(url).endsWith('/claim'))).toHaveLength(1)
      expect(attempts).toBe(3)
      expect(new Set(fetchImpl.mock.calls.slice(1).map(([, init]) => init?.body)).size).toBe(1)
      expect(options.pendingPageActionResults.size).toBe(0)
      expect(onDelivered).toHaveBeenCalledExactlyOnceWith({ ...receipt, userConfirmed: true })
    },
  )

  it.each(['missing', 'mismatch', 'bad-id', 'bad-key', 'bad-status', 'missing-status', 'not-claimed'])(
    'does not associate an untrusted or incomplete claim with a turn: %s', async (kind) => {
      const trace = 'a'.repeat(32)
      const handler = vi.fn(() => ({ status: 'SUCCESS' }))
      const bridge = createEafPageBridge({ confirmAction: async () => true })
      bridge.registerAction('search', handler)
      const fetchImpl = vi.fn(async (url: RequestInfo | URL) => {
        if (String(url).endsWith('/claim')) return new Response(JSON.stringify({ code: 200, data: {
          claimed: kind !== 'not-claimed', requestId: kind === 'bad-id' ? 'other' : 'req',
          actionKey: kind === 'bad-key' ? 'other' : 'search',
          status: kind === 'missing-status' ? undefined : kind === 'bad-status' ? 'SUCCESS' : 'EXECUTING',
          ...(kind === 'missing' ? {} : { traceId: kind === 'mismatch' ? 'b'.repeat(32) : trace }),
        } }), { status: 200 })
        return new Response(JSON.stringify({ code: 200, data: { requestId: 'req', actionKey: 'search', status: 'SUCCESS' } }), { status: 200 })
      })
      const onClaimed = vi.fn()
      await dispatchPageActionExactlyOnce({
        request: { type: 'page.action.requested', requestId: 'req', actionKey: 'search', confirm: true,
          metadata: { traceId: trace } },
        bridge, sessionId: 's', apiBase: '/api/embed', token: 'token',
        handledPageActions: new Set(), inFlightPageActions: new Map(), fetchImpl, onClaimed,
      })
      const allowed = kind === 'missing' || kind === 'mismatch'
      expect(handler).toHaveBeenCalledTimes(allowed ? 1 : 0)
      expect(fetchImpl).toHaveBeenCalledTimes(allowed ? 2 : 1)
      expect(onClaimed).not.toHaveBeenCalled()
    },
  )

  it('reports cancellation without presenting it as a confirmed success', async () => {
    const bridge = createEafPageBridge({ confirmAction: async () => false })
    const handler = vi.fn()
    bridge.registerAction('search', handler)
    const fetchImpl = vi.fn(async () => new Response(JSON.stringify({
      code: 200, data: { requestId: 'req-cancel', actionKey: 'search', status: 'USER_CANCELLED' },
    }), { status: 200 }))
    const onDelivered = vi.fn()
    await dispatchPageActionExactlyOnce({
      request: { type: 'page.action.requested', requestId: 'req-cancel', actionKey: 'search', confirm: true },
      bridge, sessionId: 's', apiBase: '/api/embed', token: 'token',
      handledPageActions: new Set(), inFlightPageActions: new Map(), fetchImpl, onDelivered,
    })
    expect(handler).not.toHaveBeenCalled()
    expect(onDelivered).toHaveBeenCalledExactlyOnceWith({
      requestId: 'req-cancel', actionKey: 'search', status: 'USER_CANCELLED', userConfirmed: false,
    })
  })

  it('reports a removed action without claiming or running the old handler', async () => {
    let finish!: (accepted: boolean) => void
    const decision = new Promise<boolean>((resolve) => { finish = resolve })
    const handler = vi.fn()
    const bridge = createEafPageBridge({ confirmAction: () => decision })
    const unregister = bridge.registerAction('change', handler)
    const fetchImpl = vi.fn(async (_url: RequestInfo | URL, _init?: RequestInit) => new Response(JSON.stringify({ code: 200, data: {} }), {
      status: 200, headers: { 'Content-Type': 'application/json' },
    }))
    const pending = dispatchPageActionExactlyOnce({
      request: { type: 'page.action.requested', requestId: 'stale-action', actionKey: 'change', confirm: true },
      bridge, sessionId: 'session-1', apiBase: '/api/embed', token: 'token',
      handledPageActions: new Set(), inFlightPageActions: new Map(), fetchImpl,
    })
    unregister()
    finish(true)
    await pending
    expect(handler).not.toHaveBeenCalled()
    expect(fetchImpl).toHaveBeenCalledTimes(1)
    expect(String(fetchImpl.mock.calls[0][0])).toContain('/result')
    expect(JSON.parse(String(fetchImpl.mock.calls[0][1]?.body))).toMatchObject({ status: 'ACTION_NOT_FOUND' })
  })

  it('reports a stale page after claim without invoking its retained handler', async () => {
    let finishClaim!: (response: Response) => void
    let notifyClaim!: () => void
    let currentPage = true
    const claimStarted = new Promise<void>((resolve) => { notifyClaim = resolve })
    const claimResponse = new Promise<Response>((resolve) => { finishClaim = resolve })
    const ok = (data: unknown) => new Response(JSON.stringify({ code: 200, data }), {
      status: 200, headers: { 'Content-Type': 'application/json' },
    })
    const fetchImpl = vi.fn(async (url: RequestInfo | URL, _init?: RequestInit) => {
      if (String(url).endsWith('/claim')) { notifyClaim(); return claimResponse }
      return ok({ requestId: 'old-page', actionKey: 'change', status: 'ACTION_NOT_FOUND' })
    })
    const handler = vi.fn()
    const bridge = createEafPageBridge()
    bridge.registerAction('change', handler)
    const pending = dispatchPageActionExactlyOnce({
      request: { type: 'page.action.requested', requestId: 'old-page', actionKey: 'change' },
      bridge, sessionId: 'session-1', apiBase: '/api/embed', token: 'token',
      handledPageActions: new Set(), inFlightPageActions: new Map(), fetchImpl,
      isCurrentPage: () => currentPage,
    })
    await claimStarted
    currentPage = false
    finishClaim(ok({ claimed: true, status: 'EXECUTING', requestId: 'old-page', actionKey: 'change' }))
    await pending
    expect(handler).not.toHaveBeenCalled()
    expect(fetchImpl).toHaveBeenCalledTimes(2)
    expect(JSON.parse(String(fetchImpl.mock.calls[1][1]?.body))).toMatchObject({ status: 'ACTION_NOT_FOUND' })
  })

  it.each([false, true])('requires confirmation before the global fallback (accepted: %s)', async (accepted) => {
    const execute = vi.fn(async () => ({ status: 'SUCCESS', data: { changed: true } }))
    ;(window as any).__REACHAI_PAGE_BRIDGE__ = { execute }
    const confirmAction = vi.fn(async () => accepted)
    const bridge = createEafPageBridge({ pageInstanceId: 'page-1', confirmAction })
    const ok = (data: unknown) => new Response(JSON.stringify({ code: 200, data }), {
      status: 200, headers: { 'Content-Type': 'application/json' },
    })
    const fetchImpl = vi.fn().mockImplementation(async (url: string) => ok(url.endsWith('/claim') ? { claimed: true, status: 'EXECUTING', requestId: 'fallback-confirm', actionKey: 'change' } : { requestId: 'fallback-confirm', actionKey: 'change', status: accepted ? 'SUCCESS' : 'USER_CANCELLED' }))
    await dispatchPageActionExactlyOnce({
      request: { type: 'page.action.requested', requestId: 'fallback-confirm', actionKey: 'change',
        confirm: true, target: { pageInstanceId: 'page-1' }, metadata: { pageKey: 'orders' } },
      bridge, sessionId: 'session-1', apiBase: '/api/embed', token: 'token',
      handledPageActions: new Set(), inFlightPageActions: new Map(), fetchImpl,
    })
    expect(confirmAction).toHaveBeenCalledTimes(1)
    expect(execute).toHaveBeenCalledTimes(accepted ? 1 : 0)
    expect(fetchImpl.mock.calls.filter(([url]) => String(url).endsWith('/claim'))).toHaveLength(accepted ? 1 : 0)
    if (accepted) {
      expect(execute).toHaveBeenCalledWith('orders', 'change', {}, expect.objectContaining({ confirmed: true }))
      expect(confirmAction.mock.invocationCallOrder[0]).toBeLessThan(fetchImpl.mock.invocationCallOrder[0])
      expect(fetchImpl.mock.invocationCallOrder[0]).toBeLessThan(execute.mock.invocationCallOrder[0])
    }
    const resultCall = fetchImpl.mock.calls.find(([url]) => String(url).endsWith('/result'))
    expect(JSON.parse(String(resultCall?.[1]?.body))).toMatchObject({
      status: accepted ? 'SUCCESS' : 'USER_CANCELLED',
      ...(accepted ? { userConfirmed: true } : {}),
    })
  })

  it('never invokes the global fallback for another page instance', async () => {
    const onRequested = vi.fn()
    const handledPageActions = new Set<string>()
    const execute = vi.fn()
    ;(window as any).__REACHAI_PAGE_BRIDGE__ = { execute }
    const confirmAction = vi.fn(async () => true)
    const fetchImpl = vi.fn()
    await dispatchPageActionExactlyOnce({
      request: { type: 'page.action.requested', requestId: 'wrong-page', actionKey: 'change', confirm: true,
        args: { private: 'foreign' },
        target: { pageInstanceId: 'other-page' }, metadata: { pageKey: 'orders' } },
      bridge: createEafPageBridge({ pageInstanceId: 'page-1', confirmAction }),
      sessionId: 'session-1', apiBase: '/api/embed', token: 'token',
      handledPageActions, onRequested, inFlightPageActions: new Map(), fetchImpl,
    })
    expect(confirmAction).not.toHaveBeenCalled()
    expect(onRequested).not.toHaveBeenCalled()
    expect(handledPageActions.size).toBe(0)
    expect(fetchImpl).not.toHaveBeenCalled()
    expect(execute).not.toHaveBeenCalled()
  })
  it('does not claim or execute when the host is destroyed during confirmation', async () => {
    let finishConfirmation!: (accepted: boolean) => void
    let active = true
    const handler = vi.fn()
    const resultListener = vi.fn()
    const bridge = createEafPageBridge({ confirmAction: () => new Promise<boolean>((resolve) => { finishConfirmation = resolve }) })
    bridge.registerAction('change', handler)
    bridge.onResult(resultListener)
    const fetchImpl = vi.fn()
    const pending = dispatchPageActionExactlyOnce({
      request: { type: 'page.action.requested', requestId: 'destroy-during-confirm', actionKey: 'change', confirm: true },
      bridge, sessionId: 'session-1', apiBase: '/api/embed', token: 'token',
      handledPageActions: new Set(), inFlightPageActions: new Map(), fetchImpl, isActive: () => active,
    })
    await vi.waitFor(() => expect(finishConfirmation).toBeTypeOf('function'))
    active = false
    finishConfirmation(true)
    await pending
    expect(fetchImpl).not.toHaveBeenCalled()
    expect(handler).not.toHaveBeenCalled()
    expect(resultListener).not.toHaveBeenCalled()
  })

  it('settles an unresponsive custom confirmation when the host is destroyed', async () => {
    const lifetime = new AbortController()
    const confirmAction = vi.fn(() => new Promise<boolean>(() => {}))
    const handler = vi.fn()
    const bridge = createEafPageBridge({ confirmAction })
    bridge.registerAction('change', handler)
    const fetchImpl = vi.fn()
    const pending = dispatchPageActionExactlyOnce({
      request: { type: 'page.action.requested', requestId: 'destroy-unresponsive', actionKey: 'change', confirm: true },
      bridge, sessionId: 'session-1', apiBase: '/api/embed', token: 'token',
      handledPageActions: new Set(), inFlightPageActions: new Map(), fetchImpl,
      isActive: () => !lifetime.signal.aborted, signal: lifetime.signal,
    })
    await vi.waitFor(() => expect(confirmAction).toHaveBeenCalledTimes(1))
    lifetime.abort()
    await pending
    expect(fetchImpl).not.toHaveBeenCalled()
    expect(handler).not.toHaveBeenCalled()
  })

  it('posts a business-terminal action result without treating it as a transport error', async () => {
    const bridge = createEafPageBridge({ pageInstanceId: 'page-instance-1' })
    bridge.registerAction('search', async () => ({
      status: 'NO_DATA' as const,
      message: 'No matching rows',
      data: { total: 0 },
    }))
    const fetchImpl = vi.fn()
      .mockResolvedValueOnce(new Response(
        JSON.stringify({ code: 200, data: { claimed: true, status: 'EXECUTING', requestId: 'request-terminal', actionKey: 'search' } }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      ))
      .mockResolvedValueOnce(new Response(
        JSON.stringify({ code: 200, data: { requestId: 'request-terminal', actionKey: 'search', status: 'NO_DATA' } }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      ))
    const onError = vi.fn()

    await dispatchPageActionExactlyOnce({
      request: {
        type: 'page.action.requested',
        requestId: 'request-terminal',
        actionKey: 'search',
        target: { pageInstanceId: 'page-instance-1' },
      },
      bridge,
      sessionId: 'session-1',
      apiBase: '/api/embed',
      token: 'embed-token',
      handledPageActions: new Set(),
      inFlightPageActions: new Map(),
      onError,
      fetchImpl,
    })

    expect(onError).not.toHaveBeenCalled()
    expect(String(fetchImpl.mock.calls[0]?.[0])).toContain('/claim')
    expect(String(fetchImpl.mock.calls[1]?.[0])).toContain('/result')
    const body = JSON.parse(String(fetchImpl.mock.calls[1]?.[1]?.body))
    expect(body).toMatchObject({
      status: 'NO_DATA',
      message: 'No matching rows',
      data: { total: 0 },
    })
  })

  it('retries result delivery without executing the page bridge twice', async () => {
    const handler = vi.fn(async () => ({ refreshed: true }))
    const bridge = createEafPageBridge({
      pageInstanceId: 'page-instance-1',
    })
    bridge.registerAction('refresh', handler)
    const handledPageActions = new Set<string>()
    const inFlightPageActions = new Map<string, Promise<void>>()
    const pendingPageActionResults = new Map()
    const onError = vi.fn()
    const onDelivered = vi.fn()
    const fetchImpl = vi.fn()
      .mockResolvedValueOnce(new Response(
        JSON.stringify({ code: 200, data: { claimed: true, status: 'EXECUTING', requestId: 'request-1', actionKey: 'refresh' } }),
        {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        },
      ))
      .mockRejectedValueOnce(new TypeError('temporary network failure'))
      .mockResolvedValueOnce(new Response(
        JSON.stringify({ code: 200, data: { requestId: 'request-1', actionKey: 'refresh', status: 'SUCCESS' } }),
        {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        },
      ))
    const options = {
      request: {
        type: 'page.action.requested' as const,
        requestId: 'request-1',
        actionKey: 'refresh',
        target: { pageInstanceId: 'page-instance-1' },
      },
      bridge,
      sessionId: 'session-1',
      apiBase: '/api/embed',
      token: 'embed-token',
      handledPageActions,
      inFlightPageActions,
      pendingPageActionResults,
      onError,
      onDelivered,
      fetchImpl,
    }

    await dispatchPageActionExactlyOnce(options)
    expect(handler).toHaveBeenCalledTimes(1)
    expect(fetchImpl).toHaveBeenCalledTimes(2)
    expect(pendingPageActionResults.has('request-1')).toBe(true)
    expect(onDelivered).not.toHaveBeenCalled()

    await dispatchPageActionExactlyOnce(options)

    expect(handler).toHaveBeenCalledTimes(1)
    expect(fetchImpl).toHaveBeenCalledTimes(3)
    expect(pendingPageActionResults.has('request-1')).toBe(false)
    expect(onError).toHaveBeenCalledTimes(1)
    expect(onDelivered).toHaveBeenCalledExactlyOnceWith({
      requestId: 'request-1', actionKey: 'refresh', status: 'SUCCESS', userConfirmed: false,
    })
  })

  it('does not execute or post a result when the claim endpoint reports an expired request', async () => {
    const handler = vi.fn(async () => ({ changed: true }))
    const bridge = createEafPageBridge({ confirmAction: async () => true })
    bridge.registerAction('setEnabled', handler)
    const onError = vi.fn()
    const fetchImpl = vi.fn().mockResolvedValue(new Response(
      JSON.stringify({ code: 409, message: 'page action request is no longer active' }),
      { status: 409, headers: { 'Content-Type': 'application/json' } },
    ))

    await dispatchPageActionExactlyOnce({
      request: {
        type: 'page.action.requested',
        requestId: 'request-expired',
        actionKey: 'setEnabled',
        confirm: true,
      },
      bridge,
      sessionId: 'session-1',
      apiBase: '/api/embed',
      token: 'embed-token',
      handledPageActions: new Set(),
      inFlightPageActions: new Map(),
      onError,
      fetchImpl,
    })

    expect(fetchImpl).toHaveBeenCalledTimes(1)
    expect(String(fetchImpl.mock.calls[0]?.[0])).toContain('/claim')
    expect(handler).not.toHaveBeenCalled()
    expect(onError).toHaveBeenCalledWith(expect.objectContaining({
      message: expect.stringContaining('expired before execution'),
    }))
  })

  it.each([false, true])('retries an uncertain claim without duplicate execution (server already claimed: %s)', async (serverClaimed) => {
    const handler = vi.fn(async () => ({ changed: true }))
    const confirmAction = vi.fn(async () => true)
    const bridge = createEafPageBridge({ confirmAction })
    bridge.registerAction('change', handler)
    const handledPageActions = new Set<string>()
    const fetchImpl = vi.fn()
      .mockRejectedValueOnce(new TypeError('claim response lost'))
      .mockResolvedValueOnce(new Response(
        JSON.stringify(serverClaimed ? { code: 409, message: 'already claimed' } : { code: 200, data: { claimed: true, status: 'EXECUTING', requestId: 'uncertain-claim', actionKey: 'change' } }),
        { status: serverClaimed ? 409 : 200, headers: { 'Content-Type': 'application/json' } },
      ))
    if (!serverClaimed) {
      fetchImpl.mockResolvedValueOnce(new Response(JSON.stringify({ code: 200, data: { requestId: 'uncertain-claim', actionKey: 'change', status: 'SUCCESS' } }), {
        status: 200, headers: { 'Content-Type': 'application/json' },
      }))
    }
    const options = {
      request: { type: 'page.action.requested' as const, requestId: 'uncertain-claim', actionKey: 'change', confirm: true },
      bridge, sessionId: 'session-1', apiBase: '/api/embed', token: 'token',
      handledPageActions, inFlightPageActions: new Map<string, Promise<void>>(), fetchImpl,
    }

    await dispatchPageActionExactlyOnce(options)
    expect(handler).not.toHaveBeenCalled()
    expect(handledPageActions.has('uncertain-claim')).toBe(false)
    await dispatchPageActionExactlyOnce(options)
    expect(confirmAction).toHaveBeenCalledTimes(2)
    expect(handler).toHaveBeenCalledTimes(serverClaimed ? 0 : 1)
    expect(fetchImpl).toHaveBeenCalledTimes(serverClaimed ? 2 : 3)
  })

  it.each([200, 401])('ignores a late source-page poll (%i) once the bridge changes', async (status) => {
    let current = true
    const refreshToken = vi.fn(async () => 'updated')
    const onEvent = vi.fn()
    const request = { type: 'page.action.requested', requestId: 'late', actionKey: 'filter' }
    const fetchImpl = vi.fn(async () => {
      current = false
      return new Response(JSON.stringify({ code: 200, data: [request] }), { status })
    })
    await pollPendingPageActions({
      apiBase: '/api/embed', sessionId: 'session', token: 'source', bridge: createEafPageBridge(),
      handledPageActions: new Set(), fetchImpl, onEvent,
      refreshToken, isCurrentPage: () => current,
    })
    expect(refreshToken).not.toHaveBeenCalled()
    expect(onEvent).not.toHaveBeenCalled()
    expect(fetchImpl).toHaveBeenCalledTimes(1)
  })

  it('recovers an unclaimed action on the next pending poll after a network failure', async () => {
    const handler = vi.fn(async () => ({ refreshed: true }))
    const bridge = createEafPageBridge()
    bridge.registerAction('refresh', handler)
    const request = { type: 'page.action.requested', requestId: 'retry-poll', actionKey: 'refresh' }
    const json = (data: unknown) => new Response(JSON.stringify({ code: 200, data }), {
      status: 200, headers: { 'Content-Type': 'application/json' },
    })
    const fetchImpl = vi.fn()
      .mockResolvedValueOnce(json([request]))
      .mockRejectedValueOnce(new TypeError('network unavailable'))
      .mockResolvedValueOnce(json([request]))
      .mockResolvedValueOnce(json({ claimed: true, status: 'EXECUTING', requestId: 'retry-poll', actionKey: 'refresh' }))
      .mockResolvedValueOnce(json({ requestId: 'retry-poll', actionKey: 'refresh', status: 'SUCCESS' }))
    const onEvent = vi.fn()
    const options = {
      apiBase: '/api/embed', token: 'token', sessionId: 'session-1', bridge,
      handledPageActions: new Set<string>(),
      inFlightPageActions: new Map<string, Promise<void>>(), fetchImpl, onEvent,
    }

    await pollPendingPageActions(options)
    expect(handler).not.toHaveBeenCalled()
    await pollPendingPageActions(options)
    expect(handler).toHaveBeenCalledTimes(1)
    expect(fetchImpl).toHaveBeenCalledTimes(5)
    expect(onEvent).toHaveBeenCalledWith({ type: 'page.action.result.delivered', data: {
      requestId: 'retry-poll', actionKey: 'refresh', status: 'SUCCESS', userConfirmed: false,
    } })
  })

  it('retries an ambiguously delivered cached result even when server no longer lists it', async () => {
    const bridge = createEafPageBridge({
      pageInstanceId: 'page-instance-1',
    })
    const handler = vi.fn()
    bridge.registerAction('refresh', handler)
    const result = {
      protocolVersion: '1.0',
      type: 'page.action.result' as const,
      requestId: 'request-1',
      actionKey: 'refresh',
      status: 'SUCCESS' as const,
      data: { refreshed: true },
    }
    const pendingPageActionResults = new Map([['request-1', result]])
    const fetchImpl = vi.fn()
      .mockResolvedValueOnce(new Response(
        JSON.stringify({ code: 200, data: [] }),
        {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        },
      ))
      .mockResolvedValueOnce(new Response(
        JSON.stringify({ code: 200, data: { requestId: 'request-1', actionKey: 'refresh', status: 'SUCCESS' } }),
        {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        },
      ))

    const onEvent = vi.fn()
    await pollPendingPageActions({
      apiBase: '/api/embed',
      token: 'embed-token',
      sessionId: 'session-1',
      bridge,
      handledPageActions: new Set(['request-1']),

      pendingPageActionResults,
      fetchImpl,
      onEvent,
    })

    expect(fetchImpl).toHaveBeenCalledTimes(2)
    expect(handler).not.toHaveBeenCalled()
    expect(pendingPageActionResults.has('request-1')).toBe(false)
    expect(onEvent).toHaveBeenCalledWith({ type: 'page.action.result.delivered', data: {
      requestId: 'request-1', actionKey: 'refresh', status: 'SUCCESS', userConfirmed: false,
    } })
  })
})
