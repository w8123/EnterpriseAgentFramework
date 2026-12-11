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
              desc: '按业务模块接入后端能力与前端页面，支持大项目分批增量接入、提交规则确认与一键开放。',
              icon: Star,
              tone: 'green',
              disabled: !deps.project.value?.id,
              action: deps.goSdkAccessWizard,
            }]
          : []),
        {
          title: '页面接入中心',
          desc: '按模块查看全部已接入与未接入页面，在线调试页面操作，或按需为单页编排专属工作流。',
          icon: Star,
          tone: 'violet',
          disabled: !deps.project.value?.id,
          action: deps.goPageAssistantWizard,
        },
        ...(deps.goCapabilityRetrofit
          ? [{
              title: 'AI 改造记录',
              desc: '查看 WorkBuddy、Codex 等 AI 工具汇报的历次改造方案与排除边界，实时核对能力契约并衔接上线。',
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
