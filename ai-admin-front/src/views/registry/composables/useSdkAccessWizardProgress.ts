import { computed, type Ref } from 'vue'
import {
  CircleCheck,
  Warning,
} from '@element-plus/icons-vue'
import type { ProjectInstance } from '@/types/registry'
import type {
  ScanProject,
  SdkAccessCheckResponse,
} from '@/types/scanProject'
import type { SdkAccessLanguage } from './useSdkAccessWizardUiState'

export type SdkAccessWizardStepKey =
  | 'starter'
  | 'identity'
  | 'gateway'
  | 'backend-check'
  | 'frontend'

export interface SdkAccessWizardManualChecks {
  starter: boolean
  identity: boolean
  gateway: boolean
  connection: boolean
  frontend: boolean
}

const SDK_CHECK_KEYS = ['REGISTRY_CREDENTIAL', 'INSTANCE_HEARTBEAT']

export interface UseSdkAccessWizardProgressDeps {
  activeStep: Ref<SdkAccessWizardStepKey>
  project: Ref<ScanProject | null>
  instances: Ref<ProjectInstance[]>
  checkResult: Ref<SdkAccessCheckResponse | null>
  isSdkBackedProject: Readonly<Ref<boolean>>
  onlineInstanceCount: Readonly<Ref<number>>
  embedTokenPath: Ref<string>
  manualChecks: SdkAccessWizardManualChecks
}

export function instanceMatchesSdkLanguage(instance: ProjectInstance, language: SdkAccessLanguage) {
  if (!instance.metadataJson) return false
  try {
    const metadata: unknown = JSON.parse(instance.metadataJson)
    if (!metadata || typeof metadata !== 'object' || Array.isArray(metadata)) return false
    const declared = (metadata as Record<string, unknown>).sdkLanguage
    return typeof declared === 'string' && declared.toLowerCase() === language
  } catch {
    return false
  }
}

export function useSdkAccessWizardProgress(deps: UseSdkAccessWizardProgressDeps) {
  const manualSdkCheck = computed(() => {
    if (!deps.checkResult.value) return null
    const checks = deps.checkResult.value.checks.filter((item) => SDK_CHECK_KEYS.includes(item.key))
    const passed = SDK_CHECK_KEYS.every((key) => checks.some((item) => item.key === key && item.status === 'PASS'))
    const status = checks.some((item) => item.status === 'FAIL') ? 'FAIL' : passed ? 'PASS' : 'WARN'
    return { checks, status }
  })

  const canConfirmConnection = computed(() =>
    manualSdkCheck.value?.status === 'PASS' && deps.onlineInstanceCount.value > 0,
  )

  const steps = computed(() => {
    const starterRegistered = deps.instances.value.length > 0
    const checks = deps.manualChecks
    return [
      {
        key: 'starter' as const,
        title: '后端 SDK',
        desc: '安装对应技术栈的 SDK，配置项目和后端注册凭据。',
        done: starterRegistered || checks.starter,
      },
      {
        key: 'identity' as const,
        title: '接入业务身份',
        desc: '沿用业务系统登录，从可信登录态取得身份，并让业务方法使用原有权限校验。',
        done: checks.identity,
      },
      {
        key: 'gateway' as const,
        title: '网关路由',
        desc: '按业务系统的网络和认证架构配置签名回调、调用和页面对话路由。',
        done: checks.gateway,
      },
      {
        key: 'backend-check' as const,
        title: '启动与自检',
        desc: '启动服务，核对项目注册与当前技术栈的实例心跳。',
        done: starterRegistered && checks.connection && manualSdkCheck.value?.checks.some(
          item => item.key === 'REGISTRY_CREDENTIAL' && item.status === 'PASS',
        ) === true,
      },
      {
        key: 'frontend' as const,
        title: '嵌入对话框与页面桥',
        desc: '需要页面对话时，配置 Agent、安装 Embed Chat SDK 并挂载对话。',
        done: Boolean(deps.embedTokenPath.value.trim() && checks.frontend),
      },
    ].map((step, index) => ({
      ...step,
      index: index + 1,
      required: step.key === 'starter' || step.key === 'backend-check',
      status: step.key === 'starter' && starterRegistered ? '已注册'
        : step.done ? '已确认' : step.key === 'starter' || step.key === 'backend-check' ? '待处理' : '按需接入',
    }))
  })

  const activeStepIndex = computed(() => steps.value.findIndex((item) => item.key === deps.activeStep.value))

  const required = computed(() => steps.value.filter(step => step.required))
  const requiredStepCount = computed(() => required.value.length)
  const completedStepCount = computed(() => required.value.filter(step => step.done).length)

  const completedPercent = computed(() =>
    requiredStepCount.value ? Math.round((completedStepCount.value / requiredStepCount.value) * 100) : 0,
  )

  const backendChecks = computed(() => [
    {
      label: '项目类型',
      desc: deps.isSdkBackedProject.value ? 'SDK / 混合接入项目' : '当前不是 SDK 项目',
      status: deps.isSdkBackedProject.value ? 'pass' : 'fail',
      icon: deps.isSdkBackedProject.value ? CircleCheck : Warning,
    },
    {
      label: '服务端凭证',
      desc: deps.project.value?.registryCredentialConfigured ? '后端已保存对接凭证' : '需要先配置服务端对接凭证',
      status: deps.project.value?.registryCredentialConfigured ? 'pass' : 'fail',
      icon: deps.project.value?.registryCredentialConfigured ? CircleCheck : Warning,
    },
    {
      label: '实例心跳',
      desc: deps.onlineInstanceCount.value > 0 ? `${deps.onlineInstanceCount.value} 个在线实例` : '暂未检测到在线实例',
      status: deps.onlineInstanceCount.value > 0 ? 'pass' : 'warn',
      icon: deps.onlineInstanceCount.value > 0 ? CircleCheck : Warning,
    },
  ])

  return {
    steps,
    activeStepIndex,
    completedStepCount,
    completedPercent,
    backendChecks,
    manualSdkCheck,
    canConfirmConnection,
    requiredStepCount,
  }
}
