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

请先读取 reachai_integration_guide（topic="platform-basics"）提供的通用规则，再按当前账号可用工具完成本次任务。

可用工具：
- 查询与市场搜索：reachai_skills_list、reachai_skill_get、reachai_skill_market_search
- Skill 包探查与导入：reachai_skill_package_discover、reachai_skill_package_import
- 评审与生命周期变更申请（仅提交申请，由我在「待办与审核」批准）：reachai_skill_version_request_review、reachai_skill_version_request_lifecycle

任务：管理或评审 Skill
我的需求：<请在这里补充真实需求>`,
}

export default scenario
