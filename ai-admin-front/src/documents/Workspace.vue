<script setup lang="ts">
import { ref, computed, watch, nextTick, shallowRef, defineAsyncComponent } from 'vue'
import {
  ArrowDown,
  ArrowLeft,
  ArrowUp,
  Check,
  ChatDotRound,
  EditPen,
  ArrowRight,
  Close,
  Document,
  FolderOpened,
  Download,
  Plus,
  RefreshLeft,
  Clock,
  User,
  Hide,
  Operation,
  View,
  MoreFilled,
} from '@element-plus/icons-vue'
import prismAvatar from '../conversation/assets/agent-prism.webp'
import ReviewMargin from './ReviewMargin.vue'
import ReviewCard from './ReviewCard.vue'
import DocumentEditor from './editor/DocumentEditor.vue'
import ControlledPanel from '../interaction/ControlledPanel.vue'
import { useWorkspace, type NativeReview, type PanelTab, type EditorApi } from './useWorkspace'
import { validAnchor } from './workspace'
import { pageDifference } from './pdf/model'
import type { DocumentOptions, WorkspaceClient } from './client'
import type { Anchor, DocumentMode, ReviewIssue } from './types'
const PdfEditor = defineAsyncComponent(() => import('./pdf/PdfEditor.vue'))
const PdfConfirm = defineAsyncComponent(() => import('./pdf/PdfConfirm.vue'))
const WordEditor = defineAsyncComponent(() => import('./word/WordEditor.vue'))
const props = defineProps<{
  client: WorkspaceClient
  options: DocumentOptions
  initial?: Pick<DocumentOptions, 'documentId' | 'agentId'>
  back?: boolean
}>()
const emit = defineEmits<{ back: [] }>()
const state = useWorkspace(props.client, props.options, props.initial)
const {
  doc,
  summaries,
  versions,
  mode,
  tab,
  sidebar,
  showRevisions,
  selected,
  focusId,
  layout,
  busy,
  running,
  error,
  info,
  dirty,
  conflict,
  saving,
  canEdit,
  agentId,
  agents,
  message,
  agent,
  candidate,
  diff,
  mapIndex,
  skill,
  files,
  attachCopy,
  suggestionFilter,
  replies,
  activeChat,
  historyForAgent,
  switchChat,
  reviewId,
  temporary,
  pending,
  unresolved,
  editor,
  editorEpoch,
  pdfProof,
  previewPdf,
  commitPdf,
  editorReady,
  wordChange,
  report,
  stop,
  act,
  start,
  switchTo,
  create,
  changed,
  history,
  save,
  listVersions,
  version,
  latest,
  adopt,
  asNew,
  locate,
  apply,
  comment,
  note,
  focusIssue,
  run,
  fileAction,
  download,
  writeback,
  handle,
} = state
defineExpose({ handle, dirty, documentId: computed(() => doc.value?.id) })
const right = shallowRef<EditorApi>()
const fixed = !!(props.options.documentId || props.options.file || props.options.externalRef)
const wordToolbar = ref<HTMLElement>()
const root = ref<HTMLElement>()
const menu = ref(''),
  input = ref<HTMLInputElement>(),
  composer = ref<HTMLTextAreaElement>(),
  stream = ref<HTMLElement>()
const fileMode = ref<'import' | 'classic' | 'compare' | 'skill' | 'reference'>('import')
const formats = '.docx,.txt,.md'
const isPdf = computed(() => doc.value?.content.format === 'pdf-v1')
const exportingPdf = computed(() => (candidate.value || doc.value)?.content.format === 'pdf-v1')
function pick(action: typeof fileMode.value) {
  menu.value = ''
  fileMode.value = action
  const el = input.value!
  el.accept =
    action === 'skill' ? '.zip,.md' : action === 'reference' ? '.docx,.pdf,.xlsx,.pptx,.txt,.md'
      : action === 'classic' ? '.docx' : action === 'import' ? '.pdf,' + formats : formats
  el.value = ''
  el.click()
}
function newDoc() {
  const name = window.prompt('新建文档', '未命名文档')?.trim()
  if (name) void create(name)
}
function choose(key: string) {
  menu.value = menu.value === key ? '' : key
}
const previewNotes = computed(() => {
  const p = candidate.value?.annotations
  return p
    ? [
        ...p.suggestions.map((a) => ({ at: a, text: a.reason || a.title || '修改建议' })),
        ...p.comments.map((a) => ({ at: a, text: a.text })),
      ]
    : []
})
const reviews = computed(
  () =>
    doc.value?.content.suggestions.filter(
      (s) => (s.status === 'pending') === (suggestionFilter.value === 'pending'),
    ) || [],
)
const reviewing = ref(false)
const native = shallowRef<NativeReview[]>([])
const reviewList = ref<HTMLElement>()
const inReview = computed(() => sidebar.value && tab.value !== 'assistant')
const issues = computed(() => {
  const content = doc.value?.content
  if (!content) return []
  const order = new Map(content.blocks.map((b, i) => [b.id, i]))
  return [...content.suggestions, ...content.comments].sort((a, b) =>
    (order.get(a.blockId) ?? Infinity) - (order.get(b.blockId) ?? Infinity) || a.start - b.start)
})
const issueIndex = computed(() => new Map(issues.value.map(item => [item.id, item])))
const openIssues = computed(() => issues.value.filter(item =>
  ('status' in item ? item.status === 'pending' : !item.resolved) && linked(item)))
const currentIssue = computed(() => issueIndex.value.get(reviewId.value))
const reviewCount = computed(() => pending.value.length + unresolved.value.length + native.value.length)
const reviewTabs = computed<[PanelTab, string, number][]>(() => [
  ['reviews', '修订', pending.value.length],
  ['comments', '批注', unresolved.value.length],
  ...(native.value.length ? [['native', '原件', native.value.length] as [PanelTab, string, number]] : []),
])
function linked(item: ReviewIssue) {
  return !!doc.value && validAnchor(doc.value.content, item)
}
function openTab(name: PanelTab) {
  if (name === 'assistant') reviewId.value = ''
  sidebar.value = true
  tab.value = name
  menu.value = ''
  if (name !== 'assistant') reviewing.value = true
}
function toggleReview(value: boolean) {
  reviewing.value = value
  menu.value = ''
  if (!value && inReview.value) openTab('assistant')
}
function versionsMenu() {
  choose('versions')
  if (menu.value) void listVersions()
}
function chooseChat(key?: string) {
  switchChat(key)
  menu.value = ''
  void nextTick(() => composer.value?.focus())
}
function reveal(item: ReviewIssue, move = true) {
  menu.value = ''
  if (!linked(item)) return report(Error('原文已变化，请核对后再操作'))
  showRevisions.value = true
  focusIssue(item.id)
  if (isPdf.value && !inReview.value) openTab('status' in item ? 'reviews' : 'comments')
  if (move) act(() => locate(item))
  void nextTick(() => {
    const entries = reviewList.value?.querySelectorAll<HTMLElement>('[data-review-id]') || []
    Array.from(entries).find(e => e.dataset.reviewId === item.id)?.scrollIntoView({ block: 'nearest' })
  })
}
function pickIssue(id: string) {
  if (!inReview.value && reviewId.value === id) {
    reviewId.value = ''
    return
  }
  const item = issueIndex.value.get(id)
  if (item) reveal(item, false)
}
function stepIssue(by: number) {
  const list = openIssues.value
  if (!list.length) return
  const i = list.findIndex(item => item.id === reviewId.value)
  const index = i < 0 ? (by > 0 ? 0 : list.length - 1) : (i + by + list.length) % list.length
  reveal(list[index]!)
}
function askIssue(item: ReviewIssue) {
  if (!linked(item)) return
  const details = 'status' in item
    ? '建议改为「' + item.replacement + '」' + (item.reason ? '，理由是「' + item.reason + '」' : '')
    : '批注为「' + item.text + '」'
  selected.value = { blockId: item.blockId, start: item.start, end: item.end, quote: item.quote }
  compose((message.value ? message.value + '\n' : '') + '针对选区，' + details + '。请解释依据，并给出可行的处理意见。')
}
function decideReview(ids: string[], accept: boolean) {
  apply(ids, accept)
  // A decision can remove the focused card. Keep keyboard shortcuts inside this workspace.
  void nextTick(() => {
    if (root.value?.ownerDocument.activeElement === root.value?.ownerDocument.body)
      root.value?.focus({ preventScroll: true })
  })
}
const cardEvents = {
  reveal, decide: decideReview, comment, note, ask: askIssue,
  close: () => { reviewId.value = '' },
}
function linkedIssues(ids?: string[]) {
  return (ids || []).map(id => issueIndex.value.get(id)).filter((item): item is ReviewIssue => !!item)
}
function openResult(ids: string[]) {
  const list = linkedIssues(ids)
  suggestionFilter.value = list.some(item => 'status' in item && item.status === 'pending') ? 'pending' : 'handled'
  openTab(list.some(item => 'status' in item) ? 'reviews' : 'comments')
}
watch([() => doc.value?.id, editorEpoch], () => {
  native.value = []
  reviewing.value = false
  menu.value = ''
})
watch(showRevisions, visible => { if (!visible) reviewId.value = '' })
watch(inReview, visible => { if (!visible) reviewId.value = '' })
watch(candidate, () => { menu.value = '' })
function ask(a: Anchor) {
  selected.value = a
  openTab('assistant')
  void nextTick(() => composer.value?.focus())
}
function compose(text:string){
  message.value=text
  openTab('assistant')
  void nextTick(()=>composer.value?.focus())
}
function onEnter(event:KeyboardEvent){
  if(!event.isComposing){event.preventDefault();send()}
}
function send() {
  if (message.value.trim()) void run(message.value.trim()).catch(report)
}
watch([replies, running, stream], () => {
  if (stream.value) stream.value.scrollTop = stream.value.scrollHeight
}, { flush: 'post' })
function align(i: number) {
  const item = diff.value[i]
  if (!item) return
  mapIndex.value = i
  if (isPdf.value && candidate.value?.content.format === 'pdf-v1' && item.before && item.after) {
    editor.value?.locate(pageDifference(item.before, item.after))
    right.value?.locate(pageDifference(item.after, item.before))
    return
  }
  if (item.before) locate(item.before.id)
  if (item.after) right.value?.locate(item.after.id)
}
watch([right, candidate], ([other, peer]) => {
  if (other && peer?.content.format === 'pdf-v1' && isPdf.value) void nextTick(() => align(0))
}, { flush: 'post' })
const excerpt = computed(() => {
  const row = diff.value[mapIndex.value]
  if (isPdf.value && row?.before && row?.after && candidate.value?.content.format === 'pdf-v1')
    return [pageDifference(row.before, row.after).quote, pageDifference(row.after, row.before).quote]
  return [row?.before?.text, row?.after?.text]
})
function position(id: string) {
  const page = layout.value?.blocks.find((b) => b.blockId === id)?.page
  const i = doc.value?.content.blocks.findIndex((b) => b.id === id) ?? -1
  if (isPdf.value && i >= 0) return '第 ' + (i + 1) + ' 页'
  return i < 0 ? '原位置已变化' : (page ? '第 ' + page + ' 页 · ' : '') + '第 ' + (i + 1) + ' 段'
}
const modes = { suggest: '建议模式', auto: '自动修改', read: '只读模式' } as const
async function setMode(next: DocumentMode) {
  if (props.options.readOnly || running.value || next === mode.value || (isPdf.value && next === 'auto')) return
  if (
    next === 'auto' &&
    !window.confirm('允许 AI 的有效文字修订直接进入草稿？仍可撤销，业务回写需要另行确认。')
  )
    return
  try {
    if (next === 'read') await save()
    mode.value = next
  } catch (ex) {
    report(ex)
  }
}
</script>
<template>
  <div
    class="rd-workspace"
    ref="root"
    tabindex="-1"
    @click="menu = ''"
    @keydown.esc="menu ? (menu = '') : (reviewId = '')"
    @keydown.ctrl.s.prevent="save().catch(report)"
    @keydown.meta.s.prevent="save().catch(report)"
  >
    <PdfConfirm v-if="pdfProof" :pending="pdfProof" :busy="busy" @cancel="pdfProof = undefined" @confirm="commitPdf" />
    <input
      hidden
      type="file"
      ref="input"
      @change="input?.files?.[0] && fileAction(input.files[0], fileMode)"
    />
    <div v-if="error || info || conflict" class="rd-alert" :class="{ warn: error || conflict }" role="status">
      {{ conflict ? '服务器版本已更新，已暂停自动保存。请保留本地副本后重新打开。' : error || info }}
      <button v-if="conflict && !candidate" @click="latest">对照最新版本</button>
      <button v-if="conflict" @click="download().catch(report)">
        导出{{ candidate ? '候选' : '本地' }}副本
      </button>
      <button v-if="conflict && !fixed" @click="asNew(true).catch(report)">另存当前草稿</button>
      <button v-if="conflict" @click="doc && switchTo(doc.id)">重新打开</button>
      <button v-else title="关闭提示" @click="error = info = ''"><Close /></button>
    </div>
    <section v-if="!doc" class="rd-empty">
      <button v-if="back" @click="emit('back')"><ArrowLeft />返回文档首页</button>
      <Document />
      <h2>{{ busy ? '正在打开文档…' : '文档工作台' }}</h2>
      <p v-if="error">{{ error }}</p>
      <template v-if="!busy && !fixed && !options.readOnly && !error"
        ><p>打开一份文档，或从空白页开始。可以随时邀请智能体协助。</p>
        <div class="rd-row">
          <button class="rd-primary" @click="newDoc"><Plus /> 新建文档</button
          ><button @click="pick('import')"><FolderOpened /> 导入 PDF、Word 或文本</button>
        </div></template
      >
      <button v-else-if="!busy" @click="start"><RefreshLeft /> 重新加载</button>
    </section>
    <template v-else>
      <div v-if="candidate" class="rd-compare">
        <b>当前草稿　/　{{ candidate.label }}</b>
        <small
          v-if="diff[mapIndex]"
          class="rd-excerpt"
          :title="(excerpt[0] || '') + ' → ' + (excerpt[1] || '')"
        >
          <del>{{ excerpt[0]?.slice(0, 12) || '新增' }}</del> →
          <ins>{{ excerpt[1]?.slice(0, 12) || '删除' }}</ins>
        </small>
        <button :disabled="!mapIndex" @click="align(mapIndex - 1)">上一处</button>
        <button :disabled="!diff.length" @click="align(mapIndex)">
          {{ diff.length ? mapIndex + 1 : 0 }} / {{ diff.length }} 处
        </button>
        <button :disabled="mapIndex >= diff.length - 1" @click="align(mapIndex + 1)">下一处</button>
        <small>{{ isPdf ? '按页对照' : '段落对照' }}</small>
        <div class="rd-spacer" />
        <button v-if="!fixed && !options.readOnly" @click="asNew().catch(report)">另存为</button>
        <button v-if="mode !== 'read' && (!isPdf || !!candidate.revision)" class="rd-primary" :disabled="conflict || busy" @click="adopt">
          {{ isPdf ? '恢复为新版本' : '采用候选稿' }}
        </button>
        <button :disabled="busy" title="退出对比" @click="candidate = undefined"><Close /></button>
      </div>
      <div v-if="candidate && previewNotes.length" class="rd-annotations">
        <details>
          <summary>智能体标注 · {{ previewNotes.length }} 处</summary>
          <button v-for="(n, i) in previewNotes" :key="i" @click="act(() => locate(n.at))">
            <strong>{{ position(n.at.blockId) }}</strong> {{ n.at.quote }}　{{ n.text }}
          </button>
        </details>
      </div>
      <div class="rd-body" :class="{ split: !!candidate }">
        <main class="rd-canvas" :class="{ reviewing: reviewing && !candidate }">
          <header class="rd-bar">
            <button v-if="back" title="返回文档首页" @click="emit('back')"><ArrowLeft /></button>
            <button
              v-if="!fixed"
              class="rd-open"
              :aria-expanded="menu === 'files'"
              :disabled="busy || saving"
              @click.stop="choose('files')"
            >
              <FolderOpened />打开<ArrowDown class="rd-caret" />
            </button>
            <div v-if="doc.content.format === 'word-v1'" ref="wordToolbar" class="rd-word-actions" />
            <button v-else :class="{ active: reviewing }" @click="toggleReview(!reviewing)">
              <EditPen />审阅<small v-if="reviewCount">{{ reviewCount }}</small>
            </button>
            <b class="rd-name" :title="doc.title">{{ doc.title }}</b>
            <button
              class="rd-version"
              title="版本历史"
              :aria-expanded="menu === 'versions'"
              :disabled="!!candidate"
              @click.stop="versionsMenu"
            >
              V{{ doc.revision }}<span> · {{ conflict ? '版本冲突' : saving ? '正在保存' : dirty ? '未保存' : '已保存' }}</span>
              <ArrowDown class="rd-caret" />
            </button>
            <button
              v-if="client.writeback && !options.readOnly"
              class="rd-primary rd-writeback"
              :disabled="!canEdit || running || conflict"
              @click="writeback"
            >
              回写业务系统
            </button>
            <button
              class="rd-menu-toggle"
              :class="{ active: mode !== 'suggest' || menu === 'actions' }"
              title="文档菜单"
              :aria-expanded="menu === 'actions'"
              @click.stop="choose('actions')"
            >
              <Operation />{{ mode === 'suggest' ? '菜单' : modes[mode] }}
            </button>
            <button v-if="!candidate && !sidebar" title="展开侧栏" @click="openTab('assistant')">
              <img class="rd-prism" :src="prismAvatar" alt="" />
            </button>
          </header>
          <div v-if="menu === 'files'" class="rd-popup rd-start">
            <template v-if="!options.readOnly">
              <button @click="newDoc"><Plus />新建文档</button>
              <button @click="pick('import')"><FolderOpened />导入文档</button>
              <button
                v-if="options.wordEngine !== 'classic'"
                title="将文件转换为普通工作台草稿，复杂排版可能变化"
                @click="pick('classic')"
              >
                <Document />兼容导入 Word
              </button>
            </template>
            <small>我的文档</small>
            <button
              v-for="d in summaries"
              :key="d.id"
              :class="{ active: doc.id === d.id }"
              @click="switchTo(d.id)"
            >
              {{ d.title }} <small>V{{ d.revision }}</small>
            </button>
          </div>
          <div v-else-if="menu === 'versions'" class="rd-popup rd-versions">
            <b>版本历史</b>
            <button v-for="v in versions" :key="v.revision" :disabled="busy || (v.revision === doc.revision && !dirty)" @click="version(v.revision)">
              <span>
                <b>V{{ v.revision }}　{{ v.label || v.title }}</b>
                <small>{{ new Date(v.updatedAt).toLocaleString() }}</small>
              </span>
              <small>{{ v.revision === doc.revision && !dirty ? '当前版本' : '对比' }}</small>
            </button>
            <button v-if="!isPdf" :disabled="busy" @click="pick('compare')"><FolderOpened />与本地文件对比</button>
          </div>
          <div v-else-if="menu === 'actions'" class="rd-popup rd-actions">
            <b class="rd-menu-title">{{ doc.title }}</b>
            <button :disabled="!dirty || !canEdit || saving" @click="save().catch(report)">
              <Document />保存 <small>V{{ doc.revision }} · Ctrl + S</small>
            </button>
            <div class="rd-modes" role="group" aria-label="工作模式">
              <button
                v-for="(name, key) in modes"
                :key="key"
                :aria-pressed="key === mode"
                :disabled="options.readOnly || busy || running || !!candidate || (isPdf && key === 'auto')"
                :title="isPdf && key === 'auto' ? 'PDF 需要逐处预览确认' : undefined"
                @click="setMode(key)"
              >
                {{ name }}
              </button>
            </div>
            <button title="显示或隐藏修订" :aria-pressed="showRevisions" @click="showRevisions = !showRevisions">
              <View v-if="showRevisions" /><Hide v-else />显示修订<Check v-if="showRevisions" class="rd-tick" />
            </button>
            <small>版本对比</small>
            <button :disabled="busy || !!candidate" @click.stop="versionsMenu"><Clock />选择历史版本</button>
            <button v-if="!isPdf" :disabled="busy || !!candidate" @click="pick('compare')"><FolderOpened />与本地文件对比</button>
            <small>导出{{ candidate ? '候选稿' : '' }}</small>
            <button v-if="exportingPdf" @click="download().catch(report)"><Download />下载 PDF 正文</button>
            <template v-else>
              <button @click="download().catch(report)"><Download />正文版 DOCX</button>
              <button @click="download(true).catch(report)"><Download />审阅版 DOCX</button>
            </template>
          </div>
          <div v-if="reviewing && !candidate" class="rd-review-tools rd-row" role="toolbar" aria-label="审阅工具" @mousedown.prevent>
            <button :aria-pressed="showRevisions" @click="showRevisions = !showRevisions">
              <View v-if="showRevisions" /><Hide v-else />{{ showRevisions ? '隐藏标记' : '显示标记' }}
            </button>
            <button :disabled="!openIssues.length" @click="stepIssue(-1)"><ArrowLeft />上一处</button>
            <button :disabled="!openIssues.length" @click="stepIssue(1)">下一处<ArrowRight /></button>
            <template v-if="canEdit">
              <template v-for="accept in [true, false]" :key="String(accept)">
                <button
                  :disabled="!currentIssue || !('status' in currentIssue) || currentIssue.status !== 'pending' || !linked(currentIssue)"
                  @click="decideReview([reviewId], accept)"
                >
                  <Check v-if="accept" /><Close v-else />{{ accept ? '采纳' : '拒绝' }}
                </button>
              </template>
              <button :disabled="!selected" @click="selected && comment(selected)"><ChatDotRound />新建批注</button>
            </template>
            <div class="rd-spacer" />
            <button v-if="inReview" @click="openTab('assistant')">返回 AI 助手</button>
            <template v-else>
              <button v-for="[key, label, count] in reviewTabs" :key="key" @click="openTab(key)">
                {{ label }} {{ count }}
              </button>
            </template>
          </div>
          <PdfEditor
            v-if="isPdf"
            ref="editor"
            :key="doc.id + '-' + editorEpoch"
            :id="doc.id"
            :revision="doc.revision"
            :content="doc.content"
            :client="client"
            :read-only="!canEdit || conflict || running"
            :working="busy"
            :comparing="!!candidate"
            :show-revisions="showRevisions"
            :highlights="candidate?.annotations?.highlights ?? temporary"
            :selected="selected"
            @ready="editorReady"
            @layout="layout = $event"
            @selection="selected = $event"
            @preview="previewPdf"
            @comment="comment"
            @issue="openResult([$event])"
            @ask="ask"
            @download="download().catch(report)"
          />
          <WordEditor
            v-else-if="doc.content.format === 'word-v1'"
            ref="editor"
            :key="editorEpoch"
            :toolbar-target="wordToolbar"
            :reviewing="reviewing && !candidate"
            :review-count="reviewCount"
            @review="toggleReview"
            @native="native = $event"
            @issue="pickIssue"
            :word-fonts="options.wordFonts"
            :content="doc.content"
            :read-only="!canEdit"
            :show-revisions="showRevisions"
            :highlights="candidate?.annotations?.highlights ?? temporary"
            @edit="wordChange"
            @ready="editorReady"
            @selection="selected = $event"
            @layout="layout = $event"
            @ask="ask"
            @comment="comment"
            @error="report"
          />
          <DocumentEditor
            v-else
            ref="editor"
            :key="doc.id"
            :title="doc.title"
            :content="doc.content"
            :read-only="!canEdit"
            :focus-id="focusId"
            :show-revisions="showRevisions"
            :highlights="candidate?.annotations?.highlights ?? temporary"
            @change="changed"
            @selection="selected = $event || undefined"
            @layout="layout = $event"
            @ask="ask"
            @issue="pickIssue"
            @comment="comment"
            @undo="history()"
            @redo="history(true)"
          />
          <ReviewMargin
            v-if="!isPdf && !candidate && layout && showRevisions && openIssues.length"
            :key="editorEpoch"
            :editor="editor"
            :items="openIssues"
            :layout="layout"
            :active="reviewId"
            :show-card="!inReview && !menu"
            @pick="pickIssue"
          >
            <ReviewCard
              v-if="currentIssue"
              :item="currentIssue"
              :position="position(currentIssue.blockId)"
              :editable="canEdit"
              :linked="linked(currentIssue)"
              :can-ask="!!agent && !running"
              floating
              v-on="cardEvents"
            />
          </ReviewMargin>
        </main>
        <section class="rd-canvas" v-if="candidate">
          <header v-if="candidate.content.format === 'pdf-v1'" class="rd-bar"><b>{{ candidate.label }}</b></header>
          <PdfEditor
            v-if="candidate.content.format === 'pdf-v1' && candidate.revision"
            ref="right"
            :id="doc.id"
            :revision="candidate.revision"
            :content="candidate.content"
            :client="client"
            read-only
            comparing
          />
          <WordEditor
            v-else-if="candidate.content.format === 'word-v1'"
            ref="right"
            :word-fonts="options.wordFonts"
            :content="candidate.content"
            read-only
            show-revisions
            @error="report"
          />
          <DocumentEditor
            v-else
            ref="right"
            :content="candidate.content"
            :title="candidate.title"
            read-only
            show-revisions
          />
        </section>
        <aside v-else-if="sidebar" class="rd-side">
          <header class="rd-side-head rd-row">
            <template v-if="tab === 'assistant'">
              <img class="rd-prism" :src="prismAvatar" alt="" />
              <b>AI 助手</b>
              <div class="rd-spacer" />
              <template v-if="client.defaultAssistant && !skill">
                <button title="新建对话" :disabled="running" @click="chooseChat()"><Plus /></button>
                <button title="历史对话" :disabled="running" :aria-expanded="menu === 'chats'" @click.stop="choose('chats')"><Clock /></button>
              </template>
            </template>
            <template v-else>
              <EditPen /><b>文档审阅</b>
              <div class="rd-spacer" />
              <button title="返回 AI 助手" @click="openTab('assistant')">
                <img class="rd-prism" :src="prismAvatar" alt="" />AI 助手
              </button>
            </template>
            <button title="收起侧栏" @click="sidebar = false"><Close /></button>
          </header>
          <div v-if="menu === 'chats' && tab === 'assistant'" class="rd-popup rd-chats">
            <b>历史对话</b>
            <small>仅保留本次打开文档期间此助手的对话</small>
            <button
              v-for="chat in historyForAgent"
              :key="chat.key"
              :class="{ active: activeChat?.key === chat.key }"
              @click="chooseChat(chat.key)"
            >
              <ChatDotRound />{{ (chat.messages[0]?.q || chat.draft || '文档任务').slice(0, 46) }}
            </button>
            <small v-if="!historyForAgent.length">暂无历史对话</small>
          </div>
          <nav v-if="inReview" class="rd-tabs">
            <button
              v-for="[key, label, count] in reviewTabs"
              :key="key"
              :class="{ active: tab === key }"
              @click="openTab(key)"
            >
              {{ label }}<small v-if="count">{{ count }}</small>
            </button>
          </nav>
          <div v-if="inReview" ref="reviewList" class="rd-stream">
            <template v-if="tab === 'reviews'">
              <div class="rd-row">
                <button
                  v-for="f in ['pending', 'handled'] as const"
                  :key="f"
                  :class="{ active: suggestionFilter === f }"
                  @click="suggestionFilter = f"
                >
                  {{ f === 'pending' ? '待处理' : '已处理' }}
                </button>
                <div class="rd-spacer" />
                <template v-if="pending.length && canEdit && suggestionFilter === 'pending'">
                  <button v-if="!isPdf"
                    @click="
                      decideReview(
                        pending.map((p) => p.id),
                        true,
                      )
                    "
                  >
                    全部采纳
                  </button>
                  <button
                    @click="
                      decideReview(
                        pending.map((p) => p.id),
                        false,
                      )
                    "
                  >
                    全部拒绝
                  </button>
                </template>
              </div>
            </template>
            <template v-if="tab === 'native'">
              <p class="rd-hint">打开时原件中的审阅记录仅供查看。无法唯一定位的内容请在桌面软件中核对。</p>
              <article v-for="entry in native" :key="entry.key">
                <b>{{ entry.author }} · {{ entry.kind === 'comment' ? '批注' : '修订' }}</b>
                <p>{{ entry.text }}</p>
                <button v-if="entry.pageIndex !== null" @click="editor?.revealNative?.(entry.key)">
                  定位到第 {{ entry.pageIndex + 1 }} 页
                </button>
              </article>
            </template>
            <template v-else>
              <p v-if="tab === 'reviews' && !reviews.length" class="rd-hint">
                暂无{{ suggestionFilter === 'pending' ? '待处理' : '已处理' }}的修订。
              </p>
              <p v-if="tab === 'comments' && !doc.content.comments.length" class="rd-hint">
                选中正文后点击「新建批注」记录意见。
              </p>
              <article
                v-for="item in tab === 'reviews' ? reviews : doc.content.comments"
                :key="item.id"
                :data-review-id="item.id"
                :class="{ marked: reviewId === item.id }"
              >
                <ReviewCard
                  :item="item"
                  :position="position(item.blockId)"
                  :editable="canEdit"
                  :linked="linked(item)"
                  :can-ask="!!agent && !running"
                  v-on="cardEvents"
                />
              </article>
            </template>
          </div>
          <div v-show="!inReview" ref="stream" class="rd-stream">
              <div class="rd-welcome" v-if="!replies.length">
                <img class="rd-prism" :src="prismAvatar" alt="" />
                <h3>{{ agent ? '一起处理这份文档' : '编辑与批注' }}</h3>
                <p>
                  {{
                    (isPdf && agent ? '选中文字后，AI 只读取所在页的文字。未选中时发送可读取的全文。图片不会随正文发送。修订需逐条预览确认。' : '') ||
                    agent?.description ||
                    (agent
                      ? '我可以读取当前正文、选区和排版。提出任务后，修改建议与批注会定位到原文。'
                      : '暂无可用智能体。你仍可编辑、对比文档和管理版本。')
                  }}
                </p>
              </div>
              <template v-for="(r, i) in replies" :key="i">
                <p v-if="r.q" class="rd-human">{{ r.q }}</p>
                <p v-if="r.status === 'stopped'" class="rd-hint">已停止接收</p>
                <p v-else-if="r.status === 'failed'" class="rd-hint">本次请求未完成</p>
                <article v-else-if="r.status === 'answered'">
                  <small>{{ r.subject }} · V{{ r.revision }}</small>
                  <p v-if="r.answer">{{ r.answer }}</p>
                  <div v-if="r.issues?.length && linkedIssues(r.issues).length" class="rd-results">
                    <b>审阅意见 · {{ linkedIssues(r.issues).length }} 处</b>
                    <button
                      v-for="(item, j) in linkedIssues(r.issues).slice(0, 5)"
                      :key="item.id"
                      :disabled="!linked(item)"
                      @click="reveal(item)"
                    >
                      <em>{{ j + 1 }}</em>
                      <span>{{ 'status' in item ? item.title || '修改建议' : item.text }}</span>
                      <small v-if="'status' in item && item.status !== 'pending'">
                        {{ item.status === 'accepted' ? '已采纳' : item.status === 'rejected' ? '已拒绝' : '原文已变化' }}
                      </small>
                      <small v-else-if="'resolved' in item && item.resolved">已解决</small>
                      <small v-else-if="'level' in item && item.level === 'high'" class="rd-risk">高风险</small>
                      <small v-else-if="'level' in item && item.level === 'medium'">中风险</small>
                      <ArrowRight v-else />
                    </button>
                    <button class="rd-link" @click="openResult(r.issues)">
                      查看全部审阅意见
                    </button>
                  </div>
                  <ControlledPanel
                    v-if="r.ui.length"
                    :items="r.ui"
                    :disabled="running || r.agent !== agentId || r.revision !== doc.revision"
                    @reply="compose($event.message + ' ' + JSON.stringify($event.values))"
                  />
                </article>
              </template>
              <p v-if="running" class="rd-hint" role="status">正在处理当前文档…</p>
          </div>
          <footer v-if="!inReview" class="rd-compose">
            <div class="rd-chips">
              <button v-if="selected" @click="compose('请润色选区并说明修改原因')">选区润色</button>
              <button v-else @click="compose('概括文档要点并标出对应段落')">提取要点</button>
              <button v-if="!isPdf && !selected && !replies.length && canEdit" @click="compose('请润色全文并逐处提出修改建议')">润色全文</button>
              <button v-if="!selected && !replies.length" @click="compose('请检查文档中的错误，逐项说明并标注原文')">检查错误</button>
              <button v-if="skill" :disabled="running" title="移除 Skill" @click="skill = undefined">
                {{ skill.name }} <Close />
              </button>
            </div>
            <div v-if="menu === 'attach'" class="rd-popup rd-up">
              <button @click="pick('reference')">添加参考文件</button
              ><button v-if="!isPdf" @click="attachCopy = !attachCopy">
                {{ attachCopy ? '取消发送' : '同时发送' }} DOCX 副本
              </button>
            </div>
            <div class="rd-box">
              <button class="rd-chip" v-if="selected" @click="selected = undefined">
                {{ isPdf ? '第 ' + selected.blockId.slice(4) + ' 页选区' : '选区' }} · {{ selected.quote.slice(0, 26) }} ×
              </button>
              <button class="rd-chip" v-if="attachCopy" @click="attachCopy = false">当前 DOCX ×</button>
              <button
                class="rd-chip"
                v-for="(f, i) in files"
                :key="i"
                @click="files = files.filter((_, j) => j !== i)"
              >
                {{ f.name }} ×
              </button>
              <textarea
                ref="composer"
                aria-label="文档对话"
                v-model="message"
                :disabled="!agent || running"
                maxlength="12000"
                :placeholder="!agent ? '请先配置可用智能体' : agentId ? '向智能体提问，或描述想对文档做的修改…' : '描述要起草、修改或润色的内容…'"
                @keydown.enter.exact="onEnter"
              />
              <div class="rd-row rd-compose-tools">
                <label
                  class="rd-agent"
                  :class="{ chosen: !!agentId && !!agent }"
                  :title="agentId ? agent?.name : client.defaultAssistant?.description"
                >
                  <User /><span>{{ agentId && agent ? agent.name : '智能体' }}</span>
                  <ArrowDown v-if="agents.length" class="rd-caret" />
                  <select v-model="agentId" :disabled="!agents.length || running" aria-label="智能体">
                    <option v-if="client.defaultAssistant" value="">不选择智能体 · 平台默认模型</option>
                    <option v-else-if="!agent" disabled value="">智能体</option>
                    <option v-for="a in agents" :key="a.id" :value="a.id">{{ a.name }}</option>
                  </select>
                </label>
                <button v-if="!skill" :disabled="running" title="挂载 Skill" @click="pick('skill')">
                  <Plus />Skill
                </button>
                <button v-if="client.upload" title="附件选项" @click.stop="choose('attach')">
                  <MoreFilled />
                </button>
                <div class="rd-spacer" />
                <button v-if="running" @click="stop">停止接收</button>
                <button
                  v-else
                  class="rd-primary"
                  title="发送"
                  :disabled="!agent || !message.trim() || busy"
                  @click="send"
                >
                  <ArrowUp />
                </button>
              </div>
            </div>
          </footer>
        </aside>
      </div>
    </template>
  </div>
</template>
<style scoped src="./workspace.css"></style>
