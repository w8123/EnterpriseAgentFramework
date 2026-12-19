<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { Filter, Search } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import MetricStrip from '@/components/common/MetricStrip.vue'
import {
  LiquidGlassButton,
  LiquidGlassEmptyState,
  LiquidGlassFilterBar,
  LiquidGlassInput,
  LiquidGlassNotice,
  LiquidGlassPagination,
  LiquidGlassSelect,
  LiquidGlassTable,
} from '@/components/common/liquid-glass'
import type { MetricStripItem } from '@/components/common/glassWorkbench'
import { getMcpCallLog, listMcpCallLogs, listMcpClients, listMcpPublications } from '@/api/mcp'
import type { McpCallLogEntry, McpClientView, McpPublication } from '@/types/mcp'
import SkillCaptureDialog from '@/views/skill/components/SkillCaptureDialog.vue'
import { platformSessionUser } from '@/auth/platformSession'
import {
  PLATFORM_PERMISSION_SKILL_IMPORT,
  PLATFORM_PERMISSION_WORKFLOW_WRITE,
  hasPlatformPermission,
} from '@/auth/platformAccess'

const numberFormatter = new Intl.NumberFormat('zh-CN')
const loading = ref(false)
const loadError = ref('')
const publicationLoadFailed = ref(false)
const advancedFiltersOpen = ref(false)
const rows = ref<McpCallLogEntry[]>([])
const total = ref(0)
const publications = ref<McpPublication[]>([])
const clients = ref<McpClientView[]>([])
const route = useRoute()
const routeConnectionId = Number(route?.query?.connectionId)
const query = reactive({
  direction: '',
  publicationId: undefined as number | undefined,
  clientId: undefined as number | undefined,
  connectionId: (Number.isFinite(routeConnectionId) && routeConnectionId > 0 ? routeConnectionId : undefined) as number | undefined,
  // 从「AI 使用情况」查看某位员工的调用时，只看真正的工具调用，不看握手等协议行。
  method: Number.isFinite(routeConnectionId) && routeConnectionId > 0 ? 'tools/call' : '',
  toolName: '',
  success: '' as '' | 'true' | 'false',
  errorCategory: '',
  days: ['7', '14', '30'].includes(String(route?.query?.days)) ? Number(route.query.days) : 7,
  limit: 50,
  offset: 0,
})

const methodOptions = ['initialize', 'tools/list', 'tools/call']

const pageSuccessCount = computed(() => rows.value.filter((row) => row.success === true).length)
const pageFailureCount = computed(() => rows.value.filter((row) => row.success === false).length)
const pageLatencySamples = computed(() => rows.value
  .map((row) => row.latencyMs)
  .filter((value): value is number => value != null && Number.isFinite(value))
  .sort((left, right) => left - right))
const pageP95Latency = computed(() => {
  const samples = pageLatencySamples.value
  if (!samples.length) return null
  return samples[Math.max(0, Math.ceil(samples.length * 0.95) - 1)]
})
const metricItems = computed<MetricStripItem[]>(() => [
  {
    key: 'matched',
    label: '匹配记录',
    value: numberFormatter.format(total.value),
    hint: `近 ${query.days} 天`,
    iconKey: 'api-discovery',
    tone: 'brand',
  },
  {
    key: 'success',
    label: '当前页成功',
    value: numberFormatter.format(pageSuccessCount.value),
    hint: rows.value.length ? `${((pageSuccessCount.value / rows.value.length) * 100).toFixed(0)}%` : '暂无样本',
    iconKey: 'agent-enabled',
    tone: 'success',
  },
  {
    key: 'failed',
    label: '当前页失败',
    value: numberFormatter.format(pageFailureCount.value),
    hint: pageFailureCount.value ? '建议排查' : '运行稳定',
    iconKey: 'scan',
    tone: pageFailureCount.value ? 'danger' : 'neutral',
  },
  {
    key: 'p95',
    label: '当前页 P95',
    value: pageP95Latency.value == null ? '—' : `${pageP95Latency.value} ms`,
    hint: pageLatencySamples.value.length ? `${pageLatencySamples.value.length} 个延迟样本` : '暂无样本',
    iconKey: 'model-ready',
    tone: 'brand',
  },
])

const hasAdvancedFilters = computed(() => Boolean(
  query.direction || query.clientId || query.method || query.errorCategory,
))
const hasRecordFilters = computed(() => Boolean(
  hasAdvancedFilters.value || query.publicationId || query.connectionId || query.toolName || query.success,
))

function formatDateTime(value?: string | null): string {
  if (!value) return '-'
  const parsed = new Date(value)
  return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString('zh-CN', { hour12: false })
}

function formatJson(value?: string | null): string {
  if (!value) return '-'
  try {
    return JSON.stringify(JSON.parse(value), null, 2)
  } catch {
    return value
  }
}

function directionLabel(direction?: string | null) {
  return direction === 'INBOUND' ? '入向' : '出向'
}

const aiToolLabels: Record<string, string> = { WORKBUDDY: 'WorkBuddy', CLAUDE_CODE: 'Claude Code', CODEX: 'Codex', OTHER: '其他 AI 工具' }

function callerTitle(row: McpCallLogEntry) {
  if (row.connectionId != null) return row.clientName || `员工 ${row.externalUserId ?? ''}`.trim()
  return row.clientName || (row.clientId != null ? `Client #${row.clientId}` : '未绑定凭证')
}

function callerDetail(row: McpCallLogEntry) {
  if (row.connectionId == null) return row.projectCode || ''
  const tool = row.toolClientName ? (aiToolLabels[row.toolClientName] ?? row.toolClientName) : 'AI 工具'
  return [`员工 · ${tool}`, row.projectCode].filter(Boolean).join(' · ')
}

function clearConnectionFilter() {
  query.connectionId = undefined
  query.offset = 0
  reload()
}

function resultLabel(success?: boolean | null) {
  if (success === true) return '成功'
  if (success === false) return '失败'
  return '未知'
}

function resultClass(success?: boolean | null) {
  if (success === true) return 'is-success'
  if (success === false) return 'is-failed'
  return 'is-unknown'
}

async function loadPublications() {
  publicationLoadFailed.value = false
  try {
    const { data } = await listMcpPublications({ limit: 200, offset: 0 })
    publications.value = data?.items ?? []
  } catch {
    publications.value = []
    publicationLoadFailed.value = true
  }
}

watch(() => query.publicationId, async (publicationId) => {
  query.clientId = undefined
  clients.value = []
  if (publicationId) {
    try {
      const { data } = await listMcpClients(publicationId)
      clients.value = data ?? []
    } catch {
      clients.value = []
    }
  }
})

async function reload() {
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await listMcpCallLogs({
      direction: query.direction || undefined,
      publicationId: query.publicationId,
      clientId: query.clientId,
      connectionId: query.connectionId,
      method: query.method || undefined,
      toolName: query.toolName || undefined,
      success: query.success === '' ? undefined : query.success === 'true',
      errorCategory: query.errorCategory || undefined,
      days: query.days,
      limit: query.limit,
      offset: query.offset,
    })
    rows.value = data?.items ?? []
    total.value = data?.total ?? 0
  } catch (error) {
    rows.value = []
    total.value = 0
    loadError.value = error instanceof Error ? error.message : '调用流水加载失败'
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  query.offset = 0
  reload()
}

function changePage(page: number, size: number) {
  query.limit = size
  query.offset = (page - 1) * size
  reload()
}

function resetFilters() {
  query.direction = ''
  query.publicationId = undefined
  query.clientId = undefined
  query.connectionId = undefined
  query.method = ''
  query.toolName = ''
  query.success = ''
  query.errorCategory = ''
  query.days = 7
  query.offset = 0
  advancedFiltersOpen.value = false
  reload()
}

// 「沉淀成 Skill」：勾选同一业务系统里成功的工具调用，按顺序生成 SKILL.md 草稿。
const canCaptureSkill = computed(() => hasPlatformPermission(
  platformSessionUser.value?.permissions, PLATFORM_PERMISSION_SKILL_IMPORT))
const canCreateWorkflow = computed(() => hasPlatformPermission(
  platformSessionUser.value?.permissions, PLATFORM_PERMISSION_WORKFLOW_WRITE))
const selectedCalls = ref<McpCallLogEntry[]>([])
const captureOpen = ref(false)
const captureIds = ref<number[]>([])

function capturable(row: McpCallLogEntry) {
  return row.id != null && row.method === 'tools/call' && row.success === true && Boolean(row.toolName)
}

function onSelectionChange(selection: McpCallLogEntry[]) {
  selectedCalls.value = selection
}

function openCapture() {
  captureIds.value = selectedCalls.value.map((row) => row.id as number)
  captureOpen.value = true
}

// 流水详情包含正文，需要 mcp-hub:payload:read 权限。
const detailOpen = ref(false)
const detailLoading = ref(false)
const detailEntry = ref<McpCallLogEntry | null>(null)
const detailError = ref('')
const payloadDenied = ref(false)
let detailLoadVersion = 0

async function openDetail(id: number) {
  const loadVersion = ++detailLoadVersion
  detailOpen.value = true
  detailLoading.value = true
  detailError.value = ''
  payloadDenied.value = false
  detailEntry.value = null
  try {
    const { data } = await getMcpCallLog(id)
    if (loadVersion === detailLoadVersion) detailEntry.value = data
  } catch (error) {
    if (loadVersion !== detailLoadVersion) return
    const status = (error as { response?: { status?: number } })?.response?.status
    const message = (error as { response?: { data?: { message?: string } }; message?: string })?.response?.data?.message
      ?? (error instanceof Error ? error.message : '请求失败')
    detailError.value = status === 404 ? '调用记录不存在' : message
    payloadDenied.value = status === 403
  } finally {
    if (loadVersion === detailLoadVersion) detailLoading.value = false
  }
}

const routeLogId = computed(() => {
  const value = route?.query?.id
  if (typeof value !== 'string' || !/^[1-9]\d*$/.test(value)) return null
  const id = Number(value)
  return Number.isSafeInteger(id) ? id : null
})

watch(routeLogId, (id, previousId) => {
  if (id != null) {
    void openDetail(id)
  } else if (previousId != null) {
    detailLoadVersion += 1
    detailOpen.value = false
    detailLoading.value = false
  }
}, { immediate: true })

onMounted(() => {
  void loadPublications()
  void reload()
})
</script>

<template>
  <section class="call-log-page mcp-list-page">
    <h2 class="visually-hidden">调用记录</h2>

    <MetricStrip v-if="total > 0" presentation="inline" source="wallpaper" class="call-log-metrics" :items="metricItems" aria-label="调用记录指标概览" />

    <LiquidGlassNotice v-if="loadError" source="wallpaper" type="error" :title="`调用记录加载失败：${loadError}`" />
    <LiquidGlassNotice v-if="query.connectionId" source="wallpaper" :title="`只看员工连接 #${query.connectionId} 的调用`">
      <template #actions>
        <LiquidGlassButton size="small" @click="clearConnectionFilter">看全部</LiquidGlassButton>
      </template>
    </LiquidGlassNotice>

    <LiquidGlassNotice
      v-if="canCaptureSkill && selectedCalls.length"
      source="wallpaper"
      :title="`已选 ${selectedCalls.length} 条调用，可以把这套做法沉淀成 Skill，给其他员工复用`"
    >
      <template #actions>
        <LiquidGlassButton size="small" type="primary" @click="openCapture">沉淀成 Skill</LiquidGlassButton>
      </template>
    </LiquidGlassNotice>

    <LiquidGlassTable class="call-log-card workbench-list-surface" :loading="loading" :show-pagination="total > 0">
      <template #toolbar>
        <div class="call-log-toolbar-stack">
          <LiquidGlassFilterBar :loading="loading" @query="applyFilters" @reset="resetFilters">
            <LiquidGlassInput
              v-model="query.toolName"
              clearable
              :prefix-icon="Search"
              placeholder="工具名称"
              aria-label="工具名称"
            />
            <LiquidGlassSelect
              v-model="query.publicationId"
              clearable
              filterable
              dropdown-title="MCP 服务"
              aria-label="MCP 服务"
              :placeholder="publicationLoadFailed ? '服务列表暂不可用' : 'MCP 服务'"
            >
              <el-option
                v-for="publication in publications"
                :key="publication.id"
                :label="publication.name"
                :value="publication.id"
              />
            </LiquidGlassSelect>
            <LiquidGlassSelect v-model="query.success" clearable placeholder="调用结果" dropdown-title="调用结果" aria-label="调用结果">
              <el-option label="成功" value="true" />
              <el-option label="失败" value="false" />
            </LiquidGlassSelect>
            <LiquidGlassSelect v-model="query.days" placeholder="时间窗口" dropdown-title="时间窗口" aria-label="时间窗口">
              <el-option label="近 7 天" :value="7" />
              <el-option label="近 14 天" :value="14" />
              <el-option label="近 30 天" :value="30" />
            </LiquidGlassSelect>
            <template #actions>
              <el-tooltip :content="advancedFiltersOpen ? '收起高级筛选' : '更多筛选'" placement="top">
                <LiquidGlassButton
                  circle
                  native-type="button"
                  :class="{ 'is-active': advancedFiltersOpen || hasAdvancedFilters }"
                  :type="advancedFiltersOpen || hasAdvancedFilters ? 'primary' : undefined"
                  :icon="Filter"
                  aria-label="更多筛选"
                  :aria-expanded="advancedFiltersOpen"
                  @click="advancedFiltersOpen = !advancedFiltersOpen"
                />
              </el-tooltip>
              <LiquidGlassButton native-type="button" @click="resetFilters">重置</LiquidGlassButton>
              <LiquidGlassButton type="primary" native-type="submit" :icon="Search" :loading="loading">搜索</LiquidGlassButton>
            </template>
          </LiquidGlassFilterBar>

          <el-collapse-transition>
            <div v-if="advancedFiltersOpen" class="advanced-filters">
              <LiquidGlassSelect
                v-model="query.clientId"
                clearable
                filterable
                placeholder="客户端凭证"
                dropdown-title="客户端凭证"
                aria-label="客户端凭证"
                :disabled="!query.publicationId"
              >
                <el-option
                  v-for="client in clients"
                  :key="client.id"
                  :label="client.name"
                  :value="client.id"
                />
              </LiquidGlassSelect>
              <LiquidGlassSelect v-model="query.method" clearable filterable allow-create placeholder="JSON-RPC 方法" dropdown-title="JSON-RPC 方法" aria-label="JSON-RPC 方法">
                <el-option v-for="method in methodOptions" :key="method" :label="method" :value="method" />
              </LiquidGlassSelect>
              <LiquidGlassInput v-model="query.errorCategory" clearable placeholder="错误分层，如 AUTH / RUNTIME" aria-label="错误分层" @keyup.enter="applyFilters" />
              <span class="advanced-filter-note">列表已脱敏，正文按权限与保留期开放</span>
            </div>
          </el-collapse-transition>
        </div>
      </template>

        <el-table :data="rows" class="call-log-table" @selection-change="onSelectionChange">
          <el-table-column v-if="canCaptureSkill" type="selection" width="40" :selectable="capturable" />
          <el-table-column prop="createdAt" label="时间" width="150">
            <template #default="{ row }"><span class="muted">{{ formatDateTime(row.createdAt) }}</span></template>
          </el-table-column>
          <el-table-column label="使用者 / AI 工具" min-width="170">
            <template #default="{ row }">
              <div class="stacked-cell">
                <strong>{{ callerTitle(row) }}</strong>
                <span v-if="callerDetail(row)">{{ callerDetail(row) }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="业务系统" min-width="130">
            <template #default="{ row }">{{ row.projectCode || '—' }}</template>
          </el-table-column>
          <el-table-column label="操作内容" min-width="220">
            <template #default="{ row }">
              <div class="stacked-cell call-target-cell">
                <strong>{{ row.toolName || row.method || '未知操作' }}</strong>
                <span v-if="row.toolName && row.method !== 'tools/call'">{{ row.method }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="结果 / 耗时" width="116">
            <template #default="{ row }">
              <div class="result-cell">
                <span class="result-pill" :class="resultClass(row.success)"><i />{{ resultLabel(row.success) }}</span>
                <small>{{ row.latencyMs == null ? '耗时 —' : `${row.latencyMs} ms` }}</small>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="68" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" :disabled="row.id == null" @click="row.id != null && openDetail(row.id)">详情</el-button>
            </template>
          </el-table-column>

          <template #empty>
            <LiquidGlassEmptyState class="call-log-empty" compact :title="loadError ? '调用记录加载失败' : hasRecordFilters ? '没有匹配的调用记录' : `近 ${query.days} 天暂无调用记录`">
              <LiquidGlassButton v-if="loadError" @click="reload">重试</LiquidGlassButton>
              <LiquidGlassButton v-else-if="hasRecordFilters" link type="primary" @click="resetFilters">重置筛选</LiquidGlassButton>
            </LiquidGlassEmptyState>
          </template>
        </el-table>

      <template #pagination>
        <div v-if="total > 0" class="table-footer">
          <span>共 {{ total }} 条</span>
          <LiquidGlassPagination
            :current-page="Math.floor(query.offset / query.limit) + 1"
            :page-size="query.limit"
            :total="total"
            :page-sizes="[20, 50, 100, 200]"
            aria-label="调用记录分页"
            :disabled="loading"
            @change="changePage"
          />
        </div>
      </template>
    </LiquidGlassTable>

    <SkillCaptureDialog
      v-if="captureOpen"
      v-model="captureOpen"
      source="MCP_CALLS"
      :call-log-ids="captureIds"
      :can-create-workflow="canCreateWorkflow"
    />

    <AppDialog v-model="detailOpen" title="调用记录详情" width="min(860px, 94vw)">
      <div v-loading="detailLoading" class="detail-body">
        <LiquidGlassNotice
          v-if="payloadDenied"
          type="warning"
          title="权限不足：查看请求/响应正文需要 mcp-hub:payload:read 权限"
          :description="detailError"
          source="backdrop"
        />
        <LiquidGlassNotice
          v-else-if="detailError"
          type="error"
          :title="`详情加载失败：${detailError}`"
          source="backdrop"
        />
        <template v-if="detailEntry">
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item label="时间">{{ formatDateTime(detailEntry.createdAt) }}</el-descriptions-item>
            <el-descriptions-item label="方向">{{ directionLabel(detailEntry.direction) }}</el-descriptions-item>
            <el-descriptions-item label="发布单元">#{{ detailEntry.publicationId ?? '-' }}</el-descriptions-item>
            <el-descriptions-item label="凭证">{{ detailEntry.clientName || `#${detailEntry.clientId ?? '-'}` }}</el-descriptions-item>
            <el-descriptions-item label="方法">{{ detailEntry.method || '-' }}</el-descriptions-item>
            <el-descriptions-item label="工具">{{ detailEntry.toolName || '-' }}</el-descriptions-item>
            <el-descriptions-item label="结果">
              <el-tag :type="detailEntry.success ? 'success' : 'danger'" size="small">{{ resultLabel(detailEntry.success) }}</el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="延迟">{{ detailEntry.latencyMs == null ? '-' : `${detailEntry.latencyMs} ms` }}</el-descriptions-item>
            <el-descriptions-item label="错误分层">{{ detailEntry.errorCategory || '-' }}</el-descriptions-item>
            <el-descriptions-item label="来源 IP">{{ detailEntry.remoteIp || '-' }}</el-descriptions-item>
            <el-descriptions-item label="TraceId">{{ detailEntry.traceId || '-' }}</el-descriptions-item>
            <el-descriptions-item label="RunId">{{ detailEntry.runId || '-' }}</el-descriptions-item>
          </el-descriptions>

          <LiquidGlassNotice
            v-if="detailEntry.errorMessage"
            type="error"
            title="错误信息"
            :description="detailEntry.errorMessage"
            source="backdrop"
          />

          <LiquidGlassNotice
            v-if="detailEntry.requestBody == null && detailEntry.responseBody == null"
            type="info"
            title="请求和响应正文未记录或已清理"
            source="backdrop"
          />
          <template v-else>
            <div class="payload-block">
              <h4>请求正文</h4>
              <pre class="payload-json">{{ formatJson(detailEntry.requestBody) }}</pre>
            </div>
            <div class="payload-block">
              <h4>响应正文</h4>
              <pre class="payload-json">{{ formatJson(detailEntry.responseBody) }}</pre>
            </div>
          </template>
        </template>
      </div>
    </AppDialog>
  </section>
</template>

<style scoped lang="scss">
.call-log-page {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: var(--layout-page-gap);
}

.visually-hidden {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

.call-log-card {
  min-height: 0;
}

.call-log-toolbar-stack {
  display: grid;
  width: 100%;
  gap: 10px;
}

.advanced-filters {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr)) auto;
  align-items: center;
  gap: var(--layout-control-gap);
}

.advanced-filter-note {
  color: var(--text-muted);
  font-size: 12px;
  white-space: nowrap;
}

.call-log-table :deep(td.el-table__cell) {
  height: 56px;
}

.muted,
.stacked-cell span,
.result-cell small { color: var(--text-muted); }
.muted { font-size: 12px; }

.stacked-cell,
.result-cell {
  display: flex;
  min-width: 0;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
}

.stacked-cell strong,
.stacked-cell span {
  display: block;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.stacked-cell strong {
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 700;
}

.stacked-cell span,
.result-cell small { font-size: 11px; }
.call-target-cell strong,
.evidence-cell strong { font-family: Consolas, 'JetBrains Mono', monospace; }
.evidence-cell strong { color: var(--text-secondary); font-size: 11px; }

.direction-pill,
.result-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  font-weight: 700;
  white-space: nowrap;
}

.direction-pill i,
.result-pill i {
  width: 7px;
  height: 7px;
  flex: 0 0 7px;
  border-radius: 50%;
  background: currentColor;
}

.direction-pill.is-outbound { color: var(--brand-active); }
.direction-pill.is-inbound { color: var(--status-info); }
.result-pill.is-success { color: var(--status-success); }
.result-pill.is-failed,
.error-category { color: var(--status-danger); }
.result-pill.is-unknown { color: var(--status-neutral); }
.error-category { font-size: 12px; font-weight: 700; }

.call-log-table :deep(.el-table__empty-block) { min-height: 152px; }
.call-log-empty { margin-block: 20px; }

.table-footer {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  color: var(--text-muted);
  font-size: 13px;
}

.detail-body {
  display: flex;
  min-height: 120px;
  flex-direction: column;
  gap: 12px;
}

.payload-block h4 { margin: 0 0 6px; color: var(--text-primary); font-size: 13px; }

.payload-json {
  max-height: 260px;
  overflow: auto;
  margin: 0;
  padding: 10px;
  border-radius: var(--radius-md);
  color: var(--text-primary);
  background: var(--surface-glass-control);
  font-family: Consolas, 'JetBrains Mono', monospace;
  font-size: 12px;
}

@media (max-width: 1200px) {
  .advanced-filters { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .advanced-filter-note { grid-column: 1 / -1; }
}

@media (max-width: 760px) {
  .advanced-filters { grid-template-columns: 1fr; }
  .call-log-empty { align-items: center; flex-direction: column; text-align: center; }

  .table-footer {
    align-items: flex-start;
    flex-direction: column;
    overflow-x: auto;
  }
}
</style>
