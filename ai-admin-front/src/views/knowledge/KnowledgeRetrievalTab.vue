<template>
  <div class="verification">
    <LiquidGlassCard source="wallpaper" class="test-panel">
      <div class="test-heading">
        <h2>验证一个问题</h2>
        <el-button link type="primary" @click="openSuite">验证题集 · {{ cases.length }}</el-button>
      </div>
      <el-input v-model="query" aria-label="验证问题" type="textarea" resize="vertical" :maxlength="2000" :rows="2"
        placeholder="输入员工可能提出的问题，按 Ctrl + Enter 检索" @keydown.ctrl.enter="submitKey" />
      <div class="actions">
        <LiquidGlassButton type="primary" :icon="Search" :loading="searching" :disabled="!query.trim() || batch" @click="search">检索</LiquidGlassButton>
        <el-button link type="primary" :disabled="!query.trim() || batch" @click="addCase">加入题集</el-button>
        <el-switch v-model="record" active-text="记录本次检索" />
        <span class="key-hint">只返回依据，不调用问答模型</span>
      </div>
      <div v-if="!external" class="config-line">
        <span>{{ custom ? '临时参数' : '库默认' }} · {{ configLabel(effective) }}</span>
        <el-button link type="primary" :disabled="batch" @click="toggleTrial">{{ custom ? '恢复库默认' : '临时调参' }}</el-button>
      </div>
      <div v-else class="config-line">由 {{ kb?.external?.providerName || '外部系统' }} 检索并排序，返回至多 {{ kb?.topK }} 条</div>
      <p v-if="custom && profileHint" class="key-hint">{{ profileHint }}。仅在本库验证检索参数，未执行工作流的身份、筛选、扩展与回答步骤。</p>
      <el-form v-if="custom && !external" label-position="top" class="params" :disabled="batch">
        <el-form-item label="检索方式">
          <el-segmented v-model="trial.searchMode" :options="modes" />
        </el-form-item>
        <el-form-item label="返回条数">
          <el-input-number v-model="trial.topK" :min="1" :max="20" controls-position="right" />
        </el-form-item>
        <el-form-item :label="'召回下限 ' + formatRank(trial.similarityThreshold)">
          <el-slider v-model="trial.similarityThreshold" :min="0" :max="1" :step="0.05" />
        </el-form-item>
        <el-form-item v-if="trial.searchMode === 'hybrid'" :label="'语义 ' + percent + '% · 关键词 ' + (100-percent) + '%'">
          <el-slider v-model="percent" :step="5" />
        </el-form-item>
        <el-form-item label="模型重排"><el-switch v-model="trial.rerankEnabled" :disabled="!kb?.rerankModelInstanceId" /></el-form-item>
        <p>参数仅用于此页。下限按召回通道分别判断，最终排序分可能低于该值。</p>
      </el-form>
    </LiquidGlassCard>

    <section class="results" aria-live="polite" :aria-busy="searching">
      <el-skeleton v-if="searching" :rows="4" animated />
      <el-alert v-else-if="error" type="error" :closable="false" show-icon :title="error">
        <el-button link @click="search">重试检索</el-button>
      </el-alert>
      <template v-else-if="result">
        <div class="test-heading">
          <h2>检索依据</h2><span>{{ result.items.length }} 条 · {{ result.costMs }} ms</span>
          <el-button v-if="result.diagnostics && !external" link type="primary" @click="showDiagnostics = !showDiagnostics">
            {{ showDiagnostics ? '收起过程' : '查看检索过程' }}
          </el-button>
        </div>
        <p class="snapshot">{{ result.query }}　·　{{ ranWith }}</p>
        <p v-if="showDiagnostics && result.diagnostics && !external" class="diagnostics">
          语义召回 {{ result.diagnostics.vectorRawCandidateCount }} 条，准入 {{ result.diagnostics.vectorAcceptedCandidateCount }} 条
          · 关键词候选 {{ result.diagnostics.keywordRawCandidateCount }} 条，准入 {{ result.diagnostics.keywordAcceptedCandidateCount }} 条
          · 去重后 {{ result.diagnostics.mergedCandidateCount }} 条 · 模型重排 {{ result.diagnostics.rerankedCandidateCount }} 条
        </p>
        <el-alert v-if="state === 'partial'" type="warning" :closable="false" title="部分来源检索失败，以下结果不完整。" />
        <el-alert v-if="result.diagnostics?.hitLoggingFailed" type="warning" :closable="false" title="本次统计未完整记录" />
        <div v-if="state === 'empty'" class="no-result">
          <h3>当前条件下没有命中</h3>
          <p>{{ external ? '请确认远端资料范围与同步情况。' : '可以核对文件是否已入库、段落是否启用，或临时调整召回下限。' }}</p>
        </div>
        <article v-for="(item, index) in result.items" :key="index" class="hit">
          <div class="order">{{ String(index + 1).padStart(2, '0') }}</div>
          <div>
            <div class="hit-header">
              <strong>{{ item.fileName || item.title || item.fileId || '外部结果' }}</strong>
              <span>{{ external ? '来源分' : '排序分' }} {{ formatRank(item.score) }}</span>
            </div>
            <div class="location">
              {{ [formatDocumentSourceLocator(item.sourceLocatorJson), item.sectionPath, item.title,
                !external && item.chunkIndex != null ? '第 ' + (item.chunkIndex + 1) + ' 段' : ''].filter(Boolean).join('　·　') }}
            </div>
            <p class="excerpt" :class="{ clipped: !expanded.has(index) }">{{ item.content }}</p>
            <div class="foot">
              <span v-if="!external">语义 {{ formatRank(item.vectorScore) }}　关键词 {{ formatRank(item.keywordScore) }}　重排 {{ formatRank(item.rerankScore) }}</span>
              <el-button v-if="item.content?.length > 80 || item.content?.includes('\n')" link @click="expand(index)">{{ expanded.has(index) ? '收起' : '全文' }}</el-button>
              <el-button v-if="!external && item.chunkDbId && item.fileId" type="primary" link @click="emit('inspect', evidence(item, result.query))">定位与修订</el-button>
            </div>
          </div>
        </article>
      </template>
      <div v-else class="no-result">
        <h3>{{ changed ? '内容或参数已变更，请重新验证' : '先检查检索依据' }}</h3>
        <p>用同一问题核对文件、段落和排序。即使检索到了相关资料，也需要判断它是否足以回答问题。</p>
      </div>
    </section>

    <KnowledgeTestSet ref="suite" :open="suiteVisible" v-model:cases="cases" :label="runLabel" :template-request="payload"
      @running="batch = $event" @close="suiteVisible = false" @pick="pickCase" />
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch, onBeforeUnmount, nextTick } from 'vue'
import { Search } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { LiquidGlassButton, LiquidGlassCard } from '@/components/common/liquid-glass'
import { retrievalTest } from '@/api/knowledge'
import type { KnowledgeBase, KbConfig, RetrievalTestRequest, RetrievalTestResponse, WorkflowRetrievalProfile } from '@/types/knowledge'
import { formatDocumentSourceLocator } from '@/utils/documentImport'
import { settingsOf, evidence, formatRank, retrievalState, type EvidenceTarget, type Trial, type TestCase } from './knowledgeQuality'
import KnowledgeTestSet from './KnowledgeTestSet.vue'

const props = withDefaults(defineProps<{ kbCode: string; kb?: KnowledgeBase | null; active?: boolean }>(), { active: true })
const emit = defineEmits<{ recorded: []; inspect: [target: EvidenceTarget] }>()
const query = ref('')
const record = ref(false)
const searching = ref(false)
const showDiagnostics = ref(false)
const changed = ref(false)
const error = ref('')
const result = ref<RetrievalTestResponse | null>(null)
const ranWith = ref('')
const state = computed(() => result.value && retrievalState(result.value))
const expanded = ref(new Set<number>())
const trial = reactive(settingsOf(props.kb))
const external = computed(() => props.kb?.sourceType === 'EXTERNAL')
const custom = ref(false)
const profileHint = ref('')
const profileLabel = ref('')
const suite = ref<InstanceType<typeof KnowledgeTestSet>>()
const dirty = computed(() => suite.value?.dirty)
const suiteVisible = ref(false)
const batch = ref(false)
const cases = ref<TestCase[]>([])
const modes = [{ label: '混合', value: 'hybrid' }, { label: '语义', value: 'vector' }, { label: '关键词', value: 'keyword' }]
const effective = computed(() => custom.value ? trial : settingsOf(props.kb))
const percent = computed({
  get: () => Math.round(trial.vectorWeight * 100),
  set: value => { trial.vectorWeight = value / 100; trial.keywordWeight = (100 - value) / 100 },
})
function configLabel(config: Trial) {
  const mode = modes.find(option => option.value === config.searchMode)?.label ?? config.searchMode
  const ratio = config.searchMode === 'hybrid' ? ' ' + Math.round(config.vectorWeight * 100) + '/' + Math.round(config.keywordWeight * 100) : ''
  return mode + ratio + ' · 前 ' + config.topK + ' 条 · 下限 ' + config.similarityThreshold + (config.rerankEnabled ? ' · 开启重排' : '')
}
const runLabel = computed(() => external.value ? '外部检索' : (custom.value ? profileLabel.value + '临时 · ' : '库默认 · ') + configLabel(effective.value))
const payload = computed<Omit<RetrievalTestRequest, 'query'>>(() => ({
  knowledgeBaseCodes: [props.kbCode],
  ...(custom.value && !external.value ? {
    topK: trial.topK, scoreThreshold: trial.similarityThreshold, searchMode: trial.searchMode,
    vectorWeight: trial.vectorWeight, keywordWeight: trial.keywordWeight, rerankEnabled: trial.rerankEnabled,
  } : {}),
}))
let generation = 0
function invalidate() {
  generation++
  if (result.value || searching.value) changed.value = true
  result.value = null
  error.value = ''
  searching.value = false
}
watch([query, payload, () => props.kb], invalidate, { deep: true, flush: 'sync' })
watch(() => props.active, active => { if (!active && searching.value) invalidate() }, { flush: 'sync' })
onBeforeUnmount(invalidate)
function expand(index: number) {
  if (expanded.value.has(index)) expanded.value.delete(index)
  else expanded.value.add(index)
}
function submitKey(event: KeyboardEvent) {
  if (!event.isComposing) { event.preventDefault(); void search() }
}
async function search() {
  if (!props.active || !query.value.trim() || searching.value || batch.value) return
  const id = ++generation
  const request = { ...payload.value, query: query.value.trim(), recordHit: record.value }
  ranWith.value = runLabel.value
  searching.value = true
  error.value = ''
  expanded.value.clear()
  result.value = null
  try {
    const { data } = await retrievalTest(request)
    if (id !== generation) return
    if (!data || !Array.isArray(data.items)) throw new Error()
    if (retrievalState(data) === 'failed') {
      error.value = '检索服务暂不可用，无法判断资料是否匹配。请检查模型或数据源。'
      return
    }
    result.value = { ...data, query: request.query }
    if (request.recordHit) emit('recorded')
  } catch {
    if (id === generation) error.value = '检索没有完成，请核对权限与服务状态。'
  } finally {
    if (id === generation) searching.value = false
  }
}
function applyWorkflow(name: string, profile: WorkflowRetrievalProfile) {
  const defaults = settingsOf(props.kb)
  const overrides: string[] = []
  for (const [key, label] of [['searchMode', '方式'], ['topK', '条数'], ['similarityThreshold', '下限'], ['rerankEnabled', '重排']] as const) {
    if (profile[key] != null) overrides.push(label)
  }
  Object.assign(trial, defaults, {
    searchMode: profile.searchMode ?? defaults.searchMode,
    topK: profile.topK ?? defaults.topK,
    similarityThreshold: profile.similarityThreshold ?? defaults.similarityThreshold,
    rerankEnabled: profile.rerankEnabled ?? defaults.rerankEnabled,
  })
  record.value = false
  profileLabel.value = name + ' ' + profile.version + ' / ' + profile.nodeId + ' · '
  profileHint.value = profileLabel.value + (overrides.length ? '从节点复制' + overrides.join('、') + '，其余取库默认值' : '未设置节点覆盖项，已复制库默认值')
  custom.value = true
  invalidate()
}
function clearProfile() { profileHint.value = ''; profileLabel.value = '' }
watch(trial, clearProfile, { flush: 'sync' })
function applyTrial(config: KbConfig) {
  clearProfile()
  record.value = false
  Object.assign(trial, settingsOf(config))
  custom.value = true
}
function toggleTrial() {
  clearProfile()
  if (custom.value) custom.value = false
  else { Object.assign(trial, settingsOf(props.kb)); custom.value = true }
}
function prepare(value: string, run: boolean) {
  query.value = value
  record.value = false
  if (run) void nextTick(search)
}
function openSuite() { suiteVisible.value = true }
function addCase() {
  const text = query.value.trim()
  if (cases.value.length >= 30) return ElMessage.warning('每组最多 30 道题')
  if (!cases.value.some(item => item.query === text)) {
    const source = result.value?.items[0]?.fileName || ''
    cases.value.push({ query: text, expectation: 'review', source })
  }
  openSuite()
}
function pickCase(item: TestCase) {
  suiteVisible.value = false
  prepare(item.query, false)
}
defineExpose({ prepare, applyTrial, applyWorkflow, invalidate, dirty })
</script>

<style scoped lang="scss">
.verification { display: grid; grid-template-columns: minmax(310px, 36%) minmax(0, 1fr); gap: 18px; align-items: start; }
.test-heading, .actions, .hit-header, .foot, .config-line { display: flex; align-items: center; gap: 8px 12px; flex-wrap: wrap; }
.test-heading, .hit-header, .config-line { justify-content: space-between; }
.test-heading { margin-bottom: 14px; }
h2, h3 { color: var(--text-primary); margin: 0; font-size: 16px; }
.actions { margin-top: 14px; }
.key-hint, .config-line, .params p, .foot, .location, .diagnostics, .snapshot { font-size: 12px; color: var(--text-secondary); line-height: 1.7; }
.config-line { padding-top: 12px; margin-top: 12px; border-top: 1px solid var(--border-subtle); }
.params { margin: 16px 4px 0; }
.params :deep(.el-form-item) { margin-bottom: 12px; }
.params :deep(.el-input-number) { width: 100%; }
.results { min-width: 0; padding: 12px 6px; font-size: 14px; overflow-wrap: anywhere; }
.snapshot { margin: 0 0 12px; }
.diagnostics { padding: 8px 12px; background: var(--surface-hover); }
.hit { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 12px; padding: 18px 0; border-top: 1px solid var(--border-subtle); }
.order, .hit-header span { font: 600 13px/1.6 ui-monospace, Consolas, monospace; color: var(--text-link); }
.excerpt { white-space: pre-wrap; line-height: 1.85; color: var(--text-primary); margin: 10px 0; }
.clipped { display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 6; overflow: hidden; }
.location { margin-top: 4px; }
.no-result { padding: 28px 14px; line-height: 1.9; color: var(--text-secondary); max-width: 55ch; }
@media (max-width: 980px) { .verification { grid-template-columns: minmax(0, 1fr); } }
</style>
