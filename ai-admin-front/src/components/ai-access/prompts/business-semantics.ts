import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'business-semantics',
  title: '用一句话提取项目业务语义',
  requiresProjectCode: true,
  variables: [
    { name: 'projectCode', label: '项目编码', defaultValue: 'orders' },
    { name: 'scopeLabel', label: '业务范围', defaultValue: '核心模块' },
  ],
  examples: [
    {
      title: '提取模块词典与跨接口关联',
      description: '帮我提取项目 {{projectCode}} 中「{{scopeLabel}}」的业务语义，梳理术语词典、业务对象和跨接口关联。',
    },
    {
      title: '核对看板与统计指标口径',
      description: '帮我核对项目 {{projectCode}} 看板和统计接口的指标口径、单位与时间粒度，补充到业务语义。',
    },
    {
      title: '补充接口常见查询用法',
      description: '帮我结合源码梳理项目 {{projectCode}} 已开放能力的常见查询用法和参数组合，增量上传语义卡。',
    },
  ],
}

export default scenario
