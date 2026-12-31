<template>
  <section class="sync">
    <header>
      <div>
        <h3>当前版本 <span v-if="stats">{{ stats.recordCount.toLocaleString() }} 条记录</span></h3>
        <p v-if="stats">{{ stats.lastSyncAt ? '最近同步 ' + formatDateTime(stats.lastSyncAt) : '暂无同步记录' }}
          <span v-if="stats.pendingCount || index.status === 'REBUILDING'" class="poll">每 5 秒自动刷新</span>
        </p>
      </div>
      <div class="actions">
        <LiquidGlassButton :icon="Connection" @click="emit('guide')">同步示例</LiquidGlassButton>
        <LiquidGlassButton v-if="writable" :icon="RefreshRight" :disabled="busy || index.status === 'PENDING' || index.status === 'REBUILDING'" @click="confirming = true">重建索引</LiquidGlassButton>
      </div>
    </header>
    <IndexProgress :stats="stats" :status="index.status" />
    <div v-if="stats" class="caption">
      <span>已发布向量 {{ stats.totalVectorCount?.toLocaleString() ?? '—' }}</span>
      <span>已删除的记录不计入当前版本</span>
    </div>
    <LiquidGlassNotice v-if="feedback" :type="feedbackError ? 'error' : 'info'" :title="feedback" />
    <header v-if="failures.length || error" class="failures">
      <h3>失败记录 <small>当前版本和重建任务合并显示，最多 100 条</small></h3>
      <LiquidGlassButton v-if="writable && selected.length" :loading="busy" :disabled="loading" @click="retry(selected)">
        重试选中（{{ selected.length }}）
      </LiquidGlassButton>
    </header>
    <p v-if="failures.length && writable">服务恢复后可直接重试。字段或类型有误时，请修正定义或使用更高修订号重新同步。</p>
    <p v-else-if="failures.length">当前仅可查看失败原因，请联系项目管理员处理。</p>
    <LiquidGlassNotice v-if="error" type="error" title="加载失败记录时出错" :description="error">
      <template #actions><LiquidGlassButton @click="fetchFailures">重新加载</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <div v-else-if="!failures.length" class="outcome" role="status">
      <el-icon :class="{ ok: healthy }"><CircleCheckFilled v-if="healthy" /><InfoFilled v-else /></el-icon>
      <div>
        <h3>{{ outcome }}</h3>
        <p v-if="!loading && stats && !stats.recordCount && index.status !== 'PENDING'">使用 SDK 写入第一条记录，重建只处理已经同步的记录。</p>
        <p v-else-if="healthy">当前版本的 {{ stats?.readyCount }} 条记录均可检索。</p>
        <p v-else-if="!loading && (stats?.failedCount || stats?.rebuildFailedCount || index.status === 'FAILED')">请刷新进度，或检查字段配置和模型服务。</p>
      </div>
      <LiquidGlassButton v-if="healthy" link type="primary" @click="emit('test')">检索测试 <el-icon><Right /></el-icon></LiquidGlassButton>
    </div>
    <table v-else class="records" :aria-busy="loading" aria-label="失败记录">
      <thead>
        <tr>
          <th v-if="writable" class="select"><el-checkbox aria-label="全选失败记录" :disabled="loading || busy"
            :model-value="selected.length === failures.length" :indeterminate="!!selected.length && selected.length < failures.length"
            @change="selected = $event ? failures.map(f => f.bizId) : []" /></th>
          <th>业务 ID</th><th class="revision">修订号</th><th class="reason">失败原因</th><th v-if="writable" class="operation">操作</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="row in failures" :key="row.bizId" :class="{ selected: selected.includes(row.bizId) }">
          <td v-if="writable" class="select"><el-checkbox :model-value="selected.includes(row.bizId)" :disabled="busy || loading"
            :aria-label="'选择 ' + row.bizId" @change="selectRow(row.bizId, Boolean($event))" /></td>
          <th scope="row">{{ row.bizId }}</th><td class="revision"><span>修订号 </span>{{ row.revision }}</td>
          <td class="reason">{{ row.message || '暂无错误详情' }}</td>
          <td v-if="writable" class="operation"><el-button link type="primary" :disabled="busy || loading" @click="retry([row.bizId])">重试</el-button></td>
        </tr>
      </tbody>
    </table>
    <AppDialog v-model="confirming" title="重建索引" width="min(480px, 96vw)">
      <p>将为项目 {{ index.projectCode }}、租户 {{ index.tenantId }} 的 {{ index.indexCode }} 重新生成检索数据，期间会调用向量模型。新版本就绪前继续使用当前版本。</p>
      <template #footer>
        <LiquidGlassButton @click="confirming = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :disabled="busy" @click="rebuild">确认重建</LiquidGlassButton>
      </template>
    </AppDialog>
  </section>
</template>

<script setup lang="ts">
import { CircleCheckFilled, Connection, InfoFilled, RefreshRight, Right } from '@element-plus/icons-vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { bizIndexRebuild, getBizIndexFailures, retryBizIndex } from '@/api/bizIndex'
import type { BizIndex, BizIndexFailure, BizIndexStats } from '@/types/bizIndex'
import { formatDateTime } from '@/utils/dateTime'
import IndexProgress from './IndexProgress.vue'
import { errorText } from './indexAccess'

const props = defineProps<{ index: BizIndex; stats?: BizIndexStats; writable: boolean; refreshKey: number }>()
const emit = defineEmits<{ refresh: []; guide: []; test: [] }>()
const failures = ref<BizIndexFailure[]>([])
const selected = ref<string[]>([])
const error = ref('')
const feedback = ref('')
const feedbackError = ref(false)
const loading = ref(false)
const busy = ref(false)
const confirming = ref(false)
const healthy = computed(() => !loading.value && props.index.status === 'ACTIVE' && !!props.stats?.recordCount
  && props.stats.readyCount === props.stats.recordCount && !props.stats.rebuildFailedCount)
const outcome = computed(() => {
  if (loading.value) return '正在读取失败记录…'
  if (props.index.status === 'PENDING') return '等待激活后同步'
  if (props.stats?.failedCount || props.stats?.rebuildFailedCount || props.index.status === 'FAILED') return '暂无可处理的失败记录'
  if (props.stats && !props.stats.recordCount) return '尚未同步记录'
  return healthy.value ? '同步完成，无失败记录' : '暂无失败记录'
})
let generation = 0
let disposed = false

function selectRow(id: string, checked: boolean) {
  selected.value = checked ? [...selected.value, id] : selected.value.filter(value => value !== id)
}

async function fetchFailures() {
  const request = ++generation
  error.value = ''
  loading.value = true
  selected.value = []
  confirming.value = false
  try {
    const { data } = await getBizIndexFailures(props.index.indexCode)
    if (!Array.isArray(data)) throw new Error('失败记录格式异常，请重试。')
    if (request === generation) failures.value = data
  } catch (e) {
    if (request === generation) {
      error.value = errorText(e)
      failures.value = []
    }
  } finally {
    if (request === generation) loading.value = false
  }
}

async function submit(action: () => Promise<string>) {
  if (disposed || busy.value || !props.writable) return
  busy.value = true
  feedback.value = ''
  feedbackError.value = false
  try {
    const message = await action()
    if (!disposed) {
      feedback.value = message
      emit('refresh')
    }
  } catch (e) {
    feedbackError.value = true
    feedback.value = errorText(e)
  } finally { busy.value = false }
}

function retry(ids: string[]) {
  if (!ids.length || loading.value || !ids.every(id => failures.value.some(f => f.bizId === id))) return
  void submit(async () => {
    const { data } = await retryBizIndex(props.index.indexCode, ids)
    return data.accepted
      ? `已接受 ${data.accepted} / ${ids.length} 条重试请求，请查看后续处理结果。`
      : '没有可重试的记录。请检查失败原因，修正数据后使用更高的修订号重新同步。'
  })
}

function rebuild() {
  if (!confirming.value || ['PENDING', 'REBUILDING'].includes(props.index.status)) return
  confirming.value = false
  void submit(async () => {
    await bizIndexRebuild(props.index.indexCode)
    return '已提交重建请求，请查看重建进度。'
  })
}
watch(() => props.refreshKey, fetchFailures, { immediate: true })
onBeforeUnmount(() => { disposed = true; generation++ })
</script>

<style scoped lang="scss">
.sync { container-type: inline-size; }
header, .actions, .caption, .outcome { display: flex; gap: 12px; align-items: center; flex-wrap: wrap; }
header { justify-content: space-between; margin-bottom: 18px; }
h3 { margin: 0; font-size: 16px; font-weight: 620; }
h3 span { font-weight: 500; margin-left: 10px; color: var(--text-secondary); font-size: 14px; }
p, small, .caption { font-size: 13px; font-weight: 400; color: var(--text-secondary); line-height: 1.6; margin: 4px 0 0; }
small { display: inline-block; margin-left: 8px; }
.poll { margin-left: 8px; color: var(--brand-on-surface); }
.caption { justify-content: space-between; margin: 8px 2px 20px; gap: 4px; font-size: 12px; }
.failures, .outcome { padding-top: 20px; border-top: 1px solid var(--border-divider); margin: 20px 0 6px; }
.outcome > div { flex: 1; min-width: 160px; }
.outcome > .el-icon { color: var(--text-muted); font-size: 22px; }
.outcome > .ok { color: var(--status-success); }
.outcome h3 { font-size: 15px; }
.records { width: 100%; margin-top: 12px; border-spacing: 0; border: 1px solid var(--border-divider); border-radius: 10px; font-size: 13px; line-height: 1.6; table-layout: fixed; }
th, td { text-align: left; font-weight: 400; padding: 8px 12px; overflow-wrap: anywhere; }
thead { background: var(--surface-reading-header); color: var(--text-secondary); }
thead th { padding-block: 4px; }
thead tr { height: 42px; }
tbody th, tbody td { border-top: 1px solid var(--border-divider); }
tbody th { font-family: var(--font-family-mono); font-weight: 550; }
tbody tr:hover, tr.selected { background: var(--surface-reading-hover); }
.select { width: 40px; }
.reason { width: 50%; }
.revision { width: 90px; }
.revision span { display: none; }
.operation { width: 72px; text-align: center; }
@container (max-width: 640px) {
  .records, tbody, thead { display: block; }
  .records { width: auto; }
  tr { display: grid; grid-template-columns: auto 1fr auto; align-items: center; padding: 6px 10px; gap: 0 6px; }
  tbody tr { border-top: 1px solid var(--border-divider); }
  tr :is(th, td) { padding: 0; border: 0; }
  tr :is(.select, .revision, .reason, .operation) { width: auto; }
  thead :is(.reason, .revision, .operation) { display: none; }
  tr .select { grid-column: 1; }
  tr th:not(.select) { grid-row: 1; grid-column: 2; }
  tr .operation { grid-column: 3; grid-row: 1; }
  tr .revision { grid-column: 2; color: var(--text-secondary); font-size: 12px; }
  .revision span { display: inline; }
  tr .reason { grid-column: 2 / -1; padding-block: 6px; }
  tr .operation { min-width: 42px; }
  .poll { display: block; margin-left: 0; }
  .actions { flex-wrap: wrap; gap: 8px; }
  .actions :deep(.el-button) { padding-inline: 10px; }
}
</style>
