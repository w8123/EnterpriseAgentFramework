export interface ParsedBatchDataset {
  format: 'json' | 'csv'
  columns: string[]
  rows: Array<Record<string, unknown>>
}

export interface BatchRunRowResult {
  index: number
  input: Record<string, unknown>
  success: boolean
  status: string
  answer: string
  elapsedMs: number
  error?: string
}

export function parseBatchDataset(raw: string): ParsedBatchDataset {
  const trimmed = String(raw || '').trim()
  if (!trimmed) {
    throw new Error('请输入 CSV 或 JSON 数组测试数据集')
  }
  if (trimmed.startsWith('[')) {
    const parsed = JSON.parse(trimmed)
    if (!Array.isArray(parsed) || !parsed.length) {
      throw new Error('JSON 数据集必须是非空对象数组')
    }
    const rows: Array<Record<string, unknown>> = []
    const colSet = new Set<string>()
    for (const item of parsed) {
      if (!item || typeof item !== 'object' || Array.isArray(item)) {
        throw new Error('JSON 数据集每一项必须是对象')
      }
      const row = item as Record<string, unknown>
      Object.keys(row).forEach((k) => colSet.add(k))
      rows.push(row)
    }
    return { format: 'json', columns: [...colSet], rows }
  }
  const lines = parseCsvMatrix(trimmed)
  if (lines.length < 2) {
    throw new Error('CSV 至少需要 1 行表头和 1 行数据')
  }
  const headers = lines[0].map((h) => h.trim())
  if (headers.some((name) => !name)) throw new Error('CSV 表头不能为空')
  if (new Set(headers).size !== headers.length) throw new Error('CSV 表头不能重复')
  const rows: Array<Record<string, unknown>> = []
  for (let i = 1; i < lines.length; i++) {
    const cells = lines[i]
    if (cells.length === 1 && !cells[0].trim()) continue
    if (cells.length !== headers.length) throw new Error(`CSV 第 ${i + 1} 行列数与表头不一致`)
    if (cells.every((c) => !c.trim())) throw new Error(`CSV 第 ${i + 1} 行没有数据`)
    const row: Record<string, unknown> = Object.create(null)
    for (let c = 0; c < headers.length; c++) {
      row[headers[c]] = (cells[c] ?? '').trim()
    }
    rows.push(row)
  }
  if (!rows.length) {
    throw new Error('CSV 不包含有效数据行')
  }
  return { format: 'csv', columns: headers, rows }
}

export async function runBatchRows(
  rows: Array<Record<string, unknown>>,
  executeRow: (input: Record<string, unknown>, index: number) => Promise<{ success: boolean; status?: string; answer?: string; error?: string }>,
  options: {
    maxConcurrency?: number
    signal?: AbortSignal
    onProgress?: (completed: number, total: number, latest: BatchRunRowResult) => void
  } = {},
): Promise<BatchRunRowResult[]> {
  if (!rows.length) return []
  const concurrency = Math.max(1, Math.min(8, Math.min(options.maxConcurrency ?? 3, rows.length)))
  const results: Array<BatchRunRowResult | undefined> = new Array(rows.length)
  let cursor = 0
  let completed = 0

  const worker = async () => {
    while (true) {
      if (options.signal?.aborted) return
      const index = cursor++
      if (index >= rows.length) return
      const input = rows[index]
      const started = Date.now()
      try {
        const res = await executeRow(input, index)
        results[index] = {
          index,
          input,
          success: Boolean(res.success),
          status: res.status || (res.success ? 'COMPLETED' : 'FAILED'),
          answer: res.answer ?? '',
          elapsedMs: Math.max(0, Date.now() - started),
          error: res.error,
        }
      } catch (err) {
        results[index] = {
          index,
          input,
          success: false,
          status: 'FAILED',
          answer: '',
          elapsedMs: Math.max(0, Date.now() - started),
          error: err instanceof Error ? err.message : String(err),
        }
      }
      completed++
      options.onProgress?.(completed, rows.length, results[index]!)
    }
  }

  await Promise.all(Array.from({ length: concurrency }, () => worker()))
  return results.filter((item): item is BatchRunRowResult => Boolean(item))
}

export function exportBatchResultsCsv(results: BatchRunRowResult[]): string {
  const escape = (val: unknown): string => {
    const s = val === null || val === undefined ? '' : String(val)
    return /[",\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s
  }
  const header = ['index', 'status', 'success', 'elapsedMs', 'input', 'answer', 'error'].join(',')
  const body = results.map((r) =>
    [
      r.index,
      escape(r.status),
      r.success ? 'true' : 'false',
      r.elapsedMs,
      escape(JSON.stringify(r.input)),
      escape(r.answer),
      escape(r.error || ''),
    ].join(','),
  )
  return [header, ...body].join('\n')
}

function parseCsvMatrix(text: string): string[][] {
  const rows: string[][] = []
  let row: string[] = []
  let cell = ''
  let inQuotes = false
  let afterQuote = false
  for (let i = 0; i < text.length; i++) {
    const ch = text[i]
    if (inQuotes) {
      if (ch === '"' && text[i + 1] === '"') {
        cell += '"'
        i++
      } else if (ch === '"') {
        inQuotes = false
        afterQuote = true
      } else {
        cell += ch
      }
    } else if (afterQuote && ![',', '\r', '\n'].includes(ch)) {
      if (ch.trim()) throw new Error('CSV 引号后有多余字符')
    } else if (ch === '"') {
      if (cell.trim()) throw new Error('CSV 字段内的双引号需要转义')
      cell = ''
      inQuotes = true
    } else if (ch === ',') {
      afterQuote = false
      row.push(cell)
      cell = ''
    } else if (ch === '\r' && text[i + 1] === '\n') {
      afterQuote = false
      row.push(cell)
      rows.push(row)
      row = []
      cell = ''
      i++
    } else if (ch === '\n' || ch === '\r') {
      afterQuote = false
      row.push(cell)
      rows.push(row)
      row = []
      cell = ''
    } else {
      cell += ch
    }
  }
  if (inQuotes) throw new Error('CSV 双引号尚未闭合')
  if (cell.length > 0 || row.length > 0) {
    row.push(cell)
    rows.push(row)
  }
  return rows
}
