<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { platformSessionId } from '@/auth/platformSession'
import { listPersonalApps, runPersonalApp, type PersonalApp } from '@/api/personalApps'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassInput } from '@/components/common/liquid-glass'

import { splitSuggestion, type WriteSuggestion } from './businessWriteSuggestion'
import BusinessWriteDialog from '@/components/personal-work/BusinessWriteDialog.vue'
import { usePersonalWork } from '@/store/personalWork'

const work = usePersonalWork()

const writeDialog = ref<{ agentId?: string }>()
const apps = ref<PersonalApp[]>([])
const active = ref<PersonalApp>()
const loading = ref(false)
const running = ref(false)
const loadError = ref('')
const error = ref('')
const text = ref('')
const result = ref('')
const suggestion = ref<WriteSuggestion>()
watch([active, text], () => { suggestion.value = undefined })
const search = ref('')
const filtered = computed(() => apps.value.filter(item =>
  [item.name, item.description, item.id].join(' ').toLowerCase().includes(search.value.trim().toLowerCase())))
const agent = computed(() => active.value?.kind === 'AGENT')
let generation = 0
async function load() {
  const request = ++generation
  active.value = undefined
  writeDialog.value = undefined
  apps.value = []
  loadError.value = text.value = error.value = result.value = search.value = ''
  running.value = false
  if (!platformSessionId.value) { loading.value = false; return }
  loading.value = true
  try {
    const { data } = await listPersonalApps()
    if (request !== generation) return
    if (!Array.isArray(data) || data.some(item => !['AGENT', 'WORKFLOW'].includes(item.kind) || !item.id)) throw new Error()
    apps.value = data
  } catch {
    if (request === generation) loadError.value = '暂时无法读取可用应用。'
  } finally {
    if (request === generation) loading.value = false
  }
}
watch(platformSessionId, load, { immediate: true })
onBeforeUnmount(() => { ++generation })
function open(item: PersonalApp) {
  if (running.value) return
  active.value = item
  error.value = result.value = ''
  text.value = agent.value ? '' : '{}'
}
async function run() {
  const item = active.value
  if (!item || running.value || !text.value.trim()) return
  const request = generation
  suggestion.value = undefined
  result.value = error.value = ''
  let payload: Parameters<typeof runPersonalApp>[1]
  if (agent.value) payload = { message: text.value.trim() }
  else {
    try {
      const input = JSON.parse(text.value)
      if (!input || typeof input !== 'object' || Array.isArray(input)) throw new Error()
      payload = { input }
    } catch {
      error.value = '工作流输入应为 JSON 对象，例如 {"question":"年假如何申请"}。'
      return
    }
  }
  running.value = true
  try {
    const { data } = await runPersonalApp(item, payload)
    if (request !== generation) return
    const output = typeof data?.output === 'string' ? data.output : '未返回内容'
    if (agent.value) {
      const parsed = splitSuggestion(output, text.value)
      result.value = parsed.answer
      suggestion.value = parsed.suggestion
    } else result.value = output
  } catch (cause) {
    if (request !== generation) return
    const response = (cause as { response?: { status?: number; data?: { message?: string } } }).response
    if (response?.status === 403 || response?.status === 404) {
      apps.value = apps.value.filter(row => row.kind !== item.kind || row.id !== item.id)
      active.value = undefined
      loadError.value = '该应用当前已不可用，请刷新应用列表。'
    } else error.value = response?.data?.message || '无法确认运行结果，请先核实，避免重复提交。'
  } finally {
    if (request === generation) running.value = false
  }
}
</script>
<template>
  <section aria-labelledby="personal-apps" class="personal-apps">
    <header>
      <h2 id="personal-apps">我的应用</h2>
      <LiquidGlassButton link :disabled="running" @click="writeDialog = {}">写入记录</LiquidGlassButton>
      <LiquidGlassInput v-if="apps.length > 5" v-model="search" clearable aria-label="搜索应用" placeholder="搜索应用" />
      <LiquidGlassButton link :loading="loading" :disabled="running" @click="load">刷新</LiquidGlassButton>
    </header>
    <p v-if="loadError" role="alert">{{ loadError }}</p>
    <p v-else-if="loading" role="status">正在读取可用应用…</p>
    <p v-else-if="!filtered.length">{{ apps.length ? '没有匹配的应用。' : '暂无可用的独立应用。可请应用负责人为你或所在团队授权。' }}</p>
    <div v-if="filtered.length" class="items">
      <article v-for="item in filtered" :key="item.kind + ':' + item.id">
        <strong>{{ item.name }}</strong>
        <p>{{ item.kind === 'AGENT' ? '智能体' : '工作流' }} · {{ item.description || item.id }}</p>
        <div class="app-actions">
          <LiquidGlassButton :disabled="running" @click="open(item)">{{ item.kind === 'AGENT' ? '提问' : '运行工作流' }}</LiquidGlassButton>
          <LiquidGlassButton v-if="item.kind === 'AGENT'" :disabled="running" @click="writeDialog = { agentId: item.id }">办理业务</LiquidGlassButton>
        </div>
      </article>
    </div>
    <BusinessWriteDialog v-if="writeDialog" :agent-id="writeDialog.agentId" :suggestion="active && writeDialog.agentId === active.id ? suggestion : undefined" @close="writeDialog = undefined" @changed="work.invalidate()" />
    <AppDialog v-if="active && !writeDialog" :model-value="true" :title="active.name" width="min(640px, 94vw)" :show-close="!running"
      :close-on-press-escape="!running" :close-on-click-modal="false" @update:model-value="!$event && !running && (active = undefined)">
      <div class="app-run">
        <p>{{ active.description }}</p>
        <label for="app-input">{{ agent ? '输入问题' : '输入参数（JSON 对象）' }}</label>
        <el-input id="app-input" v-model="text" :disabled="running" type="textarea" :rows="4" />
        <p v-if="error" role="alert">{{ error }}</p>
        <pre v-if="result" aria-live="polite">{{ result }}</pre>
      </div>
      <template #footer>
        <LiquidGlassButton v-if="agent" :disabled="running" @click="writeDialog = {}">写入记录</LiquidGlassButton>
        <LiquidGlassButton v-if="agent" :disabled="running" @click="writeDialog = { agentId: active.id }">办理业务</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="running" :disabled="!text.trim()" @click="run">{{ agent ? '提交问题' : '运行' }}</LiquidGlassButton>
      </template>
    </AppDialog>
  </section>
</template>
<style scoped>
.personal-apps, .app-run, article { display: grid; gap: 10px; min-width: 0; overflow-wrap: anywhere; }
header, .app-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
header :deep(.el-input) { max-width: 230px; }
h2 { margin: 0 auto 0 0; font-size: 16px; white-space: nowrap; }
p { margin: 0; color: var(--text-secondary); line-height: 1.55; }
.items { display: grid; grid-template-columns: repeat(auto-fill, minmax(min(250px, 100%), 1fr)); gap: 12px; max-height: 340px; overflow: auto; }
article { padding: 14px; border: 1px solid var(--border-divider); border-radius: var(--radius-md); }
article :deep(button) { justify-self: start; align-self: end; }
pre { white-space: pre-wrap; font: inherit; }
</style>
