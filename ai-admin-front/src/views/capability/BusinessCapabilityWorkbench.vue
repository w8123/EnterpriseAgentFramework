<template>
  <WorkbenchPage layout="list" class="business-capability-workbench is-catalog">
    <PageHeader
      variant="standard"
      compact
      :artwork="false"
      presentation="plain"
      action-presentation="inline"
      domain="platform"
      title="业务能力"
      description="查找、同步、试调用并维护业务方法与 HTTP API。"
    >
      <template #actions>
        <div class="business-capability-navigation">
          <PageProjectScopeSelect
            v-if="showHeaderProjectScope"
            source="wallpaper"
            :allow-all="activeTab === 'java-methods'"
            class="capability-header-scope-select"
          />
          <div class="business-capability-catalog-actions" aria-label="能力目录操作">
            <LiquidGlassButton
              v-if="classificationMode.active.value"
              source="wallpaper"
              class="catalog-tool-trigger"
              type="primary"
              :icon="Close"
              :loading="classificationMode.busy.value"
              @click="exitClassificationMode"
            >
              退出调整
            </LiquidGlassButton>
            <template v-else>
              <LiquidGlassButton
                v-if="canOpenHttpApiAuth"
                source="wallpaper"
                :icon="Key"
                @click="handleOpenHttpApiAuth"
              >
                接口鉴权
              </LiquidGlassButton>
              <LiquidGlassButton
                v-if="activeTab === 'java-methods' && canSyncSdk"
                source="wallpaper"
                :icon="Refresh"
                :loading="syncing"
                @click="handleSyncSdk"
              >
                同步 SDK
              </LiquidGlassButton>
              <LiquidGlassButton
                v-else-if="activeTab === 'http-apis' && canRescanDocument"
                source="wallpaper"
                :icon="Refresh"
                :loading="syncing"
                @click="handleRescanDocument"
              >
                重新扫描文档
              </LiquidGlassButton>
              <LiquidGlassButton
                v-if="activeTab === 'java-methods' && canReadChanges"
                source="wallpaper"
                :type="pendingChanges > 0 ? 'warning' : undefined"
                @click="openChanges()"
              >
                {{ pendingChanges > 0 ? `待确认变更 (${pendingChanges})` : '变更记录' }}
              </LiquidGlassButton>
              <LiquidGlassButton
                ref="toolsTrigger"
                source="wallpaper"
                class="catalog-tool-trigger"
                :icon="Folder"
                :disabled="!classificationMode.canAdjust.value || classificationMode.busy.value"
                :title="!classificationMode.canAdjust.value ? '请先选择具有维护权限的项目' : undefined"
                @click="classificationMode.enter()"
              >
                分类管理
              </LiquidGlassButton>
              <LiquidGlassButton
                v-if="canAddHttpApi"
                source="wallpaper"
                type="primary"
                :icon="Plus"
                @click="handleOpenAddHttpApi"
              >
                添加 API
              </LiquidGlassButton>
            </template>
          </div>
        </div>
      </template>
    </PageHeader>
    <section class="business-capability-content workbench-list-surface" aria-label="能力目录">
      <LiquidGlassNotice
        v-if="activeTab === 'java-methods' && pendingChanges > 0 && !classificationMode.active.value"
        type="warning"
        source="wallpaper"
        :title="`当前项目有 ${pendingChanges} 项契约变化待确认`"
        description="可信且无破坏性的声明已自动接纳；仅涉及引用影响或需业务判断的变化留待确认。"
        class="capability-pending-changes-notice"
      >
        <template #actions>
          <el-button type="primary" size="small" @click="openChanges({ state: 'PENDING' })">立即处理</el-button>
        </template>
      </LiquidGlassNotice>
      <LiquidGlassTabs
        source="wallpaper"
        :model-value="activeTab"
        :before-leave="selectTab"
        class="business-capability-tabs business-capability-catalog"
      >
        <el-tab-pane v-for="tab in tabs" :key="tab.value" :name="tab.value" :label="tab.label">
          <router-view v-if="activeTab === tab.value" />
        </el-tab-pane>
      </LiquidGlassTabs>
    </section>

    <CapabilityChangesDrawer
      v-model="changesDrawerVisible"
      :project-code="selectedProjectCode"
      @summary-change="onChangesSummaryChange"
      @catalog-change="notifyCatalogRefresh"
    />
  </WorkbenchPage>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, readonly, ref, watch } from 'vue'
import { Close, Folder, Key, Plus, Refresh } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { isNavigationFailure, useRoute, useRouter } from 'vue-router'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import PageProjectScopeSelect from '@/components/common/PageProjectScopeSelect.vue'
import { LiquidGlassButton, LiquidGlassNotice, LiquidGlassTabs } from '@/components/common/liquid-glass'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { listCapabilityChanges } from '@/api/registry'
import { getScanProjectOperationBlockers, triggerRescan, triggerSdkCapabilityScan } from '@/api/scanProject'
import { formatScanProjectBlockersMessage, parseScanProjectBlockersFromError } from '@/utils/scanProjectBlockers'
import { usePageProjectScope } from '@/composables/usePageProjectScope'
import CapabilityChangesDrawer from './components/CapabilityChangesDrawer.vue'
import { provideCatalogClassificationMode } from './composables/useCatalogClassificationMode'
import {
  provideCapabilityWorkbenchActions,
  type HttpApiHeaderController,
} from './composables/useCapabilityWorkbenchActions'
import {
  BUSINESS_METHOD_CATALOG_PATH,
  HTTP_API_CATALOG_PATH,
  type BusinessCapabilityCategory,
} from './businessCapabilityRoutes'

const route = useRoute()
const router = useRouter()
const pageProjectScope = usePageProjectScope()
const classificationMode = provideCatalogClassificationMode()
const toolsTrigger = ref<{ focus: () => void }>()
const tabs = [
  { value: 'java-methods', label: '业务方法', path: BUSINESS_METHOD_CATALOG_PATH },
  { value: 'http-apis', label: 'HTTP API', path: HTTP_API_CATALOG_PATH },
] as const

const activeTab = computed<BusinessCapabilityCategory>(() => (
  route.path.startsWith(HTTP_API_CATALOG_PATH) ? 'http-apis' : 'java-methods'
))
const showHeaderProjectScope = computed(() => Boolean(
  pageProjectScope?.isActive?.value && !classificationMode.active.value,
))
const selectedProjectId = computed<number | null>(() => {
  if (!pageProjectScope?.canLoadData?.value) return null
  const resolution = pageProjectScope.resolution?.value
  if (resolution?.kind === 'project') return resolution.project.id
  const selection = pageProjectScope.selection?.value
  if (typeof selection === 'number') return selection
  return pageProjectScope.requestParams?.value?.projectId ?? null
})
const selectedProject = computed(() => (
  (pageProjectScope?.readableProjects?.value || []).find(project => project.id === selectedProjectId.value) ?? null
))
const selectedProjectCode = computed(() => selectedProject.value?.projectCode?.trim() || '')
const canReadChanges = computed(() => Boolean(
  selectedProjectCode.value
  && platformSessionId.value
  && hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants,
    PLATFORM_PERMISSION_READ,
    'PROJECT',
    null,
    selectedProjectCode.value,
  ),
))
const canWriteProject = computed(() => Boolean(
  selectedProjectCode.value
  && platformSessionId.value
  && hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants,
    PLATFORM_PERMISSION_WRITE,
    'PROJECT',
    null,
    selectedProjectCode.value,
  ),
))
const canSyncSdk = computed(() => Boolean(
  canWriteProject.value
  && selectedProject.value
  && (selectedProject.value.projectKind === 'REGISTERED' || selectedProject.value.projectKind === 'HYBRID'),
))
const canRescanDocument = computed(() => Boolean(
  canWriteProject.value
  && selectedProject.value
  && selectedProject.value.projectKind === 'SCAN'
  && selectedProject.value.openapiDocumentUploaded,
))
const canOpenHttpApiAuth = computed(() => Boolean(
  activeTab.value === 'http-apis'
  && selectedProject.value
  && selectedProjectCode.value,
))
const canAddHttpApi = computed(() => Boolean(
  activeTab.value === 'http-apis'
  && canWriteProject.value,
))

const refreshRevision = ref(0)
const httpApiController = ref<HttpApiHeaderController | null>(null)
const syncing = ref(false)
const pendingChanges = ref(0)
const changesDrawerVisible = ref(false)
let disposed = false
let summarySequence = 0
let syncActionSequence = 0

onBeforeUnmount(() => {
  disposed = true
  summarySequence += 1
  syncActionSequence += 1
})

watch(selectedProjectId, () => {
  syncActionSequence += 1
  syncing.value = false
})

function notifyCatalogRefresh() {
  refreshRevision.value += 1
}

async function refreshPendingSummary() {
  const sequence = ++summarySequence
  const code = selectedProjectCode.value
  if (!code || !canReadChanges.value) {
    pendingChanges.value = 0
    return
  }
  try {
    const { data } = await listCapabilityChanges(code, { state: 'PENDING', current: 1, size: 1 })
    if (disposed || sequence !== summarySequence || code !== selectedProjectCode.value) return
    pendingChanges.value = Number.isSafeInteger(data?.pending) && data.pending > 0 ? data.pending : 0
  } catch {
    if (sequence === summarySequence) pendingChanges.value = 0
  }
}

function onChangesSummaryChange(summary: { pending: number }) {
  pendingChanges.value = Number.isSafeInteger(summary.pending) && summary.pending > 0 ? summary.pending : 0
}

function openChanges(options?: { state?: 'PENDING' | 'PROCESSED'; search?: string }) {
  if (!canReadChanges.value) return
  const nextQuery = { ...route.query }
  if (options?.state === 'PROCESSED') nextQuery.changes = 'history'
  else if (nextQuery.changes === 'history' && options?.state === 'PENDING') delete nextQuery.changes
  if (options?.search !== undefined) {
    if (options.search) nextQuery.changeSearch = options.search
    else delete nextQuery.changeSearch
    delete nextQuery.changePage
  }
  delete nextQuery.sourceSection
  if (JSON.stringify(nextQuery) !== JSON.stringify(route.query)) {
    void router.replace({ path: route.path, query: nextQuery, hash: route.hash })
  }
  changesDrawerVisible.value = true
}

function registerHttpApiActions(controller: HttpApiHeaderController) {
  httpApiController.value = controller
  return () => {
    if (httpApiController.value === controller) {
      httpApiController.value = null
    }
  }
}

function handleOpenHttpApiAuth() {
  httpApiController.value?.openApiAuth()
}

function handleOpenAddHttpApi() {
  httpApiController.value?.openAddApi()
}

provideCapabilityWorkbenchActions({
  refreshRevision: readonly(refreshRevision),
  openChanges,
  registerHttpApiActions,
})

watch(changesDrawerVisible, open => {
  if (open) return
  if (route.query.changes !== undefined || route.query.sourceSection !== undefined || route.query.changeSearch !== undefined || route.query.changePage !== undefined) {
    const nextQuery = { ...route.query }
    delete nextQuery.changes
    delete nextQuery.sourceSection
    delete nextQuery.changeSearch
    delete nextQuery.changePage
    void router.replace({ path: route.path, query: nextQuery, hash: route.hash })
  }
})

watch(
  [selectedProjectCode, canReadChanges, platformSessionId],
  () => {
    changesDrawerVisible.value = false
    void refreshPendingSummary()
  },
  { immediate: true },
)

watch(
  [() => route.query.changes, () => route.query.sourceSection, () => route.query.changeSearch, canReadChanges],
  () => {
    const requested = route.query.changes === 'open'
      || route.query.changes === 'history'
      || route.query.sourceSection === 'changes'
      || Boolean(route.query.changeSearch)
    if (requested && canReadChanges.value) {
      changesDrawerVisible.value = true
    }
  },
  { immediate: true },
)

watch(
  [activeTab, () => route.query.projectId, () => route.query.projectCode, () => route.query.scope, platformSessionId],
  classificationMode.reset,
)

async function exitClassificationMode() {
  if (await classificationMode.requestExit()) {
    await nextTick()
    toolsTrigger.value?.focus()
  }
}

async function handleSyncSdk() {
  const project = selectedProject.value
  if (disposed || syncing.value || !project || !canSyncSdk.value) return
  const actionSeq = ++syncActionSequence
  const isSameProject = () => !disposed && actionSeq === syncActionSequence && selectedProject.value?.id === project.id
  syncing.value = true
  try {
    const { data } = await triggerSdkCapabilityScan(project.id)
    if (!isSameProject()) return
    if (
      data.projectId !== project.id
      || (project.projectCode && data.projectCode !== project.projectCode)
      || !Number.isSafeInteger(data.capabilityCount)
      || data.capabilityCount < 0
    ) {
      throw new Error('SDK 同步返回的项目身份未确认，请重新核对')
    }
    notifyCatalogRefresh()
    await refreshPendingSummary()
    if (!isSameProject()) return
    ElMessage.success(`已同步 ${data.capabilityCount} 条 SDK 能力声明`)
  } catch (error) {
    if (!isSameProject()) return
    const responseMessage = (error as { response?: { data?: { message?: string } } })?.response?.data?.message
    ElMessage.error(responseMessage || (error instanceof Error ? error.message : 'SDK 同步失败'))
  } finally {
    if (actionSeq === syncActionSequence) {
      syncing.value = false
    }
  }
}

async function handleRescanDocument() {
  const project = selectedProject.value
  if (disposed || syncing.value || !project || !canRescanDocument.value) return
  const actionSeq = ++syncActionSequence
  const isSameProject = () => !disposed && actionSeq === syncActionSequence && selectedProject.value?.id === project.id
  syncing.value = true
  try {
    const { data: blockerCheck } = await getScanProjectOperationBlockers(project.id, 'RESCAN')
    if (!isSameProject()) return
    if (blockerCheck.blocked) {
      await ElMessageBox.alert(formatScanProjectBlockersMessage(blockerCheck), '操作被阻止', {
        type: 'warning',
        confirmButtonText: '知道了',
      })
      return
    }
    const { data } = await triggerRescan(project.id)
    if (!isSameProject()) return
    notifyCatalogRefresh()
    ElMessage.success(`重新扫描完成，发现 ${data.toolCount} 个接口`)
  } catch (error) {
    if (!isSameProject()) return
    const blockers = parseScanProjectBlockersFromError(error)
    if (blockers?.blocked) {
      await ElMessageBox.alert(formatScanProjectBlockersMessage(blockers), '操作被阻止', {
        type: 'warning',
        confirmButtonText: '知道了',
      })
      return
    }
    ElMessage.error('重新扫描失败，请核对项目文档后重试')
  } finally {
    if (actionSeq === syncActionSequence) {
      syncing.value = false
    }
  }
}

async function selectTab(value: string | number) {
  const tab = tabs.find(item => item.value === value)
  if (!tab) return false
  if (tab.value === activeTab.value) return true
  try {
    const failure = await router.push({ path: tab.path, query: route.query })
    return !isNavigationFailure(failure) && activeTab.value === tab.value
  } catch {
    return false
  }
}
</script>

<style scoped lang="scss">
.business-capability-navigation {
  display: flex;
  min-width: 0;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: nowrap;
  gap: var(--layout-page-header-action-gap);
}
.business-capability-navigation .capability-header-scope-select {
  flex: 0 1 220px;
  width: 220px;
  min-width: 176px;
  max-width: 240px;
}
.business-capability-content {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: var(--layout-heading-spacing);
}
.capability-pending-changes-notice {
  margin: 0;
}
.business-capability-catalog {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: var(--layout-heading-spacing);
}
// The native tabs retain their keyboard and panel lifecycle behavior.
.business-capability-tabs :deep(.el-tabs__content) { display: contents; }
.business-capability-tabs :deep(.el-tabs__header) { flex: 0 0 auto; min-width: 0; margin: 0; align-self: flex-start; }
.business-capability-catalog-actions { display: flex; align-items: center; gap: var(--layout-page-header-action-gap); }
.catalog-tool-trigger { min-width: 108px; }
.business-capability-tabs :deep(.el-tab-pane) { min-width: 0; overflow: visible; }
@media (max-width: 760px) {
  .business-capability-navigation { flex-wrap: wrap; justify-content: flex-start; width: 100%; }
  .business-capability-navigation .capability-header-scope-select { flex: 1 1 200px; width: 100%; max-width: none; }
  .business-capability-catalog-actions { flex-wrap: wrap; }
}
@media (min-width: 961px) {
  .business-capability-workbench.is-catalog { height: 100%; }
  .business-capability-workbench.is-catalog > .business-capability-content { flex: 1; min-height: 0; }
  .business-capability-catalog { flex: 1; min-height: 0; }
  .business-capability-tabs :deep(.el-tab-pane) { display: flex; flex: 1; min-height: 0; flex-direction: column; }
}
</style>
