import { reactive, ref } from 'vue'
import type { RegistrySdkLanguage } from '@/types/registry'
import type { SdkAccessWizardManualChecks, SdkAccessWizardStepKey } from './useSdkAccessWizardProgress'

export type SdkAccessMode = 'manual' | 'ai-coding'
export type SdkAccessLanguage = RegistrySdkLanguage

export const sdkAccessLanguageOptions = [
  { value: 'java', label: 'Java / Spring' },
  { value: 'csharp', label: 'C# / ASP.NET Core' },
  { value: 'python', label: 'Python / FastAPI' },
  { value: 'node', label: 'Node.js / Express' },
  { value: 'go', label: 'Go / net/http' },
  { value: 'php', label: 'PHP / Laravel / ThinkPHP' },
] as const satisfies ReadonlyArray<{ value: SdkAccessLanguage; label: string }>

export function useSdkAccessWizardUiState() {
  const accessMode = ref<SdkAccessMode>('ai-coding')
  const sdkLanguage = ref<SdkAccessLanguage>('java')
  const activeStep = ref<SdkAccessWizardStepKey>('starter')
  const gatewayBaseUrl = ref('')
  const embedTokenPath = ref('/reachai/embed/token')
  const defaultManualChecks: SdkAccessWizardManualChecks = {
    starter: false,
    capabilities: false,
    identity: false,
    gateway: false,
    sync: false,
    frontend: false,
  }
  const manualChecks = reactive({ ...defaultManualChecks })

  function resetManualChecks() {
    Object.assign(manualChecks, defaultManualChecks)
  }

  return {
    accessMode,
    sdkLanguage,
    activeStep,
    gatewayBaseUrl,
    embedTokenPath,
    manualChecks,
    resetManualChecks,
  }
}
