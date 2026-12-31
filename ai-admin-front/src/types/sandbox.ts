export type SandboxWorkerStatus = 'UP' | 'DOWN' | 'UNKNOWN'

export type SandboxComponentKind = 'language' | 'python' | 'node' | 'system'

export type SandboxTaskState = 'RUNNING' | 'QUEUED' | 'SUCCESS' | 'FAILED' | 'TIMEOUT'

export interface SandboxPolicy {
  limit: number
  queue: boolean
  wait: number
  calls: number
}

export interface SandboxEnvironment {
  id: string
  name: string
  worker: string
  version: number
  max: number
  /** 单次脚本执行超时（秒） */
  timeout: number
  /** 脚本输出上限（KB） */
  out: number
  /** 允许语言（小写 python / node / shell） */
  lang: string[]
  /** 精确匹配的 Skill 标识（publisher/name），默认环境或未绑定为空数组 */
  skills: string[]
  /** 依赖组件 ID（小写） */
  required: string[]
  /** OpenSandbox 模式下可选的环境级容器镜像 URI（留空则使用所选预置模板镜像） */
  image?: string
  /** OpenSandbox 模式下最近一次校验通过的生效镜像标识 */
  verifiedImage?: string
  /** OpenSandbox 模式下最近一次校验通过的可用组件 ID 清单 */
  verifiedComponents?: string[]
}

export interface SandboxComponent {
  id: string
  name: string
  kind: SandboxComponentKind
  version: string
  available: boolean
  description: string
}

export interface SandboxWorker {
  id: string
  status: SandboxWorkerStatus
  message?: string
  profile?: string
  activeExecutions?: number
  maxConcurrency?: number
  maxTimeoutMs?: number
  maxOutputBytes?: number
  allowedRuntimes?: string[]
  components?: SandboxComponent[]
  imageVerified?: boolean
  /** OpenSandbox 模式下预置模板绑定的容器镜像 URI */
  image?: string
}

export interface SandboxTask {
  id: string
  envId: string
  version: number
  name: string
  user: string
  source: string
  file: string
  /** epoch 毫秒 */
  startedAt: number
  durationMs: number
  state: SandboxTaskState
  errorCode?: string
}

export interface SandboxChange {
  /** epoch 毫秒 */
  at: number
  actor: string
  actorName?: string
  message: string
}

export interface SandboxHourlyMetric {
  hourEpochMs: number
  total: number
  settled: number
  success: number
  totalDurationMs: number
}

export interface SandboxCheckItem {
  name: string
  ok: boolean
  message: string
}

export interface SandboxImageInspection {
  worker: string
  image: string
  components: SandboxComponent[]
  expiresAt: number
}

export interface SandboxOverview {
  imageInspections?: SandboxImageInspection[]
  hourlyMetrics?: SandboxHourlyMetric[]
  backend: string
  workflowMode: string
  officeStorage: string
  revision: number
  policy: SandboxPolicy
  environments: SandboxEnvironment[]
  workers: SandboxWorker[]
  tasks: SandboxTask[]
  changes: SandboxChange[]
  checks: SandboxCheckItem[]
  /** OpenSandbox 模式下部署允许的镜像仓库前缀白名单 */
  allowedImagePrefixes?: string[]
}

export interface SandboxPolicyUpdatePayload {
  revision: number
  policy: SandboxPolicy
}

export interface SandboxEnvironmentSavePayload {
  revision: number
  environment: SandboxEnvironment
}

export interface SandboxBuildManifest {
  schema: 'reachai.sandbox.v1'
  components: string[]
}

export interface SandboxOptionEnvironment {
  id: string
  name: string
  version: number
  lang: string[]
  /** 已安装组件 ID（小写） */
  components: string[]
  /** 精确匹配的 Skill（publisher/name） */
  skills: string[]
  ready: boolean
  /** Worker 是否支持动态代码执行 */
  dynamicCode?: boolean
}

export interface SandboxOptions {
  environments: SandboxOptionEnvironment[]
  canSelect: boolean
  canApprove: boolean
  canGenerate: boolean
}
