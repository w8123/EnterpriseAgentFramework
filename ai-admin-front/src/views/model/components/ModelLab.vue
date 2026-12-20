<script setup lang="ts">
import { computed, ref, onMounted, watch } from 'vue'
import { UploadFilled } from '@element-plus/icons-vue'
import { getModelInstances } from '@/api/model'
import { modelRequest } from '@/api/request'
import type { ModelInstance, ModelType } from '@/types/model'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'
import { MODEL_TYPES, modelTypeLabel } from '../modelCenterUi'
import { LiquidGlassButton, LiquidGlassCard } from '@/components/common/liquid-glass'

const props = defineProps<{ initial: string }>()
const items = ref<ModelInstance[]>([])
const type = ref<ModelType>('LLM')
const selected = ref<string[]>([])
const mode = ref('chat')
const text = ref('')
const documents = ref('')
const voice = ref('')
const speed = ref(1)
const language = ref('')
const file = ref('')
const fileName = ref('')
const reading = ref(false)
const busy = ref(false)
const error = ref('')
const format = ref('mp3')
const alias = ref('')
const available = computed(() => items.value.filter((item) => item.modelType === type.value))
const targets = computed(() => available.value.filter((item) => selected.value.includes(item.id)))
const sdk = computed(
  () =>
    ({
      LLM: 'chat',
      OCR: 'ocr',
      TTS: 'synthesizeSpeech',
      ASR: 'transcribe',
      EMBEDDING: 'embed',
      RERANKER: 'rerank',
    })[type.value],
)
const accept = computed(() =>
  type.value === 'ASR'
    ? 'audio/wav,audio/mpeg,audio/mp4,audio/ogg,audio/webm,audio/flac'
    : 'image/png,image/webp,image/jpeg' +
      (type.value === 'OCR' && targets.value.every((t) => t.protocol === 'MEDIA_JSON')
        ? ',application/pdf'
        : ''),
)
const fileHint = computed(() =>
  type.value === 'ASR'
    ? 'WAV、MP3、M4A、OGG、WebM、FLAC'
    : 'PNG、JPG、WebP' + (accept.value.includes('pdf') ? '、PDF' : ''),
)
const canRun = computed(() => {
  if (!targets.value.length || reading.value) return false
  if (type.value === 'LLM' && mode.value === 'vision') return true
  if (['OCR', 'ASR'].includes(type.value)) return !!file.value
  if (['RERANKER', 'EMBEDDING'].includes(type.value)) {
    const count = documents.value.split('\\n').filter((line) => line.trim()).length
    if (count === 0 || count > 32) return false
  }
  return type.value === 'EMBEDDING' || !!text.value.trim()
})
const examples = {
  LLM: '请简明描述这张图片中的主要信息，并说明有哪些细节需要进一步核实。',
  TTS: '您好，您提交的材料已收到。审核完成后，我们会通过短信通知您。',
  RERANKER: '电子发票可以报销吗？',
  OCR: '',
  ASR: '',
  EMBEDDING: '',
}
function example() {
  text.value = examples[type.value]
  if (['RERANKER', 'EMBEDDING'].includes(type.value)) {
    documents.value =
      '电子发票可通过财务系统在线提交。\\n出差前请提交用车申请。\\n发票的抬头和税号须与公司信息一致。'
  }
}
type Result = { target: string; elapsed: number; body?: string; audio?: string; failure?: string }
const results = ref<Result[]>([])
let seq = 0
function reset() {
  seq++
  error.value = ''
  results.value = []
  file.value = ''
  fileName.value = ''
  reading.value = false
  busy.value = false
}
function selectType() {
  selected.value = available.value.slice(0, 1).map((t) => t.id)
  mode.value = 'chat'
  text.value = ''
  documents.value = ''
  reset()
}
watch(selected, reset)
onMounted(async () => {
  try {
    items.value = normalizeActiveModelInstances((await getModelInstances()).data)
    const first = items.value.find((i) => i.id === props.initial) || items.value[0]
    if (first) {
      type.value = first.modelType
      selected.value = [first.id]
    }
  } catch {
    error.value = '读取可用模型失败，请刷新页面。'
  }
})
function upload(event: Event) {
  const node = event.target as HTMLInputElement
  const f = node.files?.[0]
  reset()
  if (!f) return
  if (f.size > 8 * 1024 * 1024 || !accept.value.split(',').includes(f.type)) {
    error.value = '文件类型不匹配，或超过 8 MB。'
    node.value = ''
    return
  }
  fileName.value = f.name
  node.value = ''
  reading.value = true
  const request = seq
  const reader = new FileReader()
  reader.onload = () => {
    if (request === seq) file.value = String(reader.result)
  }
  reader.onerror = () => {
    if (request === seq) error.value = '未能读取文件'
  }
  reader.onloadend = () => {
    if (request === seq) reading.value = false
  }
  reader.readAsDataURL(f)
}
async function run() {
  if (busy.value || !canRun.value) return
  const id = ++seq
  busy.value = true
  error.value = ''
  results.value = []
  const operation = type.value === 'LLM' ? mode.value : type.value
  const messages = documents.value
    .split('\n')
    .map((s) => s.trim())
    .filter(Boolean)
  const input =
    type.value === 'TTS'
      ? { text: text.value, voice: voice.value || undefined, speed: speed.value, format: format.value }
      : file.value
        ? {
            data: file.value.split(',')[1],
            mimeType: file.value.slice(5, file.value.indexOf(';')),
            language: language.value || undefined,
          }
        : undefined
  const payload = {
    operation,
    input: type.value === 'LLM' ? undefined : input,
    query: text.value,
    documents: messages,
    images: file.value && type.value === 'LLM' ? [file.value] : undefined,
  }
  const responses = await Promise.all(
    targets.value.map(async (item) => {
      const start = performance.now()
      try {
        const { data } = await modelRequest.post(
          '/chat/probe',
          { ...payload, modelInstanceId: item.id },
          { timeout: 150000 },
        )
        const audio =
          data.mimeType && data.data ? 'data:' + data.mimeType + ';base64,' + data.data : undefined
        const body = audio
          ? undefined
          : data.content ||
            (data.text && !data.pages && !data.blocks && !data.segments
              ? data.text
              : JSON.stringify(data, null, 2))
        return { target: item.name, elapsed: Math.round(performance.now() - start), body, audio }
      } catch (e) {
        return {
          target: item.name,
          elapsed: Math.round(performance.now() - start),
          failure: e instanceof Error ? e.message : '调用失败',
        }
      }
    }),
  )
  if (id === seq) {
    results.value = responses
    busy.value = false
  }
}
</script>
<template>
  <section class="lab">
    <LiquidGlassCard class="inputs" source="wallpaper">
      <h2>调试输入</h2>
      <el-form label-position="top" :disabled="busy" @submit.prevent>
        <el-form-item label="服务类型">
          <el-select v-model="type" @change="selectType">
            <el-option v-for="key in MODEL_TYPES" :key="key" :label="modelTypeLabel(key)" :value="key" />
          </el-select>
        </el-form-item>
        <el-form-item label="选择实例 · 最多三个">
          <el-select v-model="selected" multiple filterable :multiple-limit="3" no-data-text="没有启用的实例">
            <el-option v-for="it in available" :key="it.id" :value="it.id" :label="it.name" />
          </el-select>
        </el-form-item>
        <el-radio-group v-if="type === 'LLM'" v-model="mode" @change="reset">
          <el-radio-button value="chat">图文对话</el-radio-button>
          <el-radio-button value="vision">验证看图</el-radio-button>
        </el-radio-group>
        <p v-if="mode === 'vision'">平台随机生成四位数字测试图，逐一校验模型的读图结果。</p>
        <el-form-item
          v-if="mode !== 'vision' && ['LLM', 'TTS', 'RERANKER'].includes(type)"
          :label="type === 'TTS' ? '朗读内容' : '输入文本'"
        >
          <el-input
            v-model="text"
            type="textarea"
            :rows="4"
            maxlength="8000"
            placeholder="输入本次测试的内容"
          />
        </el-form-item>
        <el-form-item v-if="['EMBEDDING', 'RERANKER'].includes(type)" label="候选文本 · 每行一条">
          <el-input v-model="documents" type="textarea" :rows="6" placeholder="每次最多 32 条" />
        </el-form-item>
        <el-form-item
          v-if="mode !== 'vision' && ['LLM', 'ASR', 'OCR'].includes(type)"
          :label="type === 'ASR' ? '录音文件' : '图片或受支持的文档'"
        >
          <label class="drop-target">
            <input
              :key="selected.join(',') + type"
              type="file"
              :disabled="busy"
              :accept="accept"
              @change="upload"
            />
            <el-icon :size="22"><UploadFilled /></el-icon>
            <strong>{{
              reading ? '读取中…' : fileName || (type === 'ASR' ? '选择录音' : '选择文件')
            }}</strong>
            <small>{{ fileHint }} · 最大 8 MiB</small>
          </label>
          <el-button v-if="file" link @click="reset">移除文件</el-button>
        </el-form-item>
        <el-form-item v-if="type === 'ASR'" label="识别语言"
          ><el-input v-model="language" placeholder="例如 zh，留空自动识别"
        /></el-form-item>
        <template v-if="type === 'TTS'">
          <el-form-item label="音色 ID"
            ><el-input v-model="voice" placeholder="留空使用默认音色"
          /></el-form-item>
          <el-form-item label="语速"
            ><el-slider v-model="speed" :min="0.25" :max="4" :step="0.05"
          /></el-form-item>
          <el-radio-group v-model="format"
            ><el-radio-button value="mp3">MP3</el-radio-button
            ><el-radio-button value="wav">WAV</el-radio-button></el-radio-group
          >
        </template>
      </el-form>
      <p class="notice">请使用脱敏样本。每个选中的实例都会收到输入，并可能产生费用。</p>
      <LiquidGlassButton type="primary" :loading="busy" :disabled="!canRun" @click="run">
        {{ targets.length > 1 ? '对比模型' : '运行测试' }}
      </LiquidGlassButton>
      <p v-if="error" role="alert">{{ error }}</p>
    </LiquidGlassCard>
    <section class="outputs" aria-live="polite">
      <img v-if="file.startsWith('data:image/')" :src="file" alt="本次识别样图" />
      <audio v-if="file.startsWith('data:audio/')" :src="file" controls />
      <LiquidGlassCard v-if="!results.length" class="preview" source="wallpaper">
        <div class="preview-head">
          <h2>测试结果</h2>
          <small>已选 {{ targets.length }} / 3</small>
        </div>
        <div v-for="item in targets" :key="item.id" class="pending">
          <div>
            <strong>{{ item.name }}</strong>
            <p>{{ item.providerAccountName || item.provider }} · {{ item.modelName }}</p>
          </div>
          <small>{{ busy ? '请求中…' : '等待测试' }}</small>
        </div>
        <p v-if="!targets.length">请选择已启用的实例。</p>
        <p v-else-if="busy">正在等待模型响应…</p>
        <p v-else-if="mode === 'vision'">校验通过后，模型中心会记录当前配置的图片理解能力。</p>
        <p v-else>最多选择三个同类实例，用相同输入对比响应内容和耗时。</p>
        <LiquidGlassButton
          v-if="!busy && mode !== 'vision' && !['OCR', 'ASR'].includes(type)"
          @click="example"
          >填入示例</LiquidGlassButton
        >
      </LiquidGlassCard>
      <div v-else class="results">
        <LiquidGlassCard v-for="result in results" :key="result.target" source="wallpaper" class="result">
          <h3>
            {{ result.target }} <small>{{ result.elapsed }} ms</small>
          </h3>
          <p v-if="result.failure" role="alert">{{ result.failure }}</p>
          <template v-else-if="result.audio"
            ><audio controls :src="result.audio" /><a :href="result.audio" :download="'speech.' + format"
              >下载音频</a
            ></template
          >
          <pre v-else>{{ result.body }}</pre>
        </LiquidGlassCard>
      </div>
      <details>
        <summary>在业务系统中使用 · Java SDK</summary>
        <p>在项目资源中授权此模型，业务 SDK 使用项目别名。后台服务使用项目签名调用，不能将凭据传入浏览器。</p>
        <el-input v-model="alias" placeholder="输入项目已授权别名" maxlength="64" />
        <pre v-if="/^[a-z][a-z0-9_-]*$/.test(alias)">
reachAi.{{ sdk }}("{{ alias }}", {{
            type === 'TTS'
              ? 'text, voice'
              : type === 'LLM'
                ? 'messages'
                : type === 'RERANKER'
                  ? 'query, documents, 5'
                  : type === 'EMBEDDING'
                    ? 'texts'
                    : 'fileRef'
          }});</pre
        >
      </details>
    </section>
  </section>
</template>
<style scoped>
.preview,
details {
  background: var(--surface-glass-frost);
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-lg);
  padding: 22px;
}
.preview-head,
.pending {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  overflow-wrap: anywhere;
}
.preview-head h2,
.pending p {
  margin: 0;
}
.pending {
  padding: 16px;
  margin: 16px 0;
  border: 1px solid var(--el-border-color-light);
  border-radius: 12px;
  font-size: 14px;
}
.pending small {
  flex-shrink: 0;
}
.preview > p,
.notice {
  margin: 12px 0;
}
.inputs :deep(.el-radio-group) {
  margin-bottom: 14px;
}
.drop-target {
  position: relative;
  width: 100%;
  display: grid;
  justify-items: center;
  gap: 6px;
  border: 1px dashed var(--el-border-color);
  border-radius: 12px;
  padding: 16px 10px;
  color: var(--el-color-primary);
  line-height: 1.4;
  overflow-wrap: anywhere;
}
.drop-target:hover,
.drop-target:focus-within {
  border-color: var(--el-color-primary);
  background: color-mix(in srgb, var(--el-color-primary) 5%, transparent);
}
.drop-target input {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  cursor: pointer;
  opacity: 0;
}
.drop-target small {
  font-size: 12px;
}

.lab {
  display: grid;
  grid-template-columns: minmax(280px, 340px) minmax(0, 1fr);
  gap: 20px;
  flex: 1;
  min-height: 0;
  overflow: auto;
  align-items: start;
}
.inputs,
.result,
details {
  padding: 20px;
  min-width: 0;
}
h2,
h3 {
  font-size: 16px;
  margin: 0 0 18px;
  color: var(--text-primary);
}
p,
small {
  font-size: 13px;
  color: var(--text-secondary);
  line-height: 1.65;
}
[role='alert'] {
  color: var(--el-color-danger);
}
img,
audio,
input {
  max-width: 100%;
  max-height: 340px;
}
.outputs {
  display: grid;
  gap: 16px;
  min-width: 0;
}
.results {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 280px), 1fr));
  gap: 12px;
}
pre {
  font: 14px/1.65 var(--font-mono, monospace);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  max-height: 50vh;
  overflow: auto;
}
summary {
  cursor: pointer;
  font-weight: 600;
}
details {
  border-top: 1px solid var(--border-glass-edge);
}
@media (max-width: 820px) {
  .lab {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
