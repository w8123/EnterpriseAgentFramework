import { describe, expect, it } from 'vitest'
import {
  exportBatchResultsCsv,
  parseBatchDataset,
  runBatchRows,
} from './workflowBatchRunner'

describe('workflowBatchRunner', () => {
  it('parses quoted CSV and JSON array datasets', () => {
    const csv = parseBatchDataset('orderId,note\nORD-1,"urgent, vip"\nORD-2,"normal""quote"')
    expect(csv.format).toBe('csv')
    expect(csv.columns).toEqual(['orderId', 'note'])
    expect(csv.rows).toEqual([
      { orderId: 'ORD-1', note: 'urgent, vip' },
      { orderId: 'ORD-2', note: 'normal"quote' },
    ])

    const json = parseBatchDataset('[{"id":"a","qty":2},{"id":"b","qty":5}]')
    expect(json.format).toBe('json')
    expect(json.rows).toHaveLength(2)
  })

  it('executes rows with bounded concurrency, isolates errors, and exports CSV', async () => {
    const progress: number[] = []
    const results = await runBatchRows(
      [{ id: '1' }, { id: '2' }, { id: '3' }],
      async (row) => {
        if (row.id === '2') throw new Error('row 2 boom')
        return { success: true, status: 'COMPLETED', answer: `ok:${row.id}` }
      },
      {
        maxConcurrency: 2,
        onProgress: (done) => progress.push(done),
      },
    )
    expect(progress).toEqual([1, 2, 3])
    expect(results.map((r) => r.success)).toEqual([true, false, true])
    expect(results[1].error).toBe('row 2 boom')

    const csvOut = exportBatchResultsCsv(results)
    expect(csvOut).toContain('index,status,success,elapsedMs,input,answer,error')
    expect(csvOut).toContain('ok:1')
    expect(csvOut).toContain('row 2 boom')
  })
})
