<template>
  <section class="overview" aria-label="索引概览">
    <div class="pulse">
      <div class="availability">
        <div class="gauge" aria-hidden="true">
          <svg viewBox="0 0 100 100">
            <circle cx="50" cy="50" r="44" class="track" />
            <circle v-for="part in segments" :key="part.tone" cx="50" cy="50" r="44" pathLength="100"
              :class="part.tone" :stroke-dasharray="part.share < 100 ? part.share + ' 100' : undefined" :stroke-dashoffset="-part.start" />
          </svg>
          <b>{{ rate }}</b>
          <span>就绪率</span>
        </div>
        <div>
          <h2>{{ summary }}</h2>
          <div class="counts">
            <span v-for="part in parts" :key="part.tone"><i :class="part.tone" />{{ part.label }} {{ count(part.value) }}</span>
          </div>
          <button v-if="hasFailure" class="action danger" type="button" @click="emit('navigate', 'sync')">
            查看失败记录 <el-icon><Right /></el-icon>
          </button>
          <button v-else-if="stats?.pendingCount || index.status === 'REBUILDING'" class="action" type="button" @click="emit('navigate', 'sync')">
            查看同步进度 <el-icon><Right /></el-icon>
          </button>
          <button v-else-if="stats && !stats.recordCount && index.status !== 'PENDING'" class="action" type="button" @click="emit('navigate', 'sdk')">
            查看 SDK 接入 <el-icon><Right /></el-icon>
          </button>
          <span v-else class="timestamp">{{ !stats ? '最近同步 —' : stats.lastSyncAt ? '最近同步 ' + formatDateTime(stats.lastSyncAt) : '暂无同步记录' }}</span>
        </div>
      </div>
      <dl class="metrics">
        <div><dt><el-icon><Search /></el-icon>检索次数</dt><dd>{{ count(stats?.searchCount) }}</dd></div>
        <div><dt><el-icon><Timer /></el-icon>平均检索耗时</dt><dd>{{ cost ?? '—' }}<small v-if="cost">ms</small></dd></div>
      </dl>
      <LiquidGlassButton v-if="stats?.readyCount && index.status !== 'PENDING'" type="primary" :icon="Search" @click="emit('navigate', 'test')">检索测试</LiquidGlassButton>
    </div>
    <div class="settings">
      <section>
        <header>
          <h3><el-icon><Operation /></el-icon>检索配置</h3>
          <button class="action" type="button" @click="emit('navigate', 'structure')">查看数据结构 <el-icon><Right /></el-icon></button>
        </header>
        <dl class="facts">
          <div><dt>向量模型</dt><dd :title="index.embeddingModelInstanceId || undefined">{{ embedding || '未配置' }} <span v-if="index.dimension" class="dim">{{ index.dimension }} 维</span></dd></div>
          <div><dt>重排模型</dt><dd :title="index.rerankModelInstanceId || undefined">{{ reranker || '未配置' }}</dd></div>
          <div><dt>字段用途</dt><dd class="coverage">
            <span v-for="item in coverage" :key="item.label">{{ item.label }} <b>{{ item.value }}</b></span>
          </dd></div>
        </dl>
      </section>
      <section>
        <header>
          <h3><el-icon><Connection /></el-icon>接入权限</h3>
          <button class="action" type="button" @click="emit('navigate', 'sdk')">查看 SDK 示例 <el-icon><Right /></el-icon></button>
        </header>
        <dl class="facts access">
          <div v-for="item in access" :key="item.label">
            <dt>{{ item.label }}</dt>
            <dd :class="{ available: item.enabled }">
              <el-icon><CircleCheckFilled v-if="item.enabled" /><RemoveFilled v-else /></el-icon>
              {{ item.enabled ? '已开通' : '未开通' }}
            </dd>
          </div>
        </dl>
      </section>
    </div>
    <footer><span>创建于 {{ formatDateTime(index.createTime) }}</span><span v-if="index.remark">{{ index.remark }}</span></footer>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { CircleCheckFilled, Connection, Operation, RemoveFilled, Right, Search, Timer } from '@element-plus/icons-vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { BizIndex, BizIndexStats, IndexField } from '@/types/bizIndex'
import { formatDateTime } from '@/utils/dateTime'

const props = defineProps<{
  index: BizIndex; stats?: BizIndexStats; fields: IndexField[]; embedding?: string | null; reranker?: string | null; hasFailure: boolean
}>()
const emit = defineEmits<{ navigate: [tab: 'structure' | 'sync' | 'test' | 'sdk'] }>()
const count = (n?: number) => n?.toLocaleString() ?? '—'
const cost = computed(() => props.stats?.searchCount ? props.stats.avgCostMs?.toFixed(1) : undefined)
const summary = computed(() => {
  const stats = props.stats
  if (props.index.status === 'PENDING') return '等待激活'
  if (!stats) return '当前记录'
  if (!stats.recordCount) return '暂无索引记录'
  return count(stats.recordCount) + ' 条记录'
})
const rate = computed(() => {
  const s = props.stats
  if (!s?.recordCount) return '—'
  const value = 100 * s.readyCount / s.recordCount
  if (value > 99.9 && value < 100) return '>99.9%'
  if (value > 0 && value < 0.1) return '<0.1%'
  return Number(value.toFixed(1)) + '%'
})
const parts = computed(() => [
  { label: '可检索', tone: 'ready', value: props.stats?.readyCount },
  { label: '处理中', tone: 'pending', value: props.stats?.pendingCount },
  { label: '失败', tone: 'failed', value: props.stats?.failedCount },
])
const segments = computed(() => {
  const total = props.stats?.recordCount
  if (!total) return []
  let start = 0
  return parts.value.filter(p => p.value).map(p => {
    const share = 100 * p.value! / total
    const segment = { ...p, start, share }
    start += share
    return segment
  })
})
const coverage = computed(() => [
  { label: '语义', value: props.fields.filter(f => f.semantic).length },
  { label: '关键词', value: props.fields.filter(f => f.keyword).length },
  { label: '过滤', value: props.fields.filter(f => f.filterable).length },
])
const access = computed(() => [
  { label: 'SDK 数据同步', enabled: props.index.sdkWriteEnabled },
  { label: 'SDK 搜索', enabled: props.index.sdkSearchEnabled },
])
</script>

<style scoped lang="scss">
.overview { container-type: inline-size; font-size: 14px; font-variant-numeric: tabular-nums; }
h2, h3, dl, dd { margin: 0; }
.pulse, .availability, .counts, .metrics, .metrics dt, header, h3, .action, .coverage, .access dd, footer {
  display: flex; align-items: center;
}
.pulse {
  gap: clamp(20px, 3cqi, 50px); padding: 24px clamp(16px, 2.4cqi, 36px);
  border: 1px solid var(--border-divider); background: var(--surface-reading-header); border-radius: 14px;
}
.availability { flex: 1.25; gap: 22px; line-height: 1.6; }
.gauge { display: grid; flex: none; position: relative; width: 108px; height: 108px; place-items: center; align-content: center; line-height: 1.35; }
.gauge svg { position: absolute; inset: 0; width: 100%; transform: rotate(-90deg); fill: none; stroke-width: 8; stroke: currentColor; }
.track { color: var(--border-divider); }
.ready, .available { color: var(--status-success); }
.pending { color: var(--status-warning); }
.failed, .danger { color: var(--status-danger); }
.gauge b { font-size: 20px; letter-spacing: -.4px; }
.gauge span, footer, .timestamp, dt, .counts, .dim { color: var(--text-secondary); font-size: 13px; }
.gauge span { font-size: 12px; margin-top: 2px; }
h2 { font-size: 21px; font-weight: 650; }
.counts, .coverage { flex-wrap: wrap; gap: 4px 16px; }
.counts { margin: 4px 0; }
.counts i { display: inline-block; width: 8px; height: 8px; margin-right: 6px; background: currentColor; border-radius: 50%; }
.metrics { flex: 1; }
.metrics > div { flex: 1; border-left: 1px solid var(--border-divider); padding-left: clamp(16px, 2.6cqi, 48px); }
.metrics dt { gap: 6px; white-space: nowrap; }
.metrics .el-icon, h3 .el-icon { color: var(--brand-on-surface); font-size: 17px; }
.metrics dd { font-size: 28px; line-height: 1.3; font-weight: 620; margin-top: 8px; overflow-wrap: anywhere; }
small { margin-left: 6px; font-size: 15px; font-weight: 450; color: var(--text-secondary); }
.settings { display: grid; grid-template-columns: minmax(0, 1.15fr) minmax(0, 1fr); margin: 26px 6px; }
.settings section:first-child { padding-right: 3cqi; }
.settings section + section { padding-left: 3cqi; border-left: 1px solid var(--border-divider); }
header { justify-content: space-between; gap: 8px; flex-wrap: wrap; margin-bottom: 12px; }
h3 { gap: 8px; font-size: 16px; font-weight: 620; }
h3 .el-icon { font-size: 19px; }
.action { padding: 3px 0; cursor: pointer; font: inherit; font-size: 13px; border: 0; background: none; gap: 5px; }
.action:not(.danger) { color: var(--brand-on-surface); }
.action:hover { text-decoration: underline; }
.action:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 2px; }
.facts > div { display: flex; align-items: baseline; gap: 12px; line-height: 1.6; padding-block: 10px; }
.facts > div + div { border-top: 1px solid var(--border-divider); }
.facts dt { min-width: 88px; }
.facts dd { overflow-wrap: anywhere; font-weight: 510; }
.dim { font-size: 12px; border-radius: 5px; padding: 2px 6px; white-space: nowrap; background: var(--surface-reading-stripe); }
.access > div { justify-content: space-between; }
.access dt { min-width: 105px; }
.access dd { gap: 6px; font-size: 13px; }
.access dd:not(.available) { color: var(--text-muted); }
.access .el-icon { flex: none; font-size: 15px; }
footer { flex-wrap: wrap; gap: 8px 24px; border-top: 1px solid var(--border-divider); padding-top: 14px; color: var(--text-muted); overflow-wrap: anywhere; }
@container (max-width: 940px) {
  .pulse { flex-wrap: wrap; gap: 20px; }
  .availability { min-width: 310px; gap: 14px; }
  .gauge { width: 94px; height: 94px; }
  .metrics { min-width: 230px; }
  .metrics dd { font-size: 23px; }
}
@container (max-width: 760px) {
  .settings { grid-template-columns: 1fr; gap: 18px; margin-inline: 0; }
  .settings section:first-child, .settings section + section { padding-inline: 0; border: 0; }
  .pulse { padding: 16px; }
  .availability { flex-basis: 100%; min-width: 0; }
  .metrics > div:first-child { border-left: 0; padding-left: 0; }
  .metrics { min-width: 0; flex-basis: 60%; }
}
@container (max-width: 470px) {
  .metrics { flex-basis: 100%; }
  .gauge { width: 78px; height: 78px; }
  .gauge b { font-size: 16px; }
  .counts { gap: 2px 9px; }
  .counts, .timestamp { font-size: 12px; }
  .facts dt { min-width: 64px; }
  .access dt { min-width: 102px; }
  h2 { font-size: 18px; }
  .pulse > :last-child { width: 100%; }
}
</style>
