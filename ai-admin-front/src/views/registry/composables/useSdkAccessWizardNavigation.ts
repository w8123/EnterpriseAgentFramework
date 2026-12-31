import type { ComputedRef, Ref } from 'vue'
import type { SdkAccessWizardStepKey } from './useSdkAccessWizardProgress'

export interface UseSdkAccessWizardNavigationDeps {
  activeStep: Ref<SdkAccessWizardStepKey>
  activeStepIndex: ComputedRef<number>
  steps: ComputedRef<Array<{ key: SdkAccessWizardStepKey }>>
}

export function useSdkAccessWizardNavigation(deps: UseSdkAccessWizardNavigationDeps) {
  function goPrev() {
    const nextIndex = Math.max(deps.activeStepIndex.value - 1, 0)
    deps.activeStep.value = deps.steps.value[nextIndex].key
  }

  function goNext() {
    const nextIndex = Math.min(deps.activeStepIndex.value + 1, deps.steps.value.length - 1)
    deps.activeStep.value = deps.steps.value[nextIndex].key
  }

  return {
    goPrev,
    goNext,
  }
}
