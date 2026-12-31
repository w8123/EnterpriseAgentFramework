import { ElMessage, ElMessageBox } from 'element-plus'
import { onScopeDispose, reactive, watch, type Ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  deleteScanProject,
  getScanProjectOperationBlockers,
  updateScanProject,
  updateScanProjectRegistryCredential,
} from '@/api/scanProject'
import {
  purgeRegistryProjectOfflineInstances,
  updateRegistryProjectInstanceStatus,
} from '@/api/registry'
import type { ProjectInstance } from '@/types/registry'
import type { ScanProject, ScanProjectUpsertRequest } from '@/types/scanProject'
import { readOpenApiDocumentFile } from '@/utils/openapiDocument'
import { useProjectStore } from '@/store/project'
import { platformSessionId } from '@/auth/platformSession'
import { isBusinessPageUrl } from '@/utils/businessPageUrl'
import {
  formatScanProjectBlockersMessage,
  parseScanProjectBlockers,
  parseScanProjectBlockersFromError,
} from '@/utils/scanProjectBlockers'
import { resolveProjectBackgroundForUpdate } from '@/views/registry/projectBackground'

export type ProjectEditSection = 'basic' | 'connect' | 'background'

export interface UseRegistryProjectDetailActionsDeps {
  project: Ref<ScanProject | null>
  projectCode: Ref<string>
  canWriteProject: Readonly<Ref<boolean>>
  offlineInstanceCount: Readonly<Ref<number>>
  refresh: () => Promise<void>
  loadInstances: () => Promise<void>
  editDialogVisible: Ref<boolean>
  editSaving: Ref<boolean>
  deleteLoading: Ref<boolean>
  purgingOffline: Ref<boolean>
  editAccessLockedToSdk: Ref<boolean>
  editForm: ScanProjectUpsertRequest
  editCredentialForm: { appKey: string; appSecret: string }
  isEditingSdkProject: Readonly<Ref<boolean>>
}

export function useRegistryProjectDetailActions(deps: UseRegistryProjectDetailActionsDeps) {
  const router = useRouter()
  const projectStore = useProjectStore()
  const changingInstances = reactive(new Set<string>())
  let contextGeneration = 0
  let documentRead = 0
  let initialBackground: string | undefined

  function canWrite() {
    const project = deps.project.value
    return Boolean(platformSessionId.value && deps.canWriteProject.value && project?.id && deps.projectCode.value
      && project.projectCode === deps.projectCode.value)
  }
  const isCurrent = (generation: number) => generation === contextGeneration && canWrite()

  function invalidateContext() {
    contextGeneration++
    changingInstances.clear()
    deps.purgingOffline.value = false
    deps.deleteLoading.value = false
    deps.editSaving.value = false
    deps.editDialogVisible.value = false
  }
  watch([platformSessionId, () => deps.project.value?.id, () => deps.project.value?.projectCode, deps.projectCode],
    invalidateContext, { flush: 'sync' })
  watch(deps.canWriteProject, allowed => {
    if (!allowed) invalidateContext()
  }, { flush: 'sync' })
  watch(deps.editDialogVisible, open => {
    if (open) return
    documentRead++
    deps.editCredentialForm.appKey = ''
    deps.editCredentialForm.appSecret = ''
    deps.editForm.specContent = ''
  }, { flush: 'sync' })
  onScopeDispose(invalidateContext)

  async function ensureProjectDeletionAllowed(projectId: number, generation: number): Promise<boolean> {
    if (!isCurrent(generation)) return false
    try {
      const { data } = await getScanProjectOperationBlockers(projectId, 'DELETE')
      if (!isCurrent(generation)) return false
      const blockers = parseScanProjectBlockers(data, true)
      if (!blockers) throw new Error()
      if (!blockers.blocked) return true
      await ElMessageBox.alert(formatScanProjectBlockersMessage(blockers), '操作被阻止', {
        type: 'warning',
        confirmButtonText: '知道了',
      })
      return false
    } catch {
      if (!isCurrent(generation)) return false
      ElMessage.error('无法完整核对业务系统的影响范围，已阻止删除。请稍后重试。')
      return false
    }
  }

  async function purgeOfflineInstances() {
    const projectCode = deps.project.value?.projectCode
    const count = deps.offlineInstanceCount.value
    if (!canWrite() || !projectCode || count <= 0 || deps.purgingOffline.value || changingInstances.size) return
    const generation = contextGeneration
    deps.purgingOffline.value = true
    try {
      try {
        await ElMessageBox.confirm(
          `将删除 ${count} 条离线状态的实例心跳记录。是否继续？`,
          '清理离线实例',
          { type: 'warning', confirmButtonText: '清理', cancelButtonText: '取消' },
        )
      } catch {
        return
      }
      if (!isCurrent(generation)) return
      if (deps.offlineInstanceCount.value !== count) {
        ElMessage.warning('离线实例数量已变化，请核对后重新清理。')
        return
      }
      const { data } = await purgeRegistryProjectOfflineInstances(projectCode, 0)
      if (!isCurrent(generation)) return
      ElMessage.success(`已清理 ${data.removed} 条离线实例`)
      await deps.loadInstances()
    } catch (error) {
      if (isCurrent(generation)) ElMessage.error((error as Error).message || '清理失败')
    } finally {
      if (isCurrent(generation)) deps.purgingOffline.value = false
    }
  }

  async function setInstanceStatus(instance: ProjectInstance, status: ProjectInstance['status']) {
    const project = deps.project.value
    const { instanceId } = instance
    if (!canWrite() || !project?.projectCode || !instanceId || instance.projectId !== project.id
      || instance.projectCode !== project.projectCode || deps.purgingOffline.value || changingInstances.has(instanceId)) return
    const generation = contextGeneration
    changingInstances.add(instanceId)
    try {
      await updateRegistryProjectInstanceStatus(project.projectCode, { instanceId, status })
      if (!isCurrent(generation)) return
      ElMessage.success(status === 'DISABLED' ? '实例已禁用' : '实例已解除禁用')
      await deps.loadInstances()
    } catch (error) {
      if (isCurrent(generation)) ElMessage.error((error as Error).message || '实例状态更新失败')
    } finally {
      if (isCurrent(generation)) changingInstances.delete(instanceId)
    }
  }

  function openEditDialog() {
    const p = deps.project.value
    if (!p?.id || !canWrite() || deps.editSaving.value || deps.editDialogVisible.value) return
    const projectKind = p.projectKind
    if (!projectKind) {
      ElMessage.warning('项目接入方式缺失，请刷新项目后重试。')
      return
    }
    deps.editAccessLockedToSdk.value = projectKind === 'REGISTERED'
    deps.editForm.name = p.name
    deps.editForm.projectCode = p.projectCode ?? ''
    deps.editForm.projectKind = projectKind
    deps.editForm.environment = p.environment || 'dev'
    deps.editForm.owner = p.owner ?? ''
    deps.editForm.visibility = p.visibility || 'PRIVATE'
    deps.editForm.baseUrl = p.baseUrl
    deps.editForm.businessPageUrl = p.businessPageUrl ?? ''
    deps.editForm.contextPath = p.contextPath || ''
    deps.editForm.specFile = p.specFile ?? ''
    // 文档内容不随项目返回；留空表示保留已上传的文档。
    deps.editForm.specContent = ''
    initialBackground = p.projectBackground || undefined
    deps.editForm.projectBackground = initialBackground
    // The credential is deliberately write-only: project detail returns only the
    // configured flag, never the stored key/secret. Keep both inputs empty so a
    // plain project edit cannot accidentally replace the credential.
    deps.editCredentialForm.appKey = ''
    deps.editCredentialForm.appSecret = ''
    deps.editDialogVisible.value = true
  }

  async function saveEditProject(): Promise<ProjectEditSection | undefined> {
    const p = deps.project.value
    if (!p?.id || !p.projectKind || !deps.editDialogVisible.value || deps.editSaving.value || !canWrite()) return
    if (!deps.editForm.name.trim() || !deps.editForm.baseUrl.trim()) {
      ElMessage.warning('请填写项目名称与业务系统后端地址')
      return !deps.editForm.name.trim() ? 'basic' : 'connect'
    }
    const backgroundResult = resolveProjectBackgroundForUpdate(deps.editForm.projectBackground)
    if (!backgroundResult.ok) {
      ElMessage.warning(backgroundResult.error)
      return 'background'
    }
    const businessPageUrl = deps.editForm.businessPageUrl?.trim() || ''
    if (businessPageUrl && (!isBusinessPageUrl(businessPageUrl) || businessPageUrl.length > 2048 || new URL(businessPageUrl).username || new URL(businessPageUrl).password)) {
      ElMessage.warning('业务系统页面地址须为有效的 HTTP 或 HTTPS 地址，且不能包含账号密码')
      return 'connect'
    }
    if (deps.editForm.projectCode !== (p.projectCode ?? '')) {
      ElMessage.warning('项目编码不可变更，请重新打开编辑窗口。')
      return 'basic'
    }
    if (
      !deps.isEditingSdkProject.value
      && deps.editForm.projectKind !== 'REGISTERED'
      && !deps.editForm.specContent
      && !p.openapiDocumentUploaded
    ) {
      ElMessage.warning('非纯 SDK 项目请上传 OpenAPI 文档')
      return 'connect'
    }
    const credentialAppKey = deps.editCredentialForm.appKey.trim()
    const credentialAppSecret = deps.editCredentialForm.appSecret.trim()
    const hasStoredRegistryCredential = Boolean(p.registryCredentialConfigured)
    const hasCredentialInput = Boolean(credentialAppKey || credentialAppSecret)
    const editingSdk = deps.isEditingSdkProject.value
    const canEditCredential = editingSdk && p.sdkRegistrationStatus !== 'PENDING'
    if (canEditCredential) {
      if (!hasStoredRegistryCredential && (!credentialAppKey || !credentialAppSecret)) {
        ElMessage.warning('请填写 App Key 和 App Secret')
        return 'connect'
      }
      if (hasCredentialInput && (!credentialAppKey || !credentialAppSecret)) {
        ElMessage.warning('更新对接凭据时请同时填写 App Key 和 App Secret')
        return 'connect'
      }
    }
    const targetProjectId = p.id
    const generation = contextGeneration
    deps.editSaving.value = true
    try {
      const { projectBackground: _rawBackground, ...restEditForm } = deps.editForm
      const payload: ScanProjectUpsertRequest = {
        ...restEditForm,
        ...(backgroundResult.value !== undefined && backgroundResult.value !== (initialBackground ?? '') ? { projectBackground: backgroundResult.value } : {}),
        businessPageUrl,
        projectKind: deps.editAccessLockedToSdk.value ? 'REGISTERED' : deps.editForm.projectKind,
        specFile: !editingSdk && deps.editForm.specContent ? deps.editForm.specFile || null : null,
        specContent: !editingSdk ? deps.editForm.specContent || null : null,
        contextPath: deps.editForm.contextPath || '',
        owner: deps.editForm.owner || '',
      }
      const { data } = await updateScanProject(targetProjectId, payload)
      if (!isCurrent(generation)) return
      if (data?.projectCode !== p.projectCode) {
        ElMessage.error('返回的项目编码与当前系统不一致，请刷新项目核对。')
        return
      }
      if (canEditCredential && credentialAppKey && credentialAppSecret) {
        await updateScanProjectRegistryCredential(targetProjectId, {
          appKey: credentialAppKey,
          appSecret: credentialAppSecret,
        })
        if (!isCurrent(generation)) return
      }
      ElMessage.success('项目已更新')
      deps.editDialogVisible.value = false
      await deps.refresh()
    } catch (error) {
      if (!isCurrent(generation)) return
      ElMessage.error((error as Error).message || '保存失败')
    } finally {
      if (isCurrent(generation)) deps.editSaving.value = false
    }
  }

  async function handleDeleteProject() {
    const p = deps.project.value
    if (!p?.id || deps.deleteLoading.value || !canWrite()) return
    const generation = contextGeneration
    const { id, projectCode, name } = p
    if (!projectCode) return
    deps.deleteLoading.value = true
    try {
      if (!(await ensureProjectDeletionAllowed(id, generation)) || !isCurrent(generation)) return
      try {
        await ElMessageBox.confirm(
          '确认删除「' + name + '」(' + projectCode + '，#' + id + ')？关联扫描、模块与语义数据将删除，项目编码不能复用。其他系统和独立资源会保留。',
          '删除确认',
          { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' },
        )
      } catch {
        return
      }
      if (!isCurrent(generation)) return
      await deleteScanProject(id)
      if (!isCurrent(generation)) return
      ElMessage.success('已删除')
      projectStore.clearCurrentProject(id)
      await router.push('/registry/projects')
    } catch (error) {
      if (!isCurrent(generation)) return
      const blockers = parseScanProjectBlockersFromError(error)
      if (blockers?.blocked) {
        await ElMessageBox.alert(formatScanProjectBlockersMessage(blockers), '无法删除', {
          type: 'warning',
          confirmButtonText: '知道了',
        })
        return
      }
      const status = (error as { response?: { status?: number } })?.response?.status
      ElMessage.error(status === 503 ? '影响范围核对未完成，删除已阻止。请稍后重试。'
        : '未能确认删除结果，请先刷新项目列表并核对当前状态。')
    } finally {
      if (isCurrent(generation)) deps.deleteLoading.value = false
    }
  }

  async function handleEditOpenApiFile(event: Event) {
    const input = event.target as HTMLInputElement
    const file = input.files?.[0]
    input.value = ''
    if (!file || !canWrite() || !deps.editDialogVisible.value || deps.editSaving.value || deps.isEditingSdkProject.value) return
    const generation = contextGeneration
    const request = ++documentRead
    const current = () => isCurrent(generation) && request === documentRead && deps.editDialogVisible.value
    try {
      const document = await readOpenApiDocumentFile(file)
      if (!current()) return
      deps.editForm.specFile = document.specFile
      deps.editForm.specContent = document.specContent
    } catch (error) {
      if (current()) ElMessage.warning((error as Error).message)
    }
  }

  return {
    handleEditOpenApiFile,
    changingInstances,
    purgeOfflineInstances,
    setInstanceStatus,
    openEditDialog,
    saveEditProject,
    handleDeleteProject,
  }
}
