import type { ChunkDetail, KbConfig, KnowledgeBase, KnowledgeHitLog, RetrievalItem, RetrievalTestResponse } from '@/types/knowledge'

export interface EvidenceTarget {
  fileId: string
  fileName?: string
  chunkId?: number
  importJobId?: string
  query?: string
  content?: string
  vectorId?: string
}

export type Trial = Required<Pick<KbConfig, 'searchMode' | 'topK' | 'similarityThreshold' | 'rerankEnabled' | 'vectorWeight' | 'keywordWeight'>>
export interface TestCase {
  query: string
  expectation: 'source' | 'empty' | 'review'
  source: string
}

export function settingsOf(kb: KbConfig | KnowledgeBase | null | undefined): Trial {
  const vector = kb?.vectorWeight ?? 0.7
  const total = vector + (kb?.keywordWeight ?? 0.3)
  const weight = total > 0 ? vector / total : 0.7
  return {
    searchMode: kb?.searchMode || 'hybrid', topK: kb?.topK ?? 5,
    similarityThreshold: kb?.similarityThreshold ?? 0.5, rerankEnabled: !!kb?.rerankEnabled,
    vectorWeight: weight, keywordWeight: 1 - weight,
  }
}

export function retrievalState(result: RetrievalTestResponse) {
  const failed = Number(result.diagnostics?.failedKnowledgeBaseCount ?? 0)
  if (failed > 0) return failed >= Number(result.diagnostics?.knowledgeBaseCount ?? 1) ? 'failed' : 'partial'
  return result.items.length ? 'found' : 'empty'
}

export function evaluateCase(test: TestCase, data: RetrievalTestResponse) {
  const state = retrievalState(data)
  if (state === 'failed' || state === 'partial') return '服务异常'
  if (test.expectation === 'review') return '待人工核对'
  if (test.expectation === 'empty') return state === 'empty' ? '符合预期' : '出现候选'
  return data.items.some(item => item.fileName === test.source) ? '命中预期文件' : '漏掉预期文件'
}

// Miss rows have no local chunk. A remote hit also has no local chunk, but uses mode "external".
export function missedQueries(logs: KnowledgeHitLog[]) {
  const counts = new Map<string, number>()
  for (const row of logs) {
    const query = row.queryText?.trim()
    if (!query || row.chunkId != null || row.searchMode === 'external' || row.score !== 0) continue
    counts.set(query, (counts.get(query) || 0) + 1)
  }
  return [...counts].map(([query, count]) => ({ query, count })).sort((a, b) => b.count - a.count)
}

export function formatRank(score: unknown) {
  return typeof score === 'number' && Number.isFinite(score) ? score.toFixed(3) : '—'
}

export function evidence(item: RetrievalItem, query: string): EvidenceTarget {
  return {
    fileId: item.fileId, fileName: item.fileName, query, chunkId: item.chunkDbId,
    vectorId: item.chunkId, content: item.content,
  }
}

// Suggest only in prose. Never mutate imported text automatically or collapse table separators.
export function joinHanGaps(text: string) {
  return text.replace(/(\p{Script=Han})[ \u3000]+(?=\p{Script=Han})/gu, '$1')
}

export function hasGap(content: string, type?: string | null) {
  return !['TABLE', 'CSV', 'PICTURE'].includes(type ?? '') && joinHanGaps(content) !== content
}

// Compare as a multiset. Identical text may appear more than once and split boundaries can move.
export function compareImport(current: ChunkDetail[], next: { content: string }[]) {
  const counts = new Map<string, number>()
  for (const row of current) counts.set(row.content, (counts.get(row.content) || 0) + 1)
  const added = next.filter(row => {
    const left = counts.get(row.content) || 0
    if (left) counts.set(row.content, left - 1)
    return !left
  })
  const removed = current.filter(row => {
    const left = counts.get(row.content) || 0
    if (left) counts.set(row.content, left - 1)
    return left > 0
  })
  return { added, removed, disabled: current.filter(row => !row.enabled) }
}

export function parseCases(raw: string): TestCase[] {
  const cases = JSON.parse(raw)
  if (!Array.isArray(cases) || !cases.length || cases.length > 30) throw new Error('请导入 1 至 30 道验证题')
  return cases.map(row => {
    if (typeof row?.query !== 'string' || !row.query.trim() || row.query.length > 2000 ||
        !['source', 'empty', 'review'].includes(row.expectation) ||
        (row.expectation === 'source' && (typeof row.source !== 'string' || !row.source.trim() || row.source.length > 255))) {
      throw new Error('验证题格式不正确，请检查问题、验证方式和预期文件名')
    }
    return { query: row.query.trim(), expectation: row.expectation, source: row.expectation === 'source' ? row.source.trim() : '' }
  })
}
