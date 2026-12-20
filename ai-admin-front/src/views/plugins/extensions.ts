import type { Contribution, ExtensionKind } from '@/api/plugins'
import type { CodeNodeConfig } from '@/types/studio'
import type { StudioFieldSchema } from '@/types/studio'

export function pluginError(error: unknown): string {
  const message = (error as { response?: { data?: { message?: unknown } } })?.response?.data?.message
  if (typeof message === 'string' && message.trim()) return message
  return error instanceof Error ? error.message : '操作失败，请刷新确认状态'
}

export const labels = { skill: 'Skill', openapi: 'OpenAPI', workflow: '工作流模板', mcp: 'MCP 工具', tool: '计算工具',
  agentTool: 'Agent 工具', page: '管理端页面', messageEvent: '消息事件' }
export const destinations: Record<ExtensionKind, string> = {
  skill: 'Skill → 导入 ZIP / GitHub → 从插件选择',
  openapi: '业务能力 → 添加 API → 批量导入文档 → 从插件选择',
  workflow: 'Workflow → 从插件选择，创建新草稿',
  mcp: 'Workflow → 从插件选择，在草稿中配置服务地址和凭据',
  tool: '管理员可试运行。Workflow → 添加节点 → 从插件选择',
  agentTool: 'Agent → 插件扩展 → 绑定工具，保存并发布版本',
  messageEvent: 'Agent → 插件扩展 → 选择消息事件，在运行轨迹中查看标签',
  page: '平台管理员可在此打开页面，核对输入并运行计算。',
}

export function pluginCodeConfig({ extension, content }: Contribution): CodeNodeConfig {
  if (extension.kind !== 'tool' || content.runtime !== 'javascript') throw Error('仅支持计算工具节点')
  return { language: 'javascript', code: String(content.code), executionMode: 'LIGHT', pluginProcess: true, timeoutMs: 1000,
    inputs: Object.fromEntries(Object.keys(content.example as object).map(name => [name, `{{ params.${name} }}`])),
    outputs: { result: String(content.output) } }
}

export async function contributionFile({ extension, content }: Contribution): Promise<File> {
  if (extension.kind === 'skill') {
    const { zipSync, strToU8 } = await import('fflate')
    const files = Object.fromEntries(Object.entries(content).map(([path, value]) =>
      [path, [strToU8(String(value)), { mtime: new Date(2000, 0, 1) }] as [Uint8Array, { mtime: Date }]]))
    return new File([new Uint8Array(zipSync(files))], extension.id + '.zip', { type: 'application/zip' })
  }
  if (extension.kind === 'mcp' || extension.kind === 'tool') {
    const { templateDocuments } = await import('@/utils/workflowTemplates')
    const { buildWorkflowFile } = await import('@/utils/workflowExchange')
    const tool = extension.kind === 'tool'
    const example = tool ? content.example as Record<string, unknown> : {}
    const params = tool ? Object.keys(example) : content.arguments as string[]
    const fields: StudioFieldSchema[] = tool ? params.map(name => ({
      name, required: true, source: 'params.' + name,
      type: typeof example[name] === 'number' ? 'number' : typeof example[name] === 'boolean' ? 'boolean' : 'string',
    })) : []
    const inputMapping = Object.fromEntries(params.map(name => [name, `{{ params.${name} }}`]))
    const docs = templateDocuments({
      key: extension.id, name: extension.title, description: '', setupHint: '', tags: [],
      build: () => tool ? {
        nodes: [
          ...(fields.length ? [{ id: 'input', kind: 'userInput' as const, label: '计算参数', x: 260, y: 220,
            data: { userInputConfig: { outputAlias: 'params', fields } } }] : []),
          { id: 'invoke', kind: 'code', label: extension.title, x: 510, y: 220,
            data: { codeConfig: pluginCodeConfig({ extension, content }) } },
          { id: 'reply', kind: 'answer', label: '返回计算结果', x: 760, y: 220,
            data: { answerConfig: { template: '{{ nodeOutput.invoke.result }}' } } },
        ],
        edges: [
          ...(fields.length ? [{ from: 'start', to: 'input' }, { from: 'input', to: 'invoke' }] : [{ from: 'start', to: 'invoke' }]),
          { from: 'invoke', to: 'reply' }, { from: 'reply', to: 'end' },
        ],
      } : ({
        nodes: [{ id: 'invoke', kind: 'mcp', label: extension.title, x: 320, y: 220,
          data: { mcpConfig: { toolName: String(content.toolName), inputMapping, retryAllowNonIdempotent: false } } }],
        edges: [{ from: 'start', to: 'invoke' }, { from: 'invoke', to: 'end' }],
      }),
    })
    const file = buildWorkflowFile({ ...docs, keySlug: extension.id, name: extension.title,
      description: tool ? '含插件 JavaScript 代码。请检查源码、输入参数和结果后再发布。'
        : '请核对 MCP 服务地址、凭据、参数和副作用后再发布。' })
    return new File([JSON.stringify(file)], extension.id + '.json', { type: 'application/json' })
  }
  return new File([JSON.stringify(content)], extension.id + '.json', { type: 'application/json' })
}
