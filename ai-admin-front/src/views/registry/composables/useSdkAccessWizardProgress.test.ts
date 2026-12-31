import { computed, ref } from 'vue'
import { describe, expect, it } from 'vitest'
import type { ProjectInstance } from '@/types/registry'
import type { ScanProject, SdkAccessCheckResponse } from '@/types/scanProject'
import { instanceMatchesSdkLanguage, useSdkAccessWizardProgress } from './useSdkAccessWizardProgress'
import { useSdkAccessWizardUiState, type SdkAccessLanguage } from './useSdkAccessWizardUiState'

function createProgress(language: SdkAccessLanguage = 'java') {
  const { activeStep, embedTokenPath, manualChecks } = useSdkAccessWizardUiState()
  const project = ref<ScanProject | null>({
    id: 27,
    name: 'Demo',
    projectCode: 'demo',
    projectKind: 'REGISTERED',
    registryCredentialConfigured: true,
  } as ScanProject)
  const instances = ref<ProjectInstance[]>([])
  const selectedInstances = computed(() => instances.value.filter((item) => instanceMatchesSdkLanguage(item, language)))
  const checkResult = ref<SdkAccessCheckResponse | null>(null)
  const progress = useSdkAccessWizardProgress({
    activeStep,
    project,
    instances: selectedInstances,
    checkResult,
    isSdkBackedProject: computed(() => true),
    onlineInstanceCount: computed(
      () => selectedInstances.value.filter((item) => item.status === 'ONLINE').length,
    ),
    embedTokenPath,
    manualChecks,
  })
  return { ...progress, instances, checkResult, manualChecks }
}

const javaInstance = { id: 1, projectId: 27, projectCode: 'demo', instanceId: 'x', status: 'ONLINE',
  metadataJson: JSON.stringify({ sdkLanguage: 'java' }) } as ProjectInstance

function projectCheck(callbackStatus: 'PASS' | 'WARN' = 'PASS'): SdkAccessCheckResponse {
  return {
    projectId: 27,
    projectCode: 'demo',
    overallStatus: 'WARN',
    readiness: [],
    checks: [
      { key: 'REGISTRY_CREDENTIAL', label: '注册凭据', status: 'PASS', message: 'credential present' },
      { key: 'INSTANCE_HEARTBEAT', label: '实例心跳', status: 'PASS', message: 'instance online' },
      { key: 'SDK_SYNC_CALLBACK', label: 'SDK 同步回调', status: callbackStatus, message: 'callback evidence' },
      { key: 'AI_CODING_ACCESS', label: 'AI Coding 接入', status: 'WARN', message: 'disabled' },
    ],
  }
}

describe('useSdkAccessWizardProgress', () => {
  it('requires an explicit SDK language in the heartbeat for every stack', () => {
    expect(instanceMatchesSdkLanguage(javaInstance, 'java')).toBe(true)
    for (const metadataJson of [undefined, '', '{}', '{invalid', '{"sdkLanguage":null}', '{"sdkLanguage":42}']) {
      expect(instanceMatchesSdkLanguage({ ...javaInstance, metadataJson }, 'java')).toBe(false)
    }
    for (const language of ['csharp', 'python', 'node', 'go', 'php'] as const) {
      const instance = { ...javaInstance, metadataJson: JSON.stringify({ sdkLanguage: language }) }
      expect(instanceMatchesSdkLanguage(javaInstance, language)).toBe(false)
      expect(instanceMatchesSdkLanguage(instance, language)).toBe(true)
      expect(instanceMatchesSdkLanguage(instance, 'java')).toBe(false)
    }
  })

  it.each(['csharp', 'python', 'node', 'go', 'php'] as const)(
    'requires a %s instance and an explicit connection check',
    (language) => {
      const progress = createProgress(language)
      progress.checkResult.value = projectCheck()
      progress.instances.value = [javaInstance]
      expect(progress.steps.value.find((step) => step.key === 'starter')?.done).toBe(false)
      expect(progress.canConfirmConnection.value).toBe(false)

      progress.instances.value.push({ ...javaInstance, metadataJson: JSON.stringify({ sdkLanguage: language }) })
      expect(progress.canConfirmConnection.value).toBe(true)
      expect(progress.steps.value.find((step) => step.key === 'backend-check')?.done).toBe(false)
      progress.manualChecks.connection = true
      expect(progress.steps.value.find((step) => step.key === 'backend-check')?.status).toBe('已确认')
    },
  )

  it('allows zero resources and ignores optional diagnostics, but requires verified credentials', () => {
    const progress = createProgress()
    progress.instances.value = [javaInstance]
    progress.checkResult.value = projectCheck('WARN')
    expect(progress.manualSdkCheck.value?.status).toBe('PASS')
    expect(progress.manualSdkCheck.value?.checks.map(item => item.key)).toEqual(['REGISTRY_CREDENTIAL', 'INSTANCE_HEARTBEAT'])
    expect(progress.canConfirmConnection.value).toBe(true)
    progress.manualChecks.connection = true
    expect(progress.completedPercent.value).toBe(100)
    progress.checkResult.value.checks[0]!.status = 'FAIL'
    expect(progress.canConfirmConnection.value).toBe(false)
    expect(progress.completedPercent.value).toBe(50)
  })

  it('does not treat a stored credential alone as proof that Starter is integrated', () => {
    const progress = createProgress()
    expect(progress.steps.value[0]).toMatchObject({ status: '待处理', done: false })
  })

  it('distinguishes platform registration from the remaining SDK implementation steps', () => {
    const progress = createProgress()
    progress.manualChecks.gateway = true
    progress.instances.value = [javaInstance]
    progress.checkResult.value = projectCheck()

    expect(progress.steps.value.map((step) => step.key)).toEqual([
      'starter', 'identity', 'gateway', 'backend-check', 'frontend',
    ])
    expect(progress.steps.value.find((step) => step.key === 'starter')?.status).toBe('已注册')
    expect(progress.steps.value.find((step) => step.key === 'gateway')?.status).toBe('已确认')
    expect(progress.completedStepCount.value).toBe(1)
  })

  it('preserves a previously checked registration when offline until the credential fails', () => {
    const progress = createProgress()
    progress.instances.value = [javaInstance]
    progress.checkResult.value = projectCheck()
    progress.manualChecks.connection = true

    progress.instances.value = [{ ...javaInstance, status: 'OFFLINE' }]
    const offlineCheck = projectCheck()
    offlineCheck.checks.find((item) => item.key === 'INSTANCE_HEARTBEAT')!.status = 'WARN'
    progress.checkResult.value = offlineCheck

    expect(progress.canConfirmConnection.value).toBe(false)
    expect(progress.backendChecks.value.find((item) => item.label === '实例心跳')?.status).toBe('warn')
    expect(progress.steps.value.find((step) => step.key === 'backend-check')?.done).toBe(true)

    progress.checkResult.value.checks[0]!.status = 'FAIL'
    expect(progress.steps.value.find((step) => step.key === 'backend-check')?.done).toBe(false)
  })
})
