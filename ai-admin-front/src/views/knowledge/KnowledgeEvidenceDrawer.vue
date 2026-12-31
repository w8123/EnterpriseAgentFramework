<template>
  <AppDrawer :model-value="true" :title="target.fileName || '查看段落'" size="min(980px, 96vw)"
    :close-on-click-modal="!dirty && !saving" :close-on-press-escape="!saving" @update:model-value="close">
    <el-skeleton v-if="loading" :rows="6" animated />
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon>
      <el-button v-if="!dirty" link @click="load">重新读取</el-button>
    </el-alert>
    <template v-if="!loading && current">
      <div class="source-bar">
        <el-select v-model="selected" :disabled="dirty || saving" filterable aria-label="定位段落" style="max-width: 390px">
          <el-option v-for="item in chunks" :key="item.id" :value="item.id" :label="caption(item)" />
        </el-select>
        <StatusTag :label="current.enabled ? '可检索' : '已停用'" :tone="current.enabled ? 'success' : 'warning'" />
        <span>{{ formatDocumentSourceLocator(current.sourceLocatorJson) || '原件未提供页码' }}</span>
        <span>累计命中 {{ current.hitCount ?? 0 }} 次</span>
      </div>
      <p v-if="target.query" class="question">验证问题　{{ target.query }}</p>
      <el-alert v-if="stale" type="warning" :closable="false" title="段落已在检索后更新。请以当前生效内容为准，核对后重新验证。" />
      <p v-if="current.sectionPath" class="section">{{ current.sectionPath }}</p>
      <div class="pair">
        <section>
          <h3>{{ original ? '原件解析文本' : '当前入库文本' }}</h3>
          <p class="note">{{ original ? '按导入任务重新读取，保留抽取时的文字。' : '未取得匹配的解析预览。以下为库中已保存的版本。' }}</p>
          <div class="excerpt">{{ original || current.content }}</div>
          <template v-if="original && original !== current.content">
            <h3>当前入库文本</h3>
            <div class="excerpt">{{ current.content }}</div>
          </template>
        </section>
        <section>
          <h3>{{ canWrite ? '修订检索内容' : '检索内容' }}</h3>
          <p class="note">修改仅作用于此段落，原件不变。正文和向量一起生效。</p>
          <el-input v-model="title" :disabled="!canWrite || saving" aria-label="段落标题" placeholder="段落标题（选填）" />
          <el-input v-model="content" :disabled="!canWrite || saving" type="textarea" :autosize="{ minRows: 7, maxRows: 16 }"
            aria-label="段落正文" />
          <div class="inline-field">
            <el-switch v-model="enabled" :disabled="!canWrite || saving" active-text="允许检索" />
            <span>{{ content.length }} 字</span>
          </div>
          <div v-if="hasGap(content, current.elementType)" class="suggestion">
            检测到汉字间空格。请核对专名和分隔符。
            <el-button v-if="canWrite" link type="primary" :disabled="saving" @click="content = joinHanGaps(content)">合并断词</el-button>
          </div>
          <div v-if="dirty" class="inline-field">
            <strong>修改尚未保存</strong><el-button link :disabled="saving" @click="reset">撤销修改</el-button>
          </div>
        </section>
      </div>
    </template>
    <el-empty v-if="!loading && !error && !current" description="该文件没有可查看的段落" />
    <template #footer>
      <div class="footer">
        <LiquidGlassButton :disabled="dirty || saving || reembedding" @click="openFile">文件详情</LiquidGlassButton>
        <LiquidGlassButton v-if="canWrite && current && !dirty" :loading="reembedding" :disabled="saving" @click="handleReembed">
          重建向量
        </LiquidGlassButton>
        <LiquidGlassButton @click="close" :disabled="saving || reembedding">关闭</LiquidGlassButton>
        <LiquidGlassButton v-if="canWrite && dirty" type="primary" :loading="saving" :disabled="reembedding || !content.trim()" @click="save(false)">保存修订</LiquidGlassButton>
        <LiquidGlassButton v-if="target.query && current && !stale" type="primary" :disabled="saving || reembedding || !content.trim()" @click="save(true)">
          {{ dirty ? '保存并复测' : '重新验证' }}
        </LiquidGlassButton>
      </div>
    </template>
  </AppDrawer>
</template>

<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessageBox, ElMessage } from 'element-plus'
import AppDrawer from '@/components/common/AppDrawer.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { getFileChunks, getKbFiles, reembedChunk, updateChunk } from '@/api/knowledge'
import { getDocumentImportJob } from '@/api/import'
import { formatDocumentSourceLocator } from '@/utils/documentImport'
import type { ChunkDetail } from '@/types/knowledge'
import type { ChunkItem } from '@/types/import'
import { joinHanGaps, hasGap, type EvidenceTarget } from './knowledgeQuality'

const props = defineProps<{ target: EvidenceTarget; kbCode: string; canWrite: boolean }>()
const emit = defineEmits<{ close: []; changed: []; verify: [query: string, run: boolean] }>()
const router = useRouter()
const loading = ref(false)
const saving = ref(false)
const reembedding = ref(false)
const error = ref('')
const chunks = ref<ChunkDetail[]>([])
const parsed = ref<ChunkItem[]>([])
const selected = ref<number>()
const current = computed(() => chunks.value.find(row => row.id === selected.value))
const title = ref('')
const content = ref('')
const enabled = ref(true)
const revised = ref(false)
const stale = computed(() => !revised.value && current.value && props.target.chunkId === current.value.id && !!props.target.vectorId &&
  props.target.vectorId !== current.value.vectorId)
const dirty = computed(() => !!current.value && (title.value !== (current.value.title || '') ||
  content.value !== current.value.content || enabled.value !== !!current.value.enabled))
const original = computed(() => {
  const row = current.value
  if (!row || parsed.value.length !== chunks.value.length) return ''
  const match = parsed.value.find(item => item.index === row.chunkIndex)
  return match && (match.sectionPath || '') === (row.sectionPath || '') && (match.sourceLocatorJson || '') === (row.sourceLocatorJson || '')
    ? match.content : ''
})
defineExpose({ dirty })
let generation = 0
function caption(item: ChunkDetail) {
  return '第 ' + (item.chunkIndex + 1) + ' 段 · ' + (item.title || item.content).slice(0, 32)
}
function reset() {
  title.value = current.value?.title || ''
  content.value = current.value?.content || ''
  enabled.value = !!current.value?.enabled
}
watch(selected, reset, { flush: 'sync' })
async function load() {
  const id = ++generation
  loading.value = true
  error.value = ''
  const target = props.target
  try {
    const { data } = await getFileChunks(target.fileId)
    if (id !== generation) return
    chunks.value = data.filter(row => row.fileId === target.fileId)
    selected.value = target.chunkId ?? chunks.value[0]?.id
    if (target.chunkId && !current.value) error.value = '原段落已被替换或移除，请返回重新检索。'
    reset()
  } catch {
    if (id === generation) error.value = '无法读取段落。请确认文件存在且有读取权限。'
  } finally {
    if (id === generation) loading.value = false
  }
  if (id !== generation || !current.value) return
  try {
    const jobId = target.importJobId ?? (await getKbFiles(props.kbCode)).data.find(f => f.fileId === target.fileId)?.importJobId
    if (!jobId || id !== generation) return
    const { data } = await getDocumentImportJob(jobId, true)
    if (id === generation && data.fileId === target.fileId && data.knowledgeBaseCode === props.kbCode) parsed.value = data.preview?.chunks || []
  } catch { /* The original parse artifact may have expired. Keep the indexed text explicitly labelled. */ }
}
async function close() {
  if (saving.value || reembedding.value) return
  if (dirty.value) {
    try { await ElMessageBox.confirm('未保存的段落修改将丢失。', '放弃修订', { confirmButtonText: '放弃修订', cancelButtonText: '继续编辑' }) }
    catch { return }
  }
  emit('close')
}
function openFile() {
  void router.push('/knowledge/' + encodeURIComponent(props.kbCode) + '/file/' + encodeURIComponent(props.target.fileId))
}
async function handleReembed() {
  const row = current.value
  if (!row || !props.canWrite || dirty.value || saving.value || reembedding.value) return
  const id = generation
  reembedding.value = true
  error.value = ''
  try {
    await reembedChunk(row.fileId, row.id)
    if (id !== generation) return
    const { data } = await getFileChunks(row.fileId)
    if (id !== generation) return
    if (Array.isArray(data)) {
      chunks.value = data.filter(item => item.fileId === row.fileId)
      reset()
    }
    revised.value = true
    emit('changed')
    ElMessage.success('段落向量已重建')
  } catch {
    if (id === generation) error.value = '重建向量失败，请检查模型与向量库状态后重试。'
  } finally {
    if (id === generation) reembedding.value = false
  }
}
async function save(retest: boolean) {
  const row = current.value
  if (!row || saving.value || !content.value.trim()) return
  if (dirty.value) {
    if (!props.canWrite) return
    const id = generation
    saving.value = true
    error.value = ''
    try {
      const { data } = await updateChunk(row.fileId, row.id, {
        title: title.value, content: content.value, enabled: enabled.value ? 1 : 0,
        expectedVectorId: row.vectorId ?? '', expectedTitle: row.title || '', expectedEnabled: row.enabled,
      })
      if (id !== generation) return
      if (data?.id !== row.id || data.fileId !== row.fileId) throw new Error()
      chunks.value = chunks.value.map(item => item.id === row.id ? data : item)
      reset()
      revised.value = true
      emit('changed')
      ElMessage.success('段落已保存')
    } catch {
      if (id === generation) error.value = '未能确认保存成功，修订已保留。请检查模型服务，若版本冲突请复制修订后重新打开。'
      return
    } finally { saving.value = false }
  }
  if (retest && props.target.query) emit('verify', props.target.query, true)
}
onMounted(load)
onBeforeUnmount(() => { generation++ })
</script>

<style scoped lang="scss">
.source-bar, .inline-field, .footer { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; }
.footer { justify-content: flex-end; }
.source-bar, .inline-field, .note, .section { font-size: 13px; color: var(--text-secondary); }
.pair { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 24px; margin: 20px 0; }
.pair section { min-width: 0; }
.pair h3 { font-size: 16px; margin: 0; }
.note { margin: 6px 0 12px; line-height: 1.6; }
.inline-field { justify-content: space-between; margin-top: 10px; }
.excerpt, .question { padding: 14px 16px; background: var(--surface-hover); white-space: pre-wrap; overflow-wrap: anywhere; line-height: 1.9; border-radius: 10px; }
.excerpt { margin-bottom: 20px; }
.question { color: var(--text-link); }
.el-textarea { margin-top: 10px; }
.suggestion { margin-top: 8px; font-size: 13px; color: var(--status-warning); }
@media (max-width: 760px) { .pair { grid-template-columns: minmax(0, 1fr); } }
</style>
