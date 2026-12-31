import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'agent-config',
  title: '用一句话创建或调整智能体',
  variables: [{ name: 'agentId', label: '智能体', defaultValue: '订单助手' }],
  examples: [
    {
      title: '修改现有智能体草稿',
      description: '帮我查看智能体「{{agentId}}」的当前草稿配置，补充知识库和业务工具后保存草稿。',
    },
    {
      title: '新建业务智能体草稿',
      description: '帮我在项目里新建一个售后分析智能体，挂载退换货查询能力，只保存草稿不发布。',
    },
    {
      title: '核对配置并申请发布',
      description: '帮我检查智能体「{{agentId}}」的草稿配置与关联 Workflow 版本，确认无误后申请发布。',
    },
  ],
}

export default scenario
