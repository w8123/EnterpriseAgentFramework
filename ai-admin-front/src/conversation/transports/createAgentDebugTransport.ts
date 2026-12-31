import { platformCsrfHeaders } from '@/utils/platformAuth'
import { agentUiCapabilities } from '../renderers/a2ui'
import type { ConversationEventEnvelope } from '../core/conversationEvents'
import { createEvent, isTerminalTurn, unconfirmedTurn } from '../core/conversationEvents'
import { asPayload, isCompletion } from '../core/adapters/streamOutcome'
import { isBlockingUiRequest } from '../core/normalizeUiRequest'
import { adaptAgentStreamEvent, expandAgentAdapted } from '../core/adapters/adaptAgentStreamEvent'
import { parseSseStream, isAbortError } from '../core/parseSseStream'
import type { ApprovalStatusView, ConversationTransport, ConversationTurnInput } from './transportTypes'

export interface AgentDebugTransportOptions {
  agentId: string
  getSessionId: () => string | undefined
  setSessionId: (sessionId: string | undefined) => void
  /** Exact config to debug (draft or published); omitted runs the published config. */
  getDebugConfigVersionId?: () => number | undefined
  fetchImpl?: typeof fetch
}

export function createAgentDebugTransport(options: AgentDebugTransportOptions): ConversationTransport {
  const fetchImpl = options.fetchImpl || fetch
  let disposed = false
  let activeAbort: AbortController | null = null

  async function* streamExecute(body: Record<string, unknown>, signal?: AbortSignal) {
    if (disposed) return
    const headers = platformCsrfHeaders({
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
    })

    const localAbort = new AbortController()
    activeAbort = localAbort
    const onAbort = () => localAbort.abort()
    signal?.addEventListener('abort', onAbort)

    let waiting: ConversationEventEnvelope | undefined
    const unconfirmed = () => unconfirmedTurn(options.getSessionId(), 'AGENT_OUTCOME_UNCONFIRMED')
    try {
      const response = await fetchImpl('/api/runtime/agents/execute/stream', {
        method: 'POST',
        headers,
        body: JSON.stringify({ ...body, a2uiVersion: '1.0' }),
        credentials: 'same-origin',
        signal: localAbort.signal,
      })
      if (response.status >= 400 && response.status < 500 && response.status !== 408) {
        // A rejected new prompt may be retried manually with its original consent.
        // An interaction submission must never re-run the initiating prompt.
        yield createEvent('turn.failed', {
          message: `Agent 流式执行失败：HTTP ${response.status}`,
          retryable: !body.interactionId && !body.uiSubmit && response.status !== 409,
        }, { sessionId: options.getSessionId() })
        return
      }
      const contentType = response.headers.get('content-type') || ''
      if (!response.ok || !response.body || !contentType.toLowerCase().includes('text/event-stream')) {
        yield unconfirmed()
        return
      }

      yield createEvent('turn.started', {}, { sessionId: options.getSessionId() })
      for await (const frame of parseSseStream(response.body, { signal: localAbort.signal })) {
        const raw = asPayload(frame.data)
        if (typeof raw?.sessionId === 'string' && raw.sessionId) options.setSessionId(raw.sessionId)
        // A validated WAITING_USER may precede a richer completion with the trace.
        // Publish it exactly once, even if the connection ends between these two frames.
        if (waiting && frame.event === 'execution.completed' && !isCompletion(raw)) break
        const adapted = adaptAgentStreamEvent(frame.event, frame.data, { sessionId: options.getSessionId() })
        for (const event of expandAgentAdapted(adapted)) {
          if (frame.event === 'ui.requested' && isBlockingUiRequest(asPayload(event.data)?.uiRequest)) continue
          if (frame.event === 'turn.waiting') {
            waiting = event
            continue
          }
          if (event.sessionId) options.setSessionId(event.sessionId)
          yield event
          if (isTerminalTurn(event.type)) return
        }
      }
      yield waiting || unconfirmed()
    } catch (error) {
      if (isAbortError(error) || localAbort.signal.aborted) {
        yield createEvent('turn.cancelled', {}, { sessionId: options.getSessionId() })
        return
      }
      yield waiting || unconfirmed()
    } finally {
      signal?.removeEventListener('abort', onAbort)
      if (activeAbort === localAbort) activeAbort = null
    }
  }

  return {
    kind: 'agent-debug',
    capabilities: {
      eventStreaming: true,
      tokenStreaming: true,
      abort: true,
      restore: false,
      structuredInitialInput: false,
      pageActions: false,
    },

    startTurn(input: ConversationTurnInput, signal?: AbortSignal): AsyncIterable<ConversationEventEnvelope> {
      const debugConfigVersionId = options.getDebugConfigVersionId?.()
      return streamExecute({
        a2uiCapabilities: agentUiCapabilities(),
        ...(debugConfigVersionId ? { debugConfigVersionId } : {}),
        message: input.message,
        ...(input.usePersonalMemory === true && !input.skipMemory && !input.interactionId && !input.uiSubmit ? { usePersonalMemory: true } : {}),
        ...(input.managedExecutorRequested === true && !input.interactionId && !input.uiSubmit
          ? { managedExecutorRequested: true } : {}),
        sessionId: options.getSessionId(),
        agentId: options.agentId,
        entryType: 'DEBUG',
        interactionId: input.interactionId,
        uiSubmit: input.uiSubmit,
        ...(input.values ? { values: input.values } : {}),
      }, signal)
    },

    resumeInteraction(interactionId, action, values, signal) {
      const debugConfigVersionId = options.getDebugConfigVersionId?.()
      return streamExecute({
        ...(debugConfigVersionId ? { debugConfigVersionId } : {}),
        sessionId: options.getSessionId(),
        agentId: options.agentId,
        entryType: 'DEBUG',
        interactionId,
        uiSubmit: { action, values },
      }, signal)
    },

    async approvalStatus(interactionId: string): Promise<ApprovalStatusView | null> {
      const sessionId = options.getSessionId()
      if (!sessionId || !interactionId || disposed) return null
      try {
        const response = await fetchImpl(
          `/api/me/workflow-approvals/runner-status/${encodeURIComponent(interactionId)}?sessionId=${encodeURIComponent(sessionId)}`,
          { method: 'GET', headers: platformCsrfHeaders({ Accept: 'application/json' }), credentials: 'same-origin' },
        )
        if (!response.ok) return null
        const view = await response.json() as ApprovalStatusView
        return view && typeof view.status === 'string' ? view : null
      } catch {
        return null
      }
    },

    async clearSession() {
      const sessionId = options.getSessionId()
      if (!sessionId) return
      await fetchImpl(`/api/runtime/agents/sessions/${encodeURIComponent(sessionId)}`, {
        method: 'DELETE',
        headers: platformCsrfHeaders(),
        credentials: 'same-origin',
      })
      options.setSessionId(undefined)
    },

    async cancelTurn() {
      activeAbort?.abort()
    },

    dispose() {
      disposed = true
      activeAbort?.abort()
      activeAbort = null
    },
  }
}
