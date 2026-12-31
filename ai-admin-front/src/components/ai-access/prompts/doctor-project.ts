import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'doctor-project',
  title: '用一句话体检项目接入状态',
  variables: [{ name: 'projectCode', label: '项目编码', defaultValue: 'orders' }],
  examples: [
    {
      title: '全面检查 SDK 与模型就绪情况',
      description: '帮我体检项目 {{projectCode}} 的接入情况，检查 SDK 实例心跳、嵌入白名单和可用模型。',
    },
    {
      title: '排查页面对话框无法打开',
      description: '项目 {{projectCode}} 的页面助手打不开，帮我排查嵌入接入策略和实例在线状态。',
    },
    {
      title: '列出待补齐的配置与修复步骤',
      description: '帮我检查项目 {{projectCode}} 还有哪些接入项没就绪，列出问题原因和修复步骤。',
    },
  ],
}

export default scenario
