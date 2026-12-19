import type { AiPromptScenario } from '../aiPromptScenarios'
import { PLATFORM_PREAMBLE } from '../promptHelpers'

const scenario: AiPromptScenario = {
  key: 'model-manage',
  title: '查看与配置模型资源',
  category: 'onboarding',
  audience: ['developer', 'admin'],
  connection: 'platform',
  summary: '让 AI 查看可用模型与提供商模板、测试模型连通性、核对模型目录状态，或申请模型配置变更。',
  order: 40,
  variables: [],
  template: `${PLATFORM_PREAMBLE}

请先读取 reachai_guide（topic="model-manage"），按指南核对目标、权限与实际影响。

任务：查看或配置模型资源
我的需求：<请在这里补充真实需求>`,
}

export default scenario
