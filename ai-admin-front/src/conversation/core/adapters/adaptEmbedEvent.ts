import type { ConversationEventEnvelope } from '../conversationEvents'
import { createEvent, unconfirmedTurn } from '../conversationEvents'
import { isBlockingUiRequest } from '../normalizeUiRequest'
import { asPayload as asRecord, completionProblem, isCompletion } from './streamOutcome'

function textFromDelta(data: unknown): string {
  const record = asRecord(data)
  if (record && 'text' in record) return String(record.text ?? '')
  if (typeof data === 'string') return data
  return ''
}

/**
 * 后端 completion 顶层为 { sessionId, answer, intentType, toolCalls, metadata, uiRequest }。
 * 公开 metadata 只能取内层 metadata，绝不能把整个 record 当作 metadata。
 */
export function extractEmbedPublicMetadata(
  completion: Record<string, unknown> | null | undefined,
): Record<string, unknown> | undefined {
  if (!completion) return undefined
  const nested = asRecord(completion.metadata)
  if (nested) return { ...nested }
  return undefined
}

function completionPayload(
  record: Record<string, unknown> | null,
  data: unknown,
  sessionId: string | undefined,
  answer: string | undefined,
) {
  const publicMetadata = extractEmbedPublicMetadata(record || undefined)
  return {
    answer,
    sessionId,
    result: data,
    metadata: publicMetadata,
    intentType: record?.intentType,
    toolCalls: record?.toolCalls,
    uiRequest: record?.uiRequest,
  }
}

/**
 * 将 Embed SSE 事件映射为公共事件（默认不暴露 supervisor.step / reasoning）。
 */
export function adaptEmbedEvent(
  eventName: string,
  data: unknown,
  extras: { sessionId?: string } = {},
): ConversationEventEnvelope | ConversationEventEnvelope[] | null {
  const record = asRecord(data)
  const sessionId = extras.sessionId
    || (record?.sessionId ? String(record.sessionId) : undefined)

  switch (eventName) {
    case 'message.delta': {
      const text = textFromDelta(data)
      if (!text) return null
      return createEvent('message.delta', { text }, { sessionId })
    }
    case 'ui.requested':
      return createEvent('ui.requested', {
        uiRequest: record?.uiRequest ?? data,
      }, { sessionId })
    case 'page.action.requested':
      return createEvent('page.action.requested', data, { sessionId })
    case 'message.completed': {
      if (!isCompletion(record)) return unconfirmedTurn(sessionId, 'EMBED_OUTCOME_UNCONFIRMED')
      const meta = asRecord(record.metadata) || {}
      const problem = completionProblem(record, meta)
      if (problem === 'unconfirmed') return unconfirmedTurn(sessionId, 'EMBED_OUTCOME_UNCONFIRMED')
      if (problem === 'failed') {
        return adaptEmbedEvent('error', { code: record.code || meta.code, message: record.message || record.answer }, { sessionId })
      }
      const answer = record?.answer != null ? String(record.answer) : undefined
      const uiRequest = record?.uiRequest
      const payload = completionPayload(record, data, sessionId, answer)
      if (uiRequest) {
        return [
          createEvent('ui.requested', { uiRequest }, { sessionId }),
          createEvent(isBlockingUiRequest(uiRequest) ? 'turn.waiting' : 'turn.completed', payload, { sessionId }),
        ]
      }
      return createEvent('turn.completed', payload, { sessionId })
    }
    case 'error': {
      const rawMessage = record?.message != null
        ? String(record.message)
        : (typeof data === 'string' ? data : 'Embed 对话失败')
      const message = rawMessage === '助手暂时无法完成请求，请稍后重试或联系管理员'
        ? '助手未能完成请求，请先核对业务记录，再决定是否重试。'
        : rawMessage
      return createEvent('turn.failed', {
        message, error: message, code: record?.code, retryable: record?.code === 'AGENT_INPUT_INVALID',
      }, { sessionId })
    }
    case 'turn.progress':
      return createEvent('turn.progress', record || {}, { sessionId })
    case 'supervisor.step':
    case 'reasoning.delta':
      return null
    default:
      return null
  }
}

export function* expandEmbedAdapted(
  adapted: ConversationEventEnvelope | ConversationEventEnvelope[] | null,
): Generator<ConversationEventEnvelope> {
  if (!adapted) return
  if (Array.isArray(adapted)) {
    for (const item of adapted) yield item
    return
  }
  yield adapted
}
