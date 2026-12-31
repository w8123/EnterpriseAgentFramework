<template>
  <LiquidGlassPage class="automation-page" :scrollable="!!editor">
    <AutomationEditor
      v-if="editor"
      :key="editor.id"
      :detail="editor.detail"
      :project="editor.project"
      :projects="writableProjectOptions"
      :seed="editor.seed"
      :enabled="!!readiness?.enabled"
      @saved="saved"
      @cancel="closeEditor"
    />
    <template v-else>
      <CollapsibleHeaderRegion :collapsed="isAutomationHeaderCollapsed">
        <PageHeader
          variant="overview"
          presentation="plain"
          action-presentation="inline"
          domain="governance"
          title="自动化中心"
          description="管理已发布的 Agent 和 Workflow，核对触发时间与运行结果。"
          :collapsed="isAutomationHeaderCollapsed"
        >
          <template #tags>
            <el-tag :type="readiness?.enabled ? 'success' : 'warning'">
              {{ readiness?.enabled ? '调度已开启' : readiness ? '调度已关闭' : '调度状态未确认' }}
            </el-tag>
            <el-tag v-if="asset" closable @close="resetFilters">{{ asset.type }} · {{ asset.id }}</el-tag>
          </template>
          <template #actions>
            <LiquidGlassButton source="wallpaper" :icon="Refresh" :loading="loading" @click="refreshAll"
              >刷新</LiquidGlassButton
            >
            <AiHandoffButton
              v-if="canCreateAutomation || projectOptions.length > 0"
              scenario="automation-manage"
              :context="{ projectCode: filters.projectCode }"
            />
            <LiquidGlassButton
              v-if="canCreateAutomation"
              source="wallpaper"
              type="primary"
              :icon="Plus"
              @click="openCreate"
            >
              新建自动化
            </LiquidGlassButton>
          </template>
        </PageHeader>
      </CollapsibleHeaderRegion>

      <LiquidGlassNotice
        v-if="readiness && !readiness.enabled"
        source="wallpaper"
        type="warning"
        title="自动运行暂未开启"
        description="现在只能保存草稿，不会按计划执行。请联系管理员确认自动化调度是否开启。"
      />

      <LiquidGlassNotice v-if="actionError" type="error" :title="actionError" source="wallpaper" />
      <LiquidGlassTable class="automation-card workbench-list-surface" :loading="loading">
        <template #toolbar>
          <LiquidGlassFilterBar :loading="loading" @query="search" @reset="resetFilters">
            <LiquidGlassInput
              v-model="filters.keyword"
              clearable
              :prefix-icon="Search"
              placeholder="搜索自动化名称、标识"
              aria-label="搜索自动化"
            />
            <LiquidGlassSelect
              v-model="filters.projectCode"
              :clearable="canReadAutomation()"
              filterable
              placeholder="所属项目"
              dropdown-title="所属项目"
              aria-label="所属项目"
              @change="onProjectFilterChanged"
            >
              <el-option
                v-for="project in projectOptions"
                :key="project.id"
                :label="projectLabel(project)"
                :value="project.projectCode"
              />
            </LiquidGlassSelect>
            <LiquidGlassSelect
              v-model="filters.status"
              clearable
              placeholder="全部状态"
              dropdown-title="自动化状态"
              aria-label="自动化状态"
            >
              <el-option label="草稿" value="DRAFT" />
              <el-option label="已启用" value="ACTIVE" />
              <el-option label="已暂停" value="PAUSED" />
              <el-option label="已触发" value="COMPLETED" />
              <el-option label="已归档" value="ARCHIVED" />
            </LiquidGlassSelect>
            <el-checkbox v-model="attention" @change="search">只看需处理</el-checkbox>
          </LiquidGlassFilterBar>
        </template>

        <div class="automation-table-shell">
          <el-table
            v-if="!loadError"
            :data="automations"
            :class="['automation-table', { 'is-empty': !loading && automations.length === 0 }]"
            empty-text=" "
          >
            <el-table-column label="计划 / 固定版本" min-width="205">
              <template #default="{ row }">
                <button type="button" class="automation-name" @click="openHistory(row)">{{ row.name }}</button>
                <div class="cell-meta">
                  {{ row.targetName || row.targetId }} · {{ row.targetType === 'AGENT' ? 'Agent' : 'Workflow' }}
                  {{ row.targetVersion || '#' + row.targetVersionId }}
                </div>
                <div v-if="!filters.projectCode" class="cell-meta">{{ row.projectCode }}</div>
              </template>
            </el-table-column>
            <el-table-column label="计划状态" width="112">
              <template #default="{ row }">
                <el-tag :type="statusTone(row.status)" size="small">{{ statusLabel(row.status) }}</el-tag>
                <div v-if="row.draftVersionId" class="cell-meta">有草稿</div>
                <div v-if="row.syncStatus && row.syncStatus !== 'COMPLETED'" class="flag">
                  {{ ['DEAD', 'RETRY'].includes(row.syncStatus) ? '同步异常' : '同步中' }}
                </div>
              </template>
            </el-table-column>
            <el-table-column label="下次触发" min-width="160">
              <template #default="{ row }">
                {{
                  row.status !== 'ACTIVE'
                    ? '—'
                    : row.triggerType === 'WEBHOOK'
                      ? '收到事件时'
                      : formatTime(row.nextFireAt, row.timeZone)
                }}
                <div class="cell-meta">{{ row.triggerType === 'WEBHOOK' ? 'Webhook' : scheduleLabel(row) }}</div>
                <div v-if="row.triggerType !== 'WEBHOOK'" class="cell-meta">{{ row.timeZone }}</div>
              </template>
            </el-table-column>
            <el-table-column label="最近运行" min-width="145">
              <template #default="{ row }">
                <el-tag v-if="row.lastStatus" :type="occurrenceTone(row.lastStatus)" size="small">{{
                  occurrenceStatusLabel(row.lastStatus)
                }}</el-tag>
                <span v-else class="muted">尚未运行</span>
                <div v-if="row.lastRunAt" class="cell-meta">{{ formatTime(row.lastRunAt, row.timeZone) }}</div>
                <div v-if="row.reviewCount" class="flag">{{ row.reviewCount }} 次待核对</div>
                <div v-if="row.runningCount || row.pendingCount" class="cell-meta">
                  执行中 {{ row.runningCount }} · 排队 {{ row.pendingCount }}
                </div>
              </template>
            </el-table-column>
            <el-table-column label="执行授权" min-width="130">
              <template #default="{ row }">
                {{ authorization(row.authorizedBy) }}
                <div class="cell-meta">{{ row.reauthorizationRequired ? '请编辑并重新授权' : row.requireEmployee ? '员工委托' : '仅服务账号' }}</div>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="150" fixed="right">
              <template #default="{ row }">
                <div class="row-actions">
                  <el-button link type="primary" @click="openHistory(row)">{{
                    row.reviewCount ? '核对' : '记录'
                  }}</el-button>
                  <el-button
                    v-if="row.status !== 'ARCHIVED' && canWriteAutomation(row.projectCode)"
                    link
                    type="primary"
                    :loading="opening === row.automationKey"
                    @click="openEdit(row)"
                    >编辑</el-button
                  >
                  <el-dropdown
                    v-if="
                      row.status !== 'ARCHIVED' &&
                      (canWriteAutomation(row.projectCode) || canOperateAutomation(row.projectCode))
                    "
                    trigger="click"
                    @command="(action: string) => operate(action, row)"
                  >
                    <el-button link :icon="MoreFilled" aria-label="更多操作" :disabled="busy" />
                    <template #dropdown>
                      <el-dropdown-menu>
                        <el-dropdown-item
                          v-if="
                            canOperateAutomation(row.projectCode) &&
                            !row.reauthorizationRequired && row.triggerType !== 'WEBHOOK' &&
                            ['ACTIVE', 'COMPLETED'].includes(row.status)
                          "
                          command="run"
                          :disabled="!readiness?.enabled"
                          >立即运行</el-dropdown-item
                        >
                        <template v-if="canWriteAutomation(row.projectCode)">
                          <el-dropdown-item v-if="row.status === 'ACTIVE'" command="pause">暂停</el-dropdown-item>
                          <el-dropdown-item
                            v-if="row.status === 'PAUSED' && !row.reauthorizationRequired"
                            command="resume"
                            :disabled="!readiness?.enabled"
                            >恢复</el-dropdown-item
                          >
                          <el-dropdown-item command="archive">归档</el-dropdown-item>
                        </template>
                      </el-dropdown-menu>
                    </template>
                  </el-dropdown>
                </div>
              </template>
            </el-table-column>
          </el-table>

          <div v-if="!loading && loadError" class="automation-empty-state" role="alert">
            <div class="automation-empty-icon" aria-hidden="true">
              <el-icon><Clock /></el-icon>
            </div>
            <div class="automation-empty-copy">
              <h3>{{ loadErrorForbidden ? '无权查看当前范围的自动化任务' : '自动化任务加载失败' }}</h3>
              <p>{{ loadError }}</p>
            </div>
            <LiquidGlassButton
              class="automation-empty-action"
              type="primary"
              :loading="loading"
              @click="loadAutomations"
            >
              重试
            </LiquidGlassButton>
          </div>

          <div v-else-if="!loading && !loadError && automations.length === 0" class="automation-empty-state">
            <div class="automation-empty-icon" aria-hidden="true">
              <el-icon><Clock /></el-icon>
            </div>
            <div class="automation-empty-copy">
              <h3>{{ filtered ? '没有符合条件的计划' : '还没有自动化任务' }}</h3>
              <p v-if="filtered">可以清空筛选，查看其他计划。</p>
              <p v-else>新建后，系统会按你设置的时间运行，并在这里保留运行记录。</p>
            </div>
            <LiquidGlassButton v-if="filtered" @click="resetFilters">清空筛选</LiquidGlassButton>
            <LiquidGlassButton
              v-else-if="canCreateAutomation"
              class="automation-empty-action"
              type="primary"
              :icon="Plus"
              @click="openCreate"
            >
              创建第一个自动化
            </LiquidGlassButton>
          </div>
        </div>

        <template #pagination>
          <LiquidGlassPagination
            v-model:current-page="page"
            v-model:page-size="size"
            :total="total"
            @change="loadAutomations"
          />
        </template>
      </LiquidGlassTable>
      <AutomationHistory
        v-if="history"
        :key="history.row.automationKey + (history.occurrence || '')"
        :occurrence="history.occurrence"
        :row="history.row"
        :issued="history.issued"
        :writable="canWriteAutomation(history.row.projectCode)"
        :operable="canOperateAutomation(history.row.projectCode)"
        :can-trace="hasAutomationProjectPermission(PLATFORM_PERMISSION_RUNOPS_READ, history.row.projectCode)"
        :enabled="!!readiness?.enabled"
        @close="closeHistory"
        @changed="loadAutomations"
      />
    </template>
  </LiquidGlassPage>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Clock, MoreFilled, Plus, Refresh, Search } from '@element-plus/icons-vue'
import CollapsibleHeaderRegion from '@/components/common/CollapsibleHeaderRegion.vue'
import AutomationEditor from './AutomationEditor.vue'
import AutomationHistory from './AutomationHistory.vue'
import {
  authorization,
  formatTime,
  messageOf,
  occurrenceStatusLabel,
  occurrenceTone,
  projectLabel,
  scheduleLabel,
  statusLabel,
  statusTone,
} from './automationPresentation'
import PageHeader from '@/components/common/PageHeader.vue'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import {
  LiquidGlassButton,
  LiquidGlassFilterBar,
  LiquidGlassInput,
  LiquidGlassNotice,
  LiquidGlassPage,
  LiquidGlassSelect,
  LiquidGlassTable,
  LiquidGlassPagination,
} from '@/components/common/liquid-glass'
import { useCollapsiblePageHeader } from '@/composables/useCollapsiblePageHeader'

import {
  archiveAutomation,
  automationPage,
  getAutomation,
  getAutomationReadiness,
  pauseAutomation,
  resumeAutomation,
  runAutomationNow,
} from '@/api/automation'
import { useProjectStore } from '@/store/project'
import type {
  AutomationDetail,
  AutomationStatus,
  AutomationSummary,
  AutomationTargetType,
} from '@/types/automation'
import { PLATFORM_PERMISSION_RUNOPS_READ } from '@/auth/platformAccess'
import { platformSessionId } from '@/auth/platformSession'
import {
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_AUTOMATION_OPERATE,
  PLATFORM_PERMISSION_AUTOMATION_READ,
  PLATFORM_PERMISSION_AUTOMATION_WRITE,
} from '@/auth/platformAccess'
import { platformSessionUser } from '@/auth/platformSession'
const route = useRoute()
const router = useRouter()
const projectStore = useProjectStore()
const loading = ref(false)
const loadError = ref<string | null>(null)
const loadErrorForbidden = ref(false)
let automationsReqSeq = 0
const automations = ref<AutomationSummary[]>([])
const readiness = ref<Awaited<ReturnType<typeof getAutomationReadiness>>['data']>()
const { collapsed: isAutomationHeaderCollapsed, refreshScrollTargets: refreshAutomationHeaderScrollTargets } =
  useCollapsiblePageHeader({
    rootSelector: '.automation-page',
    scrollSelectors: ['.automation-table .el-scrollbar__wrap', '.automation-table .el-table__body-wrapper'],
  })

const filters = reactive({
  projectCode: typeof route.query.projectCode === 'string' ? route.query.projectCode : '',
  keyword: '',
  status: '' as AutomationStatus | '',
})

function hasAutomationProjectPermission(permission: string, projectCode?: string | null) {
  return hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants,
    permission,
    'PROJECT',
    null,
    projectCode,
  )
}

function canReadAutomation(projectCode?: string | null) {
  return hasAutomationProjectPermission(PLATFORM_PERMISSION_AUTOMATION_READ, projectCode)
}

function canWriteAutomation(projectCode?: string | null) {
  return hasAutomationProjectPermission(PLATFORM_PERMISSION_AUTOMATION_WRITE, projectCode)
}

function canOperateAutomation(projectCode?: string | null) {
  return hasAutomationProjectPermission(PLATFORM_PERMISSION_AUTOMATION_OPERATE, projectCode)
}

const projectOptions = computed(() =>
  projectStore.projects.filter((item) => Boolean(item.projectCode) && canReadAutomation(item.projectCode)),
)
const writableProjectOptions = computed(() =>
  projectOptions.value.filter((item) => canWriteAutomation(item.projectCode)),
)
const canCreateAutomation = computed(() => writableProjectOptions.value.length > 0)

interface TargetSeed {
  type: AutomationTargetType
  id: string
  versionId?: number
}
const history = ref<{ row: AutomationSummary; issued?: AutomationDetail; occurrence?: string }>()
const editor = ref<{ id: number; project: string; detail?: AutomationDetail; seed?: TargetSeed }>()
const opening = ref('')
const busy = ref(false)
const actionError = ref('')
const attention = ref(false)
const total = ref(0)
const page = ref(1)
const size = ref(20)
const asset = ref<TargetSeed>()
const filtered = computed(() => filters.keyword || filters.status || attention.value || asset.value)
let generation = 0
let readySeq = 0
function invalidate() {
  generation++
  readySeq++
  automationsReqSeq++
  opening.value = ''
  editor.value = undefined
  history.value = undefined
  actionError.value = ''
}
onBeforeUnmount(invalidate)
watch(platformSessionId, () => {
  invalidate()
  automations.value = []
  total.value = 0
  readiness.value = undefined
})
let localRoute = ''
watch(
  () => route.fullPath,
  (path) => {
    const handled = localRoute === path
    localRoute = ''
    if (!handled) void initialize()
  },
)
function syncListRoute() {
  const location = { path: route.path, query: { projectCode: filters.projectCode || undefined } }
  localRoute = router.resolve(location).fullPath
  void router.replace(location)
}
onMounted(initialize)
async function initialize() {
  invalidate()
  const id = generation
  if (!projectStore.projects.length) {
    try {
      await projectStore.fetchProjects()
    } catch (error) {
      if (id === generation) loadError.value = messageOf(error, '项目加载失败，请刷新重试。')
      return
    }
  }
  if (id !== generation) return
  const { projectCode, targetType, targetId, versionId, create } = route.query
  asset.value =
    (targetType === 'AGENT' || targetType === 'WORKFLOW') && typeof targetId === 'string'
      ? { type: targetType, id: targetId, versionId: Number(versionId) || undefined }
      : undefined
  filters.projectCode =
    projectOptions.value.find((p) => p.projectCode === (projectCode || projectStore.currentProjectCode))
      ?.projectCode ||
    projectOptions.value[0]?.projectCode ||
    ''
  page.value = 1
  await refreshAll()
  const { workAutomation, workOccurrence } = route.query
  if (id === generation && workAutomation && !create) {
    if (projectCode !== filters.projectCode || typeof workAutomation !== 'string' ||
        typeof workOccurrence !== 'string' || !/^[1-9]\d*$/.test(workOccurrence)) {
      actionError.value = '无法定位原运行记录，请核对项目权限。'
      return
    }
    try {
      const { data } = await getAutomation(workAutomation)
      if (id !== generation || editor.value || history.value) return
      if (data.automation.automationKey !== workAutomation || data.automation.projectCode !== projectCode) {
        actionError.value = '计划与项目不匹配，请刷新后重试。'
        return
      }
      history.value = { row: data.automation, issued: data, occurrence: workOccurrence }
    } catch (err) {
      if (id === generation) actionError.value = messageOf(err, '读取原运行记录失败，请核对访问权限。')
    }
    return
  }
  if (
    generation === id &&
    create === '1' &&
    asset.value &&
    projectCode === filters.projectCode &&
    canWriteAutomation(filters.projectCode)
  ) {
    openCreate()
  }
}
async function refreshAll() {
  await Promise.all([loadReadiness(), loadAutomations()])
  refreshAutomationHeaderScrollTargets()
}

async function loadReadiness() {
  const seq = ++readySeq
  try {
    const { data } = await getAutomationReadiness()
    if (seq === readySeq) readiness.value = data
  } catch {
    if (seq === readySeq) readiness.value = undefined
  }
}

function isForbiddenError(err: unknown): boolean {
  const candidate = err as { status?: unknown; code?: unknown; response?: { status?: unknown } } | null | undefined
  return (
    Number(candidate?.status) === 403 ||
    Number(candidate?.code) === 403 ||
    Number(candidate?.response?.status) === 403
  )
}

async function loadAutomations() {
  const seq = ++automationsReqSeq
  const projectSnapshot = filters.projectCode
  loading.value = true
  loadError.value = null
  loadErrorForbidden.value = false
  try {
    const { data } = await automationPage({
      projectCode: projectSnapshot || undefined,
      status: filters.status,
      keyword: filters.keyword.trim() || undefined,
      page: page.value,
      size: size.value,
      attention: attention.value,
      targetType: asset.value?.type,
      targetId: asset.value?.id,
    })
    if (seq !== automationsReqSeq) return
    automations.value = data.items
    total.value = data.total
    if (page.value > 1 && !data.items.length) {
      page.value = 1
      await loadAutomations()
    }
  } catch (err) {
    if (seq !== automationsReqSeq) return
    automations.value = []
    total.value = 0
    loadErrorForbidden.value = isForbiddenError(err)
    loadError.value = loadErrorForbidden.value
      ? '当前账号无权读取该项目的自动化任务，请切换项目范围或联系管理员。'
      : messageOf(err, '自动化任务列表加载失败，请检查网络或服务状态后重试。')
  } finally {
    if (seq === automationsReqSeq) {
      loading.value = false
    }
  }
}

function search() {
  page.value = 1
  opening.value = ''
  generation++
  void loadAutomations()
}
function onProjectFilterChanged() {
  syncListRoute()
  asset.value = undefined
  automations.value = []
  history.value = undefined
  search()
}
function resetFilters() {
  attention.value = false
  filters.keyword = ''
  filters.status = ''
  if (asset.value) {
    asset.value = undefined
    void router.replace({ path: '/automations', query: { projectCode: filters.projectCode } })
  } else search()
}
function openCreate() {
  if (!canCreateAutomation.value || busy.value) return
  const project =
    (canWriteAutomation(filters.projectCode) && filters.projectCode) || writableProjectOptions.value[0]?.projectCode
  if (!project) return
  opening.value = ''
  editor.value = { id: ++generation, project, seed: asset.value }
}
async function openEdit(row: AutomationSummary) {
  if (!canWriteAutomation(row.projectCode) || busy.value) return
  const id = ++generation
  const key = row.automationKey
  opening.value = key
  actionError.value = ''
  try {
    const { data } = await getAutomation(key)
    if (id !== generation || !canWriteAutomation(row.projectCode)) return
    if (
      data.automation.automationKey !== key ||
      data.automation.projectCode !== row.projectCode ||
      !data.currentVersion ||
      data.automation.status === 'ARCHIVED'
    )
      throw new Error('计划已变化，请刷新后再编辑')
    editor.value = { id, project: row.projectCode || '', detail: data }
  } catch (err) {
    if (id === generation) actionError.value = messageOf(err, '无法读取计划，请刷新重试')
  } finally {
    if (id === generation) opening.value = ''
  }
}
function closeEditor() {
  editor.value = undefined
  if (route.query.create) void router.replace({ path: route.path, query: { ...route.query, create: undefined } })
}
function saved(data: AutomationDetail) {
  editor.value = undefined
  filters.projectCode = data.automation.projectCode || ''
  filters.keyword = ''
  filters.status = ''
  asset.value = undefined
  attention.value = false
  if (route.query.create || route.query.targetId || route.query.projectCode !== filters.projectCode) syncListRoute()
  search()
  if (data.issuedWebhookSecret) history.value = { row: data.automation, issued: data }
}
function closeHistory() {
  history.value = undefined
  if (route.query.workAutomation) syncListRoute()
}
function openHistory(row: AutomationSummary) {
  generation++
  opening.value = ''
  history.value = { row }
}

async function operate(action: string, row: AutomationSummary) {
  if (busy.value) return
  const id = ++generation
  opening.value = ''
  const key = row.automationKey
  const allowed = () =>
    action === 'run' ? canOperateAutomation(row.projectCode) : canWriteAutomation(row.projectCode)
  if (!allowed()) return
  const impact = '将取消 ' + row.pendingCount + ' 个排队或退避实例，已开始的运行不会撤销。'
  const info: Record<string, [string, string]> = {
    run: [
      '立即运行',
      '将真实执行 ' +
        row.targetName +
        ' #' +
        row.targetVersionId +
        '，授权人 ' +
        authorization(row.authorizedBy) +
        (row.requireEmployee ? '。员工账号无效时停止。' : '。只使用服务账号，授权失效时停止。'),
    ],
    pause: ['暂停计划', impact],
    resume: ['恢复计划', '按生效版本恢复，未发布的草稿不会启用。授权人 ' + authorization(row.authorizedBy)],
    archive: ['归档计划', '归档后不可恢复。' + impact],
  }
  const [title, body] = info[action]
  busy.value = true
  actionError.value = ''
  try {
    await ElMessageBox.confirm(body, title + ' · ' + row.name, {
      type: 'warning',
      confirmButtonText: title,
      cancelButtonText: '返回',
    })
    if (generation !== id || !allowed()) return
    if (action === 'run') {
      const requestId = Array.from(crypto.getRandomValues(new Uint32Array(4))).join('-')
      await runAutomationNow(key, row.revision, requestId)
    } else if (action === 'pause') await pauseAutomation(key, row.revision)
    else if (action === 'resume') await resumeAutomation(key, row.revision)
    else if (action === 'archive') await archiveAutomation(key, row.revision)
    if (generation !== id) return
    ElMessage.success(action === 'run' ? '已提交运行，请在记录中核对结果' : '计划状态已更新')
    if (action === 'run') openHistory(row)
    await loadAutomations()
  } catch (err) {
    if (id === generation && err !== 'cancel' && err !== 'close')
      actionError.value = messageOf(err, '操作未确认，请先刷新核对')
  } finally {
    busy.value = false
  }
}
</script>
<style scoped>
.automation-page {
  min-height: 100%;
  background: transparent;
}

.automation-page :deep(.app-page-header--governance) {
  --page-header-domain-tone: var(--brand-active);
  --page-header-domain-rgb: var(--brand-primary-rgb);
}

.automation-card {
  min-height: 320px;
}

.automation-table {
  width: 100%;
}

.automation-table :deep(td.el-table__cell) {
  height: 62px;
}

.automation-table.is-empty :deep(.el-table__empty-block) {
  display: none;
}

.automation-empty-state {
  display: grid;
  grid-template-columns: 72px minmax(0, 1fr) auto;
  min-height: 200px;
  align-items: center;
  gap: var(--layout-panel-padding);
  margin: var(--layout-panel-padding);
  padding: var(--layout-panel-padding);
  border: 1px dashed var(--border-glass-edge);
  border-radius: var(--radius-xl);
  background: var(--surface-glass-inset);
}

.automation-empty-icon {
  display: grid;
  width: 72px;
  height: 72px;
  place-items: center;
  border: 1px solid var(--border-glass-edge);
  border-radius: 20px;
  background: var(--surface-glass-inset);
  color: var(--brand-on-surface);
  box-shadow: var(--glass-rim-double);
}

.automation-empty-icon .el-icon {
  font-size: 32px;
}

.automation-empty-copy {
  min-width: 0;
}

.automation-empty-copy h3 {
  margin: 0 0 8px;
  color: var(--text-primary);
  font-size: 17px;
}

.automation-empty-copy p {
  max-width: 620px;
  margin: 0;
  color: var(--text-muted);
  line-height: 1.65;
}

.automation-name {
  appearance: none;
  border: 0;
  padding: 0;
  background: transparent;
  color: var(--text-link);
  cursor: pointer;
  font: inherit;
  text-align: left;
}

.automation-name {
  color: var(--text-primary);
  font-weight: 700;
}
.automation-name:hover {
  color: var(--brand-primary);
  text-decoration: underline;
}

.cell-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 5px;
  color: var(--text-muted);
  font-size: 12px;
}

.row-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}
.row-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
.flag {
  color: var(--status-warning);
  font-size: 12px;
}
.muted {
  color: var(--text-muted);
}
@media (max-width: 720px) {
  .automation-empty-state {
    grid-template-columns: 1fr;
    justify-items: start;
  }
}
</style>
