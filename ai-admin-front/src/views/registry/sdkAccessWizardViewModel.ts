import type { AiCodingTaskEvent } from '@/types/aiCodingTask'
import type { OnboardingCheckpointStage } from '@/api/projectOnboardingCheckpoint'
import type { ProjectInstance } from '@/types/registry'

const repositoryDocsUrl = 'https://github.com/w8123/EnterpriseAgentFramework/blob/main'
export const integrationGuideUrl = `${repositoryDocsUrl}/docs/integration.md`
export const embedGuideUrl = `${repositoryDocsUrl}/docs/developer/embed-chat.md`
export const sdkGuideUrls = {
  java: `${repositoryDocsUrl}/reachai-spring-boot2-starter/README.md`,
  csharp: `${repositoryDocsUrl}/reachai-dotnet/README.md`,
  python: `${repositoryDocsUrl}/reachai-python/README.md`,
  node: `${repositoryDocsUrl}/reachai-node/README.md`,
  go: `${repositoryDocsUrl}/reachai-go/README.md`,
  php: `${repositoryDocsUrl}/reachai-php/README.md`,
}

export type AiOnboardingStepStatus =
  | 'TODO'
  | 'RUNNING'
  | 'PASS'
  | 'WARN'
  | 'FAIL'
  | 'SKIPPED'

export type SdkBusinessConnectionState = 'unknown' | 'disconnected' | 'connected'

export type ProjectSdkAccessState = 'connected' | 'incomplete' | 'unregistered' | 'unknown'

type OfflineSdkActivity = AiCodingTaskEvent | { id: string; createdAt: string; title: string; message?: string }

const isoActivityDateTime = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:\d{2})?$/

function activityTimestamp(value: unknown): number {
  return typeof value === 'string' && isoActivityDateTime.test(value) ? Date.parse(value) : Number.NaN
}

export function buildOfflineSdkActivity(
  instance: Pick<ProjectInstance, 'instanceId' | 'lastHeartbeatAt'> | undefined,
  readiness: readonly { key: string; status: string; evidence?: unknown }[],
  taskEvents: readonly AiCodingTaskEvent[],
): OfflineSdkActivity[] {
  const activity: OfflineSdkActivity[] = [...taskEvents]
  if (instance?.lastHeartbeatAt) {
    activity.push({
      id: `instance:${instance.instanceId}`,
      createdAt: instance.lastHeartbeatAt,
      title: '最近实例记录',
      message: instance.instanceId,
    })
  }

  let callbackTimestamp = -Infinity
  let callbackAt: string | undefined
  for (const item of readiness) {
    if (item.key !== 'SDK_CALLBACK_READY' || item.status !== 'PASS' || !item.evidence || typeof item.evidence !== 'object') continue
    const { scope, timeKind, observedAt } = item.evidence as Record<string, unknown>
    if (scope !== 'PROJECT' || timeKind !== 'LAST_SUCCESSFUL_CALLBACK' || typeof observedAt !== 'string') continue
    const timestamp = activityTimestamp(observedAt)
    if (timestamp > callbackTimestamp) {
      callbackTimestamp = timestamp
      callbackAt = observedAt
    }
  }
  if (callbackAt) {
    activity.push({ id: 'sdk:callback', createdAt: callbackAt, title: '业务能力同步已验证' })
  }

  return activity
    .map(item => ({ item, timestamp: activityTimestamp(item.createdAt) }))
    .filter(({ timestamp }) => Number.isFinite(timestamp))
    .sort((left, right) => right.timestamp - left.timestamp)
    .slice(0, 3)
    .map(({ item }) => item)
}

interface SdkAccessWorkbenchPanelsInput {
  sdkState: ProjectSdkAccessState
  hasTask: boolean
  taskNeedsAttention: boolean
  businessConnectionState: SdkBusinessConnectionState
  hasInstanceRecord: boolean
  heartbeatReadFailed: boolean
  closedLoopStage?: OnboardingCheckpointStage | null
}

interface SdkAccessWorkbenchPanels {
  task: 'hidden' | 'expanded' | 'record'
  heartbeat: 'hidden' | 'online' | 'offline' | 'unavailable'
}

const ACTIVE_CLOSED_LOOP_STAGES = new Set<OnboardingCheckpointStage>([
  'CONNECTING',
  'SELECTING_MODULES',
  'RETROFITTING',
  'AWAITING_RISK_CONFIRM',
  'READY_TO_OPEN',
])

const FOCUSED_CLOSED_LOOP_STAGES = new Set<OnboardingCheckpointStage>([
  'CONNECTING',
  'SELECTING_MODULES',
  'RETROFITTING',
  'AWAITING_RISK_CONFIRM',
])

export function isClosedLoopInProgress(stage?: OnboardingCheckpointStage | null): boolean {
  return Boolean(stage && ACTIVE_CLOSED_LOOP_STAGES.has(stage))
}

export function resolveSdkAccessWorkbenchPanels(input: SdkAccessWorkbenchPanelsInput): SdkAccessWorkbenchPanels {
  const {
    sdkState, hasTask, taskNeedsAttention, businessConnectionState,
    hasInstanceRecord, heartbeatReadFailed, closedLoopStage,
  } = input
  const integrationNeedsWork = sdkState === 'incomplete' || sdkState === 'unregistered'
  const loopOwnsTaskProgress = isClosedLoopInProgress(closedLoopStage)
  const task = !hasTask
    ? 'hidden'
    : integrationNeedsWork && taskNeedsAttention && !loopOwnsTaskProgress
      ? 'expanded'
      : 'record'

  if (heartbeatReadFailed) return { task, heartbeat: 'unavailable' }
  if (!hasInstanceRecord && sdkState !== 'connected') return { task, heartbeat: 'hidden' }
  // 正在选模块或自动改造且服务在线时，顶部已展示连接状态，隐藏底部心跳卡减少干扰；若服务离线则立刻露出告警。
  if (closedLoopStage && FOCUSED_CLOSED_LOOP_STAGES.has(closedLoopStage) && businessConnectionState === 'connected') {
    return { task, heartbeat: 'hidden' }
  }

  const heartbeat = {
    connected: 'online',
    disconnected: 'offline',
    unknown: 'unavailable',
  } as const
  return { task, heartbeat: heartbeat[businessConnectionState] }
}

export function shouldShowSdkDiagnosticPanels(input: {
  loading: boolean
  sdkState: ProjectSdkAccessState
  panels: SdkAccessWorkbenchPanels
  closedLoopStage?: OnboardingCheckpointStage | null
}): boolean {
  const { loading, sdkState, panels, closedLoopStage } = input
  if (panels.task === 'expanded' || panels.heartbeat !== 'hidden') return true
  if (closedLoopStage === 'READY_TO_OPEN' || closedLoopStage === 'OPENED') return true
  if (closedLoopStage && FOCUSED_CLOSED_LOOP_STAGES.has(closedLoopStage)) return false
  if (sdkState === 'unregistered') return false
  if (loading) return false
  return true
}

interface SdkAccessOverviewInput {
  loading: boolean
  sdkState: ProjectSdkAccessState
  businessConnectionState: SdkBusinessConnectionState
  hasTask: boolean
  hasActionableTask?: boolean
  heartbeatReadFailed?: boolean
  taskAction: 'start' | 'detail' | 'question' | 'acceptance' | 'verify' | 'none'
  taskInterrupted: boolean
  taskLoadFailed: boolean
}

interface SdkAccessOverview {
  title: string
  description: string
  action: 'none' | 'check' | 'start' | 'resume' | 'task' | 'reload-task'
}

export function resolveSdkAccessOverview(input: SdkAccessOverviewInput): SdkAccessOverview {
  const {
    loading, sdkState, businessConnectionState, hasTask, hasActionableTask = hasTask,
    heartbeatReadFailed, taskAction, taskInterrupted, taskLoadFailed,
  } = input
  if (loading) return { title: '正在检查 SDK 接入状态', description: '', action: 'none' }

  if (sdkState === 'connected') {
    const service = heartbeatReadFailed
      ? { title: '业务服务状态暂不可用', description: '点「重新检查」重试读取实例心跳。' }
      : {
          connected: { title: '业务服务在线', description: '可以在下方核对平台检查和实例心跳。' },
          disconnected: { title: '业务服务离线', description: '启动业务服务后，点「重新检查」确认心跳已恢复。' },
          unknown: { title: '在线状态暂不可用', description: '点「重新检查」获取最新的实例心跳。' },
        }[businessConnectionState]
    return { title: `SDK 已接通 · ${service.title}`, description: service.description, action: 'check' }
  }

  if (sdkState === 'unknown' || businessConnectionState === 'unknown' || heartbeatReadFailed) {
    return { title: 'SDK 接入状态待核对', description: '点「重新检查」获取平台验证和实例状态。', action: 'check' }
  }

  if (sdkState === 'incomplete' && businessConnectionState === 'disconnected') {
    return { title: 'SDK 接入待验证 · 业务服务离线', description: '先恢复业务服务，再核对同步和注册配置。', action: 'check' }
  }

  const title = sdkState === 'unregistered' ? 'SDK 尚未注册' : 'SDK 接入待完成'
  const description = sdkState === 'unregistered'
    ? '平台尚未收到业务实例的注册记录。'
    : '请核对注册配置和签名同步，查看还有哪些接入项待处理。'

  if (sdkState === 'incomplete' && !hasActionableTask) return { title, description, action: 'check' }
  if (taskLoadFailed) return { title, description: '暂时读不到 AI 任务，重新加载后可查看进展。', action: 'reload-task' }
  if (!hasActionableTask) return { title, description, action: 'start' }
  if (taskAction === 'start') return { title, description, action: taskInterrupted ? 'resume' : 'start' }
  return { title, description, action: taskAction === 'none' ? 'check' : 'task' }
}

export function sdkAccessCheckStatusLabel(status: string): string {
  if (status === 'PASS') return '通过'
  if (status === 'WARN') return '需确认'
  if (status === 'PENDING') return '待验证'
  return '失败'
}

export function aiAccessStepStatusLabel(status: AiOnboardingStepStatus): string {
  if (status === 'PASS') return '已报告'
  if (status === 'WARN') return '需确认'
  if (status === 'FAIL') return '报告失败'
  if (status === 'RUNNING') return '进行中'
  if (status === 'SKIPPED') return '已声明跳过'
  return '待处理'
}
