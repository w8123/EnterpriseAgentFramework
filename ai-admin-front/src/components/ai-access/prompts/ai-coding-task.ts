import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'ai-coding-task',
  title: '继续 AI 编程任务',
  summary: '领取现有任务，读取任务上下文与要求，并把进度和结果返回 ReachAI。',
  variables: [
    { name: 'taskId', label: '任务编号', required: true },
    { name: 'claimCode', label: '领取码', required: true },
  ],
  template: `请在 ReachAI 平台领取并继续编程任务（先读取 reachai_guide（topic="ai-coding-task"）提供的操作指引）：
上下文：taskId="{{taskId}}"，claimCode="{{claimCode}}"
请读取任务上下文，以其中的真实目标和验收要求为准推进。`,
}

export default scenario
