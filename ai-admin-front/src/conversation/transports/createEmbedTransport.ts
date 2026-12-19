import { adaptEmbedEvent, expandEmbedAdapted } from '../core/adapters/adaptEmbedEvent'
import type { ConversationEventEnvelope } from '../core/conversationEvents'
import { createEvent } from '../core/conversationEvents'
import type { ConversationSnapshot, ConversationTurnInput } from '../core/conversationTypes'
import { parseSseStream, isAbortError } from '../core/parseSseStream'
import { createAttemptIdempotencyKey } from '../core/buildInteractionIdempotencyKey'
import { canFallbackFromStreamFailure } from '../core/streamFallbackPolicy'
import { isBlockingUiRequest, isCardOnlyUiRequest } from '../core/normalizeUiRequest'
import type { ApprovalStatusView, ConversationTransport } from './transportTypes'

export interface EmbedTransportOptions {
  apiBase: string
  tokenProvider: () => string
  getSessionId: () => string | undefined
  getOfficeFileIds?: () => string[] | undefined
  setSessionId: (sessionId: string | undefined) => void
  getContext?: () => Record<string, unknown> | undefined
  getPageObservation?: () => object | undefined
  createSessionPayload?: () => Record<string, unknown>
  onUnauthorized?: () => Promise<string | void>
  /** false 时走 JSON /messages，不走 SSE */
  preferStream?: boolean
  messagesPath?: (sessionId: string) => string
  messagesJsonPath?: (sessionId: string) => string
  interactionSubmitPath?: (sessionId: string, interactionId: string) => string
  interactionSubmitStreamPath?: (sessionId: string, interactionId: string) => string
  interactionApprovalStatusPath?: (sessionId: string, interactionId: string) => string
  sessionsPath?: string
  fetchImpl?: typeof fetch
  /** Explicitly allow the host to restore server-authorized message history. */
  restoreHistory?: boolean
}

export function createEmbedTransport(options: EmbedTransportOptions): ConversationTransport {
  const fetchImpl = options.fetchImpl || fetch
  const preferStream = options.preferStream !== false
  let disposed = false
  const abortControllers = new Set<AbortController>()
  let ensureSessionPromise: Promise<string> | null = null

  function resolveUrl(path: string): string {
    const base = options.apiBase.replace(/\/$/, '')
    if (path.startsWith('http')) return path
    return `${base}${path.startsWith('/') ? path : `/${path}`}`
  }

  async function authorizedFetch(url: string, init: RequestInit, signal?: AbortSignal): Promise<Response> {
    const headers: Record<string, string> = {
      'Content-Type': 'application/json',
      ...(init.headers as Record<string, string> | undefined),
    }
    const token = options.tokenProvider()
    if (token) headers.Authorization = `Bearer ${token}`

    let response = await fetchImpl(url, { ...init, headers, signal })
    if (response.status === 401 && options.onUnauthorized) {
      const refreshed = await options.onUnauthorized()
      if (typeof refreshed === 'string' && refreshed) {
        headers.Authorization = `Bearer ${refreshed}`
      } else {
        const next = options.tokenProvider()
        if (next) headers.Authorization = `Bearer ${next}`
      }
      response = await fetchImpl(url, { ...init, headers, signal })
    }
    return response
  }

  function httpError(message: string, status: number): Error & { status: number } {
    const error = new Error(`${message}: HTTP ${status}`) as Error & { status: number }
    error.status = status
    return error
  }

  function unconfirmed(sessionId: string): ConversationEventEnvelope {
    const message = '操作结果尚未确认，请先核对业务记录，避免重复提交。'
    return createEvent('turn.failed', { code: 'EMBED_OUTCOME_UNCONFIRMED', message }, { sessionId })
  }

  async function executionFetch(url: string, init: RequestInit, signal?: AbortSignal): Promise<Response | null> {
    try {
      return await authorizedFetch(url, init, signal)
    } catch (error) {
      if (isAbortError(error) || signal?.aborted) throw error
      return null
    }
  }

  async function executionPayload(response: Response): Promise<Record<string, unknown> | null> {
    const payload: unknown = await response.json().catch(() => null)
    if (!payload || typeof payload !== 'object' || Array.isArray(payload)) return null
    const envelope = payload as Record<string, unknown>
    if (typeof envelope.code === 'number' && envelope.code !== 200) return null
    const data = 'data' in envelope ? envelope.data : envelope
    if (!data || typeof data !== 'object' || Array.isArray(data)) return null
    const result = data as Record<string, unknown>
    return 'answer' in result || 'uiRequest' in result ? result : null
  }

  /**
   * 会话唯一所有者入口：并发调用共享同一个 create Promise。
   */
  async function ensureSession(signal?: AbortSignal): Promise<string> {
    if (disposed) throw new Error('Embed transport disposed')
    const existing = options.getSessionId()
    if (existing) return existing

    if (!ensureSessionPromise) {
      ensureSessionPromise = (async () => {
        const sessionsPath = options.sessionsPath || '/chat/sessions'
        const response = await authorizedFetch(resolveUrl(sessionsPath), {
          method: 'POST',
          body: JSON.stringify(options.createSessionPayload?.() || { context: options.getContext?.() }),
        }, signal)

        if (!response.ok) {
          throw httpError('Embed session create failed', response.status)
        }
        const payload = await response.json().catch(() => ({})) as Record<string, unknown>
        const data = (payload.data && typeof payload.data === 'object' ? payload.data : payload) as Record<string, unknown>
        const sessionId = data.sessionId ? String(data.sessionId) : (data.id ? String(data.id) : undefined)
        if (!sessionId) throw new Error('Embed session create returned no sessionId')
        options.setSessionId(sessionId)
        return sessionId
      })().finally(() => {
        ensureSessionPromise = null
      })
    }

    return ensureSessionPromise
  }

  async function recreateSession(signal?: AbortSignal): Promise<string> {
    options.setSessionId(undefined)
    return ensureSession(signal)
  }

  async function* streamFromResponse(
    response: Response,
    sessionId: string,
    signal?: AbortSignal,
  ): AsyncIterable<ConversationEventEnvelope> {
    if (!response.body) throw new Error('Embed stream has no body')
    let terminal = false
    try {
      for await (const frame of parseSseStream(response.body, { signal })) {
        const adapted = adaptEmbedEvent(frame.event, frame.data, { sessionId })
        for (const event of expandEmbedAdapted(adapted)) {
          if (['turn.completed', 'turn.waiting', 'turn.failed', 'turn.cancelled'].includes(event.type)) terminal = true
          yield event
        }
      }
    } catch (error) {
      if (isAbortError(error) || signal?.aborted) throw error
      if (!terminal) yield unconfirmed(sessionId)
      return
    }
    if (!terminal) yield unconfirmed(sessionId)
  }

  function* eventsFromJsonPayload(
    data: Record<string, unknown>,
    sessionId: string,
  ): Generator<ConversationEventEnvelope> {
    yield createEvent('turn.started', {}, { sessionId })
    if (data.answer && !isCardOnlyUiRequest(data.uiRequest)) {
      yield createEvent('message.delta', { text: String(data.answer) }, { sessionId })
    }
    const publicMetadata = data.metadata && typeof data.metadata === 'object' && !Array.isArray(data.metadata)
      ? { ...(data.metadata as Record<string, unknown>) }
      : undefined
    if (data.uiRequest) {
      yield createEvent('ui.requested', { uiRequest: data.uiRequest }, { sessionId })
      yield createEvent(isBlockingUiRequest(data.uiRequest) ? 'turn.waiting' : 'turn.completed', {
        answer: data.answer,
        uiRequest: data.uiRequest,
        sessionId,
        result: data,
        metadata: publicMetadata,
        intentType: data.intentType,
        toolCalls: data.toolCalls,
      }, { sessionId })
    } else {
      yield createEvent('turn.completed', {
        answer: data.answer,
        sessionId,
        result: data,
        metadata: publicMetadata,
        intentType: data.intentType,
        toolCalls: data.toolCalls,
      }, { sessionId })
    }
  }

  async function* startTurnJson(
    sessionId: string,
    input: ConversationTurnInput,
    signal?: AbortSignal,
    allowSessionRecovery = true,
    pageObservation?: object,
  ): AsyncIterable<ConversationEventEnvelope> {
    const path = options.messagesJsonPath?.(sessionId)
      || `/chat/sessions/${encodeURIComponent(sessionId)}/messages`
    const response = await executionFetch(resolveUrl(path), {
      method: 'POST',
      body: JSON.stringify({
        message: input.message,
        managedExecutorRequested: input.managedExecutorRequested === true ? true : undefined,
        officeFileIds: options.getOfficeFileIds?.(),
        pageObservation,
        context: options.getContext?.(),
        interactionId: input.interactionId,
        uiSubmit: input.uiSubmit,
      }),
    }, signal)
    if (!response) { yield unconfirmed(sessionId); return }
    if (response.status === 401 && allowSessionRecovery && options.getOfficeFileIds?.() === undefined) {
      const nextSessionId = await recreateSession(signal)
      yield* startTurnJson(nextSessionId, input, signal, false)
      return
    }
    if (!response.ok) {
      if (response.status >= 500) { yield unconfirmed(sessionId); return }
      throw httpError('Embed message failed', response.status)
    }
    const data = await executionPayload(response)
    if (!data) { yield unconfirmed(sessionId); return }
    yield* eventsFromJsonPayload(data, sessionId)
  }

  async function* startTurnStream(
    sessionId: string,
    input: ConversationTurnInput,
    signal?: AbortSignal,
    allowSessionRecovery = true,
    pageObservation?: object,
  ): AsyncIterable<ConversationEventEnvelope> {
    const path = options.messagesPath?.(sessionId)
      || `/chat/sessions/${encodeURIComponent(sessionId)}/messages/stream`
    const response = await executionFetch(resolveUrl(path), {
      method: 'POST',
      headers: { Accept: 'text/event-stream' },
      body: JSON.stringify({
        message: input.message,
        managedExecutorRequested: input.managedExecutorRequested === true ? true : undefined,
        officeFileIds: options.getOfficeFileIds?.(),
        pageObservation,
        context: options.getContext?.(),
        interactionId: input.interactionId,
        uiSubmit: input.uiSubmit,
      }),
    }, signal)
    if (!response) { yield unconfirmed(sessionId); return }

    if (response.status === 401 && allowSessionRecovery && options.getOfficeFileIds?.() === undefined) {
      const nextSessionId = await recreateSession(signal)
      yield* startTurnStream(nextSessionId, input, signal, false)
      return
    }

    const contentType = response.headers.get('content-type') || ''
    if (!response.ok || !response.body || !contentType.includes('text/event-stream')) {
      if (canFallbackFromStreamFailure({
        status: response.status,
        bytesOrEventsConsumed: false,
        aborted: signal?.aborted,
      })) {
        yield* startTurnJson(sessionId, input, signal, allowSessionRecovery, pageObservation)
        return
      }
      if (response.status >= 500 || response.ok) { yield unconfirmed(sessionId); return }
      throw httpError('Embed stream failed', response.status)
    }

    yield createEvent('turn.started', {}, { sessionId })
    yield* streamFromResponse(response, sessionId, signal)
  }

  async function* startTurn(
    input: ConversationTurnInput,
    signal?: AbortSignal,
  ): AsyncIterable<ConversationEventEnvelope> {
    if (disposed) return

    const controller = new AbortController()
    abortControllers.add(controller)
    const onParentAbort = () => controller.abort()
    if (signal?.aborted) {
      controller.abort()
    } else {
      signal?.addEventListener('abort', onParentAbort)
    }

    try {
      const sessionId = await ensureSession(controller.signal)

      // Take once per turn. A transport fallback may reuse this snapshot, a replacement session may not.
      const pageObservation = options.getPageObservation?.()
      if (!preferStream) {
        yield* startTurnJson(sessionId, input, controller.signal, true, pageObservation)
        return
      }
      yield* startTurnStream(sessionId, input, controller.signal, true, pageObservation)
    } catch (error) {
      if (isAbortError(error) || controller.signal.aborted) {
        yield createEvent('turn.cancelled', {}, { sessionId: options.getSessionId() })
        return
      }
      throw error
    } finally {
      signal?.removeEventListener('abort', onParentAbort)
      abortControllers.delete(controller)
    }
  }

  async function* resumeInteractionJson(
    sessionId: string,
    interactionId: string,
    action: string,
    values: Record<string, unknown>,
    idempotencyKey: string,
    signal?: AbortSignal,
  ): AsyncIterable<ConversationEventEnvelope> {
    const jsonPath = options.interactionSubmitPath?.(sessionId, interactionId)
      || `/chat/sessions/${encodeURIComponent(sessionId)}/interactions/${encodeURIComponent(interactionId)}/submit`
    const response = await executionFetch(resolveUrl(jsonPath), {
      method: 'POST',
      body: JSON.stringify({
        action,
        values,
        idempotencyKey,
        context: options.getContext?.(),
      }),
    }, signal)

    if (!response) { yield unconfirmed(sessionId); return }

    if (!response.ok) {
      if (response.status >= 500) { yield unconfirmed(sessionId); return }
      throw httpError('Embed interaction submit failed', response.status)
    }

    const data = await executionPayload(response)
    if (!data) { yield unconfirmed(sessionId); return }
    yield* eventsFromJsonPayload(data, sessionId)
  }

  async function* resumeInteraction(
    interactionId: string,
    action: string,
    values: Record<string, unknown>,
    signal?: AbortSignal,
  ): AsyncIterable<ConversationEventEnvelope> {
    if (disposed) return
    const sessionId = options.getSessionId()
    if (!sessionId) throw new Error('No embed session')

    const controller = new AbortController()
    abortControllers.add(controller)
    const onParentAbort = () => controller.abort()
    if (signal?.aborted) {
      controller.abort()
    } else {
      signal?.addEventListener('abort', onParentAbort)
    }
    const localSignal = controller.signal

    // One attempt key per user click; reuse across stream → JSON fallback / network retry.
    const idempotencyKey = createAttemptIdempotencyKey('embed', interactionId)

    try {
      if (!preferStream) {
        try {
          yield* resumeInteractionJson(sessionId, interactionId, action, values, idempotencyKey, localSignal)
        } catch (error) {
          if (isAbortError(error) || localSignal.aborted) {
            yield createEvent('turn.cancelled', {}, { sessionId })
            return
          }
          throw error
        }
        return
      }

      const streamPath = options.interactionSubmitStreamPath?.(sessionId, interactionId)
        || `/chat/sessions/${encodeURIComponent(sessionId)}/interactions/${encodeURIComponent(interactionId)}/submit/stream`

      let eventsConsumed = false
      try {
        const response = await executionFetch(resolveUrl(streamPath), {
          method: 'POST',
          headers: { Accept: 'text/event-stream' },
          body: JSON.stringify({
            action,
            values,
            idempotencyKey,
            context: options.getContext?.(),
          }),
        }, localSignal)

        if (!response) { yield unconfirmed(sessionId); return }

        const contentType = response.headers.get('content-type') || ''
        if (response.ok && response.body && contentType.includes('text/event-stream')) {
          yield createEvent('turn.started', {}, { sessionId })
          eventsConsumed = true
          yield* streamFromResponse(response, sessionId, localSignal)
          return
        }

        if (canFallbackFromStreamFailure({
          status: response.status,
          bytesOrEventsConsumed: false,
          aborted: localSignal.aborted,
        })) {
          yield* resumeInteractionJson(sessionId, interactionId, action, values, idempotencyKey, localSignal)
          return
        }

        if (response.status >= 500 || response.ok) { yield unconfirmed(sessionId); return }

        throw httpError('Embed interaction stream failed', response.status)
      } catch (error) {
        if (isAbortError(error) || localSignal.aborted) {
          yield createEvent('turn.cancelled', {}, { sessionId })
          return
        }
        if (canFallbackFromStreamFailure({
          status: (error as { status?: number })?.status,
          bytesOrEventsConsumed: eventsConsumed,
          aborted: localSignal.aborted,
          error,
        })) {
          try {
            yield* resumeInteractionJson(sessionId, interactionId, action, values, idempotencyKey, localSignal)
            return
          } catch (fallbackError) {
            if (isAbortError(fallbackError) || localSignal.aborted) {
              yield createEvent('turn.cancelled', {}, { sessionId })
              return
            }
            throw fallbackError
          }
        }
        throw error
      }
    } finally {
      signal?.removeEventListener('abort', onParentAbort)
      abortControllers.delete(controller)
    }
  }

  async function approvalStatus(interactionId: string): Promise<ApprovalStatusView | null> {
    const sessionId = options.getSessionId()
    if (!sessionId || !interactionId || disposed) return null
    const path = options.interactionApprovalStatusPath?.(sessionId, interactionId)
      || `/chat/sessions/${encodeURIComponent(sessionId)}/interactions/${encodeURIComponent(interactionId)}/approval-status`
    try {
      const response = await authorizedFetch(resolveUrl(path), { method: 'GET' })
      if (!response.ok) return null
      const payload = await response.json() as { data?: ApprovalStatusView } & Partial<ApprovalStatusView>
      const view = (payload && typeof payload === 'object' && 'data' in payload ? payload.data : payload) as ApprovalStatusView | undefined
      return view && typeof view.status === 'string' ? view : null
    } catch {
      return null
    }
  }

  return {
    kind: 'embed',
    approvalStatus,
    capabilities: {
      eventStreaming: preferStream,
      tokenStreaming: true,
      abort: true,
      restore: options.restoreHistory === true,
      structuredInitialInput: false,
      pageActions: true,
    },
    startTurn,
    resumeInteraction,
    async restoreSession(): Promise<ConversationSnapshot | null> {
      if (disposed || !options.restoreHistory) return null
      const sessionId = options.getSessionId()
      if (!sessionId) return null
      const controller = new AbortController()
      abortControllers.add(controller)
      try {
        let cursor: string | undefined
        let epoch: string | undefined
        let complete = false
        let messages: ConversationSnapshot['messages'] = []
        for (let page = 0; page < 100; page += 1) {
          const suffix = `${cursor ? `&beforeId=${encodeURIComponent(cursor)}` : ''}`
            + `${epoch ? `&expectedEpoch=${encodeURIComponent(epoch)}` : ''}`
          const response = await authorizedFetch(resolveUrl(
            `/chat/sessions/${encodeURIComponent(sessionId)}/history?limit=100${suffix}`,
          ), { method: 'GET' }, controller.signal)
          if (!response.ok) throw httpError('Embed history restore failed', response.status)
          const envelope = await response.json()
          if (envelope?.code && envelope.code !== 200 && envelope.code !== 0) {
            throw new Error('Embed history restore failed')
          }
          const pageEpoch = envelope?.data?.epoch
          if (typeof pageEpoch !== 'string' || !/^[1-9]\d*$/.test(pageEpoch)
              || (epoch && epoch !== pageEpoch)) throw new Error('Embed history changed during restore')
          epoch = pageEpoch
          const rows: unknown = envelope?.data?.messages
          if (!Array.isArray(rows) || rows.length > 100) throw new Error('Invalid Embed history response')
          const pageMessages: ConversationSnapshot['messages'] = rows.map((row: unknown) => {
          if (!row || typeof row !== 'object') throw new Error('Invalid Embed history message')
          const item = row as Record<string, unknown>
          if ((item.role !== 'user' && item.role !== 'assistant') || typeof item.text !== 'string'
              || (typeof item.id !== 'string' && (typeof item.id !== 'number' || !Number.isSafeInteger(item.id)))
              || !/^[1-9]\d*$/.test(String(item.id)) || typeof item.createdAt !== 'string') {
            throw new Error('Invalid Embed history message')
          }
          return {
            id: `history-${String(item.id)}`,
            role: item.role,
            status: 'completed',
            createdAt: item.createdAt,
            blocks: [{ id: `history-text-${String(item.id)}`, type: 'text', text: item.text, status: 'completed' }],
          }
          })
          messages = [...pageMessages, ...messages]
          const next = envelope?.data?.nextBeforeId
          if (next == null) { complete = true; break }
          if (typeof next === 'number' && !Number.isSafeInteger(next)) throw new Error('Invalid Embed history cursor')
          const nextCursor = String(next)
          if (!/^[1-9]\d*$/.test(nextCursor) || (cursor && BigInt(nextCursor) >= BigInt(cursor))) {
            throw new Error('Invalid Embed history cursor')
          }
          cursor = nextCursor
        }
        if (!complete) throw new Error('Embed history exceeds the restore limit')
        return { sessionId, turnStatus: 'idle', messages }
      } finally {
        abortControllers.delete(controller)
      }
    },
    async clearSession() {
      if (disposed) throw new Error('Embed transport disposed')
      const sessionId = options.getSessionId()
      if (!sessionId) return
      const controller = new AbortController()
      abortControllers.add(controller)
      try {
        const response = await authorizedFetch(
          resolveUrl(`/chat/sessions/${encodeURIComponent(sessionId)}/context/clear`),
          { method: 'POST' }, controller.signal,
        )
        if (response.status !== 204) throw httpError('Embed context clear failed', response.status)
      } finally {
        abortControllers.delete(controller)
      }
    },
    /** 供 facade / 测试显式预热会话（带去重） */
    ensureSession,
    async cancelTurn() {
      for (const controller of abortControllers) controller.abort()
      abortControllers.clear()
    },
    dispose() {
      disposed = true
      ensureSessionPromise = null
      for (const controller of abortControllers) controller.abort()
      abortControllers.clear()
    },
  } as ConversationTransport & { ensureSession: typeof ensureSession }
}
