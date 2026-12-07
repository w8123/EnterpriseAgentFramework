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

请先读取 reachai_integration_guide（topic="platform-basics"）提供的通用规则，再按当前账号可用工具完成本次任务。

可用工具：
- 只读查看与统计：reachai_business_indexes_list、reachai_business_index_get、reachai_business_index_stats
- 索引创建、重建与变更申请（需要审核的变更仅提交申请，由我在「待办与审核」批准）：reachai_business_index_create、reachai_business_index_rebuild、reachai_business_index_request_change

任务：查看或管理业务索引
我的需求：<请在这里补充真实需求>`,
}

export default scenario
