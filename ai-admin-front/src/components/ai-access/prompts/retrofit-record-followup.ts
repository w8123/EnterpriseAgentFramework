import type { AiPromptScenario } from '../aiPromptScenarios'
import { PLATFORM_PREAMBLE } from '../promptHelpers'

const scenario: AiPromptScenario = {
  key: 'retrofit-record-followup',
  title: '基于当前改造记录继续完善',
  category: 'retrofit',
  audience: ['developer'],
  connection: 'platform',
  summary: '把当前改造记录编号交给你的 AI 工具，继续实施评估方案、修正读写契约或补充能力声明并更新原记录。',
  requiresProjectCode: true,
  order: 20,
  variables: [
    { name: 'projectCode', label: '项目编码', required: true },
    { name: 'recordCode', label: '改造记录编号', required: true },
    { name: 'title', label: '记录标题' },
  ],
  template: `${PLATFORM_PREAMBLE}

请先调用 reachai_integration_guide（topic="capability-retrofit"，projectCode="{{projectCode}}"）和 reachai_retrofit_records（projectCode="{{projectCode}}"，recordCode="{{recordCode}}"）读取这条已有的 AI 改造记录及平台实时对账状态，再按我的补充要求完成改造并调用 reachai_retrofit_record（传入 recordCode="{{recordCode}}"）更新该记录。

任务：继续完善 AI 改造记录「{{title}}」
上下文：projectCode="{{projectCode}}"，recordCode="{{recordCode}}"
补充说明：<直接按当前记录实施 / 在此填写要补充或修正的内容>`,
}

export default scenario
