<script setup lang="ts">
import { ref, watch, onMounted, shallowRef } from 'vue'
import { loadContribution, runPluginTool, type Extension, type Installation } from '@/api/plugins'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassInput } from '@/components/common/liquid-glass'
import { pluginError } from './extensions'

const props = defineProps<{ item: Installation; extension: Extension }>()
const emit = defineEmits<{ close: [] }>()
const busy = ref(true)
const reviewed = ref(false)
const error = ref('')
const source = ref('')
const inputs = ref('')
const result = shallowRef<{ result: number | string | boolean }>()
watch(inputs, () => { result.value = undefined; error.value = '' }, { flush: 'sync' })

onMounted(async () => {
  try {
    const { data } = await loadContribution(props.item, props.extension.id)
    if (data.extension.kind !== 'tool' || data.extension.id !== props.extension.id) throw Error('插件版本发生变化，请刷新')
    inputs.value = JSON.stringify(data.content.example, null, 2)
    source.value = String(data.content.code)
  } catch (e) { error.value = pluginError(e) }
  finally { busy.value = false }
})

async function execute() {
  if (!reviewed.value || !source.value || busy.value) return
  error.value = ''
  result.value = undefined
  busy.value = true
  try {
    const values = JSON.parse(inputs.value)
    if (!values || typeof values !== 'object' || Array.isArray(values)) throw Error('请输入 JSON 对象')
    result.value = (await runPluginTool(props.item, props.extension.id, values)).data
  } catch (e) { error.value = e instanceof SyntaxError ? '请检查输入的 JSON 格式' : pluginError(e) }
  finally { busy.value = false }
}
</script>

<template>
  <AppDialog :model-value="true" :title="'试运行 · ' + extension.title" width="min(750px, 94vw)"
    :close-on-click-modal="false" @update:model-value="emit('close')">
    <div class="test-body">
      <div>{{ item.manifest.id }} @ {{ item.manifest.version }} · JavaScript · 独立进程</div>
      <small>仅传入下方 JSON 参数。请先核对来源和代码，使用模拟数据，避免输入密钥或业务信息。</small>
      <pre v-if="source" aria-label="工具源码">{{ source }}</pre>
      <template v-if="source">
        <strong>测试参数</strong>
        <LiquidGlassInput v-model="inputs" type="textarea" :rows="5" :disabled="busy" aria-label="测试参数" spellcheck="false" />
        <el-checkbox v-model="reviewed" :disabled="busy">我已检查当前版本的源码，同意试运行</el-checkbox>
      </template>
      <p v-if="error" role="alert">{{ error }}</p>
      <div v-if="result" role="status">
        <strong>运行结果</strong>
        <pre>{{ JSON.stringify(result, null, 2) }}</pre>
      </div>
    </div>
    <template #footer>
      <LiquidGlassButton @click="emit('close')">关闭</LiquidGlassButton>
      <LiquidGlassButton type="primary" :loading="busy" :disabled="!source || !reviewed || busy" @click="execute">运行测试</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<style scoped>
.test-body { display: grid; gap: 10px; overflow-wrap: anywhere; }
small { color: var(--text-secondary); line-height: 1.6; }
pre { background: var(--surface-hover); white-space: pre-wrap; overflow-wrap: anywhere; padding: 12px; margin: 0;
  max-height: 26vh; overflow-y: auto; line-height: 1.55; border-radius: var(--radius-md); font-size: 13px; }
[role=status] { display: grid; gap: 6px; }
[role=status] strong { color: var(--status-success); }
[role=alert] { color: var(--status-danger); }
</style>
