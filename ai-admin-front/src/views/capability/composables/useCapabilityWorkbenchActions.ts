import { inject, provide, type InjectionKey, type Ref } from 'vue'

export interface HttpApiHeaderController {
  openAddApi: () => void
  openApiAuth: () => void
}

export interface CapabilityWorkbenchActions {
  refreshRevision: Readonly<Ref<number>>
  openChanges: (options?: { state?: 'PENDING' | 'PROCESSED'; search?: string }) => void
  registerHttpApiActions: (controller: HttpApiHeaderController) => () => void
}

const CAPABILITY_WORKBENCH_ACTIONS_KEY: InjectionKey<CapabilityWorkbenchActions> = Symbol('CapabilityWorkbenchActions')

export function provideCapabilityWorkbenchActions(actions: CapabilityWorkbenchActions) {
  provide(CAPABILITY_WORKBENCH_ACTIONS_KEY, actions)
  return actions
}

export function useCapabilityWorkbenchActions(): CapabilityWorkbenchActions | null {
  return inject(CAPABILITY_WORKBENCH_ACTIONS_KEY, null)
}
