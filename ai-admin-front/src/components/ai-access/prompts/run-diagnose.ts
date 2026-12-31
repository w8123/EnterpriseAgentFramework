import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'run-diagnose',
  title: '用一句话排查运行异常',
  variables: [
    { name: 'projectCode', label: '项目编码', defaultValue: '当前项目' },
    { name: 'traceId', label: '运行轨迹', defaultValue: '最近一条异常轨迹' },
  ],
  examples: [
    {
      title: '归类近期失败的运行原因',
      description: '帮我分析 {{projectCode}} 最近失败的运行记录，按错误原因归类并找出最该先修的问题。',
    },
    {
      title: '定位单条轨迹的报错节点',
      description: '帮我排查「{{traceId}}」为什么执行失败，定位出错节点、入参和上游报错。',
    },
    {
      title: '对比修复前后的两次运行',
      description: '帮我对比最近两次运行的节点耗时和输出差异，看看修复后是否恢复正常。',
    },
  ],
}

export default scenario
