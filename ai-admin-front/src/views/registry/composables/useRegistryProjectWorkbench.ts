import { computed, type Ref } from 'vue'
import {
  Collection,
  Grid,
  Key,
  MagicStick,
  Operation,
  Star,
  User,
} from '@element-plus/icons-vue'
import type { ScanProject } from '@/types/scanProject'

export interface UseRegistryProjectWorkbenchDeps {
  project: Ref<ScanProject | null>
  projectCode: Ref<string>
  isSdkBackedProject: Readonly<Ref<boolean>>
  goCapability: (path: string) => void
  goCapabilitySync?: () => void
  goCapabilitySources: () => void
  goWorkflowList: () => void
  goPageActionGovernance: () => void
  goPageAssistantWizard: () => void
  goSdkAccessWizard: () => void
  goCapabilityRetrofit?: () => void
  openResourceGrants?: () => void
}

export function useRegistryProjectWorkbench(deps: UseRegistryProjectWorkbenchDeps) {
  const workbenchGroups = computed(() => [
    {
      title: '接入与上报',
      items: [
        ...(deps.isSdkBackedProject.value
          ? [{
              title: '项目接入工作台',
              desc: '配置 SDK 和网关，声明并同步业务方法，接通登录态与页面对话后查看平台自检。',
              icon: Star,
              tone: 'green',
              disabled: !deps.project.value?.id,
              action: deps.goSdkAccessWizard,
            }]
          : []),
        {
          title: '业务页面工作台',
          desc: '从后端接口资产 + 前端页面动作生成 Workflow Studio 提案。',
          icon: Star,
          tone: 'violet',
          disabled: !deps.project.value?.id,
          action: deps.goPageAssistantWizard,
        },
        ...(deps.isSdkBackedProject.value && deps.goCapabilityRetrofit
          ? [{
              title: '用 AI 改造业务能力',
              desc: '写一句目标，让 Codex / Claude Code 扫描代码、列出候选能力给你勾选，改好后评审并发布给员工 AI 工具。',
              icon: MagicStick,
              tone: 'blue',
              disabled: !deps.project.value?.id,
              action: deps.goCapabilityRetrofit,
            }]
          : []),
      ],
    },
    {
      title: '项目资源',
      items: [
        {
          title: '业务能力',
          desc: '查找业务方法和 HTTP API，查看参数、试调用及使用位置。',
          icon: Grid,
          tone: 'blue',
          disabled: !deps.project.value?.id,
          action: deps.goCapabilitySources,
        },
        {
          title: '前端页面管理',
          desc: '管理业务页面、可执行动作、嵌入授权和会话审计。',
          icon: Collection,
          tone: 'orange',
          disabled: !deps.project.value,
          action: deps.goPageActionGovernance,
        },
        ...(deps.isSdkBackedProject.value && deps.openResourceGrants
          ? [{
              title: '项目资源授权',
              desc: '配置本项目业务代码（ReachAiClient）与代码 Agent/Workflow 可调用的模型别名、知识库别名与只读执行器。',
              icon: Key,
              tone: 'green',
              disabled: !deps.project.value?.id,
              action: deps.openResourceGrants,
            }]
          : []),
      ],
    },
    {
      title: '编排与发布',
      items: [
        {
          title: 'Agent管理',
          desc: '管理版本、发布状态、Trace、页面动作闭环和权限决策。',
          icon: User,
          tone: 'orange',
          disabled: !deps.project.value?.id,
          action: () => deps.goCapability('/agent'),
        },
        {
          title: 'Workflow 编排',
          desc: '查看并编辑本项目下的可执行 Workflow，进入 Studio、版本和发布链路。',
          icon: Operation,
          tone: 'blue',
          disabled: !deps.project.value?.projectCode && !deps.projectCode.value,
          action: deps.goWorkflowList,
        },
      ],
    },
  ])

  return {
    workbenchGroups,
  }
}
