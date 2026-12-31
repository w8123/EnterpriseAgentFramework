import type { AiPromptScenario } from '../aiPromptScenarios'
import { PROJECT_CONNECTION_GUIDANCE } from '../promptHelpers'

const scenario: AiPromptScenario = {
  key: 'project-workbench-onboarding',
  title: '接入业务系统（项目接入工作台）',
  summary: '接续本项目的 SDK、身份和可选对话框接入，核实平台验证结果。',
  requiresProjectCode: true,
  variables: [
    { name: 'projectCode', label: '项目编码', required: true },
    { name: 'embedChat', label: '嵌入对话框', defaultValue: 'false' },
  ],
  template: `请在当前仓库协助完成 ReachAI 项目 projectCode="{{projectCode}}" 的系统基础接入（先读取 reachai_guide（topic="project-workbench-onboarding"，projectCode="{{projectCode}}"）提供的操作指引）。

请用原连接核对本项目已有的接入进度。新建任务时使用布尔参数 embedChat={{embedChat}}，续接时保留原任务的嵌入选项。
${PROJECT_CONNECTION_GUIDANCE}
我的需求：<请在这里补充真实需求>`,
}

export default scenario
