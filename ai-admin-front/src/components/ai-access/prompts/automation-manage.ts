import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'automation-manage',
  title: '用一句话管理定时自动化',
  variables: [{ name: 'projectCode', label: '项目编码', defaultValue: 'orders' }],
  examples: [
    {
      title: '查看定时任务与运行记录',
      description: '帮我查看项目 {{projectCode}} 的定时自动化任务列表和最近几次的执行结果。',
    },
    {
      title: '新建每日定时汇总任务',
      description: '帮我在项目 {{projectCode}} 建一个每天早上 9 点运行的自动化任务，汇总异常订单数据。',
    },
    {
      title: '检查调度状态或暂停异常任务',
      description: '帮我检查自动化调度就绪状态，把最近连续失败的定时任务先暂停。',
    },
  ],
}

export default scenario
