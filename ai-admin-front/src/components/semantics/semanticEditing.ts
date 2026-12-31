import type { CodeMap, Evidence } from '@/api/projectSemantics'

export function describeEvidence(item: Evidence) {
  if (typeof item === 'string') return item
  return [item.repo, item.path, item.symbol, item.lines?.toString()].filter(Boolean).join(' · ')
}

export function lines(value: string) {
  return value.split(/\r?\n/).map(line => line.trim()).filter(Boolean)
}

export function codeRows(map?: CodeMap) {
  return Object.entries(map ?? {}).map(([code, label]) => ({ code, label }))
}

export function codeMapping(rows: ReturnType<typeof codeRows>): CodeMap | undefined {
  if (!rows.length) return undefined
  const pairs = rows.map(({ code, label }) => [code.trim(), label.trim()])
  if (pairs.some(([key, label]) => !key || !label)) throw new Error('请补全编码和对应含义。')
  if (new Set(pairs.map(([key]) => key)).size !== pairs.length) throw new Error('同一组编码不能重复。')
  return Object.fromEntries(pairs)
}

export function semanticError(error: unknown, fallback: string) {
  const response = (error as { response?: { status?: number } })?.response
  if (response?.status === 403) return '当前账号无权执行此操作，请联系项目管理员。'
  if (response?.status === 400) return '请核对标识、必填内容和字段长度，确认口径是否已由他人裁决。'
  return fallback
}
