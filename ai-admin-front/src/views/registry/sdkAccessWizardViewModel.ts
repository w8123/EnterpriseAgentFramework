import type { AiCodingExecutionStatus } from '@/types/aiCodingTask'

const repositoryDocsUrl = 'https://github.com/w8123/EnterpriseAgentFramework/blob/main'
export const integrationGuideUrl = `${repositoryDocsUrl}/docs/integration.md`
export const embedGuideUrl = `${repositoryDocsUrl}/docs/developer/embed-chat.md`

export const sdkGuideUrls = {
  java: `${repositoryDocsUrl}/sdks/java/reachai-spring-boot2-starter/README.md`,
  csharp: `${repositoryDocsUrl}/sdks/dotnet/README.md`,
  python: `${repositoryDocsUrl}/sdks/python/README.md`,
  node: `${repositoryDocsUrl}/sdks/node/README.md`,
  go: `${repositoryDocsUrl}/sdks/go/README.md`,
  php: `${repositoryDocsUrl}/sdks/php/README.md`,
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

// SDK registration can precede a question or acceptance, including optional embedding.
export function resolveSdkTaskEntry(status?: AiCodingExecutionStatus) {
  if (!status) return 'hidden'
  return status === 'COMPLETED' || status === 'FAILED' || status === 'CANCELLED' ? 'record' : 'active'
}

interface SdkAccessOverviewInput {
  loading: boolean
  sdkState: ProjectSdkAccessState
  businessConnectionState: SdkBusinessConnectionState
  hasActionableTask: boolean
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
    loading, sdkState, businessConnectionState, hasActionableTask,
    heartbeatReadFailed, taskAction, taskInterrupted, taskLoadFailed,
  } = input
  if (loading) return { title: '正在检查 SDK 接入状态', description: '', action: 'none' }

  if (sdkState === 'connected') {
    const service = heartbeatReadFailed
      ? { title: '业务服务状态暂不可用', description: '点「重新检查」重试读取实例心跳。' }
      : {
          connected: { title: '业务服务在线', description: '可在「项目详情」核对接入情况和实例心跳。' },
          disconnected: { title: '业务服务离线', description: '启动业务服务后，点「重新检查」确认心跳已恢复。' },
          unknown: { title: '在线状态暂不可用', description: '点「重新检查」获取最新的实例心跳。' },
        }[businessConnectionState]
    return { title: `SDK 已接通 · ${service.title}`, description: service.description, action: 'check' }
  }

  if (sdkState === 'unknown' || businessConnectionState === 'unknown' || heartbeatReadFailed) {
    return { title: 'SDK 接入状态待核对', description: '点「重新检查」获取平台验证和实例状态。', action: 'check' }
  }

  if (sdkState === 'incomplete' && businessConnectionState === 'disconnected') {
    return { title: 'SDK 接入待验证 · 业务服务离线', description: '先恢复业务服务，再核对注册配置和实例心跳。', action: 'check' }
  }

  const title = sdkState === 'unregistered' ? 'SDK 尚未注册' : 'SDK 接入待完成'
  const description = sdkState === 'unregistered'
    ? '平台尚未收到业务实例的注册记录。'
    : '请在「项目详情」核对注册配置和实例心跳。'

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
