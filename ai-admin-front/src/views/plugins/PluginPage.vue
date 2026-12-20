<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft } from '@element-plus/icons-vue'
import { platformSessionId } from '@/auth/platformSession'
import { listPlugins, loadContribution, runPluginPage, type Installation } from '@/api/plugins'
import PageHeader from '@/components/common/PageHeader.vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassInput, LiquidGlassPage } from '@/components/common/liquid-glass'
import { pluginError } from './extensions'

type Scalar = string | number | boolean
interface Desk {
  item: Installation
  key: string
  title: string
  description: string
  fields: Record<string, string>
  example: Record<string, Scalar>
  source: string
  resultLabel: string
}

const route = useRoute()
const router = useRouter()
const desk = shallowRef<Desk>()
const form = ref<Record<string, string | boolean>>({})
const reviewed = ref(false)
const result = ref<Scalar>()
const busy = ref(false)
const error = ref('')
const complete = computed(() => Object.values(form.value).every(v => typeof v === 'boolean' || v.trim() !== ''))
let generation = 0

function reset(example: Desk['example']) {
  result.value = undefined
  error.value = ''
  form.value = Object.fromEntries(Object.entries(example).map(([key, value]) =>
    [key, typeof value === 'boolean' ? value : String(value)]))
}
watch(form, () => { result.value = undefined; error.value = '' }, { deep: true, flush: 'sync' })

async function load() {
  const seq = ++generation
  const { pluginId, pageId } = route.params
  const revision = route.query.revision
  desk.value = undefined
  reviewed.value = false
  reset({})
  busy.value = true
  try {
    const { data } = await listPlugins()
    if (seq !== generation) return
    const item = data.items.find(i => i.manifest.id === pluginId && i.enabled && i.revision === revision)
    const ext = item?.manifest.extensions.find(e => e.id === pageId && e.kind === 'page')
    if (!data.canManage || !item || !ext) throw Error('页面未启用、版本已变化或没有管理权限。请从插件中心重新打开。')
    const page = (await loadContribution(item, ext.id)).data
    if (seq !== generation) return
    const target = item.manifest.extensions.find(e => e.kind === 'tool' && e.id === page.content.tool)
    if (page.extension.kind !== 'page' || !target) throw Error('找不到页面关联的计算工具')
    const tool = (await loadContribution(item, target.id)).data
    if (seq !== generation) return
    const example = tool.content.example as Desk['example']
    desk.value = { item, key: ext.id, title: ext.title, description: String(page.content.description),
      fields: page.content.fields as Desk['fields'], example, source: String(tool.content.code),
      resultLabel: String(page.content.resultLabel) }
    reset(example)
  } catch (e) { if (seq === generation) error.value = pluginError(e) }
  finally { if (seq === generation) busy.value = false }
}
watch([platformSessionId, () => route.fullPath], load, { immediate: true, flush: 'sync' })
onBeforeUnmount(() => { generation++ })

async function calculate() {
  const page = desk.value
  if (!page || busy.value || !complete.value || !reviewed.value) return
  const seq = generation
  error.value = ''
  busy.value = true
  result.value = undefined
  try {
    const inputs: Record<string, Scalar> = {}
    for (const [name, sample] of Object.entries(page.example)) {
      const value = form.value[name]
      if (typeof sample === 'number' && !Number.isFinite(Number(value))) throw Error('请输入有效数字')
      inputs[name] = typeof sample === 'number' ? Number(value) : value
    }
    const response = await runPluginPage(page.item, page.key, inputs)
    if (seq === generation) result.value = response.data.result
  } catch (e) { if (seq === generation) error.value = pluginError(e) }
  finally { if (seq === generation) busy.value = false }
}
</script>

<template>
  <LiquidGlassPage scrollable density="compact">
    <PageHeader :title="desk?.title ?? '插件页面'" domain="tool" variant="overview" presentation="plain"
      action-presentation="inline" :description="desk?.description ?? '从已启用的插件加载页面。'">
      <template #actions>
        <LiquidGlassButton source="wallpaper" :icon="ArrowLeft" @click="router.push('/plugins')">返回插件中心</LiquidGlassButton>
      </template>
    </PageHeader>
    <div v-loading="busy" class="desk">
      <LiquidGlassCard v-if="desk" source="wallpaper" class="inputs">
        <header><strong>输入参数</strong><el-tag type="info">{{ desk.item.manifest.name }} · v{{ desk.item.manifest.version }}</el-tag></header>
        <form @submit.prevent="calculate">
          <label v-for="(sample, key) in desk.example" :key="key" class="field">
            <span>{{ desk.fields[key] }}</span>
            <el-switch v-if="typeof sample === 'boolean'" :model-value="Boolean(form[key])" :disabled="busy"
              :aria-label="desk.fields[key]" @change="(value: unknown) => form[key] = Boolean(value)" />
            <LiquidGlassInput v-else :model-value="String(form[key])" :aria-label="desk.fields[key]" :disabled="busy"
              :type="typeof sample === 'number' ? 'number' : 'text'" step="any" @update:model-value="(value: string) => form[key] = value" />
          </label>
          <details><summary>核对计算代码</summary><pre>{{ desk.source }}</pre></details>
          <el-checkbox v-model="reviewed" :disabled="busy">已核对本版本的计算代码</el-checkbox>
          <div class="actions">
            <LiquidGlassButton type="primary" native-type="submit" :disabled="busy || !complete || !reviewed">计算结果</LiquidGlassButton>
            <LiquidGlassButton native-type="button" :disabled="busy" @click="reset(desk.example)">还原示例</LiquidGlassButton>
          </div>
        </form>
      </LiquidGlassCard>
      <LiquidGlassCard v-if="desk" source="wallpaper" class="result">
        <strong>{{ desk.resultLabel }}</strong>
        <output aria-live="polite">{{ result === undefined ? '—' : String(result) }}</output>
        <p>{{ result === undefined ? '已填入示例值。请核对参数和代码后计算。' : '计算完成。修改参数后请重新计算。' }}</p>
        <small>仅用于计算，不会提交业务单据。</small>
        <code>{{ desk.item.manifest.id }} / {{ desk.key }}</code>
      </LiquidGlassCard>
      <p v-if="error" role="alert">{{ error }}</p>
    </div>
  </LiquidGlassPage>
</template>

<style scoped>
.desk { display: grid; grid-template-columns: minmax(0, 3fr) minmax(260px, 2fr); align-items: start; gap: var(--section-gap);
  min-height: 200px; overflow-wrap: anywhere; }
header, .actions { display: flex; flex-wrap: wrap; gap: 12px; align-items: center; }
header { justify-content: space-between; }
.inputs, form, .result, .field { display: grid; gap: 16px; min-width: 0; }
.field { gap: 6px; }
strong { font-size: 17px; }
output { font-size: 32px; line-height: 1.3; font-weight: 650; color: var(--brand-on-surface); white-space: pre-wrap; }
small, code, p { color: var(--text-secondary); margin: 0; line-height: 1.6; }
summary { cursor: pointer; color: var(--brand-on-surface); }
pre { font-size: 13px; white-space: pre-wrap; overflow-wrap: anywhere; max-height: 280px; overflow: auto; }
[role=alert] { grid-column: 1 / -1; color: var(--status-danger); }
@media (max-width: 820px) { .desk { grid-template-columns: 1fr; } }
</style>
