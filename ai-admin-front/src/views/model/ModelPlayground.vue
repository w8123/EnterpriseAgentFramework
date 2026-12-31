<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  ChatDotRound, CircleCheck, Clock, CopyDocument, DataAnalysis, Delete, Document, EditPen, Files,
  Grid, Position, Refresh, Search, Setting, SwitchButton,
} from '@element-plus/icons-vue'
import PageHeader from '@/components/common/PageHeader.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import {
  LiquidGlassButton, LiquidGlassCard, LiquidGlassEmptyState, LiquidGlassNav, LiquidGlassNotice,
} from '@/components/common/liquid-glass'
import { getModelInstances, modelChat } from '@/api/model'
import type { ModelChatMessage, ModelInstance, ModelType, TokenUsage } from '@/types/model'
import { isSupportedModelType, normalizeActiveModelInstances } from '@/utils/modelSelection'
import { canUse, capabilityTags } from '@/utils/modelCapabilities'
import { formatToolArguments } from './modelStream'
import { useModelStream } from './useModelStream'
import { copyResult, examples, imageTypes, requestError, timeLabel, usageLabel,
  type PlaygroundMode, type RunRecord, type Sample } from './playground'
import ModelLab from './components/ModelLab.vue'
import PlaygroundSample from './components/PlaygroundSample.vue'
import PlaygroundTarget from './components/PlaygroundTarget.vue'
import PlaygroundTools from './components/PlaygroundTools.vue'
import ModelProviderIcon from './components/ModelProviderIcon.vue'

const route = useRoute()
const modes = [
  { id: 'chat', label: '对话调试', icon: ChatDotRound },
  { id: 'compare', label: '模型对比', icon: DataAnalysis },
  { id: 'verify', label: '能力验证', icon: CircleCheck },
] as const
const mode = ref<PlaygroundMode>('chat')
const type = ref<ModelType>('LLM')
const service = computed(() => mode.value === 'compare' ? type.value : 'LLM')
const instances = ref<ModelInstance[]>([])
const selected = ref<Partial<Record<ModelType, string[]>>>({})
const loading = ref(true)
const loadError = ref('')
const missing = computed(() => selected.value[service.value]?.length === 0)
const options = computed(() => instances.value.filter(item => item.modelType === service.value))
const targets = computed(() => (selected.value[service.value] || [])
  .map(id => options.value.find(item => item.id === id)).filter((item): item is ModelInstance => !!item))
const current = computed(() => targets.value[0])
const tools = ref<InstanceType<typeof PlaygroundTools>>()
const records = ref<(RunRecord & { time: number })[]>([])
const settings = ref(false)
const labBusy = ref(false)
let generation = 0
function record(row: RunRecord) {
  records.value = [{ ...row, time: Date.now() }, ...records.value.slice(0, 49)]
}

function select(index: number, id: string) {
  if (busy.value || !options.value.some(item => item.id === id)) return
  const ids = targets.value.map(item => item.id)
  if (index > ids.length || index >= 3) return
  const other = ids.indexOf(id)
  if (other >= 0 && other !== index) {
    if (mode.value !== 'chat') return
    ids[other] = ids[index]
  }
  ids[index] = id
  selected.value[service.value] = ids
}

function remove(index: number) {
  if (busy.value || targets.value.length <= 1) return
  selected.value[service.value] = targets.value.filter((_, i) => i !== index).map(item => item.id)
}

function switchType(value: ModelType) {
  if (busy.value) return
  type.value = value
  if (!selected.value[value]) {
    const first = instances.value.find(item => item.modelType === value)
    if (first) selected.value[value] = [first.id]
  }
}

type Turn = {
  input: ModelChatMessage
  output?: ModelChatMessage
  elapsed?: number
  usage?: TokenUsage | null
  failure?: string
  stopped?: boolean
}
function createSession() {
  return {
    turns: [] as Turn[], text: '', file: undefined as Sample | undefined,
    system: '', stream: true, temperature: undefined as number | undefined, maxTokens: undefined as number | undefined,
  }
}
const sessions = reactive(new Map<string, ReturnType<typeof createSession>>())
const session = computed(() => {
  const id = current.value?.id || ''
  if (!sessions.has(id)) sessions.set(id, createSession())
  return sessions.get(id)!
})
const reading = ref(false)
const sending = ref(false)
const { state, isStreaming: streaming, start, stop } = useModelStream()
const refreshing = ref(false)
const busy = computed(() => refreshing.value || reading.value || sending.value || streaming.value || labBusy.value)
const streamAllowed = computed(() => !!current.value && canUse(current.value, 'stream'))
const imageAllowed = computed(() => !!current.value && canUse(current.value, 'vision'))
const canSend = computed(() => !!current.value && !busy.value && !!session.value.text.trim()
  && (!session.value.file || imageAllowed.value))
const messages = ref<HTMLElement>()
const composer = ref<{ focus(): void }>()
function scrollToEnd() {
  nextTick(() => { if (messages.value) messages.value.scrollTop = messages.value.scrollHeight })
}
watch(() => [mode.value, current.value?.id], scrollToEnd)

function resetSettings() {
  session.value.system = ''
  session.value.temperature = undefined
  session.value.maxTokens = undefined
}
async function fetchModels() {
  const response = await getModelInstances()
  return normalizeActiveModelInstances(response.data).filter(item => isSupportedModelType(item.modelType))
}
async function refreshModels() {
  if (busy.value) return
  const version = generation
  refreshing.value = true
  try {
    const updated = await fetchModels()
    if (version !== generation) return
    const ids = new Set(updated.filter(item => item.modelType === 'LLM').map(item => item.id))
    for (const id of sessions.keys()) if (!ids.has(id)) sessions.delete(id)
    for (const key of Object.keys(selected.value) as ModelType[]) {
      const chosen = selected.value[key] || []
      if (chosen.some(id => !updated.some(item => item.id === id && item.modelType === key))) {
        selected.value[key] = []
      }
    }
    instances.value = updated
  } catch (e) {
    if (version === generation) ElMessage.error('刷新模型失败，仍显示上次列表。' + requestError(e))
  } finally {
    if (version === generation) refreshing.value = false
  }
}

async function load() {
  const version = ++generation
  stop()
  refreshing.value = false
  sending.value = false
  labBusy.value = false
  reading.value = false
  settings.value = false
  loading.value = true
  loadError.value = ''
  selected.value = {}
  sessions.clear()
  instances.value = []
  const requested = String(route.query.instance || '')
  try {
    const updated = await fetchModels()
    if (version !== generation) return
    instances.value = updated
    const initial = requested ? instances.value.find(item => item.id === requested)
      : instances.value.find(item => item.modelType === 'LLM') || instances.value[0]
    type.value = initial?.modelType || 'LLM'
    mode.value = type.value !== 'LLM' || route.query.mode === 'probe' ? 'compare'
      : route.query.mode === 'verify' ? 'verify' : 'chat'
    if (initial) selected.value[type.value] = [initial.id]
    else if (requested) selected.value[type.value] = []
  } catch (e) {
    if (version === generation) loadError.value = requestError(e)
  } finally {
    if (version === generation) loading.value = false
  }
}
watch([() => route.query.instance, () => route.query.mode], load, { immediate: true })
onBeforeUnmount(() => { generation++; stop() })

function fillExample(prompt: string) {
  session.value.text = [session.value.text, prompt].filter(Boolean).join('\n')
  composer.value?.focus()
}
function keydown(e: KeyboardEvent) {
  if ((e.ctrlKey || e.metaKey) && e.key === 'Enter' && !e.isComposing) {
    e.preventDefault()
    if (canSend.value) void send()
  }
}
async function clearChat() {
  const target = session.value
  try {
    await ElMessageBox.confirm('将清空当前模型的对话，保留系统提示词和参数。', '清空对话？', {
      confirmButtonText: '清空对话', cancelButtonText: '取消',
    })
    if (!busy.value && session.value === target) target.turns = []
  } catch { /* 已取消 */ }
}

async function send(retry = false) {
  const model = current.value
  const draft = session.value
  if (!model || mode.value !== 'chat' || busy.value || (!retry && !canSend.value)) return
  const previous = draft.turns[draft.turns.length - 1]
  if (retry && !(previous?.failure || previous?.stopped)) return
  const input: ModelChatMessage = retry ? draft.turns.pop()!.input : {
    role: 'user', content: draft.text.trim(), ...(draft.file ? { imageUrls: [draft.file.url] } : {}),
  }
  const history: ModelChatMessage[] = draft.system.trim() ? [{ role: 'system', content: draft.system.trim() }] : []
  for (const turn of draft.turns) {
    if (turn.output && !turn.failure && !turn.stopped) history.push(turn.input, turn.output)
  }
  const options = {
    ...(draft.temperature != null ? { temperature: draft.temperature } : {}),
    ...(draft.maxTokens != null ? { max_tokens: draft.maxTokens } : {}),
  }
  const request = { modelInstanceId: model.id, messages: [...history, input],
    ...(Object.keys(options).length ? { options } : {}) }
  const turn = reactive<Turn>({ input })
  draft.turns.push(turn)
  if (!retry) { draft.text = ''; draft.file = undefined }
  const stream = draft.stream && streamAllowed.value
  const version = generation
  const started = performance.now()
  sending.value = true
  scrollToEnd()
  try {
    if (stream) {
      await start(request, { onEvent: scrollToEnd, onTerminal(result) {
        if (version !== generation) return
        turn.output = { role: 'assistant', content: result.content,
          reasoningContent: result.reasoningContent || undefined,
          toolCalls: result.toolCalls.length ? result.toolCalls : undefined }
        turn.usage = result.usage
        turn.stopped = result.terminal === 'aborted'
        if (result.terminal === 'error' || result.terminal === 'interrupted') {
          turn.failure = [result.errorCode, result.errorMessage || '生成未完整结束'].filter(Boolean).join(' · ')
        }
      } })
    } else {
      const { data: result } = await modelChat(request)
      if (version !== generation) return
      turn.output = { role: 'assistant', content: result.content || '', reasoningContent: result.reasoningContent,
        toolCalls: result.toolCalls == null ? undefined : Array.isArray(result.toolCalls) ? result.toolCalls : [result.toolCalls] }
      turn.usage = result.usage
    }
  } catch (e) {
    turn.failure = requestError(e)
  } finally {
    if (version === generation) {
      turn.elapsed = Math.round(performance.now() - started)
      record({ action: '对话调试', model: model.name, elapsed: turn.elapsed, usage: turn.usage,
        error: turn.failure, stopped: turn.stopped,
        settings: [stream ? '流式' : '非流式', draft.system.trim() && '有系统提示词', input.imageUrls && '图片输入',
          ...Object.entries(options).map(([key, value]) => key + ' = ' + value)].filter(Boolean).join(' · ') })
      sending.value = false
      scrollToEnd()
      nextTick(() => composer.value?.focus())
    }
  }
}

function toolInfo(raw: unknown) {
  type Tool = { name?: string, arguments?: string, id?: string, type?: string, function?: Tool }
  const call = raw as Tool
  const fn = call?.function || call
  return { label: [fn?.name || '工具调用', call?.type, call?.id].filter(Boolean).join(' · '),
    args: formatToolArguments(fn?.arguments || '') }
}
function response(turn: Turn) {
  return turn.output || (turn.elapsed === undefined && streaming.value ? state.value : undefined)
}
const wave = [3, 5, 9, 14, 8, 4, 9, 21, 30, 16, 8, 12, 23, 42, 28, 14, 9, 18, 30, 16, 8, 4]
const exampleIcons = [Document, Grid, Search]
</script>

<template>
  <div class="playground page-container">
    <PageHeader variant="standard" presentation="plain" action-presentation="inline" domain="platform" title="模型调试台">
      <template #actions>
        <LiquidGlassButton link source="wallpaper" :icon="Clock" @click="tools?.openHistory()">调试记录</LiquidGlassButton>
        <LiquidGlassButton link source="wallpaper" :icon="Files" @click="tools?.openSdk()">SDK 示例</LiquidGlassButton>
      </template>
    </PageHeader>

    <LiquidGlassCard v-if="loading" source="wallpaper" aria-busy="true" aria-label="正在读取模型"><el-skeleton animated :rows="5" /></LiquidGlassCard>
    <LiquidGlassEmptyState v-else-if="loadError" source="wallpaper" title="读取模型失败" :description="loadError">
      <LiquidGlassButton :icon="Refresh" @click="load">重试</LiquidGlassButton>
    </LiquidGlassEmptyState>
    <LiquidGlassEmptyState v-else-if="!instances.length" source="wallpaper" title="当前没有可调试的模型"
      description="请在模型中心检查模型的启用状态和访问权限。">
      <LiquidGlassButton @click="$router.push('/model/instances')">前往模型中心</LiquidGlassButton>
      <LiquidGlassButton :icon="Refresh" @click="load">刷新</LiquidGlassButton>
    </LiquidGlassEmptyState>

    <template v-else>
      <div class="workspace-tools">
        <LiquidGlassNav aria-label="调试方式" source="wallpaper" class="modes">
          <button v-for="tab in modes" :key="tab.id" type="button" :aria-pressed="mode === tab.id"
            :disabled="busy" @click="mode = tab.id">
            <el-icon aria-hidden="true"><component :is="tab.icon" /></el-icon>{{ tab.label }}
          </button>
        </LiquidGlassNav>
        <LiquidGlassButton link :icon="Refresh" source="wallpaper" :disabled="busy" :loading="refreshing" @click="refreshModels">刷新模型</LiquidGlassButton>
      </div>
      <LiquidGlassNotice v-if="missing" source="wallpaper" type="warning" title="指定的模型已停用或不可访问，请重新选择模型。" />
      <LiquidGlassCard v-if="mode === 'chat'" source="wallpaper" class="chat" aria-label="调试对话">
        <div class="chat-header">
          <PlaygroundTarget :item="current" :disabled="busy" @pick="tools?.openPicker(0)" />
          <div v-if="current" class="chat-controls">
            <label><el-switch :model-value="session.stream && streamAllowed" @change="session.stream = Boolean($event)" :disabled="busy || !streamAllowed" aria-label="流式输出" />流式输出</label>
            <LiquidGlassButton link :icon="Setting" :disabled="busy" @click="settings = true">参数设置</LiquidGlassButton>
            <LiquidGlassButton link :icon="Delete" :disabled="busy || !session.turns.length" @click="clearChat">清空对话</LiquidGlassButton>
          </div>
        </div>
        <LiquidGlassEmptyState v-if="!current" compact :title="options.length ? '选择要调试的模型' : '没有可用的对话模型'">
          <LiquidGlassButton v-if="options.length" @click="tools?.openPicker(0)">选择对话模型</LiquidGlassButton>
          <LiquidGlassButton v-else @click="mode = 'compare'">测试其他类型</LiquidGlassButton>
        </LiquidGlassEmptyState>
        <template v-else>
          <div ref="messages" class="messages">
            <div v-if="!session.turns.length" class="welcome">
              <div class="wave" aria-hidden="true">
                <span v-for="side in 2" class="wave-bars" :key="side">
                  <i v-for="(height, index) in wave" :key="index" :style="{ height: height + 'px' }" />
                </span>
                <ModelProviderIcon :provider="current.provider" :size="58" />
              </div>
              <h2>与 {{ current.name }} 对话</h2>
              <div class="features">
                <span v-for="tag in capabilityTags(current).slice(0, 4)" :key="tag.label" :title="tag.detail">
                  {{ tag.label }}{{ tag.state === 'OK' ? ' ✓' : '' }}
                </span>
              </div>
              <div class="examples">
                <button v-for="(item,i) in examples" :key="item.title" type="button" @click="fillExample(item.prompt)">
                  <el-icon><component :is="exampleIcons[i]" /></el-icon>{{ item.title }}
                </button>
              </div>
            </div>
            <article v-for="(turn,index) in session.turns" :key="index" class="turn">
              <div class="question">
                <img v-for="url in turn.input.imageUrls" :key="url.length" :src="url" alt="本轮输入的图片" />
                {{ turn.input.content }}
              </div>
              <div class="reply">
                <ModelProviderIcon :provider="current.provider" :size="32" aria-hidden="true" />
                <div class="reply-body">
                  <strong>{{ current.name }}</strong>
                  <details v-if="response(turn)?.reasoningContent" :open="turn.elapsed === undefined">
                    <summary>思考过程</summary>
                    <pre>{{ response(turn)?.reasoningContent }}</pre>
                  </details>
                  <p v-if="response(turn)?.content" class="text">{{ response(turn)?.content }}</p>
                  <details v-for="(call,i) in response(turn)?.toolCalls" :key="i">
                    <summary>{{ toolInfo(call).label }}</summary>
                    <pre>{{ toolInfo(call).args }}</pre>
                  </details>
                  <p v-if="turn.failure" class="failed" role="alert">{{ turn.failure }}</p>
                  <small v-else-if="turn.stopped">已停止生成</small>
                  <small v-else-if="turn.elapsed === undefined" role="status">生成中…</small>
                  <small v-else-if="!turn.output?.content && !turn.output?.toolCalls?.length">模型未返回正文</small>
                  <div v-if="turn.elapsed !== undefined" class="reply-footer">
                    <span>{{ timeLabel(turn.elapsed) }}</span>
                    <span v-if="turn.usage">{{ usageLabel(turn.usage) }}</span>
                    <LiquidGlassButton v-if="turn.output?.content" link :icon="CopyDocument" aria-label="复制回答"
                      title="复制回答" @click="copyResult(turn.output.content)" />
                    <LiquidGlassButton v-if="(turn.stopped || turn.failure) && index === session.turns.length - 1"
                      link type="primary" :icon="Refresh" :disabled="busy" @click="send(true)">重试</LiquidGlassButton>
                  </div>
                </div>
              </div>
            </article>
          </div>
          <div class="composer">
            <el-input ref="composer" v-model="session.text" type="textarea" resize="none" aria-label="对话消息"
              :autosize="{ minRows: 2, maxRows: 5 }" placeholder="输入消息，开始调试…" @keydown="keydown" />
            <div class="composer-actions">
              <PlaygroundSample v-if="imageAllowed || session.file" :key="current.id" v-model="session.file" v-model:reading="reading"
                :accept="imageTypes" label="添加图片" :disabled="sending || streaming || refreshing" />
              <small v-if="session.file && !imageAllowed" role="alert">当前模型不支持图片，请移除附件。</small>
              <LiquidGlassButton link :icon="EditPen" :disabled="busy" @click="settings = true">
                {{ session.system.trim() ? '已设系统提示词' : '系统提示词' }}
              </LiquidGlassButton>
              <div class="submit">
                <small v-if="!sending">Ctrl / ⌘ + Enter</small>
                <LiquidGlassButton v-if="streaming" :icon="SwitchButton" @click="stop">停止生成</LiquidGlassButton>
                <LiquidGlassButton v-else type="primary" :icon="Position" :loading="sending" :disabled="!canSend" @click="send()">发送</LiquidGlassButton>
              </div>
            </div>
          </div>
        </template>
      </LiquidGlassCard>
      <ModelLab v-show="mode !== 'chat'" v-model:busy="labBusy" :type="service" :targets="targets"
        :locked="refreshing" :verify="mode === 'verify'" :available="options.length" @type="switchType" @pick="tools?.openPicker($event)"
        @remove="remove" @record="record" />
    </template>

    <PlaygroundTools v-if="!loading" ref="tools" :type="service" :options="instances" :targets="mode === 'chat' ? targets.slice(0,1) : targets"
      :records="records" @clear="records = []" @select="select" />

    <AppDrawer v-model="settings" title="对话参数" size="min(440px, 100vw)" destroy-on-close>
      <el-form v-if="current" label-position="top" class="preferences" @submit.prevent>
        <strong>{{ current.name }}</strong>
        <p>设置仅用于本页该模型的后续对话，留空沿用实例默认值。</p>
        <el-form-item label="系统提示词">
          <el-input v-model="session.system" type="textarea" aria-label="系统提示词" :rows="6" placeholder="设定角色、目标和回复格式" />
        </el-form-item>
        <el-form-item label="随机性（temperature）">
          <el-input-number v-model="session.temperature" :min="0" :max="2" :step="0.1" placeholder="默认" />
        </el-form-item>
        <el-form-item label="最大 Token 数（max_tokens）">
          <el-input-number v-model="session.maxTokens" :min="1" :precision="0" placeholder="默认" />
        </el-form-item>
      </el-form>
      <template #footer>
        <div class="preferences-actions">
          <LiquidGlassButton @click="resetSettings">恢复默认</LiquidGlassButton>
          <LiquidGlassButton type="primary" @click="settings = false">完成</LiquidGlassButton>
        </div>
      </template>
    </AppDrawer>
  </div>
</template>

<style scoped lang="scss">
.playground {
  display: flex;
  flex-direction: column;
  gap: var(--layout-page-gap);
  width: 100%;
  height: 100%;
  min-height: 0;
  padding: var(--layout-page-start) var(--layout-content-inline) var(--layout-page-end);
  overflow: auto;
  container-type: inline-size;
}
.workspace-tools, .chat-header, .chat-controls, .composer-actions, .submit, .reply-footer, .preferences-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
}
.workspace-tools, .chat-header { justify-content: space-between; }
.modes button:disabled { opacity: .7; cursor: default; }
.modes .el-icon { font-size: 16px; }
.chat {
  display: flex;
  flex-direction: column;
  padding: 0;
  flex: 1 0 430px;
  min-height: 0;
  overflow: hidden;
}
.chat-header { padding: 12px 22px 12px 14px; border-bottom: 1px solid var(--border-divider); }
.chat-controls label {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--text-secondary);
}
.messages { flex: 1; overflow: auto; padding: 0 24px; }
.welcome {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  min-height: 100%;
  gap: 14px;
  padding-block: 18px;
  text-align: center;
  h2 { font-size: clamp(18px, 2cqi, 24px); line-height: 1.4; letter-spacing: -.02em; overflow-wrap: anywhere; }
}
.wave, .wave .wave-bars, .examples, .examples button, .features {
  display: flex;
  justify-content: center;
  align-items: center;
}
.wave {
  gap: 14px;
  width: 100%;
  overflow: hidden;
  margin-bottom: 5px;
  .wave-bars { flex: 0 1 auto; gap: 4px; mask-image: linear-gradient(90deg, transparent, var(--text-primary)); }
  .wave-bars:nth-child(2) { order: 1; transform: scaleX(-1); }
  i { width: 3px; flex: none; border-radius: var(--radius-pill); background: var(--brand-primary); opacity: .65; }
}
.features {
  flex-wrap: wrap;
  font-size: 13px;
  color: var(--text-secondary);
  span + span::before { content: '·'; padding: 0 10px; }
}
.examples {
  gap: 10px;
  margin-top: 12px;
  flex-wrap: wrap;
  button {
    gap: 8px;
    background: var(--surface-glass-inset);
    border: 1px solid var(--border-readable);
    border-radius: var(--radius-md);
    padding: 10px 14px;
    cursor: pointer;
    color: var(--text-primary);
    font: 13px var(--font-family-sans);
    &:hover { background: var(--surface-reading-hover); border-color: var(--border-focus); }
    &:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 2px; }
  }
  .el-icon { font-size: 16px; color: var(--brand-on-surface); }
}
.turn, .composer { width: min(100%, 960px); margin-inline: auto; }
.turn { padding: 22px 0; font-size: 14px; line-height: 1.75; overflow-wrap: anywhere; }
.question {
  width: fit-content;
  max-width: 80%;
  margin-left: auto;
  padding: 10px 16px;
  white-space: pre-wrap;
  border-radius: var(--radius-lg) var(--radius-lg) var(--radius-sm) var(--radius-lg);
  background: var(--surface-reading-current);
  img { display: block; max-width: min(220px,100%); max-height: 160px; margin-bottom: 6px; }
}
.reply { display: flex; align-items: flex-start; gap: 12px; margin-top: 18px; }
.reply-body {
  min-width: 0;
  flex: 1;
  display: grid;
  gap: 8px;
  strong { line-height: 32px; }
  .text, pre { white-space: pre-wrap; }
  details { color: var(--text-secondary); font-size: 13px; }
  summary { cursor: pointer; }
  pre { font: 13px/1.65 var(--font-family-mono); margin-top: 6px; }
  .failed { color: var(--status-danger); }
}
.submit, .preferences-actions { margin-left: auto; justify-content: flex-end; }
.reply-footer, .reply-body small, .submit small { font-size: 12px; color: var(--text-secondary); }
.composer {
  width: min(960px, calc(100% - 40px));
  border: 1px solid var(--border-readable);
  padding: 12px 16px;
  margin-block: 10px 20px;
  border-radius: var(--radius-lg);
  background: var(--surface-glass-control);
  &:focus-within { border-color: var(--border-focus); }
  :deep(.el-textarea__inner) {
    background: transparent;
    box-shadow: none;
    padding: 4px;
    font-size: 15px;
    line-height: 1.65;
    color: var(--text-primary);
  }
}
.composer-actions { margin-top: 12px; }
.preferences p { margin: 10px 0 18px; font-size: 13px; line-height: 1.6; color: var(--text-secondary); }
@container (max-width: 700px) {
  .chat { flex-basis: 560px; }
  .chat-header { padding: 10px 14px; gap: 6px; }
  .messages { padding-inline: 14px; }
  .submit small, .modes .el-icon, .wave .wave-bars { display: none; }
  .workspace-tools, .chat-controls, .composer-actions { gap: 8px; }
  .composer { width: calc(100% - 20px); margin-bottom: 10px; padding: 10px; }
  .examples { gap: 6px; }
  .examples button { padding: 8px; }
}
@container (max-width: 400px) {
  .modes :deep(.liquid-glass-nav__items > button) { padding: 5px 6px; font-size: 12px; }
  .workspace-tools { justify-content: flex-end; }
  .modes { margin-right: auto; }
}
</style>
