<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { useRoute } from 'vue-router'
import SdkMethodGuide from './SdkMethodGuide.vue'
import { ArrowDown, Clock, Key, Plus } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { batchAcceptHttpApis } from '@/api/httpApi'
import type { ResourceWorkspace } from '@/api/projectBusinessResources'
import { listCapabilityChanges } from '@/api/registry'
import type { PendingMethodChange } from '@/types/registry'
import { pendingMethodsFor } from './methodChanges'
import { getScanProjects, triggerSdkCapabilityScan } from '@/api/scanProject'
import { hasPlatformGlobalPermissionGrant, hasPlatformResourcePermission, PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { LiquidGlassButton, LiquidGlassDropdown, LiquidGlassNotice } from '@/components/common/liquid-glass'
import type { ScanProject } from '@/types/scanProject'
import CapabilityChangesDrawer from '@/views/capability/components/CapabilityChangesDrawer.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import HostedAgentPanel from '@/components/agent/HostedAgentPanel.vue'
import ResourceHttpTools from './ResourceHttpTools.vue'
import InternalToolAccessDialog from './InternalToolAccessDialog.vue'
import ResourceCatalogMenu from './ResourceCatalogMenu.vue'

const props = defineProps<{ workspace: ResourceWorkspace; scope?: string; tool: string; cards?: boolean; refreshing?: boolean }>()
const emit = defineEmits<{
  tool: [tool: string]
  pendingMethods: [rows: PendingMethodChange[]]
  changed: []
  detail: [apiId: number]
  search: []
  toggleView: []
}>()
const route = useRoute()
const methodGuide = ref(false)
const grants = computed(() => platformSessionUser.value?.permissionGrants)
const code = computed(() => props.workspace.projectCode)
const id = computed(() => props.workspace.projectId)
const canRead = computed(() => !!platformSessionId.value && !!code.value
  && hasPlatformResourcePermission(grants.value, PLATFORM_PERMISSION_READ, 'PROJECT', null, code.value))
const canWrite = computed(() => canRead.value
  && hasPlatformResourcePermission(grants.value, PLATFORM_PERMISSION_WRITE, 'PROJECT', null, code.value))
const canSearch = computed(() => hasPlatformGlobalPermissionGrant(grants.value, PLATFORM_PERMISSION_READ))
const projects = shallowRef<ScanProject[]>([])
const fetchedProject = computed(() => projects.value.find(item => item.id === id.value && item.projectCode === code.value))
const effectiveKind = computed(() => props.workspace.projectKind ?? fetchedProject.value?.projectKind ?? null)
const effectiveOpenapiUploaded = computed(() => props.workspace.openapiDocumentUploaded ?? fetchedProject.value?.openapiDocumentUploaded ?? false)
const projectReady = computed(() => Boolean(effectiveKind.value || fetchedProject.value))
const sdk = computed(() => effectiveKind.value === 'REGISTERED' || effectiveKind.value === 'HYBRID')
const hasHttpApis = computed(() => props.workspace.resources.some(row => row.subjectType === 'HTTP_API'))
const methodTitles = computed(() => new Map(props.workspace.resources
  .filter(row => row.subjectType === 'BUSINESS_METHOD')
  .map(row => [row.qualifiedName, row.title])))
const rescan = computed(() => canWrite.value && effectiveKind.value === 'SCAN' && effectiveOpenapiUploaded.value)
const needsHttpTools = computed(() => Boolean(props.tool && !['changes', 'search', 'internal-tools'].includes(props.tool)))
const showGrants = ref(false)
const loading = ref(false)
const syncing = ref(false)
const acceptingHttpApis = ref(false)
const syncError = ref('')
const pending = ref<number>()
const summaryError = ref(false)
const changesOpen = computed(() => props.tool === 'changes')
let generation = 0
let summarySequence = 0

async function loadProjects() {
  const request = generation
  loading.value = true
  try {
    const { data } = await getScanProjects({}, { errorFeedback: 'local' })
    if (request !== generation) return
    const readable = data.filter(item => hasPlatformResourcePermission(grants.value, PLATFORM_PERMISSION_READ, 'PROJECT', null, item.projectCode))
    const matches = readable.filter(item => item.id === id.value || item.projectCode === code.value)
    projects.value = matches.length === 1 ? readable : []
  } catch {
    if (request === generation) projects.value = []
  } finally {
    if (request === generation) loading.value = false
  }
}

function updateSummary(summary: { state: string; pending: number }) {
  if (summary.state === 'loading') return
  ++summarySequence
  summaryError.value = summary.state !== 'ready' || !Number.isSafeInteger(summary.pending) || summary.pending < 0
  pending.value = summaryError.value ? undefined : summary.pending
}

async function loadSummary() {
  const request = ++summarySequence
  if (!canRead.value || changesOpen.value) return
  try {
    const { data } = await listCapabilityChanges(code.value, { state: 'PENDING', current: 1, size: 0, includePending: true })
    if (request !== summarySequence) return
    const rows = pendingMethodsFor(code.value, data)
    updateSummary({ state: 'ready', pending: data.pending })
    emit('pendingMethods', rows)
  } catch {
    if (request !== summarySequence) return
    updateSummary({ state: 'error', pending: 0 })
    emit('pendingMethods', [])
  }
}

watch([id, code, platformSessionId, canRead, canWrite], () => {
  ++generation
  showGrants.value = false
  projects.value = []
  syncing.value = loading.value = summaryError.value = false
  syncError.value = ''
  pending.value = undefined
  emit('pendingMethods', [])
  if (canRead.value && (!props.workspace.projectKind || needsHttpTools.value)) void loadProjects()
  void loadSummary()
}, { immediate: true })
watch(needsHttpTools, open => {
  if (open && canRead.value && !projects.value.length && !loading.value) void loadProjects()
})
watch(() => props.workspace, (next, last) => {
  if (next.projectId === last.projectId && next.projectCode === last.projectCode) void loadSummary()
})
watch(changesOpen, open => {
  if (open) ++summarySequence
  else void loadSummary()
})
onBeforeUnmount(() => { ++generation; ++summarySequence })

async function syncSdk() {
  if (syncing.value || !canWrite.value || !sdk.value) return
  const request = generation
  syncing.value = true
  syncError.value = ''
  try {
    const { data } = await triggerSdkCapabilityScan(id.value)
    if (request !== generation) return
    if (data.projectId !== id.value || data.projectCode !== code.value
      || !Number.isSafeInteger(data.capabilityCount) || data.capabilityCount < 0) {
      syncError.value = '无法核实 SDK 同步结果，请刷新后核对项目及变更记录。'
      return
    }
    ElMessage.success(`已同步 ${data.capabilityCount} 条 SDK 能力声明`)
    emit('changed')
    // The parent reloads the catalog. Keep the count fresh even if that reload fails.
    void loadSummary()
  } catch (reason) {
    if (request !== generation) return
    const error = reason as { response?: { data?: { message?: string } } }
    syncError.value = error?.response?.data?.message || 'SDK 同步失败，请核对项目实例和连接后重试。'
  } finally {
    if (request === generation) syncing.value = false
  }
}

async function confirmBatchAcceptReadOnlyHttpApis() {
  if (acceptingHttpApis.value || !canWrite.value || !projectReady.value) return
  try {
    await ElMessageBox.confirm(
      '将批量接纳当前项目中来源已确认的只读 HTTP API（GET / HEAD 及 Starter 声明只读的查询接口），写入与变更类接口会自动跳过。确认继续？',
      '批量接纳只读 HTTP API',
      { type: 'info', confirmButtonText: '确认批量接纳' },
    )
  } catch {
    return
  }
  const request = generation
  acceptingHttpApis.value = true
  syncError.value = ''
  try {
    const { data } = await batchAcceptHttpApis({ projectId: id.value, readOnlyOnly: true, limit: 2000 })
    if (request !== generation) return
    ElMessage.success(
      `已新接纳 ${data.acceptedCount} 条只读 HTTP API（原先已接纳 ${data.alreadyAcceptedCount} 条，跳过非只读 ${data.skippedNonReadOnlyCount} 条）`,
    )
    emit('changed')
    void loadSummary()
  } catch (reason) {
    if (request !== generation) return
    const error = reason as { response?: { data?: { message?: string } } }
    syncError.value = error?.response?.data?.message || '批量接纳只读 HTTP API 失败，请稍后重试。'
  } finally {
    if (request === generation) acceptingHttpApis.value = false
  }
}

function selectTool(value: string) {
  if (!canRead.value) return
  if (value === 'host-grants') { showGrants.value = canWrite.value; return }
  if (value === 'search') { if (canSearch.value) emit('search') }
  else if (value === 'batch-accept-readonly') { void confirmBatchAcceptReadOnlyHttpApis() }
  else if (value === 'sdk') {
    methodGuide.value = sdk.value
  } else if (value === 'history' || value === 'auth' || value === 'internal-tools' || canWrite.value) emit('tool', value)
}
</script>

<template>
  <section v-if="canRead" class="capability-tools" aria-label="业务能力操作">
    <div class="actions">
      <LiquidGlassButton v-if="canWrite && sdk" link :loading="syncing" @click="syncSdk">同步 SDK</LiquidGlassButton>
      <LiquidGlassButton v-if="pending" link :icon="Clock" type="warning" @click="emit('tool', 'changes')">
        待确认变更 ({{ pending }})
      </LiquidGlassButton>
      <LiquidGlassButton :icon="Key" @click="selectTool('internal-tools')">{{ canWrite ? '配置开放' : '查看项目授权' }}</LiquidGlassButton>
      <ResourceCatalogMenu :cards="cards" :loading="refreshing" @refresh="emit('changed')" @toggle-view="emit('toggleView')" @command="selectTool">
        <el-dropdown-item command="history" :icon="Clock" divided>变更记录</el-dropdown-item>
        <el-dropdown-item v-if="sdk" command="sdk">查看业务方法示例</el-dropdown-item>
        <el-dropdown-item v-if="projectReady && (!sdk || hasHttpApis)" command="auth">HTTP 连接与鉴权</el-dropdown-item>
        <el-dropdown-item command="internal-tools">内部应用工具</el-dropdown-item>
        <el-dropdown-item v-if="canWrite" command="host-grants">独立助手授权</el-dropdown-item>
        <el-dropdown-item v-if="canWrite && projectReady && (!sdk || hasHttpApis)" :disabled="acceptingHttpApis" command="batch-accept-readonly">
          批量接纳只读 HTTP API
        </el-dropdown-item>
        <el-dropdown-item v-if="rescan" command="rescan">重新扫描文档</el-dropdown-item>
        <el-dropdown-item v-if="canSearch" command="search" divided>跨项目检索业务方法</el-dropdown-item>
      </ResourceCatalogMenu>
      <LiquidGlassDropdown v-if="canWrite && projectReady" trigger="click" placement="bottom-end" @command="selectTool">
        <LiquidGlassButton type="primary" :icon="Plus">添加能力<el-icon class="el-icon--right"><ArrowDown /></el-icon></LiquidGlassButton>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item v-if="sdk" command="sdk">声明 SDK 业务方法</el-dropdown-item>
            <el-dropdown-item command="agent" :divided="sdk">让我的 AI 扫描接口</el-dropdown-item>
            <el-dropdown-item command="batch" divided>导入 OpenAPI / Postman / HAR</el-dropdown-item>
            <el-dropdown-item command="curl">粘贴 curl</el-dropdown-item>
            <el-dropdown-item command="manual">手动添加 HTTP API</el-dropdown-item>
            <el-dropdown-item command="platform">导入 Dify / n8n 工作流</el-dropdown-item>
            <el-dropdown-item v-if="sdk && !hasHttpApis" command="auth" divided>HTTP 连接与鉴权</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </LiquidGlassDropdown>
    </div>
    <small v-if="route.query.moduleKey">同步、导入和变更记录覆盖整个项目</small>
    <LiquidGlassNotice v-if="!loading && (!projectReady || (needsHttpTools && !fetchedProject))" type="warning" title="无法确认项目来源，暂不能同步、导入或配置连接。">
      <template #actions><LiquidGlassButton @click="loadProjects">重新读取</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <LiquidGlassNotice v-if="syncError" type="error" :title="syncError" />
    <LiquidGlassNotice v-if="summaryError" type="warning" title="待确认变更数量读取失败。">
      <template #actions><LiquidGlassButton @click="loadSummary">重试</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <CapabilityChangesDrawer v-if="changesOpen" :key="[platformSessionId, code, id].join(':')" :model-value="true" :project-code="code"
      :method-titles="methodTitles"
      @update:model-value="!$event && emit('tool', '')" @summary-change="updateSummary" @catalog-change="emit('changed')" />
    <SdkMethodGuide v-if="methodGuide && sdk" :key="code" @close="methodGuide = false" />
    <AppDialog v-if="canWrite && showGrants" v-model="showGrants" title="独立助手授权" width="min(760px, 95vw)">
      <HostedAgentPanel :key="[platformSessionId, code, id].join(':')" :project-code="code" />
    </AppDialog>
    <InternalToolAccessDialog v-if="tool === 'internal-tools'" :key="[platformSessionId, code, id].join(':')"
      :workspace="workspace" :scope="scope" :writable="canWrite" @saved="emit('changed')" @close="emit('tool', '')" />
    <ResourceHttpTools v-if="fetchedProject && !changesOpen && tool !== 'search' && tool !== 'internal-tools'" :workspace="workspace" :projects="projects" :tool="tool"
      @close="emit('tool', '')" @changed="emit('changed')" @detail="emit('detail', $event)" />
  </section>
</template>

<style scoped>
.capability-tools { display: contents; }
.actions { display: flex; align-items: center; justify-content: flex-end; flex-wrap: wrap; gap: var(--layout-control-gap); min-width: 0; }
.actions :deep(.el-button + .el-button) { margin-left: 0; }
.capability-tools > :not(.actions) { flex-basis: 100%; }
small { font-size: 12px; color: var(--text-secondary); text-align: end; }
@container (max-width: 440px) {
  .actions { display: contents; }
}
</style>
