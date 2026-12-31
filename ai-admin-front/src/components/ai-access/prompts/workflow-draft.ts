import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'workflow-draft',
  title: '用一句话建一个 Workflow',
  examples: [
    {
      title: '低库存商品汇总',
      description: '帮我建一个流程，查询低于安全库存的商品，按仓库汇总库存与缺口。',
    },
    {
      title: '销售订单统计',
      description: '帮我统计本月各客户的订单数和销售金额，列出销售额前 10 名。',
    },
    {
      title: '描述自己的流程',
      description: '帮我创建或调整一个 Workflow，实现「在这里写下你的需求」。',
    },
  ],
}

export default scenario
