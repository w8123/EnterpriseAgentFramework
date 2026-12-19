import type { AiPromptScenario } from '../aiPromptScenarios'
import { PLATFORM_PREAMBLE } from '../promptHelpers'

const scenario: AiPromptScenario = {
  key: 'api-market-integrate',
  title: '从 API 市场选择并接入接口',
  category: 'api',
  audience: ['developer'],
  connection: 'platform',
  summary: '让 AI 浏览 API 市场目录与详情、查看项目已接入的外部接口，并按需求选择接入。',
  order: 40,
  variables: [{ name: 'projectCode', label: '项目编码' }],
  template: `${PLATFORM_PREAMBLE}

请先读取 reachai_guide（topic="api-market-integrate"，projectCode="{{projectCode}}"），按指南核对目标、权限与实际影响。

任务：从 API 市场选择并接入外部接口
上下文：projectCode="{{projectCode}}"
我的需求：<请在这里补充真实需求>`,
}

export default scenario
