<script setup lang="ts">
import { computed, ref } from 'vue'
import { Check, Search } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassEmptyState, LiquidGlassInput } from '@/components/common/liquid-glass'
import type { ModelInstance, ModelType } from '@/types/model'
import { capabilityTags } from '@/utils/modelCapabilities'
import { formatDateTime, modelTypeLabel, providerDisplayName } from '../modelCenterUi'
import { modelSource, timeLabel, usageLabel, type RunRecord } from '../playground'
import ModelProviderIcon from './ModelProviderIcon.vue'
import PlaygroundSdkExample from './PlaygroundSdkExample.vue'

const props = defineProps<{
  type: ModelType
  options: ModelInstance[]
  targets: ModelInstance[]
  records: (RunRecord & { time: number })[]
}>()
const emit = defineEmits<{ select: [index: number, id: string], clear: [] }>()
const picking = ref(false)
const index = ref(0)
const search = ref('')
const history = ref(false)
const sdk = ref(false)
const matches = computed(() => {
  const keyword = search.value.trim().toLowerCase()
  return props.options.filter(item => item.modelType === props.type && [item.name, item.modelName, item.provider,
    providerDisplayName(item.provider), item.providerAccountName, item.projectCode].some(v => v?.toLowerCase().includes(keyword)))
})
function openPicker(position: number) {
  index.value = position
  search.value = ''
  picking.value = true
}
function select(id: string) {
  emit('select', index.value, id)
  picking.value = false
}
defineExpose({ openPicker, openSdk: () => { sdk.value = true }, openHistory: () => { history.value = true } })
</script>

<template>
  <AppDialog v-model="picking" :title="'选择模型 · ' + modelTypeLabel(type)" width="min(580px, 96vw)" destroy-on-close>
    <LiquidGlassInput v-model="search" clearable :prefix-icon="Search" placeholder="搜索模型、厂商、账号或项目" aria-label="搜索模型" />
    <div class="choices">
      <button v-for="item in matches" :key="item.id" type="button" class="choice"
        :aria-pressed="targets[index]?.id === item.id"
        :disabled="targets.some((other, i) => i !== index && other.id === item.id)" @click="select(item.id)">
        <ModelProviderIcon :provider="item.provider" :size="36" aria-hidden="true" />
        <span class="choice-info">
          <strong>{{ item.name }}</strong>
          <small>{{ modelSource(item) }}</small>
          <small>{{ capabilityTags(item).slice(0, 3).map(tag => tag.label).join(' · ') }}</small>
        </span>
        <el-icon v-if="targets[index]?.id === item.id" aria-hidden="true"><Check /></el-icon>
        <small v-else-if="targets.some(other => other.id === item.id)">已选</small>
      </button>
      <LiquidGlassEmptyState v-if="!matches.length" compact :title="search ? '没有匹配的模型' : '没有可用的同类实例'"
        :description="search ? '试试搜索模型名称或账号。' : '请在模型中心检查启用状态和访问权限。'" />
    </div>
  </AppDialog>

  <AppDrawer v-model="history" title="调试记录" size="min(440px, 100vw)" destroy-on-close>
    <LiquidGlassEmptyState v-if="!records.length" compact title="还没有调试记录" description="完成调试后，这里会显示本页的请求参数、耗时和用量。" />
    <template v-else>
      <div class="record-heading">
        <small>仅保留本页最近 50 次请求</small>
        <LiquidGlassButton link @click="emit('clear')">清空记录</LiquidGlassButton>
      </div>
      <article v-for="(row,i) in records" :key="i" class="record">
        <div class="record-heading"><strong>{{ row.model }}</strong><small>{{ timeLabel(row.elapsed) }}</small></div>
        <small>{{ formatDateTime(row.time) }} · {{ row.action }}</small>
        <small>{{ row.settings }}</small>
        <small v-if="row.usage">{{ usageLabel(row.usage) }}</small>
        <span v-if="row.stopped">已停止</span>
        <span v-else-if="row.error" class="failed">{{ row.error }}</span>
        <span v-else class="success">已完成</span>
      </article>
    </template>
  </AppDrawer>

  <AppDrawer v-model="sdk" title="Java SDK 示例" size="min(460px, 100vw)" destroy-on-close>
    <PlaygroundSdkExample v-if="sdk" :type="type" :targets="targets" />
  </AppDrawer>
</template>

<style scoped lang="scss">
.choices { margin-top: 14px; max-height: 50vh; overflow-y: auto; }
.choice {
  display: flex;
  gap: 12px;
  width: 100%;
  padding: 12px;
  border: none;
  background: transparent;
  color: var(--text-primary);
  text-align: left;
  align-items: center;
  font: inherit;
  font-size: 14px;
  border-radius: var(--radius-md);
  cursor: pointer;
  .choice-info { display: grid; flex: 1; gap: 3px; overflow-wrap: anywhere; }
  &:hover:not(:disabled) { background: var(--surface-reading-hover); }
  &:focus-visible { outline: 2px solid var(--border-focus); outline-offset: -2px; }
  &:disabled { opacity: .6; cursor: default; }
  &[aria-pressed='true'] { color: var(--brand-on-surface); background: var(--surface-reading-current); }
}
.record-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.record { display: grid; gap: 6px; font-size: 14px; padding-block: 16px; border-bottom: 1px solid var(--border-divider); overflow-wrap: anywhere; }
small { color: var(--text-secondary); font-size: 12px; line-height: 1.5; }
.record-heading small { flex: none; }
.failed { color: var(--status-danger); }
.success { color: var(--status-success); }
</style>
