import type { AiPromptScenario } from '../aiPromptScenarios'
import { PLATFORM_PREAMBLE } from '../promptHelpers'

const scenario: AiPromptScenario = {
  key: 'skill-manage',
  title: '管理与评审 Skill',
  category: 'agent',
  audience: ['developer', 'manager'],
  connection: 'platform',
  summary: '让 AI 查看或搜索 Skill、探查并导入 Skill 包，并协助提交版本评审或生命周期变更申请。',
  order: 20,
  variables: [],
  template: `${PLATFORM_PREAMBLE}

请先读取 reachai_guide（topic="skill-manage"），按指南核对目标、权限与实际影响。

任务：管理或评审 Skill
我的需求：<请在这里补充真实需求>`,
}

export default scenario
