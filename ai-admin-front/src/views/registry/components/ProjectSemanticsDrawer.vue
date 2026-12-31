<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassNotice, LiquidGlassTabs } from '@/components/common/liquid-glass'
import { describeEvidence, semanticError } from '@/components/semantics/semanticEditing'
import { resolveSemanticDispute, type ProjectSemantics, type SemanticDispute } from '@/api/projectSemantics'
import ProjectSemanticDictionary from './ProjectSemanticDictionary.vue'
import SemanticDecisionLinks from './SemanticDecisionLinks.vue'

const props = defineProps<{
  overview: ProjectSemantics; canWrite: boolean; refreshing: boolean; refreshError: string
  initialSection?: 'dictionary' | 'rules' | 'disputes'; initialTermKey?: string
}>()
const emit = defineEmits<{ close: []; refresh: [] }>()
const defaultSection = props.initialTermKey || !props.overview.openDisputeCount ? 'dictionary' : 'disputes'
const tab = ref((props.initialSection ?? defaultSection) === 'disputes' ? 'disputes' : 'dictionary')
const open = computed(() => props.overview.disputes.filter(item => item.status === 'OPEN'))
const resolved = computed(() => props.overview.disputes.filter(item => item.status === 'RESOLVED'))
const answers = ref(new Map<string, { option: string; note: string; links: { termKey: string; names: string[]; approved: boolean } }>())
const pending = ref('')
const error = ref('')
const editing = ref(false)
const saving = ref(false)
const discard = ref(false)
const busy = computed(() => !!pending.value || saving.value || props.refreshing)
const writable = computed(() => props.canWrite && !props.refreshError)
let active = true
onBeforeUnmount(() => { active = false })

function answer(id: string) {
  if (!answers.value.has(id)) answers.value.set(id, { option: '', note: '', links: { termKey: '', names: [], approved: false } })
  return answers.value.get(id)!
}
function conclusion(item: SemanticDispute) {
  const value = answer(item.id)
  const chosen = item.options.find(option => option.key === value.option)
  return value.note.trim() || chosen?.effect || chosen?.label || ''
}
function ready(item: SemanticDispute) {
  const { option, links } = answer(item.id)
  if (!writable.value || busy.value || !option || item.status !== 'OPEN') return false
  if (links.termKey && !props.overview.glossary.some(term => term.key === links.termKey && !term.humanLocked)) return false
  return (!links.termKey && !links.names.length) || links.approved
}
watch(() => props.overview, (next, previous) => {
  for (const id of answers.value.keys()) {
    if (next.projectId !== previous.projectId || next.revision !== previous.revision) {
      answers.value.delete(id)
      continue
    }
    const old = previous.disputes.find(item => item.id === id)
    const current = next.disputes.find(item => item.id === id)
    if (!current || current.status !== 'OPEN' || JSON.stringify(current) !== JSON.stringify(old)) answers.value.delete(id)
  }
})
function beforeClose(done: () => void) {
  if (saving.value || pending.value) return
  if (editing.value || [...answers.value.values()].some(item => item.option || item.note)) discard.value = true
  else done()
}
async function resolve(item: SemanticDispute) {
  const { option, note, links } = answer(item.id)
  if (!ready(item)) return
  const term = props.overview.glossary.find(row => row.key === links.termKey)
  pending.value = item.id
  error.value = ''
  try {
    const { data } = await resolveSemanticDispute(props.overview.projectCode, item.id, {
      selectedOption: option, resolutionNote: note.trim() || undefined, expectedRevision: props.overview.revision,
      ...(term ? { glossaryEntry: { ...term, definition: conclusion(item), humanLocked: true } } : {}),
      ...(links.names.length ? { qualifiedNames: [...links.names] } : {}),
    })
    if (!active) return
    if (data.id !== item.id || data.status !== 'RESOLVED' || data.selectedOption !== option) throw new Error('Decision mismatch')
    answers.value.delete(item.id)
    emit('refresh')
  } catch (cause) {
    error.value = semanticError(cause, '未能确认裁决结果，请刷新核对后再操作。')
  } finally {
    pending.value = ''
  }
}
</script>

<template>
  <AppDrawer :model-value="true" title="业务语义增强" size="min(720px, 100vw)" :before-close="beforeClose"
    :description="`项目 ${overview.projectCode} · 共 ${overview.cardCount} 份能力语义记录，其中 ${overview.lockedCardCount} 份由人工锁定`"
    @update:model-value="!$event && emit('close')">
    <LiquidGlassNotice v-if="refreshError || error" type="error" :title="refreshError || error">
      <template #actions>
        <LiquidGlassButton :loading="refreshing" @click="error = ''; emit('refresh')">刷新核对</LiquidGlassButton>
      </template>
    </LiquidGlassNotice>
    <p v-if="!canWrite" role="status">当前为只读模式，项目维护人员可以编辑与裁决。</p>
    <LiquidGlassTabs v-model="tab" presentation="underline">
      <el-tab-pane :label="`待确认分歧（${open.length}）`" name="disputes" :disabled="saving">
        <p v-if="!open.length" role="status">当前没有待确认的口径分歧。</p>
        <article v-for="item in open" :key="item.id">
          <header>
            <el-tag v-if="item.module" size="small" effect="plain">{{ item.module }}</el-tag>
            <strong>{{ item.title }}</strong>
          </header>
          <h3>{{ item.question }}</h3>
          <details v-if="item.qualifiedNames?.length" class="suspended">
            <summary>已暂停自动绑定的能力（{{ item.qualifiedNames.length }}）</summary>
            <p>{{ item.qualifiedNames.join('、') }}</p>
            <p>裁决会解除本项分歧造成的暂停。只有另行选择并确认联动更新时，才会修改对应的能力语义。</p>
          </details>
          <el-radio-group v-model="answer(item.id).option" :aria-label="item.question" :disabled="busy || !writable">
            <el-radio v-for="option in item.options" :key="option.key" :value="option.key">
              {{ option.label }}
              <el-tag v-if="option.key === item.recommendedOption" size="small" type="info">AI 建议</el-tag>
              <small v-if="option.effect">{{ option.effect }}</small>
            </el-radio>
          </el-radio-group>
          <details v-if="item.evidence?.length">
            <summary>查看分歧依据</summary>
            <p v-for="(source, index) in item.evidence" :key="index">{{ describeEvidence(source) }}</p>
          </details>
          <SemanticDecisionLinks v-if="canWrite && answer(item.id).option" v-model="answer(item.id).links"
            :disabled="busy || !writable" :overview="overview" :conclusion="conclusion(item)" />
          <div v-if="canWrite" class="decision">
            <LiquidGlassInput v-model="answer(item.id).note" :disabled="busy || !writable" maxlength="1200"
              aria-label="裁决说明" placeholder="补充一句裁决说明（选填）" />
            <LiquidGlassButton type="primary" :loading="pending === item.id"
              :disabled="!ready(item)" @click="resolve(item)">确认裁决</LiquidGlassButton>
          </div>
        </article>
        <h3 v-if="resolved.length">已裁决 · {{ resolved.length }}</h3>
        <article v-for="item in resolved" :key="item.id">
          <header><strong>{{ item.title }}</strong><el-tag type="success" size="small">人工已锁定</el-tag></header>
          <p>{{ item.question }}</p>
          <strong>{{ item.options.find(option => option.key === item.selectedOption)?.label }}</strong>
          <p v-if="item.resolutionNote">{{ item.resolutionNote }}</p>
          <p v-if="item.glossaryKey">已更新词条　{{ item.glossaryKey }}</p>
          <p v-if="item.qualifiedNames?.length">已追加到能力　{{ item.qualifiedNames.join('、') }}</p>
        </article>
      </el-tab-pane>
      <el-tab-pane label="术语领域与词典" name="dictionary" :disabled="!!pending">
        <ProjectSemanticDictionary :overview="overview" :can-write="writable" :refreshing="refreshing"
          :initial-rules-only="initialSection === 'rules'" :initial-term-key="initialTermKey"
          @refresh="emit('refresh')" @editing="editing = $event" @saving="saving = $event" />
      </el-tab-pane>
    </LiquidGlassTabs>
    <AppDialog v-model="discard" title="放弃未保存的业务语义？" width="420px" append-to-body>
      <p>尚未提交的编辑和裁决选项会被清除。</p>
      <template #footer>
        <LiquidGlassButton @click="discard = false">继续编辑</LiquidGlassButton>
        <LiquidGlassButton type="danger" @click="emit('close')">放弃并关闭</LiquidGlassButton>
      </template>
    </AppDialog>
  </AppDrawer>
</template>

<style scoped>
article { padding: 18px 0; border-bottom: 1px solid var(--border-divider); overflow-wrap: anywhere; }
h3 { margin: 12px 0; font-size: 16px; line-height: 1.5; }
header, .decision { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
.decision { margin-top: 14px; }
.decision > :first-child { flex: 1 1 220px; }
p, small, details { color: var(--text-secondary); font-size: 13px; line-height: 1.6; }
summary { cursor: pointer; }
.suspended { margin-bottom: 12px; }
.suspended summary { color: var(--el-color-warning-dark-2); }
small { display: block; margin-top: 3px; }
.el-radio-group { display: grid; justify-content: stretch; margin-bottom: 10px; gap: 8px; }
.el-radio { margin: 0; padding: 12px; height: auto; white-space: normal; border: 1px solid var(--border-glass-edge); border-radius: var(--glass-control-radius); }
.el-radio.is-checked { background: var(--surface-glass-inset); border-color: var(--brand-on-surface); }
.el-radio :deep(.el-radio__label) { min-width: 0; line-height: 1.55; }
</style>
