import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'biz-index-manage',
  title: '用一句话接入或管理业务数据索引',
  variables: [
    { name: 'projectCode', label: '项目编码', defaultValue: 'orders' },
    { name: 'tenantId', label: '租户标识', defaultValue: 'default' },
    { name: 'indexCode', label: '索引编码', defaultValue: 'items' },
    { name: 'language', label: 'SDK 语言', defaultValue: 'Java' },
  ],
  examples: [
    {
      title: '核对索引状态与同步失败项',
      description: '帮我查看项目 {{projectCode}}（租户 {{tenantId}}）的业务数据索引状态、字段配置与同步失败记录。',
    },
    {
      title: '生成 SDK 同步与权限回源示例',
      description: '帮我按 {{language}} SDK 为项目 {{projectCode}} 的索引 {{indexCode}} 生成增量同步和按员工权限回源的检索代码。',
    },
    {
      title: '验证语义检索召回效果',
      description: '帮我在项目 {{projectCode}} 测试检索业务数据索引 {{indexCode}}，检查召回候选是否符合预期。',
    },
  ],
}

export default scenario
