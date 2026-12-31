<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { marketOptions } from '@/api/httpApiMarket'
import type { MarketApplication, MarketChoice, MarketBinding } from '@/types/httpApiMarket'
import { platformSessionId } from '@/auth/platformSession'
import { marketBinding, sameBinding } from '@/utils/marketBinding'

const props = defineProps<MarketApplication & { bindings: MarketBinding[]; disabled?: boolean; controlled?: boolean }>()
const emit = defineEmits<{ update: [bindings: MarketBinding[]] }>()
const choices = ref<MarketChoice[]>([])
const selected = ref<number>()
const loading = ref(false)
const error = ref('')
const choice = computed(() => choices.value.find(item => item.connectionId === selected.value))
const full = computed(() => props.bindings.length >= 16 && !props.bindings.some(pin => pin.connectionId === selected.value))
const single = computed(() => props.appKind === 'WORKFLOW')
const preset = (item: MarketChoice) => item.fixedAgentParams != null || Array.isArray(item.parameters) && !item.parameters.length
const blocked = (item: MarketChoice) => !single.value && !!props.controlled && !preset(item)
const current = (pin: MarketBinding) => choices.value.find(option => sameBinding(pin, option))
const target = computed(() => [platformSessionId.value, props.appKind, props.appId, !!props.disabled] as const)
let sequence = 0
async function load() {
  const request = ++sequence
  selected.value = undefined
  choices.value = []
  error.value = ''
  loading.value = false
  if (!props.appId || props.disabled) return
  loading.value = true
  try {
    const { data } = await marketOptions({ appKind: props.appKind, appId: props.appId })
    if (request !== sequence) return
    if (!Array.isArray(data)) throw new Error()
    data.forEach(marketBinding)
    choices.value = data
  } catch {
    if (request === sequence) error.value = '无法读取已授权的市场连接，请核对应用编辑权限后重试。'
  } finally {
    if (request === sequence) loading.value = false
  }
}
watch(target, load, { immediate: true, flush: 'sync' })
function apply() {
  const option = choice.value
  if (!option || blocked(option) || full.value || props.disabled || loading.value || props.bindings.some(pin => sameBinding(pin, option))) return
  const next = single.value ? [] : props.bindings.filter(pin => pin.connectionId !== option.connectionId)
  emit('update', [...next, marketBinding(option)])
  selected.value = undefined
}
</script>

<template>
  <div class="market-picker">
    <p v-if="!appId">先保存应用，随后可选择已授权的市场连接。</p>
    <template v-else>
      <p>应用 ID · {{ appId }}。仅显示获准使用的连接，发布和调用时会再次核验来源与权限。</p>
      <p v-if="controlled && !single">使用项目能力时，只能选择无参数或管理员预设参数的服务。业务数据在平台内处理。</p>
      <div v-if="!disabled" class="controls">
        <el-select v-model="selected" filterable clearable aria-label="已授权的市场连接" placeholder="选择市场连接" :loading="loading">
          <el-option v-for="item in choices" :key="item.connectionId" :value="item.connectionId"
            :label="item.name + ' · ' + item.title + ' · ' + item.environment + ' #' + item.connectionId + (blocked(item) ? ' · 需预设参数' : '')" />
        </el-select>
        <el-button :loading="loading" @click="load">刷新</el-button>
      </div>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-else-if="!disabled && !loading && !choices.length">没有可选连接，请联系管理员核对授权与启用状态。</p>
      <div v-if="choice && !disabled" class="preview">
        <strong>{{ choice.title }} · {{ choice.environment }} · {{ choice.origin }}</strong>
        <p>用途 · {{ choice.purpose }}　费用 · {{ choice.cost }}</p>
        <p>操作 #{{ choice.operationId }} · 版本 #{{ choice.versionId }} · 连接修订 {{ choice.connectionRevision }}</p>
        <p v-if="blocked(choice)" role="alert">该连接允许动态参数，请联系平台管理员预设参数后再添加。</p>
        <template v-else-if="!single && preset(choice)">
          <p>{{ choice.fixedAgentParams ? '管理员预设参数，Agent 无法改写' : '无需参数' }}</p>
          <pre v-if="choice.fixedAgentParams">{{ JSON.stringify(choice.fixedAgentParams, null, 2) }}</pre>
        </template>
        <details><summary>参数与来源</summary><code>{{ choice.sourceRevision }}</code><pre>{{ JSON.stringify(choice.parameters, null, 2) }}</pre></details>
        <p v-if="full" role="alert">最多选择 16 个市场连接。</p>
        <el-button type="primary" :disabled="blocked(choice) || full || bindings.some(pin => sameBinding(pin, choice!))" @click="apply">
          {{ single && bindings.length ? '更换连接并清空原参数' : bindings.some(pin => pin.connectionId === selected) ? '更新绑定版本' : '加入当前草稿' }}
        </el-button>
      </div>
      <div v-for="pin in bindings" :key="pin.connectionId" class="preview">
        <strong>{{ current(pin)?.name || '市场连接' }} #{{ pin.connectionId }} · 修订 {{ pin.connectionRevision }}</strong>
        <p v-if="current(pin)">{{ current(pin)?.title }} · {{ current(pin)?.environment }} · {{ current(pin)?.origin }}</p>
        <p v-else-if="!loading && !disabled && !error" role="alert">连接已停用、授权撤销或修订变化，请核对或重新选择。</p>
        <p v-if="current(pin)">{{ current(pin)?.purpose }} · {{ current(pin)?.cost }}</p>
        <p v-if="current(pin) && blocked(current(pin)!)" role="alert">该连接仍有动态参数。请更换为预设连接或移除此项。</p>
        <pre v-if="!single && current(pin)?.fixedAgentParams">预设参数 · {{ JSON.stringify(current(pin)?.fixedAgentParams, null, 2) }}</pre>
        <p>操作 #{{ pin.operationId }}<template v-if="!single"> · 工具名 market_{{ pin.connectionId }}</template></p>
        <details><summary>来源与参数</summary><code>{{ pin.sourceRevision }}</code><pre v-if="current(pin)">{{ JSON.stringify(current(pin)?.parameters, null, 2) }}</pre></details>
        <el-button v-if="!disabled" link type="danger" @click="emit('update', bindings.filter(item => item.connectionId !== pin.connectionId))">移除绑定</el-button>
      </div>
    </template>
  </div>
</template>
<style scoped>
.market-picker, .preview { display: grid; gap: 10px; min-width: 0; overflow-wrap: anywhere; }
.preview { border-top: 1px solid var(--border-divider); padding-top: 10px; justify-items: start; }
.controls { display: flex; gap: 8px; }
p, pre { margin: 0; line-height: 1.55; color: var(--text-secondary); white-space: pre-wrap; }
[role=alert] { color: var(--status-warning); }
</style>
