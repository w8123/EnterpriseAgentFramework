import { isBlockingUiRequest } from '../normalizeUiRequest'

type Payload = Record<string, unknown>

export function asPayload(raw: unknown): Payload | null {
  return raw && typeof raw === 'object' && !Array.isArray(raw) ? raw as Payload : null
}

// Text is valid in delta frames. A completion frame must carry a structured result.
export function isCompletion(record: Payload | null): record is Payload {
  if (!record) return false
  if ('success' in record) {
    return typeof record.success === 'boolean'
      || (typeof record.success === 'string' && /^(true|false)$/i.test(record.success))
  }
  return typeof record.answer === 'string' || Boolean(asPayload(record.uiRequest)?.component)
    || asPayload(record.metadata)?.code === 'RUNTIME_GRAPH_CANCELLED'
}

export function matchesBlockingRequest(interactionId: unknown, request: Payload | null): request is Payload {
  return Boolean(request && typeof interactionId === 'string' && interactionId.trim()
    && interactionId === request.interactionId && typeof request.component === 'string'
    && request.component.trim() && isBlockingUiRequest(request))
}

/** Supervisor can end its stream with success=false while the same interaction remains suspended. */
function isSuspendedInteraction(meta: Payload, request: Payload): boolean {
  if (meta.code === 'AGENT_INPUT_REQUIRED') return request.type === 'AGENT_INPUT' && request.component === 'a2ui'
  if (meta.code === 'SUPERVISOR_CONFIRMATION_REQUIRED') {
    return request.type === 'CONFIRM_ACTION' && request.component === 'confirm'
      && /^spv_[a-f0-9]{32}$/i.test(String(request.interactionId))
  }
  if (meta.code !== 'RUNTIME_GRAPH_INTERACTION_WAITING' || !/^wfi_[a-f0-9]{32}$/i.test(String(request.interactionId))
    || asPayload(request.behavior)?.blocking !== true || asPayload(request.extension)?.interactionType !== request.type) return false
  return (request.type === 'COLLECT_INPUT' && request.component === 'form')
    || (request.type === 'REVIEW_EDIT' && request.component === 'form')
    || (request.type === 'USER_CHOICE' && ['choice', 'select', 'multi_select'].includes(String(request.component)))
    || (request.type === 'CONFIRM_ACTION' && (request.component === 'confirm' || request.component === 'approval_pending'))
}

export function completionProblem(record: Payload, meta: Payload): 'unconfirmed' | 'failed' | undefined {
  const pending = asPayload(record.uiRequest)
  const failed = String(record.success).toLowerCase() === 'false'
  if (meta.interactionPending === true) {
    if (!matchesBlockingRequest(meta.interactionId, pending)) return 'unconfirmed'
    if (failed && !isSuspendedInteraction(meta, pending)) return 'unconfirmed'
    return
  }
  if (failed) return 'failed'
}
