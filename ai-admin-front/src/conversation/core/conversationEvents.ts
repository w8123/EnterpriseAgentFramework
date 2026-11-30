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
