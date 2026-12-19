import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { downloadAiAuditExport } from '@/api/mcp'
import { formatCount } from './aiUsageView'
import { usageError, type UsageScope } from './useUsageReport'

export function useAuditExport(scope: UsageScope) {
  const exporting = ref(false)
  const exportError = ref('')
  const exportNotice = ref('')
  let version = 0
  watch([() => scope.days, () => scope.projectCode, () => scope.viewer, () => scope.refreshVersion], () => {
    version++
    exportError.value = ''
    exportNotice.value = ''
  })

  async function exportAudit() {
    if (exporting.value || scope.enabled === false) return
    const { days, projectCode, asOf } = scope
    const requested = version
    exporting.value = true
    exportError.value = ''
    exportNotice.value = ''
    try {
      const result = await downloadAiAuditExport({ days, projectCode, asOf })
      if (requested !== version || !scope.enabled) return
      const url = URL.createObjectURL(result.blob)
      const link = document.createElement('a')
      link.href = url
      link.download = result.fileName
      document.body.appendChild(link)
      link.click()
      link.remove()
      setTimeout(() => URL.revokeObjectURL(url), 1000)
      const rows = formatCount(result.rows)
      if (result.notices || result.truncated) {
        exportNotice.value = result.notices || `仅导出最近的 ${rows} 条记录，请缩小时间范围或选择业务系统`
        ElMessage.warning(exportNotice.value)
      }
      else ElMessage.success(`已导出 ${rows} 条审计记录`)
    } catch (error) {
      if (requested === version && scope.enabled) exportError.value = usageError(error)
    } finally {
      exporting.value = false
    }
  }
  return { exporting, exportAudit, exportError, exportNotice }
}
