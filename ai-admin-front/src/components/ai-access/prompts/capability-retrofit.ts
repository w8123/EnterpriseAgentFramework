import type { AiPromptScenario } from '../aiPromptScenarios'
import { PLATFORM_PREAMBLE } from '../promptHelpers'

const scenario: AiPromptScenario = {
  key: 'capability-retrofit',
  title: '用 AI 改造项目并汇报记录',
  category: 'retrofit',
  audience: ['developer'],
  connection: 'platform',
  summary: '直接在你习惯的 WorkBuddy、Codex 或 Claude Code 中沟通并改造代码，完成后让 AI 向平台汇报改造方案与涉及能力。',
  requiresProjectCode: true,
  order: 10,
  variables: [
    { name: 'projectCode', label: '项目编码' },
  ],
  template: `${PLATFORM_PREAMBLE}

请先读取 reachai_integration_guide（topic="capability-retrofit"，projectCode="{{projectCode}}"）提供的操作指引，再按指引协助我完成项目改造并汇报 AI 改造记录。

上下文：projectCode="{{projectCode}}"
我的需求：<请在这里补充真实改造目标>`,
  examples: [
    {
      title: '改造业务代码并汇报记录',
      description: '帮我把项目 {{projectCode}} 的应收款查询和销售退货单新建开放给 ReachAI，先列给我确认，改完代码向平台汇报一条 AI 改造记录。',
    },
    {
      title: '只读盘点并留存评估方案',
      description: '先不改代码，帮我扫描项目 {{projectCode}} 的财务模块有哪些方法适合开放、哪些高危操作需要排除，整理一份方案评估记录存到 ReachAI。',
    },
    {
      title: '老系统整理接口并登记',
      description: '项目 {{projectCode}} 不改业务代码，帮我梳理订单查询相关 HTTP 接口生成 OpenAPI 文档，并汇报改造记录到 ReachAI。',
    },
  ],
  tryAfter: '帮我把应收款查询开放给 ReachAI，并在改完后汇报一条改造记录',
}

export default scenario
