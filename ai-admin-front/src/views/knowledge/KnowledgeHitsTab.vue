<template>
  <div class="knowledge-hits-tab">
    <el-alert v-if="hitsError" title="检索记录未能加载，请刷新重试。" type="warning" :closable="false" />
    <LiquidGlassTable
      :empty="hitLogs.length === 0"
      :loading="hitsLoading"
      :empty-description="emptyDescription"
      :show-pagination="false"
    >
      <template #toolbar>
        <div class="toolbar">
          <el-segmented v-model="sourceFilter" :options="sourceOptions" @change="fetchHits" />
          <el-switch v-model="lowConfidenceOnly" active-text="低于当前下限" @change="fetchHits" />
          <span class="toolbar-hint">最近 100 条明细，单次检索可返回多段。分数不代表回答正确率。</span>
          <LiquidGlassButton :icon="Refresh" :loading="hitsLoading" @click="refresh">刷新</LiquidGlassButton>
        </div>
      </template>
      <details v-if="misses.length" class="misses" open>
        <summary>待复核 · 当前明细中有 {{ misses.length }} 个问题出现过未命中</summary>
        <div v-for="item in misses" :key="item.query">
          <span>{{ item.query }}</span>
          <span>{{ item.count }} 次未命中</span>
          <el-button link type="primary" @click="emit('verify', item.query)">带回验证</el-button>
        </div>
      </details>
      <el-table :data="hitLogs" stripe empty-text=" " max-height="420">
        <el-table-column prop="queryText" label="用户问题" min-width="260" show-overflow-tooltip />
        <el-table-column label="来源" width="100" align="center">
          <template #default="{ row }">
            <StatusTag :label="hitSourceLabel(row.source)" :tone="row.source === 'RUNTIME' ? 'success' : 'info'" />
          </template>
        </el-table-column>
        <el-table-column label="分数" width="90">
          <template #default="{ row }">{{ formatScore(row.score) }}</template>
        </el-table-column>
        <el-table-column label="检索依据" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            <el-button v-if="row.fileId && row.chunkId" type="primary" link
              @click="emit('inspect', { fileId: row.fileId, chunkId: row.chunkId, fileName: row.fileName, query: row.queryText })">
              {{ row.fileName || row.fileId }}
            </el-button>
            <span v-else>{{ row.chunkId ? '原段落不可用' : row.searchMode === 'external' ? '外部来源' : '未命中' }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="createTime" label="时间" width="180" :formatter="formatTableDateTime" />
        <el-table-column label="排查" width="135" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="emit('verify', row.queryText)">复测</el-button>
            <router-link v-if="row.traceId && row.source === 'RUNTIME'" :to="'/runops/' + encodeURIComponent(row.traceId)">查运行</router-link>
          </template>
        </el-table-column>
      </el-table>
    </LiquidGlassTable>

    <p v-if="!isExternal" class="muted">当前在库段落 · 全来源累计，各显示至多 8 段。上方筛选只作用于检索明细。</p>
    <el-alert v-if="dashboardError" title="段落统计未能加载，请刷新重试。" type="warning" :closable="false" />
    <div v-else-if="!isExternal" class="chunk-grid">
      <LiquidGlassTable
        :empty="(dashboard?.hotChunks || []).length === 0"
        empty-description="还没有命中记录"
        :show-pagination="false"
      >
        <template #toolbar>
          <h3 class="chunk-title">命中最多的段落</h3>
        </template>
        <el-table :data="dashboard?.hotChunks || []" size="small" max-height="300" empty-text=" ">
          <el-table-column label="段落" min-width="220" show-overflow-tooltip>
            <template #default="{ row }"><el-button link @click="emit('inspect', {fileId: row.fileId, chunkId: row.id})">{{ row.sectionPath || row.title || truncate(row.content, 80) }}</el-button></template>
          </el-table-column>
          <el-table-column prop="hitCount" label="命中" width="80" align="center" />
        </el-table>
      </LiquidGlassTable>
      <LiquidGlassTable
        :empty="(dashboard?.zeroHitChunks || []).length === 0"
        :empty-description="zeroHitEmptyDescription"
        :show-pagination="false"
      >
        <template #toolbar>
          <h3 class="chunk-title">从未命中的段落</h3>
        </template>
        <el-table :data="dashboard?.zeroHitChunks || []" size="small" max-height="300" empty-text=" ">
          <el-table-column label="段落" min-width="260" show-overflow-tooltip>
            <template #default="{ row }"><el-button link @click="emit('inspect', {fileId: row.fileId, chunkId: row.id})">{{ row.sectionPath || row.title || truncate(row.content, 100) }}</el-button></template>
          </el-table-column>
        </el-table>
      </LiquidGlassTable>
    </div>
  </div>
</template>

<script setup lang="ts">
import { formatTableDateTime } from '@/utils/dateTime'
import { computed, onMounted, ref, watch } from 'vue'
import { Refresh } from '@element-plus/icons-vue'
import StatusTag from '@/components/common/StatusTag.vue'
import { LiquidGlassButton, LiquidGlassTable } from '@/components/common/liquid-glass'
import { getKnowledgeHitLogs, getKnowledgeOpsDashboard } from '@/api/knowledge'
import type { KnowledgeBase, KnowledgeHitLog, KnowledgeOpsDashboard } from '@/types/knowledge'
import { missedQueries } from './knowledgeQuality'
import { hitSourceLabel, type HitSourceFilter } from './knowledgeDetailModel'

const props = defineProps<{
  kbCode: string
  kb?: KnowledgeBase | null
}>()

const emit = defineEmits<{ verify: [query: string]; inspect: [target: import('./knowledgeQuality').EvidenceTarget] }>()
const hitsError = ref(false)
const dashboardError = ref(false)
let logGeneration = 0
let dashboardGeneration = 0
const sourceOptions = [
  { label: '运行检索', value: 'RUNTIME' },
  { label: '测试与评测', value: 'CONSOLE' },
  { label: '全部', value: 'ALL' },
]

const sourceFilter = ref<HitSourceFilter>('RUNTIME')
const lowConfidenceOnly = ref(false)
const hitLogs = ref<KnowledgeHitLog[]>([])
const misses = computed(() => missedQueries(hitLogs.value))
const hitsLoading = ref(false)
const dashboard = ref<KnowledgeOpsDashboard | null>(null)

const isExternal = computed(() => props.kb?.sourceType === 'EXTERNAL')
const emptyDescription = computed(() => hitsError.value ? '记录暂不可用' : sourceFilter.value === 'RUNTIME'
  ? '当前条件下没有运行检索记录。'
  : '还没有命中记录。')
const zeroHitEmptyDescription = computed(() =>
  dashboard.value?.hotChunks?.length ? '所有段落都被命中过' : '还没有入库段落')

function truncate(text = '', maxLen: number) {
  return text.length > maxLen ? `${text.slice(0, maxLen)}...` : text
}

function formatScore(score?: number) {
  return typeof score === 'number' ? score.toFixed(3) : '-'
}

async function fetchHits() {
  const id = ++logGeneration
  hitsError.value = false
  hitsLoading.value = true
  hitLogs.value = []
  try {
    const { data } = await getKnowledgeHitLogs(props.kbCode, {
      limit: 100,
      lowConfidenceOnly: lowConfidenceOnly.value,
      source: sourceFilter.value === 'ALL' ? undefined : sourceFilter.value,
    })
    if (id === logGeneration) hitLogs.value = Array.isArray(data) ? data : []
  } catch {
    if (id === logGeneration) hitsError.value = true
  } finally {
    if (id === logGeneration) hitsLoading.value = false
  }
}

async function fetchDashboard() {
  if (isExternal.value) {
    dashboard.value = null
    return
  }
  const id = ++dashboardGeneration
  try {
    const { data } = await getKnowledgeOpsDashboard(props.kbCode)
    if (id === dashboardGeneration) { dashboard.value = data; dashboardError.value = false }
  } catch {
    if (id === dashboardGeneration) dashboardError.value = true
  }
}

async function refresh() {
  await Promise.all([fetchHits(), fetchDashboard()])
}

watch(() => props.kb?.sourceType, (type) => {
  if (type === 'EXTERNAL') dashboard.value = null
})

defineExpose({ refresh })

onMounted(refresh)
</script>

<style scoped lang="scss">
.misses {
  font-size: 13px;
  padding-block: 6px 14px;
  max-height: 200px;
  overflow: auto;
  summary { cursor: pointer; font-weight: 600; }
  > div { display: grid; grid-template-columns: minmax(0, 1fr) auto auto; gap: 16px; align-items: center; padding-block: 7px; color: var(--text-secondary); overflow-wrap: anywhere; }
}
.knowledge-hits-tab {
  display: grid;
  gap: var(--layout-section-gap);
}

.toolbar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
}

.chunk-title {
  margin: 0;
  color: var(--text-primary);
  font-size: 14px;
  font-weight: 650;
}

.muted {
  color: var(--text-muted);
}

.toolbar-hint {
  flex: 1;
  font-size: 12px;
  color: var(--text-secondary);
}

.chunk-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: var(--layout-section-gap);
}

@media (max-width: 960px) {
  .chunk-grid {
    grid-template-columns: 1fr;
  }
}
</style>
