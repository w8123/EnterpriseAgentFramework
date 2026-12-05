import type { ProjectToolInfo } from '@/types/scanProject'
import type { ToolParameter } from '@/types/tool'
import { buildSingleSheetXlsxBytes, triggerXlsxDownload, type XlsxColumnSpec } from './ooxmlXlsx'
import { scanSensitiveTypeLabel } from './scanSensitiveLabels'

function buildApiAddress(tool: ProjectToolInfo): string {
  const pathPart = `${tool.contextPath ?? ''}${tool.endpointPath ?? ''}`.trim()
  const base = (tool.baseUrl ?? '').trim().replace(/\/+$/, '')
  if (base) {
    if (!pathPart) return base
    const p = pathPart.startsWith('/') ? pathPart : `/${pathPart}`
    return `${base}${p}`
  }
  return pathPart || '-'
}

function queryStylePlaceholder(p: ToolParameter): string {
  const typ = (p.type || '').toLowerCase()
  if (typ.includes('int') || typ.includes('long') || typ.includes('short') || typ.includes('number')) return '0'
  if (typ.includes('bool')) return 'true'
  return 'xxx'
}

function jsonLeafValue(p: ToolParameter): string | number | boolean | unknown[] | Record<string, unknown> {
  const typ = (p.type || '').toLowerCase()
  if (p.children && p.children.length > 0) {
    return buildJsonObjectFromParams(p.children)
  }
  if (typ.includes('int') || typ.includes('long') || typ.includes('short') || typ.includes('number')) return 0
  if (typ.includes('double') || typ.includes('float') || typ.includes('bigdecimal')) return 0
  if (typ.includes('bool')) return true
  if (typ.includes('array') || typ.includes('list') || typ.includes('[]')) return ['xxx']
  return 'xxx'
}

function buildJsonObjectFromParams(params: ToolParameter[]): Record<string, unknown> {
  const o: Record<string, unknown> = {}
  for (const p of params) {
    if (!p.name) continue
    o[p.name] = jsonLeafValue(p)
  }
  return o
}

function isBodyWrapper(p: ToolParameter): boolean {
  const n = (p.name || '').toLowerCase()
  const loc = (p.location || '').toLowerCase()
  if (!p.children?.length) return false
  if (['body_json', 'body', 'request_body', 'json'].includes(n)) return true
  if (['body_json', 'body', 'request_body'].includes(loc)) return true
  return false
}

function isResponseParameter(p: ToolParameter): boolean {
  const loc = (p.location || '').trim().toUpperCase()
  return loc === 'RESPONSE'
}

/** 仅请求体（不含 RESPONSE），生成 JSON 字符串 */
function buildRequestBodyJson(bodyRoots: ToolParameter[]): string {
  if (bodyRoots.length === 0) return ''
  if (bodyRoots.length === 1 && isBodyWrapper(bodyRoots[0])) {
    const inner = bodyRoots[0].children!
    return JSON.stringify(buildJsonObjectFromParams(inner))
  }
  const merged: Record<string, unknown> = {}
  for (const p of bodyRoots) {
    if (isBodyWrapper(p) && p.children?.length) {
      Object.assign(merged, buildJsonObjectFromParams(p.children))
    } else if (p.children?.length) {
      merged[p.name] = jsonLeafValue(p)
    } else {
      merged[p.name] = jsonLeafValue(p)
    }
  }
  return Object.keys(merged).length > 0 ? JSON.stringify(merged) : ''
}

/**
 * 返回值 JSON：Excel 行前已有「返回值：」标签，故不再用参数名（多为「返回值」）包一层根 key，避免重复。
 * 单子树根且带 children：直接序列化子字段对象；仅类型叶子：序列化为 JSON 字符串字面量。
 */
function buildResponseExampleJson(responseRoots: ToolParameter[]): string {
  if (responseRoots.length === 0) return ''
  if (responseRoots.length === 1) {
    const p = responseRoots[0]
    if (p.children?.length) {
      return JSON.stringify(buildJsonObjectFromParams(p.children))
    }
    const typ = (p.type || '').trim()
    return JSON.stringify(typ || 'xxx')
  }
  const merged: Record<string, unknown> = {}
  for (const p of responseRoots) {
    const key = p.name || 'item'
    if (p.children?.length) merged[key] = buildJsonObjectFromParams(p.children)
    else merged[key] = (p.type || '').trim() || 'xxx'
  }
  return JSON.stringify(merged)
}

/**
 * Excel「请求参数」列：
 * 请求参数：query/path/header 为 a=b&…，若有请求体 JSON 则同一行空格拼接；
 * 换行后 返回值：仅 RESPONSE 子树 JSON（行前标签已标明含义，不再叠「返回值」根 key）。
 */
function buildRequestParamsExample(tool: ProjectToolInfo): string {
  const params = tool.parameters || []
  if (params.length === 0) {
    return '-'
  }

  const kvPairs: string[] = []
  const bodyRoots: ToolParameter[] = []
  const responseRoots: ToolParameter[] = []

  for (const p of params) {
    if (isResponseParameter(p)) {
      responseRoots.push(p)
      continue
    }
    const loc = (p.location || '').toLowerCase()
    if (loc === 'query' || loc === 'path' || loc === 'header') {
      kvPairs.push(`${p.name}=${queryStylePlaceholder(p)}`)
    } else {
      bodyRoots.push(p)
    }
  }

  const queryPart = kvPairs.length > 0 ? kvPairs.join('&') : ''
  const requestBodyJson = buildRequestBodyJson(bodyRoots)
  let requestLine = ''
  if (queryPart && requestBodyJson) requestLine = `${queryPart} ${requestBodyJson}`
  else if (queryPart) requestLine = queryPart
  else if (requestBodyJson) requestLine = requestBodyJson

  const responseJson = buildResponseExampleJson(responseRoots)

  const segments: string[] = []
  if (requestLine) segments.push(`请求参数：${requestLine}`)
  if (responseJson) segments.push(`返回值：${responseJson}`)

  if (segments.length === 0) return '-'
  return segments.join('\n')
}

function formatSensitiveInvolved(tool: ProjectToolInfo): string {
  if (!tool.sensitiveData) return '未扫描'
  const types = tool.sensitiveData.types || []
  return types.length > 0 ? '是' : '否'
}

function formatSensitiveTypes(tool: ProjectToolInfo): string {
  const types = tool.sensitiveData?.types
  if (!types?.length) return '-'
  return types.map((t) => scanSensitiveTypeLabel(t)).join('、')
}

const SCAN_EXPORT_COLUMNS: XlsxColumnSpec[] = [
  { header: '接口名称', width: 24 },
  { header: '接口标识', width: 32 },
  { header: '接口地址', width: 48 },
  { header: '接口用途', width: 36 },
  { header: '访问方式', width: 10 },
  { header: '请求参数', width: 72 },
  { header: '是否涉及敏感数据', width: 18 },
  { header: '敏感数据类型', width: 28 },
]

export function buildScanProjectToolsXlsxBytes(tools: ProjectToolInfo[]): Uint8Array {
  const rows = tools.map((t) => [
    (t.title || t.name).trim(),
    t.name,
    buildApiAddress(t),
    (t.description || '').trim() || '-',
    (t.httpMethod || '-').toUpperCase(),
    buildRequestParamsExample(t),
    formatSensitiveInvolved(t),
    formatSensitiveTypes(t),
  ])

  return buildSingleSheetXlsxBytes({
    name: '扫描接口',
    columns: SCAN_EXPORT_COLUMNS,
    rows,
  })
}

/** 导出当前列表中的全部扫描接口（扁平行，与详情页 tools 数据源一致） */
export function exportScanProjectToolsExcel(tools: ProjectToolInfo[], filenameBase: string): void {
  const bytes = buildScanProjectToolsXlsxBytes(tools)
  const safe = filenameBase.replace(/[/\\?*[\]:]/g, '_').slice(0, 80)
  triggerXlsxDownload(bytes, `${safe || 'scan-export'}-扫描接口.xlsx`)
}
