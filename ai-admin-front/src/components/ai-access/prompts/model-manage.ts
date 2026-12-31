import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'model-manage',
  title: '用一句话查看或配置模型',
  examples: [
    {
      title: '查看可用模型并测试连通性',
      description: '帮我查看当前可用的对话模型列表，测试一下各模型实例的连通性。',
    },
    {
      title: '查看供应商模板与目录同步',
      description: '帮我查看已接入的模型供应商账号和目录同步状态，看看有哪些新模型可以启用。',
    },
    {
      title: '排查异常或停用的模型实例',
      description: '帮我排查哪些模型实例连接异常或已停用，汇总原因给我。',
    },
  ],
}

export default scenario
