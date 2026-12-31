import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'mcp-publication',
  title: '用一句话开放能力给员工 AI',
  variables: [{ name: 'projectCode', label: '项目编码', defaultValue: 'orders' }],
  examples: [
    {
      title: '新建项目 MCP 发布草稿',
      description: '帮我为项目 {{projectCode}} 新建一个 MCP 发布草稿，挑出只读查询能力并做发布前检查。',
    },
    {
      title: '查看已向员工开放的工具范围',
      description: '帮我查看现有的 MCP 发布服务，检查员工在自己的 Codex 或 Claude Code 里能用到哪些工具。',
    },
    {
      title: '增补条目并申请上线',
      description: '帮我往现有 MCP 服务草稿里加入库存查询 Workflow，做完预检后提交发布申请。',
    },
  ],
}

export default scenario
