import type { AiPromptScenario } from '../aiPromptScenarios'
import { PLATFORM_PREAMBLE } from '../promptHelpers'

const scenario: AiPromptScenario = {
  key: 'automation-manage',
  title: '管理自动化任务',
  category: 'workflow',
  audience: ['developer', 'manager'],
  connection: 'platform',
  summary: '让 AI 检查自动化调度就绪状态、查看任务配置与运行记录，并按需暂停、立即运行或申请变更。',
  order: 30,
  variables: [{ name: 'projectCode', label: '项目编码' }],
  template: `${PLATFORM_PREAMBLE}

请先读取 reachai_integration_guide（topic="platform-basics"，projectCode="{{projectCode}}"）提供的通用规则，再按当前账号可用工具完成本次任务。

可用工具：
- 只读查看与就绪检查：reachai_automations_list、reachai_automation_readiness、reachai_automation_get、reachai_automation_occurrences
- 操作与变更申请（需要审核的变更仅提交申请，由我在「待办与审核」批准）：reachai_automation_request_change、reachai_automation_pause、reachai_automation_run_now

任务：查看或管理自动化任务
上下文：projectCode="{{projectCode}}"
我的需求：<请在这里补充真实需求>`,
}

export default scenario
