import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'business-resource-onboarding',
  title: '用一句话盘点并接入业务资源',
  requiresProjectCode: true,
  variables: [{ name: 'projectCode', label: '项目编码', defaultValue: 'orders' }],
  examples: [
    {
      title: '扫描候选业务模块与资源',
      description: '帮我扫描项目 {{projectCode}} 的业务模块、页面和接口，列出候选模块给我确认接入范围。',
    },
    {
      title: '按选定模块接入能力与语义',
      description: '帮我把项目 {{projectCode}} 的核心业务模块接入 ReachAI，补齐业务方法、页面动作和业务语义。',
    },
    {
      title: '跟进当前批次的待确认项',
      description: '帮我继续推进项目 {{projectCode}} 当前批次的业务资源接入，检查还缺哪些待确认项。',
    },
  ],
}

export default scenario
