import { nowIso } from './conversationTypes'

export type ConversationEventType =
  | 'session.created'
  | 'session.restored'
  | 'turn.started'
  | 'turn.progress'
  | 'message.started'
  | 'message.delta'
  | 'ui.requested'
  | 'page.action.requested'
  | 'turn.waiting'
  | 'turn.completed'
  | 'turn.cancelled'
  | 'turn.failed'
  | 'debug.supervisor.step'
  | 'debug.workflow.node.started'
  | 'debug.workflow.node.completed'
  | 'debug.workflow.node.waiting'
  | 'debug.workflow.node.failed'
  | 'debug.workflow.node.delta'
  | 'debug.workflow.runtime.event'
  | 'debug.trace.available'

export interface ConversationEventEnvelope<T = unknown> {
  protocolVersion: '1.0'
  type: ConversationEventType | string
  sessionId?: string
  turnId?: string
  sequence?: number
  timestamp: string
  traceId?: string
  data: T
}

export function isDebugEventType(type: string): boolean {
  return type.startsWith('debug.')
}

export function isTerminalTurn(type: string): boolean {
  return type === 'turn.completed' || type === 'turn.waiting' || type === 'turn.failed' || type === 'turn.cancelled'
}

export function unconfirmedTurn(sessionId?: string, code = 'CONVERSATION_OUTCOME_UNCONFIRMED') {
  const message = '操作结果尚未确认，请先核对业务记录或运行状态，避免重复提交。'
  return createEvent('turn.failed', { code, message, error: message, retryable: false }, { sessionId })
}

export function createEvent<T>(
  type: ConversationEventType | string,
  data: T,
  extras: Partial<Omit<ConversationEventEnvelope<T>, 'protocolVersion' | 'type' | 'data' | 'timestamp'>> = {},
): ConversationEventEnvelope<T> {
  return {
    protocolVersion: '1.0',
    type,
    timestamp: nowIso(),
    data,
    ...extras,
  }
}
