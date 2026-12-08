import { ref, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  exportBatchResultsCsv,
  parseBatchDataset,
  runBatchRows,
  type BatchRunRowResult,
} from '@/utils/workflowBatchRunner'

export type DebugBatchRowRunner = (
  rowInput: Record<string, unknown>,
) => Promise<{ success: boolean; status?: string; answer?: string; error?: string }>

export interface UseWorkflowDebugBatchRunOptions {
  runBatchRow: Ref<DebugBatchRowRunner | undefined>
  notifyWarning?: (message: string) => unknown
}

export function useWorkflowDebugBatchRun({
  runBatchRow,
  notifyWarning = (message) => ElMessage.warning(message),
}: UseWorkflowDebugBatchRunOptions) {
  const batchDatasetText = ref('')
  const batchRunning = ref(false)
  const batchProgress = ref({ done: 0, total: 0 })
  const batchResults = ref<BatchRunRowResult[]>([])

  async function handleRunBatch() {
    const runner = runBatchRow.value
    if (!runner) {
      notifyWarning('当前上下文未提供批量调试执行器')
      return
    }
    let parsed
    try {
      parsed = parseBatchDataset(batchDatasetText.value)
    } catch (err) {
      notifyWarning(err instanceof Error ? err.message : '数据集格式无效')
      return
    }
    batchRunning.value = true
    batchProgress.value = { done: 0, total: parsed.rows.length }
    batchResults.value = []
    try {
      batchResults.value = await runBatchRows(parsed.rows, (row) => runner(row), {
        maxConcurrency: 3,
        onProgress: (done, total) => {
          batchProgress.value = { done, total }
        },
      })
    } finally {
      batchRunning.value = false
    }
  }

  function downloadBatchCsv() {
    if (!batchResults.value.length) return
    const blob = new Blob([exportBatchResultsCsv(batchResults.value)], { type: 'text/csv;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = 'workflow-batch-results.csv'
    document.body.appendChild(link)
    link.click()
    link.remove()
    URL.revokeObjectURL(url)
  }

  return {
    batchDatasetText,
    batchRunning,
    batchProgress,
    batchResults,
    handleRunBatch,
    downloadBatchCsv,
  }
}
