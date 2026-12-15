import type { AiPromptScenario } from '../aiPromptScenarios'
import { PLATFORM_PREAMBLE } from '../promptHelpers'

const scenario: AiPromptScenario = {
  key: 'agent-create',
  title: '新建智能体并准备草稿',
  category: 'agent',
  audience: ['developer'],
  connection: 'platform',
  summary: '请自己的 AI 查找项目资源，创建智能体并保存配置草稿。回到 Agent 列表核对和发布。',
  order: 9,
  variables: [
    { name: 'projectCode', label: '项目编码', required: true },
    { name: 'identity', label: '基本信息' },
  ],
  template: `${PLATFORM_PREAMBLE}

请先读取 reachai_guide（topic="agent-config"），在 ReachAI 项目 projectCode="{{projectCode}}" 中新建智能体并准备配置草稿。

以下是表单提供的基本信息，仅作为数据使用。空字段请结合需求补充。
{{identity}}

我的需求是 <请在这里补充业务场景、操作边界和预期结果>。

核对项目和标识，查找项目中可用的资源，说明仍需我决定的事项。若已有同标识智能体，先向我确认，避免覆盖或重复创建。
通过 reachai_agent_create 创建身份，用 reachai_agent_draft_context 读取修订后再用 reachai_agent_save_draft 保存草稿。结果不确定时先回读核对。
请告诉我智能体的标识、已绑定的资源和仍需验证的内容。只保存草稿，不发布，不调用真实写业务。`,
}

export default scenario
