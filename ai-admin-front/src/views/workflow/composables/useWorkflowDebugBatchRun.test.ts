import { ref } from 'vue'
import { describe, expect, it, vi } from 'vitest'
import { useWorkflowDebugBatchRun, type DebugBatchRowRunner } from './useWorkflowDebugBatchRun'

describe('useWorkflowDebugBatchRun', () => {
  it('warns when runBatchRow is missing or dataset is invalid', async () => {
    const notifyWarning = vi.fn()
    const missingRunner = useWorkflowDebugBatchRun({
      runBatchRow: ref<DebugBatchRowRunner | undefined>(undefined),
      notifyWarning,
    })

    await missingRunner.handleRunBatch()
    expect(notifyWarning).toHaveBeenCalledWith('当前上下文未提供批量调试执行器')

    const withRunner = useWorkflowDebugBatchRun({
      runBatchRow: ref<DebugBatchRowRunner | undefined>(async () => ({ success: true, answer: 'ok' })),
      notifyWarning,
    })
    withRunner.batchDatasetText.value = ''
    await withRunner.handleRunBatch()
    expect(notifyWarning).toHaveBeenCalledTimes(2)
    expect(withRunner.batchRunning.value).toBe(false)
  })

  it('runs JSON dataset rows, tracks progress, and exports CSV', async () => {
    const runBatchRow = ref<DebugBatchRowRunner | undefined>(async (row) => ({
      success: row.id !== '2',
      answer: `ans:${row.id}`,
      error: row.id === '2' ? 'boom' : undefined,
    }))
    const batch = useWorkflowDebugBatchRun({
      runBatchRow,
      notifyWarning: vi.fn(),
    })

    batch.batchDatasetText.value = JSON.stringify([{ id: '1' }, { id: '2' }])
    await batch.handleRunBatch()

    expect(batch.batchRunning.value).toBe(false)
    expect(batch.batchProgress.value).toEqual({ done: 2, total: 2 })
    expect(batch.batchResults.value).toHaveLength(2)
    expect(batch.batchResults.value[0]).toMatchObject({ index: 0, success: true, answer: 'ans:1' })
    expect(batch.batchResults.value[1]).toMatchObject({ index: 1, success: false, error: 'boom' })

    const createObjectURL = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:mock-csv')
    const revokeObjectURL = vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})

    batch.downloadBatchCsv()

    expect(createObjectURL).toHaveBeenCalledTimes(1)
    expect(clickSpy).toHaveBeenCalledTimes(1)
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:mock-csv')

    createObjectURL.mockRestore()
    revokeObjectURL.mockRestore()
    clickSpy.mockRestore()
  })
})
