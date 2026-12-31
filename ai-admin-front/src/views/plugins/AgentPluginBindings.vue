<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { platformSessionId } from '@/auth/platformSession'
import { listPlugins, type Installation } from '@/api/plugins'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { labels, pluginError } from './extensions'

interface Binding { pluginId: string; extensionId: string; version: string; sha256: string }
const props = defineProps<{ disabled?: boolean }>()
const model = defineModel<string>({ required: true })
const installed = shallowRef<Installation[]>([])
const loading = ref(false)
const error = ref('')
const unauthorized = ref(false)
const ready = ref(false)
let generation = 0

function key(row: Binding) { return [row.pluginId, row.extensionId, row.version, row.sha256].join('/') }
const parsed = computed(() => {
  try {
    const value = JSON.parse(model.value || '{}')
    const refs = value.pluginBindings ?? []
    if (!value || typeof value !== 'object' || Array.isArray(value) || !Array.isArray(refs) ||
        refs.some(row => !row || ['pluginId', 'extensionId', 'version', 'sha256'].some(k => typeof row[k] !== 'string'))) return null
    return { value, refs: refs as Binding[] }
  } catch { return null }
})
const selected = computed(() => parsed.value?.refs ?? [])
const available = computed(() => installed.value.flatMap(({ manifest }) => manifest.extensions
  .filter(ext => ext.kind === 'agentTool' || ext.kind === 'messageEvent')
  .map(ext => ({ ext, name: manifest.name, ref: { pluginId: manifest.id, extensionId: ext.id,
    version: manifest.version, sha256: manifest.sha256 } }))))
const unavailable = computed(() => selected.value.filter(row => !available.value.some(item => key(item.ref) === key(row))))
const checked = (ref: Binding) => selected.value.some(item => key(item) === key(ref))
function toggle(ref: Binding, value: boolean) {
  if (props.disabled || !parsed.value || !ready.value || loading.value) return
  const retained = selected.value.filter(row => key(row) !== key(ref))
  if (value && (retained.length >= 12 || retained.some(row =>
    row.pluginId === ref.pluginId && row.extensionId === ref.extensionId))) return
  if (value) retained.push(ref)
  const root = { ...parsed.value.value }
  if (retained.length) root.pluginBindings = retained
  else delete root.pluginBindings
  model.value = JSON.stringify(root, null, 2)
}
async function refresh() {
  const seq = ++generation
  ready.value = false
  error.value = ''
  unauthorized.value = false
  loading.value = true
  installed.value = []
  try {
    const { data } = await listPlugins()
    if (seq === generation) {
      installed.value = data.items.filter(i => i.enabled)
      ready.value = true
    }
  } catch (e) {
    if (seq === generation) {
      const status = (e as { response?: { status?: number } })?.response?.status
      if (status === 403) unauthorized.value = true
      else error.value = pluginError(e)
    }
  }
  finally { if (seq === generation) loading.value = false }
}
watch(platformSessionId, refresh, { immediate: true, flush: 'sync' })
onBeforeUnmount(() => { generation++ })
</script>

<template>
  <section class="bindings" v-loading="loading">
    <header>
      <strong>插件扩展 · 已选 {{ selected.length }} / 12</strong>
      <LiquidGlassButton :disabled="loading" @click="refresh">刷新目录</LiquidGlassButton>
    </header>
    <p>选择要随当前 Agent 版本发布的工具和消息规则。插件停用后扩展不可用，升级后需要重新选择。</p>
    <p v-if="!parsed" role="alert">扩展配置格式错误，请检查 pluginBindings 后再保存。</p>
    <p v-else-if="unauthorized" class="calm-notice">当前账号暂无插件目录读取权限，如需调整插件绑定请联系平台管理员。</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <template v-else-if="ready">
      <div v-for="row in unavailable" :key="key(row)" class="stale">
        <span>{{ row.pluginId }} / {{ row.extensionId }} · v{{ row.version }} 已不可用，请移除后重新选择。</span>
        <LiquidGlassButton :disabled="disabled" @click="toggle(row, false)">移除旧绑定</LiquidGlassButton>
      </div>
      <p v-if="!available.length">暂无可绑定的扩展。请在插件中心启用含 Agent 工具或消息事件的插件。</p>
      <div v-for="item in available" :key="key(item.ref)" class="binding">
        <el-checkbox :model-value="checked(item.ref)"
          :disabled="disabled || (!checked(item.ref) && (selected.length >= 12 || unavailable.some(x =>
            x.pluginId === item.ref.pluginId && x.extensionId === item.ref.extensionId)))"
          @change="toggle(item.ref, Boolean($event))">{{ item.ext.title }}</el-checkbox>
        <small>{{ labels[item.ext.kind] }} · {{ item.name }} · {{ item.ref.pluginId }} @ {{ item.ref.version }}</small>
        <p v-if="item.ext.kind === 'agentTool'"><code>{{ item.ext.binding?.name }}</code> {{ item.ext.binding?.description }}</p>
        <p v-else>{{ item.ext.binding?.on === 'message.received' ? '收到提问' : '完成回答' }}时，匹配任一关键词
          “{{ item.ext.binding?.containsAny?.join('、') }}” 后标记为 “{{ item.ext.binding?.tag }}”。</p>
      </div>
    </template>
  </section>
</template>

<style scoped>
.bindings { display: grid; gap: 14px; min-height: 120px; overflow-wrap: anywhere; }
header, .stale { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.binding { display: grid; gap: 4px; padding-top: 12px; border-top: 1px solid var(--border-divider); }
p, small { color: var(--text-secondary); margin: 0; line-height: 1.65; }
small { font-size: 13px; }
.stale { color: var(--status-warning); }
[role=alert] { color: var(--status-danger); }
</style>
