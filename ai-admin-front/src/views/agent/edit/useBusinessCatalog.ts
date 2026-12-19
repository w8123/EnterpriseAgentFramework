import { computed, onScopeDispose, ref, shallowRef, watch } from 'vue'
import { loadBusinessCatalog, type BusinessCatalog } from '@/api/agentBusinessCatalog'
import { useAgentEditorContext } from './useAgentEditor'

export function useBusinessCatalog() {
  const { activeConfigSection, activeSection, form, pageLoading, agentId, workflowTools,
    policyText, isNew, useProjectCapabilities } = useAgentEditorContext()
  const ready = computed(() => !pageLoading.value && activeConfigSection.value === 'business'
    && activeSection.value === 'config' && useProjectCapabilities.value && !!form.projectCode && !!form.projectId)
  const withWorkflow = computed(() => workflowTools.value.some(tool => tool.enabled !== false))
  // The embedded session is bound to the exact identifier used by the host integration.
  const byId = ref(false)
  const canSwitchIdentifier = computed(() => !isNew && !!form.keySlug && form.keySlug !== agentId)
  const embedIdentifier = computed(() => byId.value && canSwitchIdentifier.value
    ? agentId : form.keySlug?.trim() || (isNew ? '' : agentId))
  const catalog = shallowRef<BusinessCatalog>()
  const error = ref('')
  const loading = ref(false)
  const preview = ref('')
  const previewError = ref('')
  let pending: AbortController | undefined

  async function refresh(employeeId = '') {
    pending?.abort()
    error.value = ''
    previewError.value = ''
    const { projectCode, projectId } = form
    if (!ready.value || !projectId || !projectCode) return
    const request = pending = new AbortController()
    loading.value = true
    const employee = employeeId.trim()
    preview.value = ''
    if (!employee) catalog.value = undefined
    try {
      const policy = employee ? JSON.parse(policyText.value || '{}') : {}
      const { data } = await loadBusinessCatalog({
        projectId, projectCode, agentId: embedIdentifier.value,
        externalUserId: employee || undefined, allowedRoles: employee ? form.allowedRoles : undefined,
        permissionRoles: policy.permissionRoles, allowedTenantIds: policy.allowedTenantIds,
        workflowReferences: withWorkflow.value,
      }, request.signal)
      if (request.signal.aborted) return
      if (!Array.isArray(data?.items)) throw new Error('目录返回异常')
      catalog.value = data
      preview.value = data.opened ? employee : ''
    } catch (e) {
      if (request.signal.aborted) return
      const status = (e as { response?: { status: number } }).response?.status
      if (employee) {
        previewError.value = status === 404 ? '找不到该项目下已同步的员工。'
          : status === 422 ? '员工不在此 Agent 的角色或租户范围内。'
            : status === 403 ? '无权预览该员工。' : '无法预览员工权限，请检查配置后重试。'
      } else {
        error.value = status === 403 ? '无权查看此项目的能力目录。' : '读取项目能力失败，已保留原选择。'
      }
    } finally {
      if (!request.signal.aborted) loading.value = false
    }
  }
  watch([ready, () => form.projectId, () => form.projectCode, () => form.allowedRoles?.join('|'),
    policyText, withWorkflow, embedIdentifier], () => {
    pending?.abort()
    loading.value = false
    catalog.value = undefined
    preview.value = ''
    if (ready.value) void refresh()
  }, { immediate: true })
  onScopeDispose(() => pending?.abort())
  return { catalog, loading, error, refresh, preview, previewError, withWorkflow, byId, canSwitchIdentifier, embedIdentifier }
}
