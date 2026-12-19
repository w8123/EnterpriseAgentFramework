import { ElMessage, ElMessageBox } from 'element-plus'
import { onScopeDispose, watch, type Ref } from 'vue'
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
  parseScanProjectBlockersFromError,
} from '@/utils/scanProjectBlockers'
import { resolveProjectBackgroundForUpdate } from '@/views/registry/projectBackground'

export interface UseRegistryProjectDetailActionsDeps {
  project: Ref<ScanProject | null>
  projectCode: Ref<string>
  canWriteProject?: Readonly<Ref<boolean>>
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
  const canWrite = () => (deps.canWriteProject ? deps.canWriteProject.value : true)

  let deletionContextGeneration = 0
  let initialBackground: string | undefined
  let editContextGeneration = 0
  watch(() => [platformSessionId.value, deps.project.value?.id, deps.project.value?.projectCode, deps.projectCode.value] as const,
    () => {
      deletionContextGeneration++
      editContextGeneration++
      deps.deleteLoading.value = false
      deps.editSaving.value = false
      deps.editDialogVisible.value = false
    }, { flush: 'sync' })
  if (deps.canWriteProject) {
    watch(deps.canWriteProject, (allowed) => {
      if (!allowed) {
        editContextGeneration++
        deps.editSaving.value = false
        deps.editDialogVisible.value = false
      }
    }, { flush: 'sync' })
  }
  onScopeDispose(() => {
    deletionContextGeneration++
    editContextGeneration++
  })
  const deletionIsCurrent = (generation: number) =>
    generation === deletionContextGeneration && Boolean(platformSessionId.value)
  const editIsCurrent = (generation: number) =>
    generation === editContextGeneration && Boolean(platformSessionId.value) && canWrite()

  async function ensureProjectDeletionAllowed(projectId: number, generation: number): Promise<boolean> {
    if (!deletionIsCurrent(generation)) return false
    try {
      const { data } = await getScanProjectOperationBlockers(projectId, 'DELETE')
      if (!deletionIsCurrent(generation)) return false
      if (!data.blocked) return true
      await ElMessageBox.alert(formatScanProjectBlockersMessage(data), '操作被阻止', {
        type: 'warning',
        confirmButtonText: '知道了',
      })
      return false
    } catch {
      if (!deletionIsCurrent(generation)) return false
      ElMessage.error('检查引用关系失败')
      return false
    }
  }

  async function purgeOfflineInstances() {
    if (!deps.projectCode.value || deps.offlineInstanceCount.value === 0) return
    try {
      await ElMessageBox.confirm(
        `将删除 ${deps.offlineInstanceCount.value} 条离线状态的实例心跳记录。是否继续？`,
        '清理离线实例',
        { type: 'warning', confirmButtonText: '清理', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    deps.purgingOffline.value = true
    try {
      const { data } = await purgeRegistryProjectOfflineInstances(deps.projectCode.value, 0)
      ElMessage.success(`已清理 ${data.removed} 条离线实例`)
      await deps.loadInstances()
    } catch (error) {
      ElMessage.error((error as Error).message || '清理失败')
    } finally {
      deps.purgingOffline.value = false
    }
  }

  async function setInstanceStatus(instance: ProjectInstance, status: ProjectInstance['status']) {
    try {
      await updateRegistryProjectInstanceStatus(deps.projectCode.value, {
        instanceId: instance.instanceId,
        status,
      })
      ElMessage.success(status === 'DISABLED' ? '实例已禁用' : '实例已解除禁用')
      await deps.loadInstances()
    } catch (error) {
      ElMessage.error((error as Error).message || '实例状态更新失败')
    }
  }

  function openEditDialog() {
    const p = deps.project.value
    if (!p?.id || !canWrite()) return
    const projectKind = p.projectKind || 'REGISTERED'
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

  async function saveEditProject() {
    const p = deps.project.value
    if (!p?.id || deps.editSaving.value || !canWrite() || !platformSessionId.value) return
    if (!deps.editForm.name.trim() || !deps.editForm.baseUrl.trim()) {
      ElMessage.warning('请填写项目名称与业务系统后端地址')
      return
    }
    const backgroundResult = resolveProjectBackgroundForUpdate(deps.editForm.projectBackground)
    if (!backgroundResult.ok) {
      ElMessage.warning(backgroundResult.error)
      return
    }
    const businessPageUrl = deps.editForm.businessPageUrl?.trim() || ''
    if (businessPageUrl && (!isBusinessPageUrl(businessPageUrl) || businessPageUrl.length > 2048 || new URL(businessPageUrl).username || new URL(businessPageUrl).password)) {
      ElMessage.warning('业务系统页面地址须为有效的 HTTP 或 HTTPS 地址，且不能包含账号密码')
      return
    }
    if (deps.isEditingSdkProject.value && !deps.editForm.projectCode?.trim()) {
      ElMessage.warning('请填写项目编码')
      return
    }
    if (
      !deps.isEditingSdkProject.value
      && deps.editForm.projectKind !== 'REGISTERED'
      && !deps.editForm.specContent
      && !p.openapiDocumentUploaded
    ) {
      ElMessage.warning('非纯 SDK 项目请上传 OpenAPI 文档')
      return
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
        return
      }
      if (hasCredentialInput && (!credentialAppKey || !credentialAppSecret)) {
        ElMessage.warning('更新对接凭据时请同时填写 App Key 和 App Secret')
        return
      }
    }
    const targetProjectId = p.id
    const generation = editContextGeneration
    const sessionAtStart = platformSessionId.value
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
      if (!editIsCurrent(generation)) return
      if (canEditCredential && credentialAppKey && credentialAppSecret) {
        await updateScanProjectRegistryCredential(targetProjectId, {
          appKey: credentialAppKey,
          appSecret: credentialAppSecret,
        })
        if (!editIsCurrent(generation)) return
      }
      ElMessage.success('项目已更新')
      deps.editDialogVisible.value = false
      const routeCode = deps.projectCode.value
      const newCode = (data?.projectCode || '').trim()
      if (newCode && newCode !== routeCode) {
        await router.replace(`/registry/projects/${encodeURIComponent(newCode)}`)
        if (platformSessionId.value === sessionAtStart) {
          await deps.refresh()
        }
        return
      }
      if (editIsCurrent(generation)) {
        await deps.refresh()
      }
    } catch (error) {
      if (!editIsCurrent(generation)) return
      ElMessage.error((error as Error).message || '保存失败')
    } finally {
      if (editIsCurrent(generation)) deps.editSaving.value = false
    }
  }

  async function handleDeleteProject() {
    const p = deps.project.value
    if (!p?.id) return
    const generation = deletionContextGeneration
    if (!(await ensureProjectDeletionAllowed(p.id, generation))) return
    try {
      await ElMessageBox.confirm(
        `确认删除项目「${p.name}」吗？将删除项目及关联扫描、模块与语义数据。仍有业务方法、API 资产或受保护引用的项目无法删除。`,
        '删除确认',
        { type: 'warning' },
      )
    } catch {
      return
    }
    if (!deletionIsCurrent(generation)) return
    deps.deleteLoading.value = true
    try {
      await deleteScanProject(p.id)
      if (!deletionIsCurrent(generation)) return
      ElMessage.success('已删除')
      projectStore.clearCurrentProject(p.id)
      await router.push('/registry/projects')
    } catch (error) {
      if (!deletionIsCurrent(generation)) return
      const blockers = parseScanProjectBlockersFromError(error)
      if (blockers?.blocked) {
        await ElMessageBox.alert(formatScanProjectBlockersMessage(blockers), '无法删除', {
          type: 'warning',
          confirmButtonText: '知道了',
        })
        return
      }
      ElMessage.error((error as Error).message || '删除失败')
    } finally {
      if (deletionIsCurrent(generation)) deps.deleteLoading.value = false
    }
  }

  async function handleEditOpenApiFile(event: Event) {
    const input = event.target as HTMLInputElement
    const file = input.files?.[0]
    input.value = ''
    if (!file) return
    try {
      const document = await readOpenApiDocumentFile(file)
      deps.editForm.specFile = document.specFile
      deps.editForm.specContent = document.specContent
    } catch (error) {
      ElMessage.warning((error as Error).message)
    }
  }

  return {
    handleEditOpenApiFile,
    purgeOfflineInstances,
    setInstanceStatus,
    openEditDialog,
    saveEditProject,
    handleDeleteProject,
  }
}
