<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  ArrowRight, ChatLineRound, CircleCheck, CircleClose, Clock, Coin, Document,
  Headset, Microphone, Refresh, Search, Sort,
} from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassEmptyState, LiquidGlassInput } from '@/components/common/liquid-glass'
import type { ModelInstance, ModelTestStatus } from '@/types/model'
import { formatDateTime, modelTypeLabel, runtimeStatusLabel, testStatusLabel } from '../modelCenterUi'

const props = defineProps<{ items: ModelInstance[], count: number, loading: boolean, error: string }>()
defineEmits<{ retry: [] }>()
const icons = { LLM: ChatLineRound, EMBEDDING: Coin, RERANKER: Sort, OCR: Document, ASR: Microphone, TTS: Headset }
const keyword = ref('')
const status = ref<ModelTestStatus | ''>('')
const matched = computed(() => {
  const query = keyword.value.trim().toLowerCase()
  return props.items.filter(item => [item.name, item.modelName, item.modelType, modelTypeLabel(item.modelType)]
    .some(value => value?.toLowerCase().includes(query)))
})
const filters = computed(() => [
  { value: '', label: '全部', count: matched.value.length },
  ...(['SUCCESS', 'FAILED', 'UNKNOWN'] as const).map(value => ({
    value, label: testStatusLabel(value), count: matched.value.filter(item => (item.lastTestStatus || 'UNKNOWN') === value).length,
  })),
] as const)
const shown = computed(() => status.value
  ? matched.value.filter(item => (item.lastTestStatus || 'UNKNOWN') === status.value)
  : matched.value)
</script>

<template>
  <LiquidGlassCard class="instances" source="wallpaper" aria-label="关联实例">
    <div class="instance-heading">
      <h3>关联实例 <span>{{ count }}</span></h3>
      <LiquidGlassInput v-if="items.length" v-model="keyword" class="instance-search" clearable
        :prefix-icon="Search" placeholder="搜索实例或模型" aria-label="搜索关联实例" />
    </div>
    <LiquidGlassEmptyState v-if="error" compact :title="error" description="请先重新加载实例，再编辑共享连接。">
      <LiquidGlassButton :icon="Refresh" :loading="loading" @click="$emit('retry')">重新加载</LiquidGlassButton>
    </LiquidGlassEmptyState>
    <LiquidGlassEmptyState v-else-if="!items.length" compact
      :title="count ? '当前没有可见的关联实例' : '尚未关联模型实例'"
      :description="count ? '编辑连接仍会影响此账号下的所有实例。' : '接入模型时选择此账号，即可复用连接。'" />
    <template v-else>
      <p v-if="items.length !== count" class="scope" role="status">
        当前可见 {{ items.length }} 个实例，修改连接会影响此账号下的所有实例。
      </p>
      <div class="test-filters" role="group" aria-label="按最近测试结果筛选">
        <button v-for="tab in filters" :key="tab.value" type="button" :aria-pressed="status === tab.value"
          @click="status = tab.value">
          {{ tab.label }} <span>{{ tab.count }}</span>
        </button>
      </div>
      <div class="instance-columns column-labels" aria-hidden="true">
        <span>实例名称</span><span>模型类型</span><span>运行状态</span><span>最近测试</span>
      </div>
      <div v-if="shown.length" :key="status + ':' + keyword" class="instance-rows">
        <RouterLink v-for="item in shown" :key="item.id" class="instance-columns instance-row"
          :to="{ name: 'ModelInstanceDetail', params: { id: item.id } }">
          <span class="instance-identity">
            <el-icon class="type-symbol" :class="item.modelType" aria-hidden="true">
              <component :is="icons[item.modelType] || Document" />
            </el-icon>
            <span class="names">
              <strong>{{ item.name }}</strong>
              <code v-if="item.modelName && item.name !== item.modelName">{{ item.modelName }}</code>
            </span>
          </span>
          <span class="model-type">{{ modelTypeLabel(item.modelType) }}</span>
          <span class="runtime" :class="{ enabled: item.status === 'ACTIVE' }">{{ runtimeStatusLabel(item.status) }}</span>
          <span class="last-test" :class="item.lastTestStatus" :title="item.lastTestAt ? formatDateTime(item.lastTestAt) : undefined">
            <el-icon aria-hidden="true">
              <CircleCheck v-if="item.lastTestStatus === 'SUCCESS'" />
              <CircleClose v-else-if="item.lastTestStatus === 'FAILED'" />
              <Clock v-else />
            </el-icon>
            {{ testStatusLabel(item.lastTestStatus) }}
          </span>
          <el-icon class="open-indicator" aria-hidden="true"><ArrowRight /></el-icon>
        </RouterLink>
      </div>
      <LiquidGlassEmptyState v-else compact title="没有匹配的关联实例">
        <LiquidGlassButton link type="primary" @click="keyword = ''; status = ''">清空筛选</LiquidGlassButton>
      </LiquidGlassEmptyState>
    </template>
  </LiquidGlassCard>
</template>

<style scoped lang="scss">
.instances {
  --inset: 24px;
  display: flex;
  flex-direction: column;
  min-height: 265px;
  padding: 0;
  overflow: hidden;
}
.instance-heading, .test-filters, .instance-identity, .runtime, .last-test {
  display: flex;
  align-items: center;
  gap: 6px;
}
.instance-heading {
  padding: 18px var(--inset) 8px;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  h3 { margin: 0; font-size: 16px; }
  h3 span { color: var(--text-muted); font-size: 14px; margin-left: 4px; font-variant-numeric: tabular-nums; }
}
.instance-search { width: min(230px, 100%); }
.scope { margin: 4px var(--inset); font-size: 13px; color: var(--status-warning); }
.test-filters {
  padding-inline: var(--inset);
  gap: clamp(14px, 2cqi, 28px);
  flex-wrap: wrap;
  border-bottom: 1px solid var(--border-divider);
  button {
    display: flex;
    gap: 6px;
    align-items: center;
    padding: 10px 0 12px;
    background: transparent;
    border: 0;
    border-bottom: 2px solid transparent;
    color: var(--text-secondary);
    font: inherit;
    font-size: 13px;
    cursor: pointer;
    &:hover, &[aria-pressed='true'] { color: var(--brand-on-surface); }
    &[aria-pressed='true'] { font-weight: 650; border-color: var(--brand-primary); }
    span { font-variant-numeric: tabular-nums; }
  }
}
.instance-columns {
  display: grid;
  align-items: center;
  grid-template-columns: minmax(0, 1fr) 18% 15% 18% 16px;
  gap: 8px;
  padding-inline: var(--inset);
}
.column-labels {
  color: var(--text-secondary);
  background: var(--surface-reading-stripe);
  padding-block: 11px;
  font-size: 12px;
}
.instance-rows { overflow-y: auto; min-height: 0; }
.instance-row {
  padding-block: 13px;
  min-height: 60px;
  color: var(--text-secondary);
  text-decoration: none;
  font-size: 13px;
  border-top: 1px solid var(--border-divider);
  transition: background-color var(--motion-duration-fast) ease;
  &:hover, &:focus-visible {
    background: var(--surface-reading-hover);
    strong, .open-indicator { color: var(--brand-on-surface); }
  }
}
.instance-identity { min-width: 0; gap: 12px; }
.type-symbol {
  width: 32px;
  height: 32px;
  flex: none;
  background: var(--surface-reading-current);
  color: var(--brand-on-surface);
  border-radius: var(--radius-md);
  font-size: 17px;
  &.EMBEDDING, &.RERANKER { color: var(--status-info); background: var(--status-info-soft); }
  &.OCR, &.ASR, &.TTS { color: var(--status-success); background: var(--status-success-soft); }
}
.names {
  display: grid;
  gap: 3px;
  overflow-wrap: anywhere;
  line-height: 1.45;
  strong { color: var(--text-primary); font-weight: 600; font-size: 14px; }
  code { font: 12px/1.4 var(--font-family-mono); color: var(--text-secondary); background: transparent; padding: 0; }
}
.runtime::before {
  content: '';
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--text-muted);
}
.runtime.enabled::before { background: var(--status-success); }
.last-test .el-icon { font-size: 16px; }
.SUCCESS .el-icon { color: var(--status-success); }
.FAILED { color: var(--status-danger); }
.open-indicator { color: var(--text-muted); }
.instance-row:focus-visible, .test-filters button:focus-visible { outline: 2px solid var(--border-focus); outline-offset: -2px; }
@container (max-width: 1020px) {
  .instances { --inset: 18px; }
}
@container (max-width: 840px) {
  .instances { flex: none; min-height: 0; }
  .instance-rows { overflow: visible; }
}
@container (max-width: 580px) {
  .instances { --inset: 16px; }
  .instance-search { flex: 1 1 160px; }
  .column-labels { display: none; }
  .instance-row {
    grid-template-columns: repeat(3, minmax(0, auto)) 1fr;
    gap: 8px 12px;
    font-size: 12px;
  }
  .instance-identity { grid-column: 1 / 4; }
  .open-indicator { grid-column: 4; grid-row: 1 / 3; justify-self: end; }
  .test-filters { justify-content: space-between; gap: 4px; }
  .test-filters button { font-size: 12px; gap: 3px; }
}
@container (max-width: 275px) {
  .instance-row { grid-template-columns: minmax(0, 1fr) auto 14px; }
  .instance-identity, .model-type { grid-column: 1 / 3; }
  .open-indicator { grid-area: 1 / 3; }
  .test-filters button { flex: 1 0 43%; justify-content: center; }
}
@media (prefers-reduced-motion: reduce) {
  .instance-row { transition: none; }
}
</style>
