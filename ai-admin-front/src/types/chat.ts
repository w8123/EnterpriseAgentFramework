import type { UiRequestPayload } from './interaction'

/** 对话响应 */
export interface ChatResponse {
  answer: string
  sessionId?: string
  intentType?: string
  toolCalls?: string[]
  reasoningSteps?: string[]
  metadata?: Record<string, unknown>
  uiRequest?: UiRequestPayload
}
