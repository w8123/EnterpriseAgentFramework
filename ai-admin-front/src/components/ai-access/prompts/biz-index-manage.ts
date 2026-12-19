import type { AiPromptScenario } from '../aiPromptScenarios'
import { PLATFORM_PREAMBLE } from '../promptHelpers'

const scenario: AiPromptScenario = {
  key: 'biz-index-manage',
  title: '查看与管理业务索引',
  category: 'knowledge',
  audience: ['developer', 'manager'],
  connection: 'platform',
  summary: '让 AI 查看业务索引定义与统计，按需新建空索引、重建向量或申请变更。',
  order: 20,
  variables: [],
  template: `${PLATFORM_PREAMBLE}

请先读取 reachai_guide（topic="biz-index-manage"），按指南核对目标、权限与实际影响。

任务：查看或管理业务索引
我的需求：<请在这里补充真实需求>`,
}

export default scenario
