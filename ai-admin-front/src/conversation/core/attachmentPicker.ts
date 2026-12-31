import type { InjectionKey } from 'vue'

/** Local-only affordance. The request never supplies an upload URL, a file reference or a callback. */
export const ATTACHMENT_PICKER: InjectionKey<{
  current: (interactionId: string) => boolean
  open: (interactionId: string) => void
}> = Symbol('reachai-attachment-picker')
