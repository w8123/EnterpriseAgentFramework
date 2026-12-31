import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest'
import { createConversationController } from '../core/createConversationController'
import { createAgentDebugTransport } from './createAgentDebugTransport'
import { createEmbedTransport } from './createEmbedTransport'
import {
  createWorkflowWorkingCopyTransport,
  WORKFLOW_INITIAL_INPUT_ID,
} from './createWorkflowWorkingCopyTransport'
import { StreamFallbackForbiddenError } from '../core/streamFallbackPolicy'

vi.mock('@/utils/platformAuth', () => ({
  platformCsrfHeaders: (headers?: HeadersInit) => new Headers({
    ...Object.fromEntries(new Headers(headers).entries()),
    'X-ReachAI-CSRF': 'pls-test',
  }),
}))

const createWorkflowDebugSession = vi.fn()
const submitWorkflowDebugSession = vi.fn()
const getWorkflowDebugSession = vi.fn()
const cancelWorkflowDebugSession = vi.fn()

vi.mock('@/api/workflow', () => ({
  createWorkflowDebugSession: (...args: unknown[]) => createWorkflowDebugSession(...args),
  submitWorkflowDebugSession: (...args: unknown[]) => submitWorkflowDebugSession(...args),
  getWorkflowDebugSession: (...args: unknown[]) => getWorkflowDebugSession(...args),
  cancelWorkflowDebugSession: (...args: unknown[]) => cancelWorkflowDebugSession(...args),
}))

function sseResponse(chunks: string[], status = 200) {
  const encoder = new TextEncoder()
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      for (const chunk of chunks) controller.enqueue(encoder.encode(chunk))
      controller.close()
    },
  })
  return new Response(stream, {
    status,
    headers: { 'Content-Type': 'text/event-stream' },
  })
}

function sessionView(overrides: Record<string, unknown> = {}) {
  return {
    sessionId: 'wf-1',
    status: 'COMPLETED',
    success: true,
    messages: [],
    steps: [],
    ...overrides,
  }
}

describe('confirmed stream outcomes', () => {
  const interactionId = 'spv_' + 'a'.repeat(32)
  const uiRequest = { schemaVersion: '1.0', type: 'CONFIRM_ACTION', component: 'confirm', interactionId, title: '确认' }
  const pending = {
    success: false, answer: '请确认', uiRequest, sessionId: 's1',
    metadata: { interactionId, interactionPending: true, code: 'SUPERVISOR_CONFIRMATION_REQUIRED', traceId: 't1' },
  }
  const wait = { status: 'WAITING_USER', interactionId, uiRequest }
  function frame(name: string, payload: unknown) {
    return 'event: ' + name + '\ndata: ' + JSON.stringify(payload) + '\n\n'
  }

  async function execute(source: 'agent' | 'embed' | 'json', response: () => Response, resume = false) {
    const fetchImpl = vi.fn(async () => response())
    const options = { getSessionId: () => 's1', setSessionId: vi.fn(), fetchImpl }
    const transport = source === 'agent'
      ? createAgentDebugTransport({ ...options, agentId: 'agent-1' })
      : createEmbedTransport({ ...options, apiBase: '/embed', tokenProvider: () => 'token', preferStream: source !== 'json' })
    const published: string[] = []
    const controller = createConversationController({ transport, onPublicEvent: event => published.push(event.type) })
    if (resume) await controller.submitInteraction(interactionId, 'confirm')
    else await controller.send('hi')
    const state = controller.getState()
    const assistant = state.messages[state.messages.length - 1]
    controller.dispose()
    expect(fetchImpl).toHaveBeenCalledTimes(1)
    return { published, state, assistant }
  }

  it('preserves the user prompt and a blocking interaction through Embed JSON', async () => {
    const { state } = await execute('json', () => Response.json({ code: 200, data: {
      answer: 'hello', sessionId: 's1', uiRequest: { ...uiRequest, schemaVersion: '1.0', message: '?' },
    } }))
    expect(state.messages).toHaveLength(2)
    expect(state.turnStatus).toBe('waiting')
  })

  it('renders only the card while preserving the JSON text fallback', async () => {
    const { state, assistant } = await execute('json', () => Response.json({ code: 200, data: {
      answer: 'duplicated details', sessionId: 's1', uiRequest: {
        schemaVersion: '1.0', component: 'list_card', interactionId: 'output-card-only', presentation: { mode: 'card_only' },
      },
    } }))
    expect(assistant.blocks.filter(block => block.type === 'text')).toHaveLength(0)
    expect(assistant.blocks.filter(block => block.type === 'interaction')).toHaveLength(1)
    expect(state.turnStatus).toBe('completed')
  })

  it.each([{ answer: 'raw' }, { code: 0, data: { answer: 'old' } }, { data: { answer: 'missing' } }])('rejects non-contract JSON %#', async payload => {
    const { state } = await execute('json', () => Response.json(payload))
    expect(state.turnStatus).toBe('failed')
  })

  it.each(['agent', 'embed', 'json'] as const)('keeps Supervisor confirmation pending without a retry in %s', async source => {
    const { published, state, assistant } = await execute(source, () => source === 'json'
      ? Response.json({ code: 200, data: pending })
      : sseResponse([
        ...(source === 'agent' ? [frame('execution.started', {}), frame('ui.requested', uiRequest)] : []),
        frame('turn.waiting', wait),
        frame(source === 'agent' ? 'execution.completed' : 'message.completed', pending),
      ]))
    expect(state.turnStatus).toBe('waiting')
    expect(state.error).toBeNull()
    expect(assistant.metadata?.traceId).toBe('t1')
    expect(published.filter(type => type === 'turn.waiting')).toHaveLength(1)
    expect(published).not.toContain('turn.failed')
    expect(published).not.toContain('turn.completed')
    expect(assistant.blocks.filter(block => block.type === 'interaction')).toHaveLength(1)
    expect(assistant.blocks.some(block => block.type === 'error')).toBe(false)
  })

  it('preserves a validated turn.waiting if the stream ends before the full result', async () => {
    const { state, assistant } = await execute('agent', () => sseResponse([
      frame('ui.requested', uiRequest), frame('turn.waiting', wait),
    ]))
    expect(state.turnStatus).toBe('waiting')
    expect(assistant.metadata).toMatchObject({ interactionPending: true, interactionId })
    expect(assistant.blocks).toMatchObject([{ type: 'interaction', state: 'waiting', request: { interactionId } }])
  })

  it('does not render an actionable confirmation when the result and request ids disagree', async () => {
    const { state, assistant } = await execute('agent', () => sseResponse([
      frame('ui.requested', uiRequest), frame('turn.waiting', { ...wait, interactionId: 'different' }),
      frame('execution.completed', { ...pending, metadata: { ...pending.metadata, interactionId: 'different' } }),
    ]))
    expect(state.turnStatus).toBe('failed')
    expect(state.errorRetryable).toBe(false)
    expect(assistant.blocks.some(block => block.type === 'interaction')).toBe(false)
  })

  it.each(['agent', 'embed'] as const)('does not infer success from EOF or invalid terminal frames in %s', async source => {
    const done = source === 'agent' ? 'execution.completed' : 'message.completed'
    for (const suffix of ['', 'event: ' + done + '\ndata: {"success":fa', frame(done, {}), frame(done, [1])]) {
      const { published, state, assistant } = await execute(source, () => sseResponse([
        'event: message.delta\ndata: 处理中\n\n', suffix,
      ]))
      expect(published).not.toContain('turn.completed')
      expect(state.turnStatus).toBe('failed')
      expect(state.errorRetryable).toBe(false)
      expect(assistant.status).toBe('failed')
      expect(assistant.blocks).toMatchObject([
        { type: 'text', text: '处理中', status: 'completed' },
        { type: 'error', retryable: false, text: expect.stringContaining('尚未确认') },
      ])
    }
  })

  it('does not replay an approval submission after a network failure', async () => {
    const { state } = await execute('agent', () => { throw new Error('connection lost') }, true)
    expect(state.errorRetryable).toBe(false)
    expect(state.error).toContain('尚未确认')
  })

  it('permits manually retrying a rejected prompt but never an ambiguous outcome or approval', async () => {
    for (const [status, resume, retryable] of [
      [400, false, true], [400, true, false], [408, false, false], [409, false, false], [502, false, false],
    ] as const) {
      const { state } = await execute('agent', () => new Response(null, { status }), resume)
      expect(state.turnStatus).toBe('failed')
      expect(state.errorRetryable).toBe(retryable)
      if (status === 408 || status === 502) expect(state.error).toContain('尚未确认')
    }
  })

  it('disables an embedded confirmation card if its stream ends before the result', async () => {
    const { state, assistant } = await execute('embed', () => sseResponse([frame('ui.requested', uiRequest)]))
    expect(state.errorRetryable).toBe(false)
    expect(assistant.blocks).toMatchObject([
      { type: 'interaction', state: 'failed', retryable: false }, { type: 'error', retryable: false },
    ])
  })
})

describe('createAgentDebugTransport', () => {
  const originalFetch = globalThis.fetch

  beforeEach(() => {
    globalThis.fetch = vi.fn()
  })

  afterEach(() => {
    globalThis.fetch = originalFetch
  })

  it('sends the chosen debug config only on new turns', async () => {
    ;(globalThis.fetch as any).mockImplementation(() => Promise.resolve(sseResponse([
      'event: execution.completed\ndata: {"answer":"ok","sessionId":"sess-1"}\n\n',
    ])))
    const transport = createAgentDebugTransport({
      agentId: 'agent-1',
      getSessionId: () => undefined,
      setSessionId: () => {},
      getDebugConfigVersionId: () => 12,
      fetchImpl: globalThis.fetch,
    })
    for await (const _ of transport.startTurn({ message: 'hi', managedExecutorRequested: true, usePersonalMemory: true })) { /* drain */ }
    const body = JSON.parse((globalThis.fetch as any).mock.calls[0][1].body)
    expect(body.usePersonalMemory).toBe(true)
    expect(body.managedExecutorRequested).toBe(true)
    expect(body.a2uiVersion).toBe('1.0')
    expect(body.a2uiCapabilities.catalogs).toContain('urn:reachai:typed-input:1')
    for await (const _ of transport.startTurn({ message: 'next' })) { /* drain */ }
    for await (const _ of transport.resumeInteraction!('i1', 'confirm', {})) { /* drain */ }
    for (const call of vi.mocked(globalThis.fetch).mock.calls.slice(1)) {
      expect(JSON.parse(String(call[1]?.body))).not.toHaveProperty('managedExecutorRequested')
      expect(JSON.parse(String(call[1]?.body))).not.toHaveProperty('usePersonalMemory')
      expect(JSON.parse(String(call[1]?.body))).toHaveProperty('a2uiVersion', '1.0')
      expect(JSON.parse(String(call[1]?.body))).toHaveProperty('debugConfigVersionId', 12)
    }
    expect(body.debugConfigVersionId).toBe(12)
    expect(body.entryType).toBe('DEBUG')
  })

  it('streams agent events through adapter', async () => {
    ;(globalThis.fetch as any).mockResolvedValue(
      sseResponse([
        'event: execution.started\ndata: {}\n\n',
        'event: message.delta\ndata: {"text":"Hi"}\n\n',
        'event: execution.completed\ndata: {"answer":"Hi","sessionId":"sess-1"}\n\n',
      ]),
    )

    let sessionId: string | undefined
    const transport = createAgentDebugTransport({
      agentId: 'agent-1',
      getSessionId: () => sessionId,
      setSessionId: (id) => { sessionId = id },
      fetchImpl: globalThis.fetch,
    })

    const events = []
    for await (const event of transport.startTurn({ message: 'hello' })) {
      events.push(event.type)
    }
    expect(events).toContain('message.delta')
    expect(events).toContain('turn.completed')
    expect(sessionId).toBe('sess-1')
    transport.dispose()
  })
})

describe('createEmbedTransport', () => {
  const originalFetch = globalThis.fetch

  it.each([true, false])('negotiates A2UI and resumes the pending server surface (stream=%s)', async preferStream => {
    const interactionId = 'aui_0123456789abcdef0123456789abcdef'
    const pending = { type: 'AGENT_INPUT', component: 'a2ui', interactionId, behavior: { blocking: true } }
    const body = { answer: '补充条件', uiRequest: pending }
    const requests: Record<string, unknown>[] = []
    const transport = createEmbedTransport({
      apiBase: '/embed', tokenProvider: () => 'token', preferStream, restoreHistory: true, resultKeys: ['records.table'],
      getSessionId: () => 'session', setSessionId: vi.fn(),
      fetchImpl: async (url, init) => {
        if (init?.method === 'GET') {
          expect(String(url)).toContain('&a2uiVersion=1.0')
          return Response.json({ code: 200, data: { epoch: '1', messages: [], pendingUiRequest: pending } })
        }
        requests.push(JSON.parse(String(init?.body)))
        const result = requests.length === 1 ? body : { answer: '完成', uiRequest: {
          type: 'AGENT_DISPLAY', component: 'a2ui', interactionId: 'display', behavior: { blocking: false },
        } }
        return preferStream ? sseResponse(['event: message.completed\ndata: ' + JSON.stringify(result) + '\n\n'])
          : Response.json({ code: 200, data: result })
      },
    })
    const events = []
    for await (const event of transport.startTurn({ message: '查询' })) events.push(event.type)
    expect(events).toContain('turn.waiting')
    const restored = await transport.restoreSession!()
    expect(restored?.turnStatus).toBe('waiting')
    expect(restored?.messages[0].blocks[0]).toMatchObject({ type: 'interaction', state: 'waiting', request: pending })
    const values = { a2ui: { version: '1.0', action: { name: 'submit', surfaceId: interactionId } } }
    for await (const event of transport.resumeInteraction!(interactionId, 'submit', values)) events.push(event.type)
    expect(events[events.length - 1]).toBe('turn.completed')
    expect(requests).toMatchObject([{ a2uiVersion: '1.0' }, { a2uiVersion: '1.0', action: 'submit', values }])
    expect(requests[0].a2uiCapabilities).toEqual({
      catalogs: ['https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json', 'urn:reachai:typed-input:1', 'urn:reachai:result-view:1'],
      components: ['records.table'],
    })
    transport.dispose()
  })

  it.each([true, false])('allows only correction of rejected input, without replaying the prompt (stream=%s)', async preferStream => {
    const code = 'AGENT_INPUT_INVALID'
    const transport = createEmbedTransport({
      apiBase: '/embed', tokenProvider: () => 'token', preferStream, getSessionId: () => 'session', setSessionId: vi.fn(),
      fetchImpl: async () => preferStream ? sseResponse(['event: error\ndata: ' + JSON.stringify({ code }) + '\n\n'])
        : Response.json({ message: '请核对输入', data: { metadata: { code } } }, { status: 400 }),
    })
    const events = []
    for await (const event of transport.resumeInteraction!('ix', 'submit', {})) events.push(event)
    expect(events[events.length - 1]).toMatchObject({ type: 'turn.failed', data: { code, retryable: true } })
    transport.dispose()
  })

  it('restores authorized history in order, including across an empty page', async () => {
    const pages = [
      { epoch: '7', messages: [{ id: '3', role: 'assistant', text: 'answer', createdAt: '2026-01-01T00:00:03' }], nextBeforeId: '3' },
      { epoch: '7', messages: [], nextBeforeId: '2' },
      { epoch: '7', messages: [{ id: '1', role: 'user', text: 'question', createdAt: '2026-01-01T00:00:01' }], nextBeforeId: null },
    ]
    const fetchImpl = vi.fn(async (_url: RequestInfo | URL, _init?: RequestInit) => new Response(JSON.stringify({ code: 200, data: pages.shift() }), { status: 200 }))
    const transport = createEmbedTransport({ apiBase: '/embed', tokenProvider: () => 'target-token',
      getSessionId: () => 'same-session', setSessionId: () => {}, fetchImpl, restoreHistory: true })
    const snapshot = await transport.restoreSession!()
    expect(snapshot?.messages.map(message => message.blocks[0])).toMatchObject([
      { type: 'text', text: 'question' }, { type: 'text', text: 'answer' },
    ])
    expect(fetchImpl).toHaveBeenCalledTimes(3)
    expect(String(fetchImpl.mock.calls[1]?.[0])).toContain('beforeId=3')
    expect(String(fetchImpl.mock.calls[1]?.[0])).toContain('expectedEpoch=7')
    transport.dispose()
  })

  it('discards a restore when the history epoch changes between pages', async () => {
    const pages = [
      { epoch: '7', messages: [{ id: '3', role: 'user', text: 'old', createdAt: '2026-01-01T00:00:03' }], nextBeforeId: '3' },
      { epoch: '8', messages: [], nextBeforeId: null },
    ]
    const fetchImpl = vi.fn(async () => new Response(JSON.stringify({ code: 200, data: pages.shift() }), { status: 200 }))
    const transport = createEmbedTransport({ apiBase: '/embed', tokenProvider: () => 'target-token',
      getSessionId: () => 'same-session', setSessionId: () => {}, fetchImpl, restoreHistory: true })
    await expect(transport.restoreSession!()).rejects.toThrow('history changed')
    transport.dispose()
  })

  it('does not restore history when authorization is denied', async () => {
    const fetchImpl = vi.fn(async () => new Response(null, { status: 403 }))
    const transport = createEmbedTransport({ apiBase: '/embed', tokenProvider: () => 'target-token',
      getSessionId: () => 'same-session', setSessionId: () => {}, fetchImpl, restoreHistory: true })
    await expect(transport.restoreSession!()).rejects.toThrow('HTTP 403')
    expect(fetchImpl).toHaveBeenCalledTimes(1)
    transport.dispose()
  })

  it.each(['network', 'http', 'eof', 'broken'])('reports an unconfirmed outcome without resending after %s', async (mode) => {
    const encoder = new TextEncoder()
    const fetchImpl = vi.fn(async () => {
      if (mode === 'network') throw new TypeError('network failed')
      if (mode === 'http') return new Response(null, { status: 503 })
      const body = new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(encoder.encode('event: message.delta\ndata: {"text":"partial"}\n\n'))
          if (mode === 'broken') controller.error(new TypeError('connection lost'))
          else controller.close()
        },
      })
      return new Response(body, { headers: { 'Content-Type': 'text/event-stream' } })
    })
    const transport = createEmbedTransport({
      apiBase: 'http://localhost/embed', tokenProvider: () => 'tok',
      getSessionId: () => 'existing', setSessionId: () => {}, fetchImpl,
    })
    const events = []
    for await (const event of transport.startTurn({ message: 'write' })) events.push(event)
    expect(fetchImpl).toHaveBeenCalledTimes(1)
    expect(events[events.length - 1]?.type).toBe('turn.failed')
    expect(events[events.length - 1]?.data).toMatchObject({ code: 'EMBED_OUTCOME_UNCONFIRMED' })
    transport.dispose()
  })

  it('reports an unconfirmed outcome for a failed JSON interaction submission', async () => {
    const fetchImpl = vi.fn(async () => new Response(null, { status: 503 }))
    const transport = createEmbedTransport({
      apiBase: 'http://localhost/embed', tokenProvider: () => 'tok', preferStream: false,
      getSessionId: () => 'existing', setSessionId: () => {}, fetchImpl,
    })
    const events = []
    for await (const event of transport.resumeInteraction!('ix', 'confirm', {})) events.push(event)
    expect(fetchImpl).toHaveBeenCalledTimes(1)
    expect(events[events.length - 1]?.data).toMatchObject({ code: 'EMBED_OUTCOME_UNCONFIRMED' })
    transport.dispose()
  })

  it('does not treat malformed JSON from an execution as a successful answer', async () => {
    const fetchImpl = vi.fn(async () => new Response('{broken', { status: 200 }))
    const transport = createEmbedTransport({
      apiBase: 'http://localhost/embed', tokenProvider: () => 'tok', preferStream: false,
      getSessionId: () => 'existing', setSessionId: () => {}, fetchImpl,
    })
    const events = []
    for await (const event of transport.startTurn({ message: 'write' })) events.push(event)
    expect(events[events.length - 1]?.type).toBe('turn.failed')
    expect(events[events.length - 1]?.data).toMatchObject({ code: 'EMBED_OUTCOME_UNCONFIRMED' })
    expect(fetchImpl).toHaveBeenCalledTimes(1)
    transport.dispose()
  })

  beforeEach(() => {
    globalThis.fetch = vi.fn()
    vi.useFakeTimers()
  })

  afterEach(() => {
    vi.useRealTimers()
    globalThis.fetch = originalFetch
  })

  it.each([true, false])('only requests delegation for the selected embed turn (stream=%s)', async (preferStream) => {
    const payloads: Record<string, unknown>[] = []
    const transport = createEmbedTransport({
      apiBase: '/api/embed', preferStream, getSessionId: () => 'chat', setSessionId: vi.fn(),
      tokenProvider: () => 'token',
      fetchImpl: async (_url, init) => {
        payloads.push(JSON.parse(String(init?.body)))
        return preferStream ? sseResponse(['event: message.completed\ndata: {"answer":"ok"}\n\n'])
          : new Response(JSON.stringify({ code: 200, data: { answer: 'ok' } }))
      },
    })
    for await (const _ of transport.startTurn({ message: 'first', managedExecutorRequested: true, skipMemory: true, usePersonalMemory: true, modelInstanceId: 'model-1' })) { /* drain */ }
    for await (const _ of transport.startTurn({ message: 'next' })) { /* drain */ }
    await expect((async () => {
      for await (const _ of transport.startTurn({ message: 'submit', interactionId: 'step', uiSubmit: { action: 'ok' } })) { /* drain */ }
    })()).rejects.toThrow('resumeInteraction')
    const a2uiCapabilities = { catalogs: ['https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json', 'urn:reachai:typed-input:1'] }
    expect(payloads).toEqual([
      { message: 'first', managedExecutorRequested: true, skipMemory: true, modelInstanceId: 'model-1', a2uiVersion: '1.0', a2uiCapabilities },
      { message: 'next', a2uiVersion: '1.0', a2uiCapabilities },
    ])
    transport.dispose()
  })

  it('creates session then streams messages', async () => {
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(new Response(JSON.stringify({ code: 200, data: { sessionId: 'emb-1' } }), { status: 200 }))
      .mockResolvedValueOnce(
        sseResponse([
          'event: message.delta\ndata: {"text":"A"}\n\n',
          'event: message.completed\ndata: {"answer":"A"}\n\n',
        ]),
      )

    let sessionId: string | undefined
    const transport = createEmbedTransport({
      apiBase: 'http://localhost/api/embed',
      tokenProvider: () => 'tok',
      getSessionId: () => sessionId,
      setSessionId: (id) => { sessionId = id },
      fetchImpl: globalThis.fetch,
    })

    const types = []
    for await (const event of transport.startTurn({ message: 'hi' })) {
      types.push(event.type)
    }
    expect(sessionId).toBe('emb-1')
    expect(types).toContain('message.delta')
    expect(types).toContain('turn.completed')
    transport.dispose()
  })

  it('refreshes the token once and recreates an expired session after a repeated 401', async () => {
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(new Response(null, { status: 401 }))
      .mockResolvedValueOnce(new Response(null, { status: 401 }))
      .mockResolvedValueOnce(new Response(JSON.stringify({ code: 200, data: { sessionId: 'emb-new' } }), { status: 200 }))
      .mockResolvedValueOnce(sseResponse([
        'event: message.delta\ndata: {"text":"Recovered"}\n\n',
        'event: message.completed\ndata: {"answer":"Recovered"}\n\n',
      ]))

    let sessionId: string | undefined = 'emb-expired'
    let token = 'tok-old'
    const onUnauthorized = vi.fn(async () => {
      token = 'tok-new'
      return token
    })
    const transport = createEmbedTransport({
      apiBase: 'http://localhost/api/embed',
      tokenProvider: () => token,
      getSessionId: () => sessionId,
      setSessionId: (id) => { sessionId = id },
      onUnauthorized,
      fetchImpl: globalThis.fetch,
    })

    const types: string[] = []
    for await (const event of transport.startTurn({ message: 'recover' })) {
      types.push(event.type)
    }

    expect(onUnauthorized).toHaveBeenCalledTimes(1)
    expect(sessionId).toBe('emb-new')
    expect(types).toContain('turn.completed')
    const urls = (globalThis.fetch as any).mock.calls.map((call: unknown[]) => String(call[0]))
    expect(urls).toEqual([
      'http://localhost/api/embed/chat/sessions/emb-expired/messages/stream',
      'http://localhost/api/embed/chat/sessions/emb-expired/messages/stream',
      'http://localhost/api/embed/chat/sessions',
      'http://localhost/api/embed/chat/sessions/emb-new/messages/stream',
    ])
    transport.dispose()
  })

  it('never silently replays a strict workbench turn in a new session after transfer', async () => {
    for (const preferStream of [true, false]) {
      const fetchImpl = vi.fn(async () => new Response(null, { status: 401 }))
      const setSessionId = vi.fn()
      const transport = createEmbedTransport({
        apiBase: '/api/embed', tokenProvider: () => 'initial', getSessionId: () => 'old',
        setSessionId, preferStream, strictSession: true, onUnauthorized: async () => 'fresh', fetchImpl,
      })
      const send = async () => {
        for await (const event of transport.startTurn({ message: '保留原对话' })) {
          expect(event.type).not.toBe('turn.completed')
        }
      }
      await expect(send()).rejects.toThrow('401')
      expect(fetchImpl).toHaveBeenCalledTimes(2)
      expect(setSessionId).not.toHaveBeenCalled()
      transport.dispose()
    }
  })

  it('dedupes concurrent ensureSession into a single POST /chat/sessions', async () => {
    let resolveCreate: ((value: Response) => void) | undefined
    const createPromise = new Promise<Response>((resolve) => {
      resolveCreate = resolve
    })
    ;(globalThis.fetch as any).mockImplementationOnce(() => createPromise)

    let sessionId: string | undefined
    const transport = createEmbedTransport({
      apiBase: 'http://localhost/api/embed',
      tokenProvider: () => 'tok',
      getSessionId: () => sessionId,
      setSessionId: (id) => { sessionId = id },
      fetchImpl: globalThis.fetch,
    }) as ReturnType<typeof createEmbedTransport> & {
      ensureSession: (signal?: AbortSignal) => Promise<string>
    }

    const p1 = transport.ensureSession()
    const p2 = transport.ensureSession()
    expect(globalThis.fetch).toHaveBeenCalledTimes(1)
    resolveCreate?.(new Response(JSON.stringify({ code: 200, data: { sessionId: 'emb-once' } }), { status: 200 }))
    await expect(Promise.all([p1, p2])).resolves.toEqual(['emb-once', 'emb-once'])
    expect(sessionId).toBe('emb-once')
    transport.dispose()
  })

  it('does not create a session when idle without ensureSession', async () => {
    let sessionId: string | undefined
    const transport = createEmbedTransport({
      apiBase: 'http://localhost/api/embed',
      tokenProvider: () => 'tok',
      getSessionId: () => sessionId,
      setSessionId: (id) => { sessionId = id },
      fetchImpl: globalThis.fetch,
    })
    await vi.advanceTimersByTimeAsync(2000)
    expect(globalThis.fetch).not.toHaveBeenCalled()
    expect(sessionId).toBeUndefined()
    transport.dispose()
  })

  it('uses JSON messages path when preferStream is false', async () => {
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(new Response(JSON.stringify({ code: 200, data: { sessionId: 'emb-json' } }), { status: 200 }))
      .mockResolvedValueOnce(new Response(JSON.stringify({
        code: 200, data: { answer: 'ok', sessionId: 'emb-json' },
      }), { status: 200 }))

    let sessionId: string | undefined
    const transport = createEmbedTransport({
      apiBase: 'http://localhost/api/embed',
      tokenProvider: () => 'tok',
      getSessionId: () => sessionId,
      setSessionId: (id) => { sessionId = id },
      preferStream: false,
      fetchImpl: globalThis.fetch,
    })

    const types: string[] = []
    for await (const event of transport.startTurn({ message: 'hi' })) {
      types.push(event.type)
    }
    expect(types).toContain('turn.completed')
    const urls = (globalThis.fetch as any).mock.calls.map((c: unknown[]) => String(c[0]))
    expect(urls.some((u: string) => u.includes('/messages') && !u.includes('/stream'))).toBe(true)
    transport.dispose()
  })

  it('finishes JSON turns with non-blocking output cards', async () => {
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(new Response(JSON.stringify({ code: 200, data: { sessionId: 'emb-output' } }), { status: 200 }))
      .mockResolvedValueOnce(new Response(JSON.stringify({
        code: 200, data: {
          answer: 'done',
          sessionId: 'emb-output',
          uiRequest: {
            interactionId: 'output-1',
            schemaVersion: '1.0', component: 'list_card',
            behavior: { blocking: false },
            presentation: { mode: 'card_only' },
          },
        },
      }), { status: 200 }))

    let sessionId: string | undefined
    const transport = createEmbedTransport({
      apiBase: 'http://localhost/api/embed',
      tokenProvider: () => 'tok',
      getSessionId: () => sessionId,
      setSessionId: (id) => { sessionId = id },
      preferStream: false,
      fetchImpl: globalThis.fetch,
    })

    const types: string[] = []
    for await (const event of transport.startTurn({ message: 'show output' })) {
      types.push(event.type)
    }
    expect(types).toEqual(['turn.started', 'ui.requested', 'turn.completed'])
    transport.dispose()
  })

  it('falls back to JSON only on 404 before consuming stream body', async () => {
    ;(globalThis.fetch as any)
      .mockResolvedValueOnce(new Response(JSON.stringify({ code: 200, data: { sessionId: 'emb-fb' } }), { status: 200 }))
      .mockResolvedValueOnce(new Response('not found', { status: 404 }))
      .mockResolvedValueOnce(new Response(JSON.stringify({
        code: 200, data: { answer: 'fallback', sessionId: 'emb-fb' },
      }), { status: 200 }))

    let sessionId: string | undefined
    const transport = createEmbedTransport({
      apiBase: 'http://localhost/api/embed',
      tokenProvider: () => 'tok',
      getSessionId: () => sessionId,
      setSessionId: (id) => { sessionId = id },
      fetchImpl: globalThis.fetch,
    })

    const types: string[] = []
    for await (const event of transport.startTurn({ message: 'hi' })) {
      types.push(event.type)
    }
    expect(types).toContain('turn.completed')
    expect(globalThis.fetch).toHaveBeenCalledTimes(3)
    transport.dispose()
  })

  it('does not REST-fallback when interaction stream aborts after events', async () => {
    const abort = new AbortController()
    ;(globalThis.fetch as any).mockResolvedValueOnce(
      sseResponse([
        'event: message.delta\ndata: {"text":"partial"}\n\n',
      ]),
    )

    let sessionId: string | undefined = 'emb-abort'
    const transport = createEmbedTransport({
      apiBase: 'http://localhost/api/embed',
      tokenProvider: () => 'tok',
      getSessionId: () => sessionId,
      setSessionId: (id) => { sessionId = id },
      fetchImpl: globalThis.fetch,
    })

    const resume = transport.resumeInteraction
    expect(resume).toBeTypeOf('function')
    const iter = resume!('ix-1', 'submit', { a: 1 }, abort.signal)[Symbol.asyncIterator]()
    const first = await iter.next()
    expect(first.value?.type).toBe('turn.started')
    abort.abort()
    try {
      while (true) {
        const step = await iter.next()
        if (step.done) break
      }
    } catch {
      // abort path
    }
    const postCalls = (globalThis.fetch as any).mock.calls.filter((c: unknown[]) => {
      const init = c[1] as RequestInit | undefined
      return init?.method === 'POST'
    })
    // only the stream attempt — no JSON submit fallback
    expect(postCalls.length).toBe(1)
    transport.dispose()
  })

  it('stops issuing requests after dispose', async () => {
    let sessionId: string | undefined
    const transport = createEmbedTransport({
      apiBase: 'http://localhost/api/embed',
      tokenProvider: () => 'tok',
      getSessionId: () => sessionId,
      setSessionId: (id) => { sessionId = id },
      fetchImpl: globalThis.fetch,
    }) as ReturnType<typeof createEmbedTransport> & {
      ensureSession: (signal?: AbortSignal) => Promise<string>
    }
    transport.dispose()
    await expect(transport.ensureSession()).rejects.toThrow(/disposed/i)
    expect(globalThis.fetch).not.toHaveBeenCalled()
  })

  it('aborts an in-flight resumeInteraction stream when cancelTurn() is called', async () => {
    let resumeFetchSignal: AbortSignal | undefined
    ;(globalThis.fetch as any).mockImplementation((_url: RequestInfo | URL, init?: RequestInit) => {
      resumeFetchSignal = init?.signal ?? undefined
      return new Promise<Response>((_resolve, reject) => {
        resumeFetchSignal?.addEventListener('abort', () => {
          reject(new DOMException('The operation was aborted.', 'AbortError'))
        })
      })
    })

    const transport = createEmbedTransport({
      apiBase: 'http://localhost/api/embed',
      tokenProvider: () => 'tok',
      getSessionId: () => 'emb-active',
      setSessionId: () => {},
      fetchImpl: globalThis.fetch,
    })

    const events: string[] = []
    const consumePromise = (async () => {
      for await (const event of transport.resumeInteraction!('ix-1', 'submit', { ok: true })) {
        events.push(event.type)
      }
    })()

    await Promise.resolve()
    expect(resumeFetchSignal).toBeDefined()
    expect(resumeFetchSignal?.aborted).toBe(false)

    await transport.cancelTurn!()
    await consumePromise

    expect(resumeFetchSignal?.aborted).toBe(true)
    expect(events).toEqual(['turn.cancelled'])
    transport.dispose()
  })
})

describe('createWorkflowWorkingCopyTransport', () => {
  const originalFetch = globalThis.fetch

  beforeEach(() => {
    globalThis.fetch = vi.fn()
    createWorkflowDebugSession.mockReset()
    submitWorkflowDebugSession.mockReset()
    getWorkflowDebugSession.mockReset()
    cancelWorkflowDebugSession.mockReset()
  })

  afterEach(() => {
    globalThis.fetch = originalFetch
  })

  it('creates on first message and creates again after completed (never submits stale session)', async () => {
    createWorkflowDebugSession
      .mockResolvedValueOnce({ data: sessionView({ sessionId: 'wf-a', status: 'COMPLETED' }) })
      .mockResolvedValueOnce({ data: sessionView({ sessionId: 'wf-b', status: 'COMPLETED' }) })

    let hostSessionId: string | undefined
    const transport = createWorkflowWorkingCopyTransport({
      tryStream: false,
      getSessionId: () => hostSessionId,
      setSessionId: (id) => { hostSessionId = id },
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
    })

    for await (const _ of transport.startTurn({ message: 'first' })) {
      // drain
    }
    expect(hostSessionId).toBe('wf-a')
    expect(createWorkflowDebugSession).toHaveBeenCalledTimes(1)
    expect(submitWorkflowDebugSession).not.toHaveBeenCalled()

    // Simulate beginWorkingCopyDebugTurn clearing host session then sending again
    hostSessionId = undefined
    await transport.clearSession?.()

    for await (const _ of transport.startTurn({ message: 'second' })) {
      // drain
    }
    expect(hostSessionId).toBe('wf-b')
    expect(createWorkflowDebugSession).toHaveBeenCalledTimes(2)
    expect(submitWorkflowDebugSession).not.toHaveBeenCalled()
    transport.dispose()
  })

  it('submits only for interaction resume on existing session', async () => {
    createWorkflowDebugSession.mockResolvedValueOnce({
      data: sessionView({ sessionId: 'wf-wait', status: 'SUSPENDED' }),
    })
    submitWorkflowDebugSession.mockResolvedValueOnce({
      data: sessionView({ sessionId: 'wf-wait', status: 'COMPLETED' }),
    })

    let hostSessionId: string | undefined
    const transport = createWorkflowWorkingCopyTransport({
      tryStream: false,
      getSessionId: () => hostSessionId,
      setSessionId: (id) => { hostSessionId = id },
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
    })

    for await (const _ of transport.startTurn({
      interactionId: WORKFLOW_INITIAL_INPUT_ID,
      values: { question: 'q' },
      message: 'q',
    })) {
      // drain
    }
    expect(hostSessionId).toBe('wf-wait')

    for await (const _ of transport.startTurn({
      interactionId: 'ui-1',
      uiSubmit: { action: 'submit', values: { x: 1 } },
      values: { x: 1 },
    })) {
      // drain
    }
    expect(submitWorkflowDebugSession).toHaveBeenCalledTimes(1)
    expect(createWorkflowDebugSession).toHaveBeenCalledTimes(1)
    transport.dispose()
  })

  it('rejects interaction resume without session and never creates', async () => {
    const transport = createWorkflowWorkingCopyTransport({
      tryStream: false,
      getSessionId: () => undefined,
      setSessionId: () => {},
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
    })

    await expect(async () => {
      for await (const _ of transport.resumeInteraction!('ix-orphan', 'submit', { a: 1 })) {
        // drain
      }
    }).rejects.toThrow(/requires an active debug session/i)

    expect(createWorkflowDebugSession).not.toHaveBeenCalled()
    expect(submitWorkflowDebugSession).not.toHaveBeenCalled()
    expect(globalThis.fetch).not.toHaveBeenCalled()
    transport.dispose()
  })

  it('rejects resume after clearSession and never creates', async () => {
    createWorkflowDebugSession.mockResolvedValueOnce({
      data: sessionView({ sessionId: 'wf-clear', status: 'SUSPENDED' }),
    })
    let hostSessionId: string | undefined
    const transport = createWorkflowWorkingCopyTransport({
      tryStream: false,
      getSessionId: () => hostSessionId,
      setSessionId: (id) => { hostSessionId = id },
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
    })

    for await (const _ of transport.startTurn({
      interactionId: WORKFLOW_INITIAL_INPUT_ID,
      values: { q: 1 },
    })) {
      // drain
    }
    expect(hostSessionId).toBe('wf-clear')
    await transport.clearSession?.()
    expect(hostSessionId).toBeUndefined()
    createWorkflowDebugSession.mockClear()
    submitWorkflowDebugSession.mockClear()

    await expect(async () => {
      for await (const _ of transport.resumeInteraction!('ix-old', 'submit', {})) {
        // drain
      }
    }).rejects.toThrow(/requires an active debug session/i)
    expect(createWorkflowDebugSession).not.toHaveBeenCalled()
    expect(submitWorkflowDebugSession).not.toHaveBeenCalled()
    transport.dispose()
  })

  it('action=cancel with sessionId submits once and never creates or session-cancels', async () => {
    submitWorkflowDebugSession.mockResolvedValueOnce({
      data: sessionView({ sessionId: 'wf-cxl', status: 'CANCELLED', uiRequest: null, currentNodeId: null }),
    })
    let hostSessionId: string | undefined = 'wf-cxl'
    const transport = createWorkflowWorkingCopyTransport({
      tryStream: false,
      getSessionId: () => hostSessionId,
      setSessionId: (id) => { hostSessionId = id },
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
    })

    const types: string[] = []
    for await (const event of transport.resumeInteraction!('ix-1', 'cancel', {})) {
      types.push(event.type)
    }
    expect(submitWorkflowDebugSession).toHaveBeenCalledTimes(1)
    expect(submitWorkflowDebugSession.mock.calls[0][1]).toMatchObject({ action: 'cancel' })
    expect(createWorkflowDebugSession).not.toHaveBeenCalled()
    expect(cancelWorkflowDebugSession).not.toHaveBeenCalled()
    expect(types).toContain('turn.cancelled')
    expect(types).not.toContain('turn.failed')
    transport.dispose()
  })

  it('WORKFLOW_INITIAL_INPUT_ID still creates a new session', async () => {
    createWorkflowDebugSession.mockResolvedValueOnce({
      data: sessionView({ sessionId: 'wf-init', status: 'SUSPENDED' }),
    })
    let hostSessionId: string | undefined
    const transport = createWorkflowWorkingCopyTransport({
      tryStream: false,
      getSessionId: () => hostSessionId,
      setSessionId: (id) => { hostSessionId = id },
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
    })
    for await (const _ of transport.startTurn({
      interactionId: WORKFLOW_INITIAL_INPUT_ID,
      values: { foo: 'bar' },
    })) {
      // drain
    }
    expect(createWorkflowDebugSession).toHaveBeenCalledTimes(1)
    expect(submitWorkflowDebugSession).not.toHaveBeenCalled()
    expect(hostSessionId).toBe('wf-init')
    transport.dispose()
  })

  it('creates a new session after failed/cancelled free-text turns', async () => {
    createWorkflowDebugSession.mockResolvedValueOnce({
      data: sessionView({ sessionId: 'wf-new', status: 'COMPLETED' }),
    })

    let hostSessionId: string | undefined = 'wf-fail'
    const transport = createWorkflowWorkingCopyTransport({
      tryStream: false,
      getSessionId: () => hostSessionId,
      setSessionId: (id) => { hostSessionId = id },
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
    })

    for await (const _ of transport.startTurn({ message: 'retry after fail' })) {
      // drain
    }
    expect(createWorkflowDebugSession).toHaveBeenCalledTimes(1)
    expect(submitWorkflowDebugSession).not.toHaveBeenCalled()
    expect(hostSessionId).toBe('wf-new')
    transport.dispose()
  })

  it('honors setSessionId(undefined) via clearSession', async () => {
    let hostSessionId: string | undefined = 'stale'
    const transport = createWorkflowWorkingCopyTransport({
      tryStream: false,
      getSessionId: () => hostSessionId,
      setSessionId: (id) => { hostSessionId = id },
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
    })
    await transport.clearSession?.()
    expect(hostSessionId).toBeUndefined()
    transport.dispose()
  })

  it('falls back to REST on 404 SSE unsupported without prior events', async () => {
    ;(globalThis.fetch as any).mockResolvedValueOnce(new Response('missing', { status: 404 }))
    createWorkflowDebugSession.mockResolvedValueOnce({
      data: sessionView({ sessionId: 'wf-rest', status: 'COMPLETED' }),
    })

    let hostSessionId: string | undefined
    const transport = createWorkflowWorkingCopyTransport({
      tryStream: true,
      getSessionId: () => hostSessionId,
      setSessionId: (id) => { hostSessionId = id },
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
      fetchImpl: globalThis.fetch,
    })

    for await (const _ of transport.startTurn({ message: 'hello' })) {
      // drain
    }
    expect(createWorkflowDebugSession).toHaveBeenCalledTimes(1)
    transport.dispose()
  })

  it('forbids REST fallback after SSE body/events were consumed', async () => {
    const encoder = new TextEncoder()
    let pulls = 0
    const brokenStream = new ReadableStream<Uint8Array>({
      pull(controller) {
        pulls += 1
        if (pulls === 1) {
          controller.enqueue(encoder.encode('event: turn.failed\ndata: {"message":"cut"}\n\n'))
          return
        }
        controller.error(new TypeError('stream cut after events'))
      },
    })
    ;(globalThis.fetch as any).mockResolvedValueOnce(new Response(brokenStream, {
      status: 200,
      headers: { 'Content-Type': 'text/event-stream' },
    }))

    let hostSessionId: string | undefined
    const transport = createWorkflowWorkingCopyTransport({
      tryStream: true,
      getSessionId: () => hostSessionId,
      setSessionId: (id) => { hostSessionId = id },
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
      fetchImpl: globalThis.fetch,
    })

    let caught: unknown
    try {
      for await (const _ of transport.startTurn({ message: 'hello' })) {
        // drain until failure
      }
    } catch (error) {
      caught = error
    }
    expect(caught).toBeInstanceOf(StreamFallbackForbiddenError)
    expect(createWorkflowDebugSession).not.toHaveBeenCalled()
    transport.dispose()
  })

  it('SSE turn.cancelled maps to cancelled without failed; REST CANCELLED matches', async () => {
    const encoder = new TextEncoder()
    ;(globalThis.fetch as any).mockResolvedValueOnce(new Response(new ReadableStream({
      start(controller) {
        controller.enqueue(encoder.encode(
          'event: turn.started\ndata: {"phase":"submit"}\n\n'
          + 'event: turn.cancelled\ndata: {"sessionId":"wf-c","status":"CANCELLED","answer":"","message":"debug session cancelled"}\n\n'
          + 'event: session.completed\ndata: {"sessionId":"wf-c","status":"CANCELLED"}\n\n',
        ))
        controller.close()
      },
    }), {
      status: 200,
      headers: { 'Content-Type': 'text/event-stream' },
    }))
    getWorkflowDebugSession.mockResolvedValueOnce({
      data: sessionView({ sessionId: 'wf-c', status: 'CANCELLED', uiRequest: null, currentNodeId: null }),
    })

    let hostSessionId: string | undefined = 'wf-c'
    const transport = createWorkflowWorkingCopyTransport({
      tryStream: true,
      getSessionId: () => hostSessionId,
      setSessionId: (id) => { hostSessionId = id },
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
      fetchImpl: globalThis.fetch,
    })

    const sseTypes: string[] = []
    const sseResume = transport.resumeInteraction
    expect(sseResume).toBeTypeOf('function')
    for await (const event of sseResume!('ix-1', 'cancel', {})) {
      sseTypes.push(event.type)
    }
    expect(sseTypes).toContain('turn.cancelled')
    expect(sseTypes).not.toContain('turn.failed')

    submitWorkflowDebugSession.mockResolvedValueOnce({
      data: sessionView({ sessionId: 'wf-c2', status: 'CANCELLED', uiRequest: null, currentNodeId: null }),
    })
    const restTransport = createWorkflowWorkingCopyTransport({
      tryStream: false,
      getSessionId: () => 'wf-c2',
      setSessionId: () => {},
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
    })
    const restTypes: string[] = []
    const restResume = restTransport.resumeInteraction
    expect(restResume).toBeTypeOf('function')
    for await (const event of restResume!('ix-1', 'cancel', {})) {
      restTypes.push(event.type)
    }
    expect(restTypes).toContain('turn.cancelled')
    expect(restTypes).not.toContain('turn.failed')
    transport.dispose()
    restTransport.dispose()
  })

  it('safe final output sequence produces message.delta once (no hellohello)', async () => {
    const encoder = new TextEncoder()
    ;(globalThis.fetch as any).mockResolvedValueOnce(new Response(new ReadableStream({
      start(controller) {
        controller.enqueue(encoder.encode(
          'event: turn.started\ndata: {"phase":"create"}\n\n'
          + 'event: node.output.delta\ndata: {"nodeId":"llm-final","text":"hello","publicUserOutput":true}\n\n'
          + 'event: message.delta\ndata: {"text":"hello"}\n\n'
          + 'event: turn.completed\ndata: {"sessionId":"wf-hello","status":"COMPLETED","answer":"hello"}\n\n'
          + 'event: session.completed\ndata: {"sessionId":"wf-hello","status":"COMPLETED","answer":"hello"}\n\n',
        ))
        controller.close()
      },
    }), {
      status: 200,
      headers: { 'Content-Type': 'text/event-stream' },
    }))
    getWorkflowDebugSession.mockResolvedValueOnce({
      data: sessionView({ sessionId: 'wf-hello', status: 'COMPLETED', answer: 'hello' }),
    })

    let hostSessionId: string | undefined
    const transport = createWorkflowWorkingCopyTransport({
      tryStream: true,
      getSessionId: () => hostSessionId,
      setSessionId: (id) => { hostSessionId = id },
      getCreateRequest: () => ({
        targetType: 'WORKFLOW_WORKING_COPY',
        workingCopyDefinition: { nodes: [], edges: [] },
      }),
      fetchImpl: globalThis.fetch,
    })

    const types: string[] = []
    const texts: string[] = []
    for await (const event of transport.startTurn({ message: 'q' })) {
      types.push(event.type)
      if (event.type === 'message.delta') {
        texts.push(String((event.data as { text?: string })?.text || ''))
      }
    }
    expect(types.filter((t) => t === 'debug.workflow.node.delta')).toHaveLength(1)
    expect(types.filter((t) => t === 'message.delta')).toHaveLength(1)
    expect(types.filter((t) => t === 'turn.completed')).toHaveLength(1)
    expect(texts.join('')).toBe('hello')
    expect(texts.join('')).not.toBe('hellohello')
    transport.dispose()
  })
})
