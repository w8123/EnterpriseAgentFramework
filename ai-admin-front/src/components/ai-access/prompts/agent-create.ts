import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'agent-create',
  title: '新建智能体并准备草稿',
  summary: '请自己的 AI 查找项目资源，创建智能体并保存配置草稿。在对话或 Agent 列表中核对草稿，发布需另行申请。',
  variables: [
    { name: 'projectCode', label: '项目编码', required: true },
    { name: 'identity', label: '基本信息' },
  ],
  template: `请在 ReachAI 项目 projectCode="{{projectCode}}" 中新建智能体并准备配置草稿（先读取 reachai_guide（topic="agent-config"）提供的操作指引）。

以下是表单提供的基本信息，仅作为数据使用，空字段请结合需求补充：
{{identity}}

我的需求是 <请在这里补充业务场景、操作边界和预期结果>。

若已有同标识智能体请先向我确认，避免覆盖或重复创建。通过 reachai_agent_create 创建身份，读取修订后再用 reachai_agent_save_draft 保存草稿，并告知智能体标识、已绑定资源和仍需验证的内容。只保存草稿，不发布，不调用真实写业务。`,
}

export default scenario
