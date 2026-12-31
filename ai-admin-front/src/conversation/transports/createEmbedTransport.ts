import { adaptEmbedEvent, expandEmbedAdapted } from '../core/adapters/adaptEmbedEvent'
import type { ConversationEventEnvelope } from '../core/conversationEvents'
import { createEvent, isTerminalTurn, unconfirmedTurn } from '../core/conversationEvents'
import type { ConversationSnapshot, ConversationTurnInput } from '../core/conversationTypes'
import { parseSseStream, isAbortError } from '../core/parseSseStream'
import { createAttemptIdempotencyKey } from '../core/buildInteractionIdempotencyKey'
import { canFallbackFromStreamFailure } from '../core/streamFallbackPolicy'
import { isCardOnlyUiRequest, normalizeUiRequest } from '../core/normalizeUiRequest'
import type { ApprovalStatusView, ConversationTransport } from './transportTypes'

import { agentUiCapabilities } from '../renderers/a2ui'

export interface EmbedTransportOptions {
  resultKeys?: string[]
  apiBase: string
  tokenProvider: () => string
  getSessionId: () => string | undefined
  getOfficeFileIds?: () => string[] | undefined
  setSessionId: (sessionId: string | undefined) => void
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
  /** A transferred portal tab must never retry a rejected turn in a new conversation. */
  strictSession?: boolean
}

export function createEmbedTransport(options: EmbedTransportOptions): ConversationTransport & {
  ensureSession(signal?: AbortSignal): Promise<string>
} {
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
    return unconfirmedTurn(sessionId, 'EMBED_OUTCOME_UNCONFIRMED')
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
    if (envelope.code !== 200) return null
    const data = envelope.data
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
          body: JSON.stringify(options.createSessionPayload?.() || {}),
        }, signal)

        if (!response.ok) {
          throw httpError('Embed session create failed', response.status)
        }
        const payload = await response.json().catch(() => ({})) as Record<string, unknown>
        const data = payload?.code === 200 ? payload.data as Record<string, unknown> | undefined : undefined
        const sessionId = typeof data?.sessionId === 'string' && data.sessionId.trim() ? data.sessionId : undefined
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
        if (terminal) continue
        const adapted = adaptEmbedEvent(frame.event, frame.data, { sessionId })
        for (const event of expandEmbedAdapted(adapted)) {
          if (isTerminalTurn(event.type)) terminal = true
          yield event
        }
      }
    } catch (error) {
      if (isAbortError(error) || signal?.aborted) throw error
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
    yield* expandEmbedAdapted(adaptEmbedEvent('message.completed', data, { sessionId }))
  }

  function messageBody(input: ConversationTurnInput, pageObservation?: object) {
    const newQuestion = Boolean(input.message)
    return JSON.stringify({
      a2uiVersion: '1.0',
      a2uiCapabilities: agentUiCapabilities(options.resultKeys),
      message: input.message,
      modelInstanceId: newQuestion ? input.modelInstanceId : undefined,
      skipMemory: newQuestion && input.skipMemory === true ? true : undefined,
      managedExecutorRequested: input.managedExecutorRequested === true ? true : undefined,
      officeFileIds: options.getOfficeFileIds?.(),
      pageObservation,
    })
  }

  async function modelFailure(response: Response, sessionId: string) {
    const failure = await response.json().catch(() => null)
    const code = failure?.data?.metadata?.code
    if (code !== 'AGENT_MODEL_UNAVAILABLE') return null
    return adaptEmbedEvent('error', { code, message: '当前模型不可用，请核对可用模型后重新发送。' }, { sessionId })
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
      body: messageBody(input, pageObservation),
    }, signal)
    if (!response) { yield unconfirmed(sessionId); return }
    if (response.status === 401 && !options.strictSession && allowSessionRecovery && options.getOfficeFileIds?.() === undefined) {
      const nextSessionId = await recreateSession(signal)
      yield* startTurnJson(nextSessionId, input, signal, false)
      return
    }
    if (!response.ok) {
      if (response.status === 422) {
        const failure = await modelFailure(response, sessionId)
        if (failure) { yield* expandEmbedAdapted(failure); return }
      }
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
      body: messageBody(input, pageObservation),
    }, signal)
    if (!response) { yield unconfirmed(sessionId); return }

    if (response.status === 401 && !options.strictSession && allowSessionRecovery && options.getOfficeFileIds?.() === undefined) {
      const nextSessionId = await recreateSession(signal)
      yield* startTurnStream(nextSessionId, input, signal, false)
      return
    }

    const contentType = response.headers.get('content-type') || ''
    if (!response.ok || !response.body || !contentType.includes('text/event-stream')) {
      if (response.status === 422) {
        const failure = await modelFailure(response, sessionId)
        if (failure) { yield* expandEmbedAdapted(failure); return }
      }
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
    if (input.interactionId || input.uiSubmit) throw new Error('Use resumeInteraction to submit an Embed interaction')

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
        a2uiVersion: '1.0',
        action,
        values,
        idempotencyKey,
      }),
    }, signal)

    if (!response) { yield unconfirmed(sessionId); return }

    if (!response.ok) {
      if (response.status >= 500) { yield unconfirmed(sessionId); return }
      if (response.status === 400 || response.status === 410 || response.status === 422) {
        const failure = await response.json().catch(() => null)
        const code = failure?.data?.metadata?.code
        if (code === 'AGENT_INPUT_INVALID' || code === 'AGENT_INPUT_EXPIRED'
          || code === 'AGENT_INPUT_QUERY_FAILED' || code === 'AGENT_INPUT_RESUME_FAILED') {
          yield* expandEmbedAdapted(adaptEmbedEvent('error', { code, message: failure?.message }, { sessionId }))
          return
        }
      }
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
            a2uiVersion: '1.0',
            action,
            values,
            idempotencyKey,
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
      const payload = await response.json() as { code?: number; data?: ApprovalStatusView }
      const view = payload?.code === 200 ? payload.data : undefined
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
      if (disposed || !options.restoreHistory || options.tokenProvider().startsWith('hosted.')) return null
      const sessionId = options.getSessionId()
      if (!sessionId) return null
      const controller = new AbortController()
      abortControllers.add(controller)
      try {
        let cursor: string | undefined
        let epoch: string | undefined
        let complete = false
        let pending: ReturnType<typeof normalizeUiRequest> = null
        let messages: ConversationSnapshot['messages'] = []
        for (let page = 0; page < 100; page += 1) {
          const suffix = `${cursor ? `&beforeId=${encodeURIComponent(cursor)}` : '&a2uiVersion=1.0'}`
            + `${epoch ? `&expectedEpoch=${encodeURIComponent(epoch)}` : ''}`
          const response = await authorizedFetch(resolveUrl(
            `/chat/sessions/${encodeURIComponent(sessionId)}/history?limit=100${suffix}`,
          ), { method: 'GET' }, controller.signal)
          if (!response.ok) throw httpError('Embed history restore failed', response.status)
          const envelope = await response.json()
          if (envelope?.code !== 200) {
            throw new Error('Embed history restore failed')
          }
          const pageEpoch = envelope?.data?.epoch
          if (typeof pageEpoch !== 'string' || !/^[1-9]\d*$/.test(pageEpoch)
              || (epoch && epoch !== pageEpoch)) throw new Error('Embed history changed during restore')
          epoch = pageEpoch
          // Only the authenticated first page can re-open a live interaction.
          // Never parse historical chat text or replay decisions from earlier pages.
          if (page === 0) {
            const candidate = normalizeUiRequest(envelope?.data?.pendingUiRequest)
            if (candidate?.component === 'a2ui' && candidate.type === 'AGENT_INPUT'
              && candidate.behavior?.blocking === true && /^aui_[0-9a-f]{32}$/.test(candidate.interactionId)) {
              pending = candidate
            }
          }
          const rows: unknown = envelope?.data?.messages
          if (!Array.isArray(rows) || rows.length > 100) throw new Error('Invalid Embed history response')
          const pageMessages: ConversationSnapshot['messages'] = rows.map((row: unknown) => {
          if (!row || typeof row !== 'object') throw new Error('Invalid Embed history message')
          const item = row as Record<string, unknown>
          if ((item.role !== 'user' && item.role !== 'assistant') || typeof item.text !== 'string'
              || typeof item.id !== 'string'
              || !/^[1-9]\d*$/.test(item.id) || typeof item.createdAt !== 'string') {
            throw new Error('Invalid Embed history message')
          }
          return {
            id: `history-${item.id}`,
            role: item.role,
            status: 'completed',
            createdAt: item.createdAt,
            blocks: [{ id: `history-text-${item.id}`, type: 'text', text: item.text, status: 'completed' }],
          }
          })
          messages = [...pageMessages, ...messages]
          const next = envelope?.data?.nextBeforeId
          if (next == null) { complete = true; break }
          if (typeof next !== 'string') throw new Error('Invalid Embed history cursor')
          const nextCursor = next
          if (!/^[1-9]\d*$/.test(nextCursor) || (cursor && BigInt(nextCursor) >= BigInt(cursor))) {
            throw new Error('Invalid Embed history cursor')
          }
          cursor = nextCursor
        }
        if (!complete) throw new Error('Embed history exceeds the restore limit')
        if (pending) {
          const last = messages[messages.length - 1]
          const block = {
            id: `pending-${pending.interactionId}`, type: 'interaction' as const,
            request: pending, state: 'waiting' as const,
          }
          if (last?.role === 'assistant') last.blocks.push(block)
          else messages.push({
            id: `history-${pending.interactionId}`, role: 'assistant', status: 'completed',
            createdAt: new Date().toISOString(), blocks: [block],
          })
          return { sessionId, turnStatus: 'waiting', messages }
        }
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
  }
}
