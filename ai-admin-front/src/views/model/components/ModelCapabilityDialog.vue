<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { modelRequest } from '@/api/request'
import type { ModelInstance } from '@/types/model'
import { checks, featureDetail, featureLabels, modeNotice, modelLabel } from '@/utils/modelCapabilities'
import { probeOperation, verificationDisabled } from '../modelCenterUi'

const props = defineProps<{ modelValue: boolean; items: ModelInstance[]; initial?: string }>()
const emit = defineEmits<{ 'update:modelValue': [boolean]; refresh: [] }>()
const mode = ref('discover')
const selected = ref<string[]>([])
const features = ref<string[]>([])
const busy = ref(false)
const stopping = ref(false)
const reports = ref<{ label: string; message: string; failed: boolean }[]>([])
let generation = 0
const options = computed(() => props.items.filter(i => i.modelType === 'LLM' && i.status !== 'ARCHIVED'
  && i.capabilityMode !== 'DECISION' && (mode.value === 'discover' || i.status === 'ACTIVE')))
const targets = computed(() => options.value.filter(i => selected.value.includes(i.id)))
const dynamic = computed(() => targets.value.find(item => item.capabilityMode === 'DYNAMIC'))
const connections = computed(() => [...new Map(targets.value.map(i => [i.providerAccountId || 'instance/' + i.id, i])).values()])
const tasks = computed(() => mode.value === 'discover'
  ? connections.value.map(item => ({ item, key: '' }))
  : targets.value.flatMap(item => features.value.filter(key => !verificationDisabled(item, key))
    .map(key => ({ item, key }))))
const known = computed(() => targets.value.filter(i => i.capabilityMode !== 'DYNAMIC'
  && i.capabilities?.some(key => key !== 'chat')).length)
const skipped = computed(() => mode.value === 'discover' ? 0 : features.value.length * targets.value.length - tasks.value.length)
const selectAll = () => { selected.value = options.value.map(i => i.id) }
const failed = computed(() => reports.value.filter(r => r.failed).length)
const summary = ref('')
function resetTargets() {
  selected.value = props.initial ? options.value.filter(i => i.id === props.initial).map(i => i.id) : []
  if (!props.initial && mode.value === 'discover') selectAll()
  features.value = []
  reports.value = []
  summary.value = ''
}
watch(() => props.modelValue, (open) => {
  if (open) {
    mode.value = 'discover'
    resetTargets()
  } else { generation++ }
})
watch(mode, resetTargets)
watch([features, selected], () => { reports.value = []; summary.value = '' }, { deep: true })
onBeforeUnmount(() => { generation++ })

async function run() {
  if (busy.value || !tasks.value.length) return
  const id = ++generation
  const queue = tasks.value.slice()
  reports.value = []
  busy.value = true
  stopping.value = false
  try {
    for (const { item, key } of queue) {
      if (id !== generation || stopping.value) break
      const label = key ? item.name + ' · ' + featureLabels[key] : item.providerAccountName || item.name
      summary.value = '正在' + (key ? '验证 ' : '识别 ') + label
      try {
        if (key) {
          await modelRequest.post('/chat/probe', { modelInstanceId: item.id, operation: probeOperation(key) }, { timeout: 75000 })
          reports.value.push({ label, message: '验证通过', failed: false })
        } else {
          const { data } = await modelRequest.post<{ message: string }>(
            '/instances/' + encodeURIComponent(item.id) + '/discover-capabilities', {}, { timeout: 60000 })
          reports.value.push({ label, message: data.message || '已更新目录', failed: false })
        }
      } catch (error) {
        reports.value.push({ label, message: error instanceof Error ? error.message : '请求失败，请检查连接', failed: true })
      }
    }
  } finally {
    busy.value = false
    if (id === generation) {
      summary.value = (stopping.value ? '已停止' : '已完成') + ' ' + reports.value.length + ' / ' + queue.length
        + (failed.value ? '，' + failed.value + ' 项需复核' : '')
      emit('refresh')
    }
  }
}
</script>

<template>
  <AppDialog title="模型能力检测" :model-value="modelValue" width="min(660px, 94vw)" destroy-on-close
    :close-on-click-modal="false" :show-close="!busy" :close-on-press-escape="!busy"
    @update:model-value="emit('update:modelValue', $event)">
    <div class="cap-check">
      <el-radio-group v-model="mode" :disabled="busy" aria-label="检测方式">
        <el-radio-button value="discover">识别能力</el-radio-button>
        <el-radio-button value="verify">验证能力</el-radio-button>
      </el-radio-group>
      <p v-if="mode === 'discover'">查询厂商模型列表，结合内置和同步目录识别能力。同一账号只查询一次，不发起推理。</p>
      <p v-else>向已启用的模型发送合成样本，逐项检查返回结果。工具验证只检查模拟调用，不执行任何业务操作。</p>
      <div class="scope">
        <strong>对话模型 · 已选 {{ targets.length }} 个</strong>
        <LiquidGlassButton link type="primary" :disabled="busy" @click="selectAll">全选当前范围</LiquidGlassButton>
        <LiquidGlassButton link :disabled="busy" @click="selected = []">清空</LiquidGlassButton>
      </div>
      <el-select v-model="selected" multiple collapse-tags filterable :disabled="busy" :max-collapse-tags="2"
        aria-label="待检测模型" placeholder="选择一个或多个实例" no-data-text="当前范围内没有可检测的模型">
        <el-option v-for="item in options" :key="item.id" :label="item.name" :value="item.id">
          {{ modelLabel(item) }} · {{ item.providerAccountName || item.provider }}
        </el-option>
      </el-select>
      <p v-if="mode === 'discover' && targets.length > 1">
        当前识别到 {{ known }} 个常规模型的扩展能力
        <template v-if="dynamic"> · {{ targets.filter(i => i.capabilityMode === 'DYNAMIC').length }} 个动态路由</template>
      </p>
      <p v-else-if="dynamic">{{ modeNotice(dynamic) }}</p>
      <template v-if="mode === 'verify'">
        <strong>验证项目</strong>
        <el-checkbox-group v-model="features" :disabled="busy" class="checks">
          <el-checkbox v-for="key in checks" :key="key" :value="key"
            :disabled="!!targets.length && targets.every(i => verificationDisabled(i, key))">
            {{ featureLabels[key] }}
          </el-checkbox>
        </el-checkbox-group>
        <p class="cost">预计发起 {{ tasks.length }} 次模型请求，可能消耗额度。{{ skipped ? '已跳过 ' + skipped + ' 项禁用能力。' : '' }}</p>
      </template>
      <div v-if="summary" role="status" class="progress">{{ summary }}</div>
      <div v-if="reports.length" class="results" tabindex="0">
        <div v-for="(report,index) in reports" :key="index" class="line">
          <span>{{ report.label }}</span><span :class="report.failed ? 'failed' : 'passed'">{{ report.message }}</span>
        </div>
      </div>
      <div v-else-if="targets.length === 1 && !busy" class="results">
        <div v-for="key in checks" :key="key" class="line">
          <span>{{ featureLabels[key] }}</span><span>{{ featureDetail(targets[0], key) }}</span>
        </div>
      </div>
    </div>
    <template #footer>
      <LiquidGlassButton v-if="busy" :disabled="stopping" @click="stopping = true">{{ stopping ? '等待当前请求完成' : '停止后续请求' }}</LiquidGlassButton>
      <LiquidGlassButton v-else @click="emit('update:modelValue', false)">关闭</LiquidGlassButton>
      <LiquidGlassButton type="primary" :disabled="!tasks.length || busy" :loading="busy" @click="run">
        {{ mode === 'discover' ? '识别能力' : '确认验证' }}{{ tasks.length ? ' (' + tasks.length + ')' : '' }}
      </LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<style scoped>
.cap-check { display: grid; grid-template-columns: minmax(0, 1fr); gap: 12px; color: var(--text-primary); }
.cap-check p { margin: 0; color: var(--text-secondary); line-height: 1.6; }
.scope, .line { display: flex; align-items: baseline; gap: 10px; flex-wrap: wrap; }
.scope strong { margin-right: auto; }
.checks { display: grid; grid-template-columns: repeat(auto-fit, minmax(136px, 1fr)); gap: 4px; }
.checks :deep(.el-checkbox) { margin-right: 0; }
.results { max-height: min(30vh, 265px); overflow: auto; }
.line { justify-content: space-between; font-size: 13px; padding: 7px 0; color: var(--text-secondary); overflow-wrap: anywhere; }
.line + .line { border-top: 1px solid var(--el-border-color-lighter); }
.cap-check .cost, .failed { color: var(--status-warning); }
.passed { color: var(--status-success); }
.progress { color: var(--brand-on-surface); font-variant-numeric: tabular-nums; }
</style>
