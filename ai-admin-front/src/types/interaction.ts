import type { UiFieldPayload } from '@/conversation/core/conversationTypes'

export type InteractionComponent = 'FORM' | 'TABLE' | 'DETAIL' | 'CARD' | 'REPORT' | 'CHOICE' | 'CONFIRM' | string

export interface UiRequestPayload {
  type: string
  component: InteractionComponent
  interactionId?: string
  traceId?: string
  title?: string
  ttlSeconds?: number
  fields?: UiFieldPayload[]
  prefilled?: Record<string, unknown>
  missing?: string[]
  summary?: Record<string, unknown>
  data?: unknown
  schema?: Record<string, unknown>
  actions?: Array<Record<string, unknown>>
  datasources?: Record<string, unknown>
  behavior?: Record<string, unknown>
  extension?: Record<string, unknown>
  message?: string
}
