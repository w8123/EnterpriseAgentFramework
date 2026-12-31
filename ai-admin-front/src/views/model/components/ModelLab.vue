<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import {
  ChatDotRound, CircleCheck, Close, Coin, Document, Headset, Loading, Microphone,
  Plus, Position, Refresh, Sort, Tickets, VideoPlay,
} from '@element-plus/icons-vue'
import { modelRequest } from '@/api/request'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'
import type { ModelInstance, ModelType } from '@/types/model'
import { canUse, checks, featureDetail, featureLabels, speechFormats } from '@/utils/modelCapabilities'
import { MODEL_TYPES, modelTypeLabel, probeOperation, verificationDisabled } from '../modelCenterUi'
import { checkDescriptions, examples, requestError, sampleTypes, timeLabel, usageLabel,
  type RunRecord, type Sample, type ProbeResponse } from '../playground'
import PlaygroundResult from './PlaygroundResult.vue'
import PlaygroundSample from './PlaygroundSample.vue'
import PlaygroundTarget from './PlaygroundTarget.vue'

const props = defineProps<{ type: ModelType, targets: ModelInstance[], available: number, verify: boolean, locked: boolean }>()
const emit = defineEmits<{
  type: [value: ModelType], pick: [index: number], remove: [index: number], record: [record: RunRecord],
}>()
const busy = defineModel<boolean>('busy', { required: true })
const reading = ref(false)
const pending = ref(0)
watch([reading, pending], () => { busy.value = reading.value || !!pending.value }, { flush: 'sync' })
const icons = { LLM: ChatDotRound, EMBEDDING: Coin, RERANKER: Sort, OCR: Document, ASR: Microphone, TTS: Headset }
const feature = ref('vision')
const comparing = computed(() => props.targets.length > 1)
const types = computed(() => sampleTypes(props.type, props.targets))
const formats = computed(() => speechFormats(props.targets))
const adjustable = computed(() => props.targets.every(item => item.speechOptions?.adjustableSpeed !== false))
const defaultVoice = computed(() => props.targets.length === 1 ? props.targets[0].speechOptions?.defaultVoice : '')
const vision = computed(() => props.targets.every(item => canUse(item, 'vision')))
const fileRequired = computed(() => ['OCR', 'ASR'].includes(props.type))
const documentsRequired = computed(() => ['EMBEDDING', 'RERANKER'].includes(props.type))
const operation = computed(() => props.verify ? probeOperation(feature.value)
  : props.type === 'LLM' ? 'chat' : props.type)
const disabled = computed(() => props.verify && props.targets.some(item => verificationDisabled(item, feature.value)))

type Outcome = { cancelled?: boolean, elapsed?: number, body?: ProbeResponse, failure?: string, audio?: string }
function createDraft() {
  return {
    text: '', documents: '', voice: '', speed: 1, format: 'mp3' as 'wav' | 'mp3', language: '',
    sample: undefined as Sample | undefined,
    results: {} as Record<string, Outcome>,
  }
}
const drafts = reactive(new Map<string, ReturnType<typeof createDraft>>())
const draft = computed(() => {
  const key = props.verify ? 'verify' : props.type
  if (!drafts.has(key)) drafts.set(key, createDraft())
  return drafts.get(key)!
})
const lines = computed(() => draft.value.documents.split(/\r?\n/).map(s => s.trim()).filter(Boolean))
const results = computed(() => draft.value.results)
const fileHint = computed(() => props.type === 'ASR' ? 'WAV、MP3、M4A、OGG、WebM、FLAC'
  : 'PNG、JPG、WebP' + (types.value.includes('application/pdf') ? '、PDF' : ''))
const notice = computed(() => {
  if (!props.targets.length) return '请选择模型实例'
  if (props.verify) return disabled.value ? '所选模型已禁用该能力，请调整选择。' : ''
  if (props.type === 'TTS' && !formats.value.length) return '所选模型没有共同音频格式，请分开测试。'
  if (draft.value.sample && (!types.value.includes(draft.value.sample.type) || (props.type === 'LLM' && !vision.value))) {
    return '部分模型不支持当前附件，请移除附件或更换模型。'
  }
  if (fileRequired.value && !draft.value.sample) return '请添加' + (props.type === 'ASR' ? '录音' : '识别样本')
  if (documentsRequired.value && (lines.value.length > 32 || !lines.value.length)) return '请提供 1 至 32 条候选文本'
  if (documentsRequired.value && lines.value.some(s => s.length > 8000)) return '每条文本最多 8000 字符'
  if (['LLM', 'TTS', 'RERANKER'].includes(props.type) && !draft.value.text.trim()) return '请输入测试内容'
  return ''
})
watch(formats, values => {
  if (props.type === 'TTS' && values.length && !values.includes(draft.value.format)) draft.value.format = values[0]
}, { immediate: true })
// The response belongs to a particular input. Switching tabs retains each draft separately.
watch(draft, (value, _, onCleanup) => {
  const unwatch = watch(() => [value.text, value.documents, value.sample, value.voice, value.speed, value.format, value.language],
    () => { value.results = {} }, { flush: 'sync' })
  onCleanup(unwatch)
}, { immediate: true })
watch(feature, () => { draft.value.results = {} })
watch(() => [props.type, props.targets] as const, ([type, current], [previousType, previous]) => {
  if (type !== previousType) return
  for (const target of previous) {
    if (current.some(item => item.id === target.id)) continue
    for (const item of drafts.values()) delete item.results[target.id]
  }
})

function fillExample() {
  const value = draft.value
  if (props.type === 'LLM') value.text = value.sample ? '概括图片中的主要信息，指出需要进一步核实的细节。' : examples[0].prompt
  if (props.type === 'TTS') value.text = '您好，您提交的材料已收到。审核完成后，我们会通过短信通知您。'
  if (props.type === 'RERANKER') value.text = '电子发票可以报销吗？'
  if (documentsRequired.value) value.documents = '电子发票可通过财务系统在线提交。\n出差前请提交用车申请。\n发票的抬头和税号须与公司信息一致。'
}

function payload() {
  const { text, sample, voice, speed, format, language } = draft.value
  const op = operation.value
  if (props.verify) return { operation: op }
  if (props.type === 'LLM') return { operation: op, query: text, images: sample ? [sample.url] : undefined }
  if (documentsRequired.value) return { operation: op, query: props.type === 'RERANKER' ? text : undefined, documents: lines.value }
  if (props.type === 'TTS') return { operation: op, input: {
    text, voice: voice.trim() || undefined, speed: adjustable.value ? speed : undefined, format,
  } }
  return { operation: op, input: { data: sample?.url.split(',')[1], mimeType: sample?.type,
    language: props.type === 'ASR' ? language.trim() || undefined : undefined } }
}

let controller = new AbortController()
function stopWaiting() {
  if (!pending.value) return
  controller.abort()
  controller = new AbortController()
  for (const [id, result] of Object.entries(results.value)) {
    if (result.elapsed == null) results.value[id] = { cancelled: true }
  }
  pending.value = 0
}
onBeforeUnmount(() => controller.abort())
async function run(only?: ModelInstance) {
  if (props.locked || reading.value || notice.value) return
  if (only ? !results.value[only.id]?.failure : busy.value || pending.value) return
  const targets = only ? props.targets.filter(model => model.id === only.id) : props.targets
  const { signal } = controller
  const params = payload()
  const action = props.verify ? '验证' + featureLabels[feature.value] : modelTypeLabel(props.type)
  const settings = props.verify ? '合成样本' : props.type === 'TTS'
    ? [draft.value.format.toUpperCase(), draft.value.voice || '默认音色', adjustable.value ? draft.value.speed + ' 倍速' : '默认语速'].join(' · ')
    : documentsRequired.value ? lines.value.length + ' 条候选文本' : draft.value.sample?.type || '文本输入'
  const result = results.value
  pending.value += targets.length
  for (const item of targets) result[item.id] = {}
  await Promise.all(targets.map(async item => {
    const start = performance.now()
    const output: Outcome = {}
    try {
      const { data } = await modelRequest.post<ProbeResponse>('/chat/probe',
        { ...params, modelInstanceId: item.id }, { timeout: 150000, signal, errorFeedback: 'local' })
      if (!data || typeof data !== 'object') throw new Error('服务未返回有效结果。')
      if (data.data && ['audio/wav', 'audio/mpeg'].includes(data.mimeType || '')) {
        output.audio = 'data:' + data.mimeType + ';base64,' + data.data
      } else output.body = data
    } catch (e) {
      output.failure = requestError(e)
    } finally {
      if (!signal.aborted) {
        output.elapsed = Math.round(performance.now() - start)
        result[item.id] = output
        emit('record', { model: item.name, action, settings, elapsed: output.elapsed,
          usage: output.body?.usage, error: output.failure })
        pending.value--
      }
    }
  }))
}

function keydown(e: KeyboardEvent) {
  if (!e.isComposing && (e.ctrlKey || e.metaKey) && e.key === 'Enter') {
    e.preventDefault()
    if (!busy.value && !notice.value) void run()
  }
}
</script>

<template>
  <section class="lab" :aria-label="verify ? '能力验证' : '模型对比'">
    <div class="lab-tools">
      <LiquidGlassSelect v-if="!verify" class="kind" source="wallpaper" :model-value="type" :disabled="busy || locked"
        placeholder="服务类型" aria-label="服务类型" @change="emit('type', $event)">
        <el-option v-for="key in MODEL_TYPES" :key="key" :label="modelTypeLabel(key)" :value="key" />
      </LiquidGlassSelect>
      <strong v-else>选择验证项目</strong>
      <span>{{ targets.length }} / 3 个实例</span>
      <LiquidGlassButton v-if="targets.length < 3" link type="primary" source="wallpaper" :icon="Plus"
        :disabled="busy || locked || available <= targets.length" @click="emit('pick', targets.length)">
        {{ targets.length ? '添加模型' : '选择模型' }}
      </LiquidGlassButton>
    </div>
    <div v-if="verify" class="checks" role="group" aria-label="验证项目">
      <button v-for="key in checks" :key="key" type="button" :aria-pressed="key === feature"
        :disabled="busy || locked" @click="feature = key">{{ featureLabels[key] }}</button>
    </div>
    <div v-if="targets.length" class="columns" :style="{ '--count': targets.length }">
      <LiquidGlassCard v-for="(item, i) in targets" :key="item.id" class="column" source="wallpaper"
        :aria-label="item.name + ' 测试结果'">
        <div class="column-head">
          <PlaygroundTarget :item="item" :disabled="busy || locked" @pick="emit('pick', i)" />
          <LiquidGlassButton v-if="comparing" link :icon="Close" :aria-label="'移除 ' + item.name"
            :disabled="busy || locked" @click="emit('remove', i)" />
        </div>
        <div v-if="!results[item.id]" class="standby">
          <el-icon aria-hidden="true"><component :is="verify ? CircleCheck : icons[type]" /></el-icon>
          <strong>{{ verify ? featureLabels[feature] : comparing ? '等待对比' : '准备测试' + modelTypeLabel(type) }}</strong>
          <span v-if="verify">{{ featureDetail(item, feature) }}</span>
          <span v-else-if="comparing">{{ item.modelName }}</span>
          <span v-else-if="available > 1">可单独测试，也可以添加同类模型一起对比。</span>
          <LiquidGlassButton v-if="!verify && !comparing && available > 1" link type="primary" :icon="Plus"
            :disabled="busy || locked" @click="emit('pick', 1)">添加对比模型</LiquidGlassButton>
        </div>
        <div v-else-if="results[item.id].cancelled" class="standby" role="status">
          <strong>已停止等待</strong>
          <span>厂商可能仍在处理本次请求并计费。</span>
        </div>
        <div v-else-if="results[item.id].elapsed === undefined" class="standby" role="status">
          <el-icon class="is-loading"><Loading /></el-icon>正在等待响应…
        </div>
        <template v-else>
          <div class="response-meta">
            <span :class="results[item.id].failure ? 'failed' : 'passed'">
              {{ results[item.id].failure ? '未成功' : verify ? '验证通过' : '已完成' }}
            </span>
            <span>{{ timeLabel(results[item.id].elapsed!) }}</span>
            <span>{{ usageLabel(results[item.id].body?.usage) }}</span>
          </div>
          <div class="result" tabindex="0" aria-live="polite">
            <div v-if="results[item.id].failure" class="failure">
              <p role="alert">{{ results[item.id].failure }}</p>
              <LiquidGlassButton link type="primary" :icon="Refresh" :disabled="locked" @click="run(item)">重试此模型</LiquidGlassButton>
            </div>
            <div v-else-if="verify" class="verified">
              <el-icon><CircleCheck /></el-icon>
              <strong>{{ featureLabels[feature] }}验证通过</strong>
              <details v-if="results[item.id].body">
                <summary>原始响应</summary>
                <pre>{{ JSON.stringify(results[item.id].body, null, 2) }}</pre>
              </details>
              <span v-if="item.capabilityMode === 'DYNAMIC'">动态路由仅代表本次结果。</span>
            </div>
            <template v-else-if="results[item.id].audio">
              <audio controls :src="results[item.id].audio" />
              <a :href="results[item.id].audio" :download="item.name + '.' + draft.format">下载音频</a>
            </template>
            <PlaygroundResult v-else-if="results[item.id].body" :body="results[item.id].body!" :documents="lines" />
          </div>
        </template>
      </LiquidGlassCard>
    </div>
    <LiquidGlassCard v-else class="standby" source="wallpaper">
      <strong>{{ available ? '请选择要测试的模型' : '没有已启用的' + modelTypeLabel(type) }}</strong>
      <LiquidGlassButton v-if="available" :icon="Plus" @click="emit('pick', 0)">选择模型实例</LiquidGlassButton>
      <span v-else>请在模型中心检查实例状态和权限。</span>
    </LiquidGlassCard>

    <LiquidGlassCard v-if="targets.length" source="wallpaper" class="sample-panel" @keydown="keydown">
      <div v-if="verify" class="description">
        <strong>{{ featureLabels[feature] }}</strong>
        {{ checkDescriptions[feature] }}使用合成样本，结果计入验证记录。不会执行真实工具。
      </div>
      <template v-else>
        <div v-if="!fileRequired" class="text-inputs">
          <el-input v-if="type !== 'EMBEDDING'" v-model="draft.text" type="textarea" resize="none" :rows="2" maxlength="8000"
            :disabled="busy" :placeholder="type === 'TTS' ? '输入朗读内容' : type === 'RERANKER' ? '输入查询问题' : '输入测试内容，各模型将收到相同的消息…'"
            aria-label="测试内容" />
          <el-input v-if="documentsRequired" v-model="draft.documents" type="textarea" resize="none" :rows="3"
            :disabled="busy" placeholder="候选文本，每行一条，最多 32 条" aria-label="候选文本" />
        </div>
        <div class="sample-tools">
          <PlaygroundSample v-if="fileRequired || (type === 'LLM' && (vision || draft.sample))" :key="type"
            v-model="draft.sample" v-model:reading="reading" :disabled="busy" :accept="types"
            :label="type === 'ASR' ? '选择录音' : type === 'OCR' ? '选择文件' : '添加图片'" />
          <small v-if="fileRequired || (type === 'LLM' && vision)">{{ fileHint }} · 最大 8 MiB</small>
          <small v-if="type === 'LLM' && !vision">部分模型不支持图片输入</small>
          <LiquidGlassInput v-if="type === 'ASR'" v-model="draft.language" class="voice" aria-label="识别语言"
            :disabled="busy" placeholder="自动识别语言，可填 zh" />
          <template v-if="type === 'TTS'">
            <LiquidGlassInput v-model="draft.voice" class="voice" :disabled="busy" aria-label="音色 ID"
              :placeholder="defaultVoice ? '默认音色 ' + defaultVoice : '音色 ID，留空使用默认'" />
            <label v-if="adjustable">语速
              <el-input-number v-model="draft.speed" :disabled="busy" aria-label="语速" :min="0.25" :max="4" :step="0.05" size="small" />
            </label>
            <span v-else>默认语速</span>
            <el-radio-group v-if="formats.length > 1" v-model="draft.format" :disabled="busy" aria-label="音频格式" size="small">
              <el-radio-button v-for="fmt in formats" :key="fmt" :value="fmt">{{ fmt.toUpperCase() }}</el-radio-button>
            </el-radio-group>
            <span v-else-if="formats.length">{{ formats[0].toUpperCase() }}</span>
          </template>
          <LiquidGlassButton v-if="!fileRequired && !draft.text && !draft.documents" link :icon="Tickets" :disabled="busy" @click="fillExample">填入示例</LiquidGlassButton>
        </div>
      </template>
      <div class="run-bar">
        <div>
          <p v-if="pending" class="hint" role="status">还有 {{ pending }} 项等待响应</p>
          <p v-else-if="notice" class="hint">{{ notice }}</p>
          <small>{{ verify ? '' : '请使用脱敏样本。' }}将向 {{ targets.length }} 个实例发送请求，可能产生费用。</small>
        </div>
        <LiquidGlassButton v-if="pending" @click="stopWaiting">停止等待</LiquidGlassButton>
        <LiquidGlassButton v-else type="primary" :icon="verify ? VideoPlay : Position"
          :disabled="busy || locked || !!notice" @click="run()">
          {{ verify ? '开始验证' : comparing ? '对比模型' : '运行测试' }}
        </LiquidGlassButton>
      </div>
    </LiquidGlassCard>
  </section>
</template>

<style scoped lang="scss">
.lab {
  min-height: 0;
  flex: 1 0 445px;
  display: flex;
  flex-direction: column;
  gap: var(--layout-section-gap);
}
.lab-tools, .column-head, .sample-tools, .run-bar, .response-meta, .checks {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  min-width: 0;
}
.lab-tools {
  font-size: 13px;
  color: var(--text-on-wallpaper-secondary);
  .kind { width: 166px; }
  strong { font-size: 15px; color: var(--text-on-wallpaper); }
  span { margin-left: auto; }
}
.checks {
  gap: 8px;
  button {
    flex: 1 0 auto;
    min-height: 36px;
    padding: 6px 10px;
    font: 13px var(--font-family-sans);
    color: var(--text-on-wallpaper);
    border: 1px solid var(--border-readable);
    background: var(--surface-glass-inset);
    border-radius: var(--radius-md);
    cursor: pointer;
    &:hover:not(:disabled) { background: var(--surface-reading-hover); }
    &[aria-pressed='true'] { background: var(--surface-glass-selected); border-color: var(--border-focus); font-weight: 650; }
    &:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 2px; }
  }
}
.columns {
  display: grid;
  flex: 1;
  min-height: 185px;
  grid-template-columns: repeat(var(--count), minmax(0,1fr));
  grid-template-rows: minmax(0,1fr);
  gap: var(--layout-section-gap);
}
.column {
  display: flex;
  flex-direction: column;
  min-height: 0;
  padding: 0;
  overflow: hidden;
}
.column-head {
  justify-content: space-between;
  flex-wrap: nowrap;
  padding: 12px 16px 12px 10px;
  border-bottom: 1px solid var(--border-divider);
}
.standby, .verified {
  flex: 1;
  display: flex;
  flex-direction: column;
  justify-content: center;
  text-align: center;
  align-items: center;
  color: var(--text-secondary);
  gap: 8px;
  padding: 12px;
  font-size: 13px;
  overflow-wrap: anywhere;
  line-height: 1.55;
  > .el-icon { font-size: 26px; color: var(--brand-on-surface); margin-bottom: 4px; }
  strong { color: var(--text-primary); font-size: 15px; }
}
.standby { overflow: auto; justify-content: safe center; }
.verified {
  min-height: 100%;
  details { max-width: 100%; }
  summary { cursor: pointer; }
  pre { white-space: pre-wrap; text-align: left; font: 12px/1.6 var(--font-family-mono); }
}
.verified .el-icon, .passed { color: var(--status-success); }
.response-meta {
  padding: 10px 20px;
  line-height: 1.5;
  color: var(--text-secondary);
  font-size: 12px;
  gap: 4px 12px;
  font-variant-numeric: tabular-nums;
  background: var(--surface-reading-stripe);
}
.failed, .failure p { color: var(--status-danger); }
.failure p { margin-bottom: 12px; overflow-wrap: anywhere; }
.result {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 16px 20px;
  font-size: 14px;
  line-height: 1.65;
  &:focus-visible { outline: 2px solid var(--border-focus); outline-offset: -3px; }
  audio { display: block; max-width: 100%; margin-bottom: 12px; }
  a { color: var(--brand-on-surface); }
}
.sample-panel {
  display: grid;
  gap: 10px;
  padding: 14px 20px;
  color: var(--text-secondary);
  font-size: 13px;
  small { font-size: 12px; line-height: 1.6; }
}
.text-inputs { display: flex; gap: 12px; min-width: 0; }
.sample-tools {
  gap: 8px 14px;
  .voice { width: min(210px, 100%); }
  label { display: flex; align-items: center; gap: 8px; }
}
.description {
  line-height: 1.75;
  strong { font-size: 14px; margin-right: 12px; color: var(--text-primary); }
}
.run-bar {
  justify-content: space-between;
  border-top: 1px solid var(--border-divider);
  padding-top: 10px;
  > div:first-child { flex: 1; min-width: 140px; }
}
.hint { font-size: 12px; font-weight: 600; color: var(--text-primary); }
@container (max-width: 760px) {
  .lab { flex: 1 0 auto; }
  .columns { display: flex; flex-direction: column; flex: 1 0 auto; }
  .column { flex: 1 0 210px; max-height: 480px; }
  .text-inputs { flex-direction: column; }
  .sample-panel { padding: 14px; }
  .lab-tools .kind { width: 140px; }
  .lab-tools span { margin-left: 0; }
  .checks button { flex-basis: 20%; }
}
@container (max-width: 460px) {
  .checks button { flex-basis: 42%; }
  .run-bar > div:first-child { flex-basis: 100%; }
}
</style>
