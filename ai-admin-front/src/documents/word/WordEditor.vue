<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { ChatDotRound, MagicStick, RefreshLeft, RefreshRight } from '@element-plus/icons-vue'
import type { Anchor, Block, DocContent, LayoutInfo, Suggestion } from '../types'
import type { NativeReview } from '../useWorkspace'
import type { DocumentOptions } from '../client'
import { validAnchor } from '../workspace'
import { bytesToBase64 } from '../office/binary'
import { validatePackage, wordPackage } from './package'
import { originalReviews, type OriginalReview } from '../office/docxImport'
import { openWord, WordProjection, type WordEditor } from './engine'

const props = defineProps<{
  content: DocContent
  readOnly?: boolean
  showRevisions?: boolean
  highlights?: Anchor[]
  toolbarTarget?: HTMLElement
  reviewing?: boolean
  reviewCount?: number
  wordFonts?: DocumentOptions['wordFonts']
}>()
const emit = defineEmits<{
  ready: []
  review: [boolean]
  issue: [string]
  native: [NativeReview[]]
  edit: [Block[]]
  selection: [Anchor | undefined]
  ask: [Anchor]
  comment: [Anchor]
  layout: [LayoutInfo]
  error: [unknown]
}>()
const host = ref<HTMLElement>(),
  ready = ref(false),
  failure = ref('')
const page = ref(1),
  pages = ref(0),
  zoom = ref(100),
  fonts = ref(false),
  menu = ref(false)
const selected = shallowRef<Anchor>()
const reviews = shallowRef<NativeReview[]>([])
let original: (OriginalReview & { blockId?: string })[] = []
const marks = ref<string[]>([])
const tools = ref('开始'),
  query = ref(''),
  replacement = ref(''),
  cursor = ref(-1)
const picker = ref<HTMLInputElement>(),
  rows = ref(3),
  columns = ref(3)
const family = ref(''),
  size = ref<number>(),
  line = ref(1)
const families = ref<string[]>([])
const standardSizes = [9, 10.5, 11, 12, 14, 15, 16, 18, 20, 22, 24, 26, 28, 36, 48, 72]
const fontSizes = computed(() =>
  size.value && !standardSizes.includes(size.value)
    ? [...standardSizes, size.value].sort((a, b) => a - b)
    : standardSizes,
)
const labels = { bold: '加粗', italic: '斜体', underline: '下划线', strike: '删除线' }
const aligns = ['left', 'center', 'right', 'justify'] as const
const abort = new AbortController()
let ed: WordEditor | undefined, index: WordProjection | undefined
let editing = false,
  layoutVersion = 0,
  timer: ReturnType<typeof setTimeout> | undefined
const locked = computed(() => !ready.value || props.readOnly)
function requireEditor() {
  if (!ready.value || !ed || !index) throw Error(failure.value || 'Word 编辑器尚未就绪')
  return { editor: ed, map: index }
}
function mode() {
  if (props.readOnly && tools.value === '插入') tools.value = '开始'
  if (!ed) return
  ed.setMode(props.readOnly ? 'view' : 'edit')
  ed.surface?.setEditable(!props.readOnly)
}
function readLayout(): LayoutInfo {
  const { editor, map } = requireEditor()
  const model = editor.surface!.layout()
  const blocks: LayoutInfo['blocks'] = []
  // Model geometry includes offscreen paragraphs. Emit each page fragment, in
  // page-local CSS pixels at 100% zoom, including paragraphs nested in tables.
  for (const p of model.pages) {
    function visit(entries: typeof p.fragments) {
      for (const item of entries) {
        if (item.kind === 'table') {
          for (const row of item.rows) for (const cell of row.cells) visit(cell.blocks)
          continue
        }
        const blockId = map.local(item.paragraphId)
        if (!blockId) continue
        const { x, y, width, height } = item.box
        const px = (n: number) => Math.round(((n * 4) / 3) * 100) / 100
        blocks.push({ blockId, page: p.index + 1, x: px(x), y: px(y), width: px(width), height: px(height) })
      }
    }
    visit(p.fragments)
  }
  return { layoutId: 'word-' + model.revision + '-' + layoutVersion, pages: model.pages.length, blocks }
}
function updateLayout() {
  if (!ready.value || !ed) return
  layoutVersion++
  const layout = readLayout()
  pages.value = layout.pages
  zoom.value = Math.round(ed.getZoom() * 100)
  if (original.length) {
    // Bind only a unique, still-matching paragraph. Never guess from an ordinal or a duplicate.
    const current = new Map(props.content.blocks.map(b => [b.id, b.text]))
    const pagesById = new Map<string, number | null>()
    for (const b of layout.blocks) {
      const page = b.page - 1
      pagesById.set(b.blockId, pagesById.has(b.blockId) && pagesById.get(b.blockId) !== page ? null : page)
    }
    reviews.value = original.map(({ kind, author, text, paragraph, blockId }, i) => {
      const pageIndex = blockId && current.get(blockId) === paragraph ? pagesById.get(blockId) ?? null : null
      return { key: String(i), kind, author, text, pageIndex }
    })
    emit('native', reviews.value)
  }
  emit('layout', layout)
}
function later() {
  clearTimeout(timer)
  timer = setTimeout(updateLayout, 180)
}
function selection() {
  if (!ed || !index || !ready.value) return
  selected.value = index.selection()
  emit('selection', selected.value)
  const state = ed.snapshot()
  family.value = state.formatting?.fontFamily ?? ''
  size.value = state.formatting?.fontSizePt
  marks.value = Object.keys(labels).filter((mark) => ed!.isActive({ type: 'toggleMark', mark }))
  page.value = ed.getCurrentPage()
  if (state.zoom) zoom.value = Math.round(state.zoom * 100)
}
// Match painted ranges to immutable workbench ids, including split ranges in a paragraph.
let markIds: Array<string | undefined> = []
function markFor(i: number) {
  return markIds[i]
}
function revealMark(event: MouseEvent) {
  if (!ed || selected.value || !props.showRevisions) return
  const hit = ed.getHighlightsAt(event.clientX, event.clientY).find(h => h.name === 'reachai' && markFor(h.index))
  if (hit) emit('issue', markFor(hit.index)!)
}
function revealNative(key: string) {
  const item = reviews.value.find(r => r.key === key)
  if (!ed || !item || item.pageIndex === null) return
  ed.scrollToPage(item.pageIndex + 1)
}
function highlight() {
  if (!ready.value || !ed || !index) return
  const notes = [
    ...(props.highlights || []),
    ...(props.showRevisions
      ? [
          ...props.content.suggestions.filter((s) => s.status === 'pending'),
          ...props.content.comments.filter((c) => !c.resolved),
        ]
      : []),
  ]
  markIds = []
  const ranges = notes.filter((a) => validAnchor(props.content, a)).flatMap((a) => {
    const parts = index!.ranges(a)
    for (const _part of parts) markIds.push('id' in a && typeof a.id === 'string' ? a.id : undefined)
    return parts
  })
  if (ranges.length) ed.setHighlights('reachai', ranges, { color: 'rgba(255,186,48,.35)' })
  else ed.clearHighlights('reachai')
}
watch(() => props.readOnly, mode, { flush: 'sync' })
watch(() => [props.content, props.highlights, props.showRevisions], highlight)
function locate(a: string | Anchor) {
  const { editor, map } = requireEditor()
  if (typeof a === 'string') editor.scrollToBlock(map.nativeId(a))
  else map.select(a)
}
function exec(cmd: Parameters<WordEditor['exec']>[0]) {
  if (!ed || locked.value) return
  const result = ed.exec(cmd)
  if (!result.ok) return emit('error', Error('当前选区无法执行此操作'))
  ed.focus()
  selection()
}
function search(replace = false) {
  if (!ed || !query.value || (replace && locked.value)) return
  const matches = ed.findMatches(query.value, { matchCase: true })
  if (!matches.length) {
    cursor.value = -1
    return
  }
  if (!replace || cursor.value < 0) cursor.value = (cursor.value + 1) % matches.length
  const match = matches[cursor.value % matches.length]
  if (!ed.selectMatch(match).ok) return emit('error', Error('无法定位匹配文字'))
  if (replace) {
    exec({ type: 'replaceMatch', match, text: replacement.value })
    cursor.value = -1
  }
}
async function image() {
  const file = picker.value?.files?.[0],
    editor = ed
  if (!file || locked.value || !editor) return
  picker.value!.value = ''
  const revision = editor.getDocumentHandle().revision
  try {
    const mime = file.type
    if (file.size > 4 * 1024 * 1024 || (mime !== 'image/png' && mime !== 'image/jpeg'))
      throw Error('请选择 4 MiB 以内的 PNG 或 JPEG 图片')
    const data = new Uint8Array(await file.arrayBuffer())
    const bitmap = await createImageBitmap(file)
    const widthPoints = Math.min(390, bitmap.width * 0.75)
    const heightPoints = (widthPoints * bitmap.height) / bitmap.width
    bitmap.close()
    if (abort.signal.aborted || locked.value) return
    const result = await editor.executeImageCommand({
      type: 'insertImage',
      data,
      mime,
      widthPoints,
      heightPoints,
      expectedPackageRevision: revision,
    })
    if (!result.ok) throw Error('未能插入图片，请检查光标位置和文件格式')
  } catch (e) {
    emit('error', e)
  }
}
function replace(items: Suggestion[], expected: Block[]) {
  const { editor, map } = requireEditor()
  if (locked.value) throw Error('文档只读')
  const prior = editor.getDocumentHandle().revision
  editing = true
  try {
    editor.setMode('edit')
    map.replace(items)
    const actual = map.read()
    if (
      actual.length !== expected.length ||
      actual.some((p, i) => p.text !== expected[i].text || p.id !== expected[i].id)
    ) {
      if (editor.getDocumentHandle().revision !== prior) editor.exec({ type: 'undo' })
      throw Error('修改后的 Word 正文与预期不符，已停止应用')
    }
  } finally {
    mode()
    editing = false
    later()
  }
}
function flush() {
  ed?.surface?.flushPendingInput()
}
async function capture() {
  const { editor } = requireEditor()
  const revision = editor.getDocumentHandle().revision
  const bytes = new Uint8Array(await editor.save())
  if (abort.signal.aborted || editor.getDocumentHandle().revision !== revision)
    throw Error('Word 内容已变化，请重新保存')
  return bytesToBase64(validatePackage(bytes))
}
defineExpose({ locate, getLayout: readLayout, capture, replace, flush, markFor, revealNative })
const toolNames = computed(() => [
  '开始', ...(!props.readOnly ? ['插入'] : []), ...(props.toolbarTarget ? ['审阅'] : []), '查找',
])
function selectTool(name: string) {
  if (name !== '审阅') tools.value = name
  emit('review', name === '审阅')
}
function resize(by: number) {
  if (!ed) return
  if (!by) ed.setZoomMode({ type: 'fit', fit: 'pageWidth', maxZoom: 1 })
  else ed.setZoom(Math.max(0.25, Math.min(3, ed.getZoom() + by)))
  updateLayout()
}
async function allowFonts() {
  if (!ed) return
  try {
    await ed.setLocalFonts('read')
    const access = await ed.requestLocalFontAccess()
    if (access !== 'granted') throw Error('未获得本机字体访问权限，仍使用浏览器替代字体')
    fonts.value = true
    later()
  } catch (e) {
    emit('error', e)
  }
}
onMounted(async () => {
  try {
    const supplied = await props.wordFonts?.()
    if (abort.signal.aborted) return
    const { bytes, archive, mainDocPath } = wordPackage(props.content)
    try {
      const entries = originalReviews(archive, mainDocPath)
      if (entries.length) {
        const unique = new Map<string, string | undefined>()
        for (const b of props.content.blocks) unique.set(b.text, unique.has(b.text) ? undefined : b.id)
        original = entries.map(entry => ({ ...entry, blockId: entry.paragraph ? unique.get(entry.paragraph) : undefined }))
      }
    } catch {
      emit('error', Error('无法读取原文件的审阅记录，请在桌面软件中核对'))
    }
    const instance = await openWord(host.value!, bytes, abort.signal, supplied)
    if (abort.signal.aborted) {
      instance.destroy()
      return
    }
    ed = instance
    index = new WordProjection(ed, props.content.blocks)
    families.value = [
      ...new Set([
        '宋体',
        '黑体',
        '微软雅黑',
        '仿宋',
        '楷体',
        'Times New Roman',
        'Arial',
        ...ed.getDocumentFonts(),
      ]),
    ]
    await document.fonts.ready
    if (abort.signal.aborted) return
    const complete = () =>
      (ed!.surface as typeof instance.surface & { reachCompleteOpen(): boolean }).reachCompleteOpen()
    complete()
    let key = '',
      stable = 0
    for (let i = 0; i < 60 && stable < 4; i++) {
      await new Promise((resolve) => setTimeout(resolve, 100))
      if (abort.signal.aborted) return
      if (complete()) stable = 0
      const next = ed
        .surface!.layout()
        .pages.map((p) => p.fragments[p.fragments.length - 1]?.id || p.id)
        .join('|')
      stable = next && key === next && !ed.fontMeasurement().resolving ? stable + 1 : 0
      key = next
    }
    if (stable < 4) throw Error('Word 分页尚未稳定，暂不允许编辑')
    ready.value = true
    mode()
    ed.on('change', (change) => {
      if (change.source || editing || !index || props.readOnly) return
      emit('edit', index.read())
      later()
    })
    ed.on('selectionChange', selection)
    highlight()
    updateLayout()
    selection()
    emit('ready')
  } catch (e) {
    if (abort.signal.aborted) return
    ready.value = false
    ed?.destroy()
    ed = undefined
    failure.value = e instanceof Error ? e.message : 'Word 打开失败'
    emit('error', e)
  }
})
onBeforeUnmount(() => {
  abort.abort()
  clearTimeout(timer)
  ready.value = false
  ed?.destroy()
  ed = undefined
})
</script>
<template>
  <div class="word-shell">
    <!-- The primary editor shares the file bar. A comparison pane keeps its own controls. -->
    <Teleport :to="toolbarTarget" :disabled="!toolbarTarget">
      <div class="word-tools word-tabs" role="toolbar" aria-label="Word 编辑" @mousedown.prevent>
        <button
          v-for="name in toolNames"
          :key="name"
          :class="{ active: (reviewing ? '审阅' : tools) === name }"
          @click="selectTool(name)"
        >
          {{ name }}<small v-if="name === '审阅' && reviewCount">{{ reviewCount }}</small>
        </button>
        <template v-if="!readOnly">
          <i />
          <button title="撤销" :disabled="locked" @click="exec({ type: 'undo' })"><RefreshLeft /></button>
          <button title="重做" :disabled="locked" @click="exec({ type: 'redo' })"><RefreshRight /></button>
          <button title="添加批注" :disabled="!selected" @click="selected && emit('comment', selected)">
            <ChatDotRound /><span>批注</span>
          </button>
        </template>
        <button v-if="selected && toolbarTarget" title="带选区提问" @click="emit('ask', selected)">
          <MagicStick />
        </button>
      </div>
    </Teleport>
    <div
      class="word-tools"
      v-if="!reviewing && tools === '开始' && !readOnly"
      @mousedown="($event.target as Element).closest('button') && $event.preventDefault()"
    >
      <select
        aria-label="字体"
        v-model="family"
        @change="exec({ type: 'setMarkAttr', mark: 'fontFamily', attr: 'family', value: family })"
      >
        <option value="" disabled>字体</option>
        <option v-for="face in families" :key="face">{{ face }}</option>
      </select>
      <select
        aria-label="字号"
        v-model="size"
        @change="size && exec({ type: 'setMarkAttr', mark: 'fontSize', attr: 'val', value: size * 2 })"
      >
        <option :value="undefined" disabled>字号</option>
        <option
          v-for="pt in fontSizes"
          :value="pt"
          :key="pt"
        >
          {{ pt }}
        </option>
      </select>
      <button
        v-for="(label, mark) in labels"
        :key="mark"
        :disabled="locked"
        :class="['mark', mark, { active: marks.includes(mark) }]"
        :aria-pressed="marks.includes(mark)"
        :title="label"
        @click="exec({ type: 'toggleMark', mark })"
      >
        {{ { bold: 'B', italic: 'I', underline: 'U', strike: 'S' }[mark] }}
      </button>
      <button title="增大字号" :disabled="locked" @click="exec({ type: 'increaseFontSize' })">A+</button>
      <button title="减小字号" :disabled="locked" @click="exec({ type: 'decreaseFontSize' })">A−</button>
      <i />
      <button
        v-for="(align, i) in aligns"
        :key="align"
        :disabled="locked"
        @click="exec({ type: 'setAlignment', align })"
      >
        {{ ['左对齐', '居中', '右对齐', '两端对齐'][i] }}
      </button>
      <select
        aria-label="行距"
        v-model="line"
        @change="exec({ type: 'setLineSpacing', rule: 'multiple', value: line })"
      >
        <option v-for="l in [1, 1.15, 1.25, 1.5, 2]" :key="l" :value="l">{{ l }} 倍</option>
      </select>
    </div>
    <div class="word-tools" v-if="!reviewing && tools === '插入' && !readOnly">
      <button @click="exec({ type: 'insertBreak', kind: 'page' })">分页符</button>
      <button @click="picker?.click()">图片</button
      ><input hidden type="file" accept="image/png,image/jpeg" ref="picker" @change="image" /> <i /><input
        type="number"
        min="1"
        max="50"
        aria-label="行数"
        v-model.number="rows"
      />
      行 <input type="number" min="1" max="20" aria-label="列数" v-model.number="columns" /> 列
      <button
        :disabled="
          !Number.isInteger(rows) ||
          !Number.isInteger(columns) ||
          rows < 1 ||
          rows > 50 ||
          columns < 1 ||
          columns > 20
        "
        @click="exec({ type: 'insertTable', rows, cols: columns })"
      >
        插入表格
      </button>
      <button @click="exec({ type: 'insertRow', where: 'below' })">下方插入行</button>
      <button @click="exec({ type: 'insertColumn', where: 'right' })">右侧插入列</button>
    </div>
    <div class="word-tools" v-if="!reviewing && tools === '查找'">
      <input
        placeholder="查找文字"
        v-model="query"
        @input="cursor = -1"
        @keydown.enter.stop.prevent="!$event.isComposing && search()"
      />
      <button :disabled="!query" @click="search()">下一处</button>
      <template v-if="!readOnly">
        <input placeholder="替换为" v-model="replacement" />
        <button :disabled="!query || cursor < 0" @click="search(true)">替换此处</button>
      </template>
    </div>
    <!-- EigenPal discovers this scroll container for fit-to-width and page navigation. -->
    <div class="word-viewport docx-editor__scroll-container" @click.capture="revealMark" @scroll.capture="ed && (page = ed.getCurrentPage())">
      <div ref="host" class="word-pages docx-editor" />
    </div>
    <div v-if="!ready" class="word-wait" role="status">{{ failure || '正在加载字体与 Word 版面…' }}</div>
    <div v-if="menu" class="word-review">
      <div class="word-tools">
        <strong>文件内的修订和批注</strong><button @click="menu = false">关闭</button>
      </div>
      <div v-for="item in reviews" :key="item.key" class="word-item">
        <button
          :disabled="item.pageIndex === null"
          @click="item.pageIndex !== null && ed?.scrollToPage(item.pageIndex + 1)"
        >
          {{ item.kind === 'comment' ? '批注' : '修订' }} · {{ item.author }}　{{ item.text.slice(0, 80) }}
        </button>
      </div>
    </div>
    <div v-if="ready" class="word-tools word-foot">
      <span>第 {{ page }} / {{ pages }} 页</span>
      <button v-if="reviews.length && !toolbarTarget" @click="menu = !menu">原生审阅 {{ reviews.length }}</button>
      <span v-if="wordFonts">宿主字体</span>
      <button v-else title="在支持的浏览器中授权读取本机字体以改善排版" @click="allowFonts">
        {{ fonts ? '已启用本机字体' : '使用本机字体' }}
      </button>
      <button title="缩小" @click="resize(-0.1)">−</button
      ><button title="适应宽度" @click="resize(0)">{{ zoom }}%</button
      ><button title="放大" @click="resize(0.1)">＋</button>
    </div>
  </div>
</template>
<style scoped>
.word-shell {
  display: flex;
  flex-direction: column;
  min-height: 0;
  flex: 1;
  position: relative;
}
.word-viewport {
  min-height: 0;
  flex: 1;
  overflow: auto;
  background: color-mix(in srgb, var(--line) 34%, var(--tint));
  position: relative;
  isolation: isolate;
  padding-block: 12px;
  scrollbar-gutter: stable both-edges;
}
.word-pages {
  /* The engine sizes the host at the current zoom. Keep its origin reachable on overflow. */
  flex: none;
  margin-inline: auto;
  min-height: 100%;
  position: relative;
}
.word-pages :deep(.docx-page) {
  color-scheme: light;
  background: white;
  box-shadow: 0 1px 5px color-mix(in srgb, var(--ink) 13%, transparent);
}
.word-tools {
  display: flex;
  gap: 3px;
  align-items: center;
  flex: none;
  white-space: nowrap;
  overflow-x: auto;
  padding: 4px 10px;
  scrollbar-width: thin;
  background: var(--paper);
  border-bottom: 1px solid var(--line);
}
.word-tabs {
  height: 40px;
  box-sizing: border-box;
}
.word-tabs small {
  color: var(--iris);
  font-weight: 650;
}
.word-tabs svg {
  width: 16px;
  height: 16px;
}
.word-tabs button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
}
@container (max-width: 690px) {
  .word-tabs button span {
    display: none;
  }
  .word-tabs button[title] {
    padding-inline: 5px;
  }
}
.word-tools strong {
  color: var(--iris);
  padding: 0 7px;
}
.word-tools select,
.word-tools input {
  max-width: 130px;
  border: 1px solid var(--line);
  border-radius: 5px;
  padding: 4px 6px;
  font-size: 13px;
  color: var(--ink);
  background: var(--paper);
}
.word-tools input[type='number'] {
  width: 65px;
}
:is(.word-tools, .word-item) button {
  font: inherit;
  font-size: 13px;
  line-height: 20px;
  border: 0;
  border-radius: 7px;
  cursor: pointer;
  color: var(--ink);
  background: transparent;
  padding: 5px 8px;
  min-width: 28px;
  flex: none;
}
:is(.word-tools, .word-item) button:disabled {
  opacity: 0.45;
  cursor: default;
}
:is(.word-tools, .word-item) button:focus-visible {
  outline: 2px solid var(--iris);
  outline-offset: -2px;
}
:is(.word-tools, .word-item) button.active,
:is(.word-tools, .word-item) button:enabled:hover {
  color: var(--iris);
  background: var(--soft);
}
:is(.word-tools, .word-item) button.active {
  font-weight: 600;
}
.word-tools i {
  height: 17px;
  border-left: 1px solid var(--line);
  margin: 0 5px;
}
.word-tools .mark {
  font:
    16px Georgia,
    serif;
}
.word-tools .bold {
  font-weight: 700;
}
.word-tools .italic {
  font-style: italic;
}
.word-tools .underline {
  text-decoration: underline;
}
.word-tools .strike {
  text-decoration: line-through;
}
.word-foot {
  border-top: 1px solid var(--line);
  border-bottom: 0;
  padding: 1px 12px;
  color: var(--muted);
  font-size: 12px;
}
.word-foot span {
  margin-right: auto;
}
.word-foot button {
  font-size: 12px;
}
.word-wait {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  color: var(--muted);
  background: var(--tint);
  padding: 24px;
}
.word-review {
  position: absolute;
  bottom: 44px;
  right: 12px;
  z-index: 3;
  max-height: 60%;
  max-width: min(380px, 95%);
  overflow: auto;
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: 10px;
}
.word-item {
  padding: 8px;
  border-bottom: 1px solid var(--line);
}
.word-item button {
  white-space: normal;
  text-align: left;
}
</style>
