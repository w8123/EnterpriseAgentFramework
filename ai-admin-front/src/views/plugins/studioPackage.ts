import type { ExtensionKind } from '@/api/plugins'

export interface PackageDocument {
  id: string
  name: string
  version: string
  description: string
  contributes: Array<{ id: string; kind: ExtensionKind; title: string; content: Record<string, unknown> }>
}

const freightTool = [
  'function main(inputs) {',
  '  var kg = inputs.weight',
  '  if (kg <= 0) throw Error("重量必须为正数")',
  '  var extra = Math.ceil(kg) - 1',
  '  console.log("续重 " + extra + " 公斤")',
  '  return { result: inputs.base + extra * inputs.rate }',
  '}',
].join('\n')

export function starterPackage() {
  return JSON.stringify({
    format: 'reachai-plugin', apiVersion: 1, id: 'example.freight', name: '运费试算',
    version: '1.0.0', description: '按首重和续重计算国内快递运费，不足一公斤向上取整。',
    contributes: [
      { id: 'quote', kind: 'tool', title: '计算运费', content: {
        runtime: 'javascript', example: { weight: 3.6, base: 10, rate: 4 }, output: 'number', code: freightTool } },
      { id: 'assistant', kind: 'agentTool', title: '运费查询', content: {
        tool: 'quote', name: 'plugin_freight_quote', description: '按重量 weight（千克）、首重价格 base、每公斤续重价格 rate 计算运费（元）。' } },
      { id: 'desk', kind: 'page', title: '快递运费试算', content: {
        tool: 'quote', fields: { weight: '重量（千克）', base: '首重价格（元）', rate: '续重单价（元 / 千克）' },
        description: '输入快递重量与价格，试算本次运费。', resultLabel: '预计运费（元）' } },
      { id: 'question', kind: 'messageEvent', title: '标记运费咨询', content: {
        on: 'message.received', containsAny: ['运费', '快递费'], tag: '运费咨询' } },
    ],
  }, null, 2) + '\n'
}

// Local parsing is only for the editor. Control always validates the original UTF-8 bytes.
export function parseEditorDocument(source: string): PackageDocument | undefined {
  try {
    const data = JSON.parse(source)
    if (!Array.isArray(data?.contributes) || data.contributes.length > 32 ||
      ![data.id, data.name, data.description, data.version].every(v => typeof v === 'string') ||
      !data.contributes.every((entry: PackageDocument['contributes'][number]) =>
        entry && typeof entry.id === 'string' && typeof entry.title === 'string' &&
        typeof entry.kind === 'string' && entry.content && typeof entry.content === 'object')) return
    return data as PackageDocument
  } catch { return }
}

export function pluginFile(source: string, name = 'draft.plugin.json') {
  const file = new File([source], name, { type: 'application/json' })
  if (file.size > 1024 * 1024) throw Error('插件包不能超过 1 MiB')
  return file
}

export function downloadSource(source: string, name: string) {
  const url = URL.createObjectURL(new Blob([source], { type: 'application/json' }))
  const a = document.createElement('a')
  a.href = url
  a.download = name
  a.click()
  window.setTimeout(() => URL.revokeObjectURL(url), 1000)
}
