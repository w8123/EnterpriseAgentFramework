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

请先读取 reachai_integration_guide（topic="platform-basics"）提供的通用规则，再按当前账号可用工具完成本次任务。

可用工具：
- 模型与模板查看：reachai_models_list、reachai_model_get、reachai_model_templates_list、reachai_model_catalog_status
- 连通性测试与变更申请（变更仅提交申请，由我在「待办与审核」批准）：reachai_model_test、reachai_model_request_change

任务：查看或配置模型资源
我的需求：<请在这里补充真实需求>`,
}

export default scenario
