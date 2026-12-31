import type { InjectionKey, Ref } from 'vue'

/** Optional in-memory draft owned by the enclosing conversation page. Never persisted or sent on mount. */
export const conversationDraft: InjectionKey<Ref<string>> = Symbol('conversationDraft')
