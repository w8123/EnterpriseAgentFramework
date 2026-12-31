import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'skill-manage',
  title: '用一句话查找、导入或评审 Skill',
  examples: [
    {
      title: '查看可绑定的已发布 Skill',
      description: '帮我查看当前可见的 Skill 列表，看看有哪些已发布版本可以绑定到智能体。',
    },
    {
      title: '探查本地压缩包并申请评审',
      description: '帮我探查并导入本地的 Skill 压缩包，核对风险报告后提交版本评审申请。',
    },
    {
      title: '从 Skill 市场搜索并导入',
      description: '帮我在 Skill 市场搜索数据分析相关技能，探查包内容后导入到平台。',
    },
  ],
}

export default scenario
