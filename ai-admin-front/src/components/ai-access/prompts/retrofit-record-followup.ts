import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'retrofit-record-followup',
  title: '用一句话继续完善这条改造记录',
  requiresProjectCode: true,
  variables: [
    { name: 'projectCode', label: '项目编码', defaultValue: 'orders' },
    { name: 'recordCode', label: '改造记录编号', defaultValue: 'RR-001' },
    { name: 'title', label: '记录标题', defaultValue: '能力改造方案' },
  ],
  examples: [
    {
      title: '按评估方案落代码并更新记录',
      description: '帮我按项目 {{projectCode}} 的改造记录 {{recordCode}}（{{title}}）实施代码改造，完成后更新这条记录。',
    },
    {
      title: '对齐平台对账差异与读写契约',
      description: '帮我核对项目 {{projectCode}} 改造记录 {{recordCode}} 的平台对账状态，修正读写契约并同步。',
    },
    {
      title: '在原记录基础上补充能力声明',
      description: '帮我在项目 {{projectCode}} 改造记录 {{recordCode}} 的基础上补充相关查询能力并更新记录。',
    },
  ],
}

export default scenario
