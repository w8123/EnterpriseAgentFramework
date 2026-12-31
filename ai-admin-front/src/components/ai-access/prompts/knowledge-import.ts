import type { AiPromptScenario } from '../aiPromptScenarios'

const scenario: AiPromptScenario = {
  key: 'knowledge-import',
  title: '用一句话导入或管理知识库',
  variables: [{ name: 'knowledgeBaseCode', label: '知识库编码', defaultValue: '产品知识库' }],
  examples: [
    {
      title: '上传本地文档并申请入库',
      description: '帮我把本地文档上传到知识库「{{knowledgeBaseCode}}」，预览切片后提交入库申请。',
    },
    {
      title: '查看解析进度与检索统计',
      description: '帮我查看知识库「{{knowledgeBaseCode}}」最近的文档解析进度、切片统计和命中记录。',
    },
    {
      title: '测试业务问题召回切片',
      description: '帮我在知识库「{{knowledgeBaseCode}}」里测试检索「退货审批流程」，看看召回切片准不准。',
    },
  ],
}

export default scenario
