import type { AiPromptScenario } from '../aiPromptScenarios'
import { PLATFORM_PREAMBLE } from '../promptHelpers'

const scenario: AiPromptScenario = {
  key: 'workflow-edit',
  title: '修改或调试当前 Workflow',
  category: 'workflow',
  audience: ['developer'],
  connection: 'platform',
  summary: '读取当前 Workflow 工作副本，按需求预览并保存修改、校验和只读试运行，再申请发布。',
  order: 20,
  variables: [
    { name: 'projectCode', label: '项目编码' },
    { name: 'workflowKey', label: 'Workflow 标识', required: true },
    { name: 'selectedNodes', label: '当前选中节点' },
    { name: 'validationIssues', label: '当前草稿阻断项' },
    { name: 'requirement', label: '具体需求' },
  ],
  template: `${PLATFORM_PREAMBLE}

请先读取 reachai_integration_guide（topic="workflow-draft"，projectCode="{{projectCode}}"）提供的操作指引，再按指引完成本次任务。

任务：修改、调试或发布当前 Workflow
上下文：projectCode="{{projectCode}}"，workflowKey="{{workflowKey}}"
当前选中节点：{{selectedNodes}}
当前草稿阻断项：{{validationIssues}}
我的需求：{{requirement}}`,
}

export default scenario
