<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { Search } from '@element-plus/icons-vue'
import McpApprovalDialog from '@/components/personal-work/McpApprovalDialog.vue'
import { canDecide, extractErrorMessage, formatDateTime, formatToolKind, stateLabels, stateTones, systemName } from '@/components/personal-work/mcpApproval'
import McpListToolbar from './McpListToolbar.vue'
import { LiquidGlassButton, LiquidGlassEmptyState, LiquidGlassFilterBar, LiquidGlassInput, LiquidGlassSelect, LiquidGlassTable } from '@/components/common/liquid-glass'
import { listMcpWriteApprovals } from '@/api/mcp'
import type { McpWriteApproval } from '@/types/mcp'
import { platformSessionUser } from '@/auth/platformSession'
import { PLATFORM_PERMISSION_MCP_WRITE_APPROVAL_MANAGE } from '@/auth/platformAccess'
import { usePersonalWork } from '@/store/personalWork'
import { useMobileShell } from '@/utils/mobileShell'

import BusinessWriteDialog from '@/components/personal-work/BusinessWriteDialog.vue'

const reviewingWrites = ref(false)
const canReviewWrites = computed(() => {
  const grants = platformSessionUser.value?.permissionGrants || []
  return grants.some(g => g.permissionCode === PLATFORM_PERMISSION_MCP_WRITE_APPROVAL_MANAGE || g.permissionCode === '*')
})
const isMobile = useMobileShell()


const route = useRoute()
const work = usePersonalWork()
const loading = ref(false)
const loadError = ref('')
const rows = ref<McpWriteApproval[]>([])
const total = ref(0)
const pendingCount = ref(0)
// 从「AI 使用情况」跳来时带上员工账号；state=ALL 表示全部状态。
const routeKeyword = typeof route.query.keyword === 'string' ? route.query.keyword.trim() : ''
const routeState = typeof route.query.state === 'string' ? route.query.state.trim().toUpperCase() : ''
const query = reactive({
  keyword: routeKeyword,
  projectCode: typeof route.query.projectCode === 'string' ? route.query.projectCode.trim() : '',
  state: routeState === 'ALL' ? '' : routeState || 'PENDING',
  limit: 20,
  offset: 0,
})
const hasFilters = computed(() => Boolean(query.keyword.trim() || query.projectCode.trim() || query.state !== 'PENDING'))

const detailId = ref<number>()
const stateOptions = [
  { value: 'PENDING', label: '待审批' },
  { value: 'SUCCEEDED', label: '已通过并执行' },
  { value: 'FAILED', label: '已通过但执行失败' },
  { value: 'REJECTED', label: '已驳回' },
  { value: 'EXPIRED', label: '已过期' },
]
/** One-line preview of the frozen arguments for the list. */
function argumentPreview(value: unknown): string {
  if (value == null) return '-'
  if (typeof value !== 'object') return String(value)
  const entries = Object.entries(value as Record<string, unknown>)
  if (entries.length === 0) return '（无参数）'
  return entries.map(([key, item]) => `${key}=${typeof item === 'object' ? JSON.stringify(item) : String(item)}`).join('，')
}

async function reload() {
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await listMcpWriteApprovals({
      keyword: query.keyword.trim() || undefined,
      projectCode: query.projectCode.trim() || undefined,
      state: query.state || undefined,
      limit: query.limit,
      offset: query.offset,
    })
    rows.value = data?.items ?? []
    total.value = data?.total ?? 0
    pendingCount.value = data?.pendingCount ?? 0
  } catch (error) {
    rows.value = []
    total.value = 0
    loadError.value = extractErrorMessage(error)
    pendingCount.value = 0
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  query.offset = 0
  reload()
}

function setMobileState(nextState: string) {
  query.state = nextState
  applyFilters()
}

function resetFilters() {
  query.keyword = ''
  query.projectCode = ''
  query.state = 'PENDING'
  applyFilters()
}

function changePage(page: number, size: number) {
  query.limit = size
  query.offset = (page - 1) * size
  reload()
}

function openDetail(row: McpWriteApproval) {
  detailId.value = row.id
}

function changed() {
  work.invalidate()
  void reload()
}

onMounted(async () => {
  await reload()
  const id = Number(route.query.id)
  if (Number.isSafeInteger(id) && id > 0) detailId.value = id
})
</script>

<template>
  <section class="write-approval-page mcp-list-page">
    <BusinessWriteDialog v-if="reviewingWrites" review :project-code="query.projectCode" @close="reviewingWrites = false" @changed="work.invalidate()" />
    <McpListToolbar v-if="!isMobile" label="审批记录" :count="total">
      <template #meta><LiquidGlassButton v-if="canReviewWrites" link @click="reviewingWrites = true">应用写入</LiquidGlassButton>
        <el-tag v-if="pendingCount > 0" type="warning" size="small" round>{{ pendingCount }} 项待审批</el-tag></template>
    </McpListToolbar>

    <LiquidGlassTable
      class="workbench-list-surface"
      :current-page="Math.floor(query.offset / query.limit) + 1"
      :page-size="query.limit"
      :total="total"
      :page-sizes="[20, 50, 100]"
      pagination-label="写操作审批分页"
      :body-layout="isMobile ? 'cards' : 'table'"
      :loading="loading"
      :empty="!loading && rows.length === 0"
      @change="changePage"
    >
      <template #empty>
        <LiquidGlassEmptyState v-if="loadError" compact title="审批记录加载失败" :description="loadError">
          <LiquidGlassButton @click="reload">重试</LiquidGlassButton>
        </LiquidGlassEmptyState>
        <LiquidGlassEmptyState v-else-if="hasFilters" compact title="没有匹配的审批记录">
          <LiquidGlassButton link type="primary" @click="resetFilters">重置筛选</LiquidGlassButton>
        </LiquidGlassEmptyState>
        <LiquidGlassEmptyState v-else compact title="暂无待审批操作" />
      </template>
      <template #toolbar>
        <div v-if="isMobile" class="mobile-approval-bar">
          <LiquidGlassButton v-if="canReviewWrites" @click="reviewingWrites = true">应用写入</LiquidGlassButton>
          <div class="mobile-approval-bar__row">
            <div class="mobile-state-pills" role="group" aria-label="审批状态">
              <button type="button" :class="{ active: query.state === 'PENDING' }" @click="setMobileState('PENDING')">待审批</button>
              <button type="button" :class="{ active: query.state === '' }" @click="setMobileState('')">全部</button>
            </div>
            <LiquidGlassButton :loading="loading" @click="reload">刷新</LiquidGlassButton>
          </div>
          <LiquidGlassInput
            v-if="rows.length > 3 || Boolean(query.keyword.trim())"
            v-model="query.keyword"
            :prefix-icon="Search"
            clearable
            placeholder="搜索员工或工具名"
            aria-label="搜索审批单"
            @change="applyFilters"
            @keydown.enter="applyFilters"
            @clear="applyFilters"
          />
        </div>
        <LiquidGlassFilterBar v-else :loading="loading" @query="applyFilters" @reset="resetFilters">
          <LiquidGlassInput
            v-model="query.keyword"
            :prefix-icon="Search"
            clearable
            placeholder="员工、账号或工具名"
            aria-label="搜索审批单"
            @clear="applyFilters"
          />
          <LiquidGlassInput
            v-model="query.projectCode"
            class="system-filter"
            clearable
            placeholder="业务系统编码"
            aria-label="业务系统编码"
            @clear="applyFilters"
          />
          <LiquidGlassSelect v-model="query.state" class="state-filter" clearable placeholder="全部状态" dropdown-title="审批状态" aria-label="审批状态" @change="applyFilters">
            <el-option v-for="option in stateOptions" :key="option.value" :label="option.label" :value="option.value" />
          </LiquidGlassSelect>
        </LiquidGlassFilterBar>
      </template>

      <div v-if="isMobile" class="mobile-approval-cards">
        <article
          v-for="row in rows"
          :key="row.id"
          class="mobile-approval-card"
          @click="openDetail(row)"
        >
          <div class="mobile-approval-card__head">
            <strong :title="row.toolName">#{{ row.id }} · {{ row.toolDescription?.trim() || row.toolName }}</strong>
            <el-tag :type="stateTones[row.state] ?? 'info'" size="small">{{ stateLabels[row.state] ?? row.state }}</el-tag>
          </div>
          <p class="mobile-approval-card__meta">
            {{ row.userName || row.externalUserId }} · {{ systemName(row) }}
          </p>
          <p v-if="row.arguments != null" class="mobile-approval-card__args">{{ argumentPreview(row.arguments) }}</p>
          <div class="mobile-approval-card__foot">
            <small>{{ formatDateTime(row.createdAt) }}</small>
            <el-button link type="primary" @click.stop="openDetail(row)">{{ canDecide(row) ? '审批' : '查看' }}</el-button>
          </div>
        </article>
      </div>
      <el-table v-else :data="rows" stripe empty-text=" " @row-click="openDetail">
        <el-table-column label="提交时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="员工" min-width="140">
          <template #default="{ row }">
            <div class="cell-stack">
              <strong>{{ row.userName || row.externalUserId }}</strong>
              <small>{{ formatToolKind(row.toolKind) }}</small>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="要做的操作" min-width="220">
          <template #default="{ row }">
            <div class="cell-stack">
              <strong :title="row.toolName">#{{ row.id }} · {{ row.toolDescription?.trim() || row.toolName }}</strong>
              <small>{{ systemName(row) }}<template v-if="row.arguments != null"> · {{ argumentPreview(row.arguments) }}</template></small>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="stateTones[row.state] ?? 'info'" size="small">{{ stateLabels[row.state] ?? row.state }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="审批人" width="120">
          <template #default="{ row }">{{ row.decidedBy || '-' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button link type="primary" @click.stop="openDetail(row)">{{ canDecide(row) ? '审批' : '查看' }}</el-button>
          </template>
        </el-table-column>
      </el-table>
    </LiquidGlassTable>

    <McpApprovalDialog v-if="detailId" :key="detailId" :id="detailId" @close="detailId = undefined" @changed="changed" />
  </section>
</template>

<style scoped lang="scss">
.write-approval-page {
  display: flex;
  flex-direction: column;
  gap: var(--layout-page-gap);
}

.workbench-list-surface :deep(.filter-bar__fields > .liquid-glass-control.state-filter),
.workbench-list-surface :deep(.filter-bar__fields > .liquid-glass-control.system-filter) {
  flex: 0 1 160px;
  max-width: 180px;
}

.workbench-list-surface :deep(.el-table__row) {
  cursor: pointer;
}

.cell-stack strong,
.cell-stack small {
  display: block;
}

.cell-stack strong {
  color: var(--text-primary);
  overflow-wrap: anywhere;
}

.cell-stack small {
  margin-top: 3px;
  overflow: hidden;
  color: var(--text-muted);
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mobile-approval-bar {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 10px 12px 4px;
}

.mobile-approval-bar__row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.mobile-state-pills {
  display: inline-flex;
  overflow: hidden;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-sm);

  button {
    padding: 6px 12px;
    border: 0;
    color: var(--text-secondary);
    font-size: 13px;
    background: transparent;
    cursor: pointer;
  }

  button + button {
    border-left: 1px solid var(--border-divider);
  }

  button.active {
    color: var(--brand-primary);
    font-weight: 600;
    background: var(--surface-glass-inset);
  }
}

.mobile-approval-cards {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.mobile-approval-card {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 12px 14px;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-md);
  cursor: pointer;
}

.mobile-approval-card__head,
.mobile-approval-card__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.mobile-approval-card__head strong {
  min-width: 0;
  color: var(--text-primary);
  font-size: 14px;
  overflow-wrap: anywhere;
}

.mobile-approval-card__meta,
.mobile-approval-card__args {
  margin: 0;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.mobile-approval-card__args {
  overflow: hidden;
  color: var(--text-muted);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mobile-approval-card__foot small {
  color: var(--text-muted);
  font-size: 11px;
}

@media (max-width: 760px) {
  .workbench-list-surface :deep(.filter-bar__fields > .liquid-glass-control.state-filter),
  .workbench-list-surface :deep(.filter-bar__fields > .liquid-glass-control.system-filter) {
    max-width: none;
  }
}
</style>
