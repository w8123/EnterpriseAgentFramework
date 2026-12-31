<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Delete, Refresh, TopRight } from '@element-plus/icons-vue'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { LiquidGlassButton, LiquidGlassNotice, LiquidGlassTable } from '@/components/common/liquid-glass'
import type { BizIndex } from '@/types/bizIndex'
import type { ProjectInstance } from '@/types/registry'
import { formatDateTime } from '@/utils/dateTime'
import { formatRelativeTime } from '@/utils/relativeTime'
import { indexAccess } from '@/views/biz-index/indexAccess'
import { indexRoute } from '@/views/biz-index/indexModel'
import { useBizIndexList } from '@/views/biz-index/useBizIndexList'
import AppDialog from '@/components/common/AppDialog.vue'
import ProjectRuntimeCards from './ProjectRuntimeCards.vue'
import ProjectActivityInstances from './ProjectActivityInstances.vue'

const props = defineProps<{
  projectCode: string
  projectId: number
  instances: ProjectInstance[]
  instancesObservedAt: number | null
  loadingInstances: boolean
  instancesLoadError: string
  offlineInstanceCount: number
  purgingOffline: boolean
  changingInstances: Set<string>
  canWriteProject: boolean
  canReadIndexes: boolean
  canOpenAccess?: boolean
  refreshTrigger: number
}>()
const emit = defineEmits<{
  refreshInstances: []
  purgeOffline: []
  setInstanceStatus: [instance: ProjectInstance, status: 'DISABLED' | 'OFFLINE']
  manageIndexes: []
  openAccess: []
}>()

const instancesVisible = ref(false)
const router = useRouter()
const canViewIndexes = computed(() => !!platformSessionId.value && props.canReadIndexes && !!props.projectCode
  && indexAccess(props.projectCode))
function belongsToProject(row: BizIndex) {
  return canViewIndexes.value && row.projectCode === props.projectCode && row.projectId === props.projectId
}
const catalog = reactive(useBizIndexList(belongsToProject))
const instances = computed(() => props.instances.filter(row => row.projectCode === props.projectCode && row.projectId === props.projectId))
const instancePager = reactive({ page: 1, size: 10 })
const indexPager = reactive({ page: 1, size: 10 })
function pageRows<T>(rows: T[], { page, size }: { page: number; size: number }) {
  return rows.slice((page - 1) * size, page * size)
}
watch(() => instances.value.length, count => {
  instancePager.page = Math.min(instancePager.page, Math.max(1, Math.ceil(count / instancePager.size)))
})
watch(() => catalog.indexes.length, count => {
  indexPager.page = Math.min(indexPager.page, Math.max(1, Math.ceil(count / indexPager.size)))
})

function refreshIndexes() {
  if (canViewIndexes.value) void catalog.fetchList()
}
const scope = computed(() => JSON.stringify([
  props.projectCode, props.projectId, platformSessionId.value, platformSessionUser.value?.permissionGrants, props.canReadIndexes,
]))
const generation = ref(0)
watch(scope, () => {
  generation.value++
  instancesVisible.value = false
  instancePager.page = indexPager.page = 1
  catalog.reset()
  refreshIndexes()
}, { immediate: true })
watch(() => props.refreshTrigger, refreshIndexes)

function openIndex(row: BizIndex) {
  if (belongsToProject(row)) void router.push(indexRoute(row))
}

const toolbar = ref<HTMLElement>()
const compact = ref(false)
watch(toolbar, (element, _, onCleanup) => {
  if (!element || typeof ResizeObserver === 'undefined') return
  const observer = new ResizeObserver(([entry]) => { compact.value = entry.contentRect.width < 930 })
  observer.observe(element)
  onCleanup(() => observer.disconnect())
}, { flush: 'post' })
onBeforeUnmount(() => catalog.reset())

function showInstances() {
  instancesVisible.value = true
}
defineExpose({ showInstances })
</script>

<template>
  <ProjectRuntimeCards
    v-if="canOpenAccess || instances.length || instancesLoadError"
    :project-id="projectId" :project-code="projectCode" :instances="instances" :observed-at="instancesObservedAt"
    :error="instancesLoadError" :loading="loadingInstances" :can-write="canWriteProject"
    :can-open-access="!!canOpenAccess" :refresh-trigger="refreshTrigger"
    @show-instances="showInstances" @refresh-instances="emit('refreshInstances')"
  />

  <AppDialog :key="generation" v-model="instancesVisible" title="实例心跳" width="min(1140px, 96vw)" align-center destroy-on-close>
    <LiquidGlassTable
      v-model:current-page="instancePager.page" v-model:page-size="instancePager.size"
      class="project-activity" source="backdrop" presentation="collection"
      :total="instances.length" :show-pagination="!instancesLoadError && instances.length >= 6"
      :page-sizes="[5, 10, 20, 50]" :empty="!!instancesLoadError || !instances.length"
      :loading="loadingInstances" pagination-label="实例分页"
    >
      <template #toolbar>
        <div ref="toolbar" class="activity-toolbar">
          <span class="instance-summary">
            {{ projectCode }}<template v-if="!instancesLoadError && instancesObservedAt != null"> · 共 {{ instances.length }} 个实例</template>
          </span>
          <div class="activity-actions">
            <LiquidGlassButton
              v-if="canWriteProject && offlineInstanceCount && !instancesLoadError"
              link :icon="Delete" :loading="purgingOffline" :disabled="changingInstances.size > 0 || loadingInstances"
              aria-label="清理离线实例" :title="'清理离线（' + offlineInstanceCount + '）'" @click="emit('purgeOffline')"
            >清理离线</LiquidGlassButton>
            <LiquidGlassButton link :icon="Refresh" :loading="loadingInstances" aria-label="刷新实例"
              @click="emit('refreshInstances')">刷新</LiquidGlassButton>
          </div>
        </div>
      </template>
      <template #empty>
        <LiquidGlassNotice v-if="instancesLoadError" type="error" :title="instancesLoadError">
          <template #actions>
            <LiquidGlassButton size="small" @click="emit('refreshInstances')">重新加载实例</LiquidGlassButton>
          </template>
        </LiquidGlassNotice>
        <div v-else class="activity-empty" role="status">
          还没有实例上报心跳
          <LiquidGlassButton v-if="canOpenAccess" link type="primary" @click="emit('openAccess')">查看接入步骤</LiquidGlassButton>
        </div>
      </template>
      <ProjectActivityInstances
        v-if="instancesVisible && !instancesLoadError && instances.length"
        :rows="pageRows(instances, instancePager)" :compact="compact" :can-write="canWriteProject"
        :purging="purgingOffline" :changing="changingInstances"
        @set-status="(row, status) => emit('setInstanceStatus', row, status)"
      />
    </LiquidGlassTable>
  </AppDialog>

  <LiquidGlassTable
    v-if="canViewIndexes && (catalog.error || catalog.indexes.length)"
    v-model:current-page="indexPager.page" v-model:page-size="indexPager.size" class="project-activity"
    :total="catalog.indexes.length" :show-pagination="!catalog.error && catalog.indexes.length >= 6" :page-sizes="[5, 10, 20, 50]"
    :empty="!!catalog.error" :loading="catalog.loading" pagination-label="业务数据索引分页"
  >
    <template #toolbar>
      <div class="activity-toolbar">
        <h2>业务数据索引<span v-if="!catalog.error" class="count">{{ catalog.indexes.length }}</span></h2>
        <div class="activity-actions">
          <LiquidGlassButton link @click="emit('manageIndexes')">
            管理索引<el-icon><TopRight /></el-icon>
          </LiquidGlassButton>
          <LiquidGlassButton link :icon="Refresh" :loading="catalog.loading" aria-label="刷新业务数据索引"
            @click="refreshIndexes" />
        </div>
      </div>
    </template>
    <template #empty>
      <LiquidGlassNotice v-if="catalog.error" type="error" :title="catalog.error">
        <template #actions><LiquidGlassButton size="small" @click="refreshIndexes">重新加载</LiquidGlassButton></template>
      </LiquidGlassNotice>
    </template>
    <el-table
      v-if="!catalog.error"
      :data="pageRows(catalog.indexes, indexPager)" row-key="id" aria-label="业务数据索引明细"
    >
      <el-table-column label="索引" min-width="152" show-overflow-tooltip>
        <template #default="{ row }">
          <LiquidGlassButton link type="primary" class="activity-link" @click="openIndex(row)">
            {{ row.indexName || row.indexCode }}
          </LiquidGlassButton>
        </template>
      </el-table-column>
      <el-table-column prop="indexCode" label="编码" min-width="146" show-overflow-tooltip />
      <el-table-column prop="sourceSystem" label="来源系统" min-width="135" show-overflow-tooltip />
      <el-table-column label="记录数" min-width="110">
        <template #default="{ row }">{{ row.recordCount?.toLocaleString('zh-CN') ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="最近更新" min-width="125">
        <template #default="{ row }">
          <span :title="formatDateTime(row.updateTime)">{{ formatRelativeTime(row.updateTime) }}</span>
        </template>
      </el-table-column>
    </el-table>
  </LiquidGlassTable>
</template>

<style scoped lang="scss">
.project-activity.liquid-glass-table {
  --workbench-toolbar-inset: 0;
  --workbench-toolbar-padding: 0;
  --workbench-toolbar-border: none;
  --workbench-toolbar-surface: transparent;
  --workbench-table-inset: 0;
  --workbench-table-border: 0;
  --workbench-table-radius: 0;
  --workbench-table-heading-size: 12px;
  --row-height: clamp(48px, 6vh, 57px);
  flex: none;
  min-height: 136px;
  container-type: inline-size;
}
.project-activity.liquid-glass-table :deep(.data-table-shell__body),
.project-activity.liquid-glass-table :deep(.data-table-shell__body > .el-table) {
  flex: none;
  height: auto;
}
.activity-toolbar, .activity-actions, .activity-empty {
  display: flex;
  align-items: center;
  gap: 12px;
}
.activity-toolbar {
  min-height: 48px;
  justify-content: space-between;
  flex-wrap: wrap;
  padding-inline: 20px;
  border-bottom: 1px solid var(--border-divider);
}
.activity-actions { flex-wrap: wrap; margin-left: auto; gap: 8px; }
.activity-actions :deep(.el-button) { font-size: 12px; }
.activity-actions :deep(.el-button + .el-button) { margin-left: 0; }
.activity-actions :deep(.el-icon) { margin-left: 3px; font-size: 14px; }
.instance-summary { color: var(--text-secondary); font-size: 13px; overflow-wrap: anywhere; }
.activity-toolbar h2 { margin: 0; font-size: 16px; color: var(--text-primary); }
.count {
  display: inline-grid;
  place-items: center;
  min-width: 19px;
  height: 18px;
  margin-left: 7px;
  padding-inline: 5px;
  border-radius: var(--radius-pill);
  color: var(--text-secondary);
  background: var(--surface-glass-inset);
  font-size: 11px;
}
.project-activity :deep(.el-table .cell) { padding-inline: 20px 10px; font-size: 12.5px; }
.project-activity :deep(.el-table th.el-table__cell) { height: 38px; }
.project-activity :deep(.el-table .el-table__cell:last-child .cell) { padding-right: 20px; }
.project-activity :deep(.activity-link) {
  max-width: 100%;
  padding-inline: 0;
  font-size: inherit;
  color: var(--brand-on-surface);
}
.project-activity :deep(.activity-link > span) { display: block; overflow: hidden; text-overflow: ellipsis; }
.activity-empty { min-height: 66px; flex-wrap: wrap; justify-content: center; color: var(--text-secondary); }

@container (max-width: 720px) {
  .activity-toolbar { padding-inline: 12px; gap: 4px; }
  .activity-actions { gap: 7px; padding-block: 6px; }
  .project-activity :deep(.el-table .cell) { padding-inline: 10px; }
  .project-activity :deep(.el-table .el-table__cell:last-child .cell) { padding-right: 10px; }
}
@container (max-width: 365px) {
  .count { display: none; }
  .activity-actions:has(.el-button + .el-button) { width: 100%; justify-content: flex-end; border-top: 1px solid var(--border-divider); }
}
</style>
