import { controlRequest, modelRequest } from '@/api/request'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'
import type { McpEmployeeConnectionPage, McpPublicationState } from '@/types/mcp'
import type { ModelInstance } from '@/types/model'
import type { ScanProject } from '@/types/scanProject'
import { getBusinessResources } from '@/api/projectBusinessResources'
import { isSdkBackedProjectKind } from '@/views/registry/registryProjectDetailViewModel'

export type SetupRoute = 'full' | 'tools' | 'embed'
type EmployeePublication = {
  found: boolean
  projectId: number | null
  projectCode: string | null
  publicationName?: string | null
  publicationState: McpPublicationState | null
  enabled: boolean
  toolCount: number
  hiddenToolCount: number
}
export type GettingStartedStepKey = 'model' | 'system' | 'resources' | 'publish' | 'employee'

/** done=已完成，next=建议现在做，todo=还没做，unknown=当前账号看不到这项数据。 */
export type GettingStartedStepState = 'done' | 'next' | 'todo' | 'unknown'

export interface GettingStartedFacts {
  /** null 表示读取失败或没有权限。 */
  models: ModelInstance[] | null
  projects: ScanProject[] | null
  project: ScanProject | null
  accepted: number | null
  publication: EmployeePublication | null
  activeEmployeeConnections: number | null
}

export interface GettingStartedStep {
  key: GettingStartedStepKey
  order: number
  title: string
  description: string
  state: GettingStartedStepState
  /** 已完成时的一句话摘要，例如「已有 2 个可用模型：DeepSeek…」。 */
  summary: string
  actionLabel: string
  actionPath: string
}

export interface GettingStartedProgress {
  steps: GettingStartedStep[]
  doneCount: number
  total: number
  allDone: boolean
  nextStep: GettingStartedStep | null
}

const STEP_COPY: Record<GettingStartedStepKey, Omit<GettingStartedStep, 'state' | 'summary' | 'order'>> = {
  model: {
    key: 'model',
    title: '连接一个大模型',
    description: '填入 DeepSeek、通义千问、OpenAI 等厂商的 API Key，AI 助手才能思考和回答。',
    actionLabel: '去连接模型',
    actionPath: '/model/instances',
  },
  system: {
    key: 'system',
    title: '登记业务系统',
    description: '创建项目后，在业务服务中安装 SDK 并完成注册。仅通过 HTTP API 接入时，可以直接创建 OpenAPI 项目。',
    actionLabel: '去接入系统',
    actionPath: '/registry/projects',
  },
  resources: {
    key: 'resources',
    title: '接入业务资源',
    description: '在「业务资源管理」中接入页面、业务能力和语义。向员工工具开放前，至少接纳一项可用的业务方法或 HTTP API。',
    actionLabel: '打开业务资源管理',
    actionPath: '/registry/projects',
  },
  publish: {
    key: 'publish',
    title: '把业务能力开放给 AI 工具',
    description: '挑选允许员工使用的能力，发布工具集，再为当前系统开启「员工可用」。',
    actionLabel: '去发布工具集',
    actionPath: '/mcp-hub/publications',
  },
  employee: {
    key: 'employee',
    title: '让员工连接自己的 AI 工具',
    description: '员工从业务系统的助手打开个人页，为当前系统生成连接，在自己的 AI 工具中试一次只读查询。',
    actionLabel: '查看员工连接',
    actionPath: '/mcp-hub/employee-connections',
  },
}

const ORDER: Record<SetupRoute, GettingStartedStepKey[]> = {
  full: ['model', 'system', 'resources', 'publish', 'employee'],
  tools: ['system', 'resources', 'publish', 'employee'],
  embed: ['model', 'system', 'employee'],
}

function namesPreview(names: string[], limit = 2): string {
  const shown = names.slice(0, limit).join('、')
  return names.length > limit ? `${shown} 等` : shown
}

function hasSdk(project: ScanProject) {
  return !!project.sdkRegistrationStatus || isSdkBackedProjectKind(project.projectKind || '')
}

function stepFacts(key: GettingStartedStepKey, facts: GettingStartedFacts, route: SetupRoute): { done: boolean | null; summary: string } {
  switch (key) {
    case 'model': {
      if (!facts.models) return { done: null, summary: '' }
      const usable = normalizeActiveModelInstances(facts.models, 'LLM')
      return {
        done: usable.length > 0,
        summary: usable.length ? `已有 ${usable.length} 个可用模型：${namesPreview(usable.map((item) => item.name))}` : '',
      }
    }
    case 'system': {
      if (!facts.projects) return { done: null, summary: '' }
      const project = facts.project
      if (!project || project.sdkRegistrationStatus === 'PENDING') return { done: false, summary: '' }
      if (hasSdk(project)) {
        const registered = project.sdkRegistrationStatus === 'REGISTERED'
        return registered ? { done: true, summary: `${project.name} 的 SDK 已注册` } : { done: null, summary: '' }
      }
      if (route === 'embed') return { done: false, summary: '' }
      if (project.projectKind !== 'SCAN') return { done: null, summary: '' }
      return { done: true, summary: `${project.name} 已建立 HTTP 项目` }
    }
    case 'resources': {
      if (!facts.projects) return { done: null, summary: '' }
      const project = facts.project
      if (!project) return { done: false, summary: '' }
      if (facts.accepted == null) return { done: null, summary: '' }
      return { done: facts.accepted > 0, summary: facts.accepted ? `${project.name} 已接纳 ${facts.accepted} 项能力` : '' }
    }
    case 'publish': {
      if (!facts.project) return { done: facts.projects ? false : null, summary: '' }
      const pub = facts.publication
      if (!pub || pub.projectCode !== facts.project.projectCode ||
        (pub.projectId != null && pub.projectId !== facts.project.id)) return { done: null, summary: '' }
      if (!Number.isSafeInteger(pub.toolCount) || !Number.isSafeInteger(pub.hiddenToolCount)
        || pub.hiddenToolCount < 0 || pub.hiddenToolCount > pub.toolCount) return { done: null, summary: '' }
      const visible = pub.toolCount - pub.hiddenToolCount
      const ready = pub.found && pub.enabled && pub.publicationState === 'PUBLISHED' && visible > 0
      return { done: ready, summary: ready ? `${pub.publicationName || '员工工具集'} 已开放 ${visible} 项能力` : '' }
    }
    case 'employee': {
      if (!facts.project) return { done: facts.projects ? false : null, summary: '' }
      if (facts.activeEmployeeConnections === null) return { done: null, summary: '' }
      return {
        done: facts.activeEmployeeConnections > 0,
        summary: facts.activeEmployeeConnections > 0 ? `${facts.activeEmployeeConnections} 个有效员工连接` : '',
      }
    }
  }
}

export function buildGettingStartedProgress(facts: GettingStartedFacts, route: SetupRoute = 'full'): GettingStartedProgress {
  let nextAssigned = false
  const steps = ORDER[route].map((key, index) => {
    const embed = route === 'embed' && key === 'employee'
    const { done, summary } = embed ? { done: false, summary: '' } : stepFacts(key, facts, route)
    const copy = { ...STEP_COPY[key] }
    if (key === 'employee' && !embed && facts.project?.projectCode) {
      copy.actionPath += '?projectCode=' + encodeURIComponent(facts.project.projectCode)
    }
    if (embed) Object.assign(copy, {
      title: '配置并验证页面助手', actionPath: '/agent', actionLabel: '前往 Agent 配置嵌入',
      description: '打开已发布的 Agent，在「嵌入」核对宿主和来源域。在「项目接入工作台」接入对话框，用业务账号验证登录、对话和退出。这一步需要人工确认。',
    })
    if (key === 'system' && route === 'embed') {
      copy.description = '请选择已接入 SDK 的业务系统，或创建项目并在业务服务中安装 SDK，完成首次注册。'
    }
    const project = facts.project
    if (project?.projectCode && project.sdkRegistrationStatus !== 'PENDING') {
      const path = '/registry/projects/' + encodeURIComponent(project.projectCode)
      if (key === 'system' && hasSdk(project)) {
        copy.actionLabel = '查看项目接入工作台'
        copy.actionPath = path + '/sdk-access'
      }
      if (key === 'resources') copy.actionPath = path + '/resources'
    }
    let state: GettingStartedStepState
    if (done === null) {
      state = 'unknown'
      if (key === 'system' || key === 'resources' || key === 'publish') nextAssigned = true
    } else if (done) state = 'done'
    else if (!nextAssigned) {
      state = 'next'
      nextAssigned = true
    } else state = 'todo'
    return { ...copy, order: index + 1, state, summary }
  })
  const doneCount = steps.filter((step) => step.state === 'done').length
  return {
    steps,
    doneCount,
    total: steps.length,
    allDone: doneCount === steps.length,
    nextStep: steps.find((step) => step.state === 'next') ?? null,
  }
}

function listPayload<T>(payload: unknown): T[] | null {
  return Array.isArray(payload) ? payload : null
}

async function settle<T>(load: () => Promise<T>): Promise<T | null> {
  try {
    return await load()
  } catch {
    return null
  }
}

// Resolve the project before reading its publication and connections. Never combine global totals.
export async function loadGettingStartedFacts(selected = '', route: SetupRoute = 'full'): Promise<GettingStartedFacts> {
  const quiet = { errorFeedback: 'local' as const }
  const [models, projects] = await Promise.all([
    route === 'tools' ? null : settle(async () => listPayload<ModelInstance>((await modelRequest.get('/instances', quiet)).data)),
    settle(async () => listPayload<ScanProject>((await controlRequest.get('/api/scan-projects', quiet)).data)),
  ])
  const project = projects?.find(p => p.projectCode && p.projectCode === selected)
    ?? (selected ? null : projects?.find(p => !!p.projectCode)) ?? null
  const code = project?.projectCode
  if (!project || !code || route === 'embed') return { models, projects, project, accepted: null, publication: null, activeEmployeeConnections: null }
  const [accepted, publication, activeEmployeeConnections] = await Promise.all([
    settle(async () => {
      const { data } = await getBusinessResources(code)
      if (data.projectCode !== code || data.projectId !== project.id) return null
      return data.resources.filter(row => row.status === 'ACCEPTED' && (row.subjectType === 'HTTP_API' ||
        (row.subjectType === 'BUSINESS_METHOD' && project.sdkRegistrationStatus !== 'PENDING'
          && row.methodEnabled && row.sourceAvailability === 'READY'))).length
    }),
    settle(async () => (await controlRequest.get<EmployeePublication>(
      '/api/mcp/employee-access/by-project', { ...quiet, params: { projectCode: code } })).data),
    settle(async () => {
      const page = (await controlRequest.get<McpEmployeeConnectionPage>('/api/mcp/employee-connections', {
        ...quiet, params: { projectCode: code, state: 'ACTIVE', limit: 1 },
      })).data
      if (!Number.isSafeInteger(page?.total) || page.total < 0) return null
      if (page.total && (page.items[0]?.state !== 'ACTIVE' || !page.items[0].systems.some(s => s.projectCode === code))) return null
      return page.total
    }),
  ])
  return { models, projects, project, accepted, publication, activeEmployeeConnections }
}

export type SystemCheckStatus = 'OK' | 'WARN' | 'ERROR' | 'OFF'

export interface SystemCheckItem {
  key: string
  database?: {
    currentVersion: string | null
    targetVersion: string
    pending: string[]
    history: { version: string; kind: 'BASELINE' | 'UPGRADE'; appliedAt: string }[]
  }
  group: 'services' | 'security' | 'optional' | string
  title: string
  status: SystemCheckStatus
  detail: string
  fix?: string
  link?: string
}

export interface SystemCheckReport {
  checkedAt: string
  summary: Record<SystemCheckStatus, number>
  items: SystemCheckItem[]
}

export function getSystemCheck() {
  return controlRequest.get<SystemCheckReport>('/api/platform/system-check', { errorFeedback: 'local' })
}

export const SYSTEM_CHECK_GROUPS: { key: string; title: string }[] = [
  { key: 'services', title: '服务' },
  { key: 'security', title: '安全' },
  { key: 'optional', title: '可选组件' },
]
