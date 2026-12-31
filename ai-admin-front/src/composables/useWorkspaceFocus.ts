import { inject, onBeforeUnmount, provide, ref, type InjectionKey, type Ref } from 'vue'

const workspaceFocus: InjectionKey<Ref<boolean>> = Symbol('workspaceFocus')

/** The active workbench owns focus. Never change the user's saved sidebar preference. */
export function provideWorkspaceFocus() {
  const focused = ref(false)
  provide(workspaceFocus, focused)
  return focused
}

export function useWorkspaceFocus() {
  const focused = inject(workspaceFocus, () => ref(false), true)
  onBeforeUnmount(() => { focused.value = false })
  return focused
}
