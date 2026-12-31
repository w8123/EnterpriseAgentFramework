import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'project-onboarding',
  title: '用一句话把项目接入 ReachAI',
  requiresProjectCode: true,
  examples: [
    {
      title: '接入当前项目',
      description: '帮我把当前项目接入 ReachAI',
    },
  ],
}

export default scenario
