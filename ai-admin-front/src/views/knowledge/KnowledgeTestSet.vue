<template>
  <AppDrawer :model-value="open" title="验证题集" size="min(900px, 96vw)" @update:model-value="close">
    <p class="intro">最多 30 题。可核对预期文件、检查零命中，或留给人工判断。题集仅在本页保留，导出文件只含问题和预期。</p>
    <div class="actions">
      <LiquidGlassButton :disabled="running || cases.length >= 30" @click="append">添加问题</LiquidGlassButton>
      <LiquidGlassButton :disabled="running" @click="upload?.click()">导入 JSON</LiquidGlassButton>
      <input ref="upload" hidden type="file" accept=".json" @change="loadCases" />
      <LiquidGlassButton :disabled="running || !valid" @click="download">导出题集</LiquidGlassButton>
    </div>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-empty v-if="!cases.length" description="添加常见问题和资料未覆盖的问题，保存为一套可以复测的题目。" />
    <ol>
      <li v-for="(test, index) in cases" :key="index">
        <el-input v-model="test.query" type="textarea" :autosize="{minRows:1,maxRows:4}" :maxlength="2000"
          :disabled="running" placeholder="输入问题" :aria-label="'第 ' + (index+1) + ' 题'" />
        <div class="actions">
          <el-select v-model="test.expectation" style="width: 144px" :disabled="running" aria-label="验证方式">
            <el-option value="review" label="人工判断" /><el-option value="source" label="期望文件" /><el-option value="empty" label="期望零命中" />
          </el-select>
          <el-input v-if="test.expectation === 'source'" v-model="test.source" placeholder="完整文件名，含后缀"
            :disabled="running" style="max-width: 260px" aria-label="预期文件" :maxlength="255" />
          <el-button link type="primary" :disabled="running" @click="emit('pick', test)">带回验证</el-button>
          <el-button link :disabled="running" @click="cases.splice(index, 1)">移除</el-button>
        </div>
        <div class="comparison">
          <div v-for="(run, slot) in runs" :key="slot" class="score">
            <span>{{ slot === 0 ? '本轮' : '上轮' }} · {{ run.label }}</span>
            <template v-if="run.rows[index]?.key === fingerprint(test)">
              <strong>{{ run.rows[index].outcome }}</strong>
              {{ run.rows[index].detail }}
            </template>
            <span v-else>{{ run.rows[index] ? '题目已变化' : '尚未验证' }}</span>
          </div>
        </div>
      </li>
    </ol>
    <template #footer>
      <div class="actions">
        <span>{{ label }} · 逐题检索，可能消耗模型额度，不写入命中记录</span>
        <LiquidGlassButton v-if="running" @click="stop">停止后续问题</LiquidGlassButton>
        <LiquidGlassButton v-else type="primary" :disabled="!valid" @click="runAll">验证 {{ cases.length }} 题</LiquidGlassButton>
      </div>
    </template>
  </AppDrawer>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { retrievalTest } from '@/api/knowledge'
import type { RetrievalTestRequest } from '@/types/knowledge'
import { parseCases, evaluateCase, type TestCase } from './knowledgeQuality'

const props = defineProps<{ open: boolean; label: string; templateRequest: Omit<RetrievalTestRequest, 'query'> }>()
const emit = defineEmits<{ close: []; running: [value: boolean]; pick: [test: TestCase] }>()
const cases = defineModel<TestCase[]>('cases', { required: true })
interface Row { key: string; outcome: string; detail: string }
const runs = ref<Array<{ label: string; rows: Row[] }>>([])
const running = ref(false)
const exported = ref('[]')
const dirty = computed(() => cases.value.length > 0 && JSON.stringify(cases.value) !== exported.value)
defineExpose({ dirty })
const upload = ref<HTMLInputElement>()
const error = ref('')
const valid = computed(() => cases.value.length > 0 && cases.value.every(t => t.query.trim() && (t.expectation !== 'source' || t.source.trim())))
function append() { cases.value.push({ query: '', expectation: 'review', source: '' }) }
function fingerprint(item: TestCase) { return JSON.stringify([item.query.trim(), item.expectation, item.expectation === 'source' ? item.source.trim() : '']) }
let generation = 0
function stop() {
  ++generation
  running.value = false
  emit('running', false)
}
function close() { stop(); emit('close') }
watch(() => props.label, () => { if (running.value) stop() })
onBeforeUnmount(stop)
async function runAll() {
  if (!valid.value || running.value) return
  const id = ++generation
  running.value = true
  emit('running', true)
  error.value = ''
  const request = { ...props.templateRequest, recordHit: false }
  const questions = cases.value.map(test => ({ ...test, source: test.source.trim(), query: test.query.trim() }))
  runs.value = [{ label: props.label, rows: [] }, ...runs.value.slice(0, 1)]
  for (const test of questions) {
    if (id !== generation) return
    const key = fingerprint(test)
    try {
      const { data } = await retrievalTest({ ...request, query: test.query })
      if (id !== generation) return
      const outcome = evaluateCase(test, data)
      const detail = outcome === '服务异常' ? '结果不可用' : data.items.length + ' 条 · ' + data.costMs + ' ms · ' +
        [...new Set(data.items.map(item => item.fileName).filter(Boolean))].slice(0, 3).join('、')
      runs.value[0].rows.push({ key, outcome, detail })
    } catch {
      if (id === generation) runs.value[0].rows.push({ key, outcome: '请求失败', detail: '未取得结果' })
    }
  }
  if (id === generation) stop()
}
async function loadCases(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || running.value) return
  error.value = ''
  const id = generation
  try {
    if (file.size > 256 * 1024) throw new Error()
    const next = parseCases(await file.text())
    if (id !== generation) return
    if (cases.value.length + next.length > 30) throw new Error()
    const empty = cases.value.length === 0
    cases.value.push(...next)
    if (empty) exported.value = JSON.stringify(cases.value)
  } catch { error.value = '无法导入。请检查题集格式、大小（256 KB 以内）和合计题数（最多 30 道）。' }
}
function download() {
  const link = document.createElement('a')
  const text = JSON.stringify(parseCases(JSON.stringify(cases.value)), null, 2)
  link.href = URL.createObjectURL(new Blob([text], { type: 'application/json' }))
  link.download = '知识库验证题集.json'
  link.click()
  exported.value = JSON.stringify(cases.value)
  setTimeout(() => URL.revokeObjectURL(link.href), 1000)
}
</script>

<style scoped lang="scss">
.intro, .score, .actions span { font-size: 13px; color: var(--text-secondary); line-height: 1.65; }
.actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-block: 10px; }
ol { padding-left: 26px; }
li { padding-block: 14px; border-top: 1px solid var(--border-subtle); }
.comparison { display: grid; grid-template-columns: repeat(auto-fit,minmax(min(240px,100%),1fr)); gap: 12px; }
.score { display: grid; overflow-wrap: anywhere; }
.score strong { color: var(--text-primary); }
</style>
