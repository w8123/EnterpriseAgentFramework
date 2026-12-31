import { computed, type Ref } from 'vue'
import type ProjectTaskIcon from '../components/ProjectTaskIcon.vue'

export interface UseRegistryProjectWorkbenchDeps {
  isSdkBackedProject: Readonly<Ref<boolean>>
  canManageProjectMembers?: Readonly<Ref<boolean>>
  canWriteProject?: Readonly<Ref<boolean>>
  canReadAgents?: Readonly<Ref<boolean>>
  canReadWorkflows?: Readonly<Ref<boolean>>
  canViewCodeAgents?: Readonly<Ref<boolean>>
  goCapability: (path: string) => void
  goWorkflowList: () => void
  goBusinessResources: () => void
  canReadIndexes: Readonly<Ref<boolean>>
  goBizIndexes: () => void
  goSdkAccessWizard: () => void
  goCapabilityRetrofit?: () => void
  goProjectMembers?: () => void
  openAiCodingDialog?: () => void
  openCodeAgents?: () => void
}

interface ProjectTask {
  disabled?: boolean
  showChanges?: boolean
  title: string
  desc: string
  icon: InstanceType<typeof ProjectTaskIcon>['$props']['name']
  action: () => void
}

export function useRegistryProjectWorkbench(deps: UseRegistryProjectWorkbenchDeps) {
  const workbenchGroups = computed(() => {
    const access: ProjectTask[] = []
    if (deps.isSdkBackedProject.value) {
      access.push({ title: '项目接入工作台', desc: '配置 SDK、业务身份和对话框嵌入', icon: 'linkup', action: deps.goSdkAccessWizard })
    }
    if (deps.canWriteProject?.value && deps.openAiCodingDialog) {
      access.push({ title: 'AI Coding 接入', desc: '连接 Codex 等 AI 编程工具', icon: 'source', action: deps.openAiCodingDialog })
    }
    if (deps.goCapabilityRetrofit) {
      access.push({ title: 'AI 改造记录', desc: '查看历次改造方案和上报结果', icon: 'history', action: deps.goCapabilityRetrofit })
    }

    const resources: ProjectTask[] = [
      { title: '业务资源管理', desc: '接入和维护页面、业务能力与语义', icon: 'tiles', showChanges: true, action: deps.goBusinessResources },
    ]
    if (deps.canReadIndexes.value) {
      resources.push({ title: '业务数据索引', desc: '管理检索字段和同步状态', icon: 'index', action: deps.goBizIndexes })
    }
    if (deps.canManageProjectMembers?.value && deps.goProjectMembers) {
      resources.push({ title: '项目成员', desc: '管理成员角色和访问权限', icon: 'team', action: deps.goProjectMembers })
    }

    const agents = {
      title: 'Agent 管理', icon: 'bot',
      desc: deps.canReadAgents?.value ? '配置、调试和发布智能体' : '需要本项目的 Agent 读取权限',
      disabled: !deps.canReadAgents?.value,
      action: () => deps.goCapability('/agent'),
    } satisfies ProjectTask
    const workflows = {
      title: 'Workflow 编排', icon: 'flow',
      desc: deps.canReadWorkflows?.value ? '设计工作流并管理发布版本' : '需要本项目的 Workflow 读取权限',
      disabled: !deps.canReadWorkflows?.value,
      action: deps.goWorkflowList,
    } satisfies ProjectTask
    const publish: ProjectTask[] = [agents, workflows]
    if (deps.isSdkBackedProject.value && deps.canViewCodeAgents?.value && deps.openCodeAgents) {
      publish.push({ title: '代码 Agent 接入状态', desc: '核对代码登记和依赖状态', icon: 'source', action: deps.openCodeAgents })
    }
    return [
      { key: 'access', title: '接入与上报', items: access },
      { key: 'resources', title: '项目资源', items: resources, open: deps.goBusinessResources },
      { key: 'publish', title: '编排与发布', items: publish, agents, workflows },
    ] as const
  })
  return { workbenchGroups }
}
