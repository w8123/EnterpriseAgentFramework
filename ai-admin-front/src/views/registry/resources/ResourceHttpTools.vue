<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { ResourceWorkspace } from '@/api/projectBusinessResources'
import { getScanProjectOperationBlockers, triggerRescan } from '@/api/scanProject'
import {
  hasPlatformResourcePermission, PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_WORKFLOW_CREDENTIAL_MANAGE,
  PLATFORM_PERMISSION_WRITE,
} from '@/auth/platformAccess'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import type { ScanProject } from '@/types/scanProject'
import { formatScanProjectBlockersMessage, parseScanProjectBlockersFromError } from '@/utils/scanProjectBlockers'
import HttpApiAddDialog from '@/views/api/components/HttpApiAddDialog.vue'
import ProjectApiAuthDialog from '@/views/api/components/ProjectApiAuthDialog.vue'

const props = defineProps<{ workspace: ResourceWorkspace; projects: readonly ScanProject[]; tool: string }>()
const emit = defineEmits<{ close: []; changed: []; detail: [apiId: number] }>()

function allowed(permission: string, code?: string | null) {
  return !!platformSessionId.value && !!code && hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants, permission, 'PROJECT', null, code,
  )
}
const project = computed(() => props.projects.find(p => p.id === props.workspace.projectId
  && p.projectCode === props.workspace.projectCode && allowed(PLATFORM_PERMISSION_READ, p.projectCode)))
const writable = computed(() => allowed(PLATFORM_PERMISSION_WRITE, project.value?.projectCode))
const canRescan = computed(() => writable.value && project.value?.projectKind === 'SCAN' && project.value.openapiDocumentUploaded)
const targets = computed(() => props.projects
  .filter(p => allowed(PLATFORM_PERMISSION_READ, p.projectCode) && allowed(PLATFORM_PERMISSION_WRITE, p.projectCode))
  .map(({ id, name, contextPath, projectCode }) => ({
    id, name, contextPath, projectCode,
    canManageCredential: allowed(PLATFORM_PERMISSION_WORKFLOW_CREDENTIAL_MANAGE, projectCode),
  })))
const addTab = computed(() => {
  switch (props.tool) {
    case 'agent': return 'agent'
    case 'manual': return 'form'
    case 'batch': case 'platform': case 'curl': return props.tool
    default: return null
  }
})
const configureAfterImport = ref(false)
const importedId = ref<number>()
const sampleId = computed(() => importedId.value ?? props.workspace.resources.find(
  row => row.subjectType === 'HTTP_API' && Number.isSafeInteger(row.subjectId) && row.subjectId > 0,
)?.subjectId ?? null)
const busy = ref(false)
const error = ref('')
let generation = 0
const changed = ref(false)
let openDetail: number | undefined

const context = computed(() => JSON.stringify([props.workspace.projectId, props.workspace.projectCode, platformSessionId.value, writable.value]))
watch([() => props.tool, context], ([, owner], [, previousOwner]) => {
  ++generation
  // Browser Back may dismiss the import result without triggering the dialog's close event.
  if (changed.value && owner === previousOwner) emit('changed')
  busy.value = false
  error.value = ''
  changed.value = false
  configureAfterImport.value = false
  importedId.value = undefined
  openDetail = undefined
})
onBeforeUnmount(() => { ++generation })

function close() {
  ++generation
  // Opening a freshly saved API also refreshes the parent workspace.
  const refresh = changed.value
  changed.value = false
  if (openDetail) { emit('detail', openDetail); return }
  if (refresh) emit('changed')
  emit('close')
}
function imported(result: { projectId: number; sampleApiId: number }) {
  if (result.projectId !== project.value?.id) return
  changed.value = true
  if (Number.isSafeInteger(result.sampleApiId) && result.sampleApiId > 0) importedId.value = result.sampleApiId
}
function saved(result: { apiId?: number; projectId?: number }) {
  if (result.projectId != null && result.projectId !== project.value?.id) return
  changed.value = true
  if (result.apiId && Number.isSafeInteger(result.apiId) && result.apiId > 0) openDetail = result.apiId
}
function configureAuth(targetId: number) {
  if (targetId !== project.value?.id) {
    ElMessage.info('接口已导入其他项目。请在目标项目的「更多」中打开「HTTP 连接与鉴权」。')
    return
  }
  configureAfterImport.value = true
}
async function rescan() {
  if (busy.value || props.tool !== 'rescan' || !canRescan.value || !project.value) return
  const id = project.value.id
  const request = generation
  busy.value = true
  error.value = ''
  try {
    const { data: check } = await getScanProjectOperationBlockers(id, 'RESCAN')
    if (generation !== request || !canRescan.value || project.value?.id !== id) return
    if (check.blocked !== false) {
      error.value = formatScanProjectBlockersMessage(check)
      return
    }
    const { data } = await triggerRescan(id)
    if (generation !== request) return
    if (!data || data.projectId !== id || !Number.isSafeInteger(data.apiCount) || data.apiCount < 0
      || typeof data.inventoryComplete !== 'boolean' || !Number.isSafeInteger(data.removedCount)
      || data.removedCount < 0 || (!data.inventoryComplete && data.removedCount !== 0)) {
      error.value = '无法核实扫描结果，请刷新后核对项目与接口。'
      return
    }
    if (data.inventoryComplete) {
      ElMessage.success(`重新扫描完成，发现 ${data.apiCount} 个接口${data.removedCount ? `，${data.removedCount} 个来源已移除` : ''}`)
    } else {
      ElMessage.warning(`仅识别 ${data.apiCount} 个接口，清单不完整，未列出的来源已保留。请核对 OpenAPI 3 文档。Swagger 2 请从「添加能力」导入。`)
    }
    changed.value = true
    close()
  } catch (cause) {
    if (generation !== request) return
    const blockers = parseScanProjectBlockersFromError(cause)
    error.value = blockers?.blocked ? formatScanProjectBlockersMessage(blockers) : '重新扫描失败，请核对项目文档后重试。'
  } finally {
    if (generation === request) busy.value = false
  }
}
</script>

<template>
  <template v-if="project && (addTab || tool === 'auth' || tool === 'rescan')">
    <ProjectApiAuthDialog v-if="tool === 'auth' || configureAfterImport" :model-value="true"
      :project-id="workspace.projectId" :project-code="workspace.projectCode" :base-url="project.baseUrl"
      :sample-api-id="sampleId" :can-write="writable"
      :can-manage-credential="allowed(PLATFORM_PERMISSION_WORKFLOW_CREDENTIAL_MANAGE, workspace.projectCode)"
      @saved="changed = true" @update:model-value="!$event && close()" />
    <HttpApiAddDialog v-else-if="addTab && writable" :key="tool" :model-value="true"
      :initial-tab="addTab" :project="project" :can-write="writable" :import-targets="targets" :can-configure-auth="writable"
      @imported="imported" @saved="saved" @configure-auth="configureAuth"
      @update:model-value="!$event && !configureAfterImport && close()" />
    <AppDialog v-else-if="tool === 'rescan' && canRescan" :model-value="true" title="重新扫描文档" width="500px"
      :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" @update:model-value="!$event && close()">
      <p>将重新扫描「{{ project.name }}」的 {{ project.specFile || 'OpenAPI 文档' }}，检查整个项目的接口变化。</p>
      <LiquidGlassNotice v-if="error" type="warning" source="backdrop" :title="error" />
      <template #footer>
        <LiquidGlassButton :disabled="busy" @click="close">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="busy" @click="rescan">确认扫描</LiquidGlassButton>
      </template>
    </AppDialog>
    <LiquidGlassNotice v-else type="warning" title="当前项目或账号无法使用此操作。">
      <template #actions><LiquidGlassButton @click="close">关闭</LiquidGlassButton></template>
    </LiquidGlassNotice>
  </template>
</template>
