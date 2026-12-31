import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'api-market-integrate',
  title: '用一句话评估或挂载市场 API',
  examples: [
    {
      title: '浏览市场接口与授权连接',
      description: '帮我查看 API 市场里可用的外部接口，核对认证要求、费用说明和已获批的连接。',
    },
    {
      title: '评估外发范围与绑定条件',
      description: '帮我评估市场里的企业工商查询 API 能否绑定到我的智能体草稿，并说明外发数据范围。',
    },
    {
      title: '挂载已获批连接到草稿',
      description: '帮我把已获批准的市场 API 挂载到目标智能体草稿，只保存草稿不发布。',
    },
  ],
}

export default scenario
