<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import {
  ArrowLeft,
  ArrowRight,
  Search,
  Minus,
  Plus,
  Download,
  Close,
  ChatDotRound,
  MagicStick,
  RefreshRight,
} from '@element-plus/icons-vue'
import type { WorkspaceClient } from '../client'
import type { Anchor, DocContent, LayoutInfo } from '../types'
import { nearestGlyph, pdfLayout, regions, searchPdf, type Glyph, type PdfPage } from './model'

const props = defineProps<{
  content: DocContent
  id: string
  revision: number
  client: WorkspaceClient
  readOnly: boolean
  comparing?: boolean
  working?: boolean
  selected?: Anchor
  showRevisions?: boolean
  highlights?: Anchor[]
}>()
const emit = defineEmits<{
  selection: [anchor?: Anchor]
  preview: [anchor: Anchor, replacement: string]
  comment: [anchor: Anchor]
  ask: [anchor: Anchor]
  issue: [id: string]
  layout: [layout: LayoutInfo]
  ready: []
  download: []
}>()
const page = ref(1)
const current = computed(() => props.content.blocks[page.value - 1])
const layout = computed(() => pdfLayout(props.content, props.id, props.revision))
const view = shallowRef<PdfPage>()
const loading = ref(false)
const failure = ref('')
const query = ref('')
const replacement = ref('')
const occurrence = ref(-1)
const matches = computed(() => searchPdf(props.content, query.value))
const zoom = ref(0)
const viewport = ref<HTMLElement>()
const paper = ref<HTMLElement>()
const input = ref<HTMLInputElement>()
const marker = ref<Anchor>()
const focus = computed(() => (props.comparing ? marker.value : (props.selected ?? marker.value)))
const active = computed(() => (focus.value?.blockId === current.value?.id ? focus.value : undefined))
const details = computed(() => view.value?.glyphs.find((g) => g[0] === active.value?.start))
const editable = computed(() => !props.readOnly && !view.value?.rotated && !!details.value && !loading.value)
const cache = new Map<number, PdfPage>()
let ticket = 0
let drag: Glyph | undefined

function select(anchor?: Anchor) {
  if (!sameAnchor(anchor, focus.value)) replacement.value = ''
  marker.value = anchor
  if (!props.comparing)
    emit(
      'selection',
      anchor && {
        blockId: anchor.blockId,
        start: anchor.start,
        end: anchor.end,
        quote: anchor.quote,
      },
    )
}
function sameAnchor(a?: Anchor, b?: Anchor) {
  return a?.blockId === b?.blockId && a?.start === b?.start && a?.end === b?.end && a?.quote === b?.quote
}
watch(
  () => props.comparing,
  () => {
    marker.value = undefined
  },
)
watch(
  () => props.selected,
  (a, prev) => {
    if (!a && prev) marker.value = undefined
    if (a && !sameAnchor(a, prev)) replacement.value = ''
  },
)
function position() {
  const frame = viewport.value,
    sheet = paper.value,
    g = details.value,
    block = current.value
  if (!frame || !sheet || !block) return
  if (!g) {
    frame.scrollTop = frame.scrollLeft = 0
    return
  }
  const scale = sheet.clientWidth / block.width!
  frame.scrollTop = sheet.offsetTop + g[3] * scale - frame.clientHeight * 0.4
  frame.scrollLeft = sheet.offsetLeft + g[2] * scale - frame.clientWidth * 0.38
}
async function load() {
  const job = ++ticket,
    number = page.value
  loading.value = true
  failure.value = ''
  drag = undefined
  view.value = undefined
  try {
    const result =
      cache.get(number) ||
      (await props.client.command({
        action: 'PDF_PAGE',
        id: props.id,
        revision: props.revision,
        page: number,
      }))
    if (ticket !== job) return
    cache.set(number, result)
    if (cache.size > 3) cache.delete(cache.keys().next().value!)
    view.value = result
    await nextTick()
    if (ticket !== job) return
    position()
    emit('layout', layout.value)
    emit('ready')
  } catch (ex) {
    if (ticket === job) {
      const e = ex as { response?: { data?: { message?: string } }; message?: string }
      failure.value = e.response?.data?.message || e.message || '无法读取这一页'
    }
  } finally {
    if (job === ticket) loading.value = false
  }
}
watch(
  () => props.content.originalPdf,
  () => {
    cache.clear()
    query.value = ''
    occurrence.value = -1
    marker.value = undefined
    replacement.value = ''
    page.value = Math.min(props.content.blocks.length, page.value)
    void load()
  },
  { immediate: true },
)
watch(
  () => props.revision,
  () => emit('layout', layout.value),
)
onBeforeUnmount(() => {
  ticket++
  cache.clear()
})

function go(n: number, anchor?: Anchor) {
  if (!Number.isInteger(n) || n < 1 || n > props.content.blocks.length) return
  select(anchor)
  if (n !== page.value) {
    page.value = n
    void load()
  } else void nextTick(position)
}
function enterPage(e: Event) {
  const field = e.target as HTMLInputElement
  go(Number(field.value))
  field.value = String(page.value)
}
function locate(a: string | Anchor) {
  const id = typeof a === 'string' ? a : a.blockId
  const i = props.content.blocks.findIndex((b) => b.id === id)
  if (i >= 0) go(i + 1, typeof a === 'string' ? undefined : a)
}
function find(by: number) {
  const count = matches.value.length
  if (!count) return
  occurrence.value = occurrence.value < 0 ? (by < 0 ? count - 1 : 0) : (occurrence.value + by + count) % count
  locate(matches.value[occurrence.value])
}
watch(query, () => {
  occurrence.value = -1
})
function scale(by: number) {
  const ratio = (paper.value?.clientWidth || 0) / (current.value?.width || 1)
  zoom.value = by ? Math.min(3.5, Math.max(0.4, (zoom.value || ratio) * by)) : 0
  void nextTick(position)
}
function hit(e: PointerEvent) {
  const box = paper.value!.getBoundingClientRect()
  return nearestGlyph(
    view.value?.glyphs || [],
    ((e.clientX - box.left) * current.value.width!) / box.width,
    ((e.clientY - box.top) * current.value.height!) / box.height,
  )
}
function startDrag(e: PointerEvent) {
  if (e.button !== 0 || props.comparing || loading.value || props.working) return
  drag = hit(e)
  if (!drag) {
    select()
    return
  }
  paper.value?.setPointerCapture(e.pointerId)
  updateDrag(e)
}
function updateDrag(e: PointerEvent) {
  if (!drag) return
  const g = hit(e)
  if (!g || Math.abs(g[3] - drag[3]) > Math.max(2, drag[6] * 0.48)) return
  const start = Math.min(g[0], drag[0]),
    end = Math.max(g[1], drag[1])
  const quote = current.value.text.slice(start, end)
  if (quote.includes('\n') || end - start > 240) return
  select({ blockId: current.value.id, start, end, quote })
}
function finishDrag(e: PointerEvent) {
  if (!drag) return
  updateDrag(e)
  drag = undefined
  if (editable.value) void nextTick(() => input.value?.focus({ preventScroll: true }))
}
const markings = computed(() => {
  const glyphs = view.value?.glyphs || [],
    block = current.value
  if (!glyphs.length || !block) return []
  const boxes: Array<{ key: string; id?: string; style: Record<string, string> }> = []
  function paint(a: Anchor, key: string, id?: string) {
    if (a.blockId !== block.id) return
    for (const [x, y, r, b] of regions(glyphs, a)) {
      boxes.push({
        key,
        id,
        style: {
          left: (x / block.width!) * 100 + '%',
          top: (y / block.height!) * 100 + '%',
          width: ((r - x) / block.width!) * 100 + '%',
          height: ((b - y) / block.height!) * 100 + '%',
        },
      })
    }
  }
  if (props.showRevisions && !props.comparing) {
    for (const item of props.content.suggestions)
      if (item.status === 'pending') paint(item, 'suggestion', item.id)
    for (const item of props.content.comments)
      if (!item.resolved && block.text.slice(item.start, item.end) === item.quote)
        paint(item, 'comment', item.id)
  }
  for (const item of props.highlights || []) paint(item, 'suggestion')
  if (active.value) paint(active.value, 'selected')
  return boxes
})
function preview() {
  if (active.value && editable.value && replacement.value.trim())
    emit('preview', active.value, replacement.value)
}
defineExpose({ locate, getLayout: () => layout.value })
</script>

<template>
  <section class="pdf-editor" aria-label="PDF 编辑器">
    <div class="pdf-tools" role="toolbar" aria-label="PDF 页面与查找">
      <div class="pdf-pack">
        <button aria-label="上一页" :disabled="page === 1 || loading" @click="go(page - 1)">
          <ArrowLeft />
        </button>
        <input
          class="pdf-number"
          aria-label="PDF 页码"
          inputmode="numeric"
          :value="page"
          @change="enterPage"
          @keydown.enter="($event.target as HTMLInputElement).blur()"
        />
        <span>/ {{ content.blocks.length }}</span>
        <button
          aria-label="下一页"
          :disabled="page === content.blocks.length || loading"
          @click="go(page + 1)"
        >
          <ArrowRight />
        </button>
      </div>
      <div class="pdf-pack">
        <button aria-label="缩小" @click="scale(0.85)"><Minus /></button>
        <button title="适应宽度" @click="scale(0)">{{ zoom ? Math.round(zoom * 75) + '%' : '适宽' }}</button>
        <button aria-label="放大" @click="scale(1.18)"><Plus /></button>
      </div>
      <div class="pdf-search">
        <Search />
        <input
          v-model="query"
          type="search"
          placeholder="查找原文"
          aria-label="查找 PDF 原文"
          maxlength="120"
          @keydown.enter.prevent="!$event.isComposing && find($event.shiftKey ? -1 : 1)"
        />
        <span v-if="query"
          >{{ occurrence + 1 }}/{{ matches.length }}{{ matches.length === 2000 ? '+' : '' }}</span
        >
        <button aria-label="上一个匹配" :disabled="!matches.length" @click="find(-1)"><ArrowLeft /></button>
        <button aria-label="下一个匹配" :disabled="!matches.length" @click="find(1)"><ArrowRight /></button>
      </div>
      <button v-if="!comparing" title="下载当前 PDF" aria-label="下载 PDF" @click="emit('download')">
        <Download />导出
      </button>
    </div>
    <div
      ref="viewport"
      class="pdf-viewport"
      tabindex="0"
      aria-label="PDF 画布"
      @keydown.page-down.prevent="go(page + 1)"
      @keydown.page-up.prevent="go(page - 1)"
    >
      <p v-if="failure" class="pdf-message" role="alert">
        {{ failure }} <button @click="load"><RefreshRight />重试</button>
      </p>
      <p v-else-if="loading && !view" class="pdf-message" role="status">正在读取第 {{ page }} 页…</p>
      <div
        v-if="view && current"
        ref="paper"
        class="pdf-page"
        :class="{ selectable: !!view.glyphs.length && !comparing }"
        :style="{
          width: zoom ? current.width! * zoom + 'px' : 'min(100%, 1040px)',
          aspectRatio: current.width + '/' + current.height,
        }"
        @pointerdown="startDrag"
        @pointermove="updateDrag"
        @pointerup="finishDrag"
        @pointercancel="drag = undefined"
      >
        <img :src="'data:image/png;base64,' + view.image" :alt="'PDF 第 ' + page + ' 页'" draggable="false" />
        <span class="pdf-reader">{{ current.text }}</span>
        <span v-for="(box, i) in markings" :key="i" class="pdf-mark" :class="box.key" :style="box.style">
          <button
            v-if="box.id"
            aria-label="查看审阅意见"
            @pointerdown.stop
            @click.stop="emit('issue', box.id!)"
          />
        </span>
      </div>
    </div>
    <div class="pdf-foot">
      <template v-if="active && !comparing">
        <span class="pdf-quote" :title="active.quote">{{ active.quote }}</span>
        <small v-if="details" :title="'X ' + details[2] + ' · Y ' + details[3] + ' pt'"
          >{{ details[7] }} · {{ details[6] }} pt</small
        >
        <template v-if="!readOnly || working">
          <input
            ref="input"
            v-model="replacement"
            placeholder="替换为…"
            aria-label="PDF 替换文字"
            maxlength="120"
            :disabled="!editable"
            @keydown.enter.prevent="!$event.isComposing && preview()"
          />
          <button
            class="primary"
            :disabled="!editable || !replacement.trim() || replacement === active.quote"
            @click="preview"
          >
            {{ working ? '核验中…' : '预览修改' }}
          </button>
          <button title="添加批注" :disabled="!editable" @click="emit('comment', active)">
            <ChatDotRound />
          </button>
        </template>
        <button title="带选区询问 AI" @click="emit('ask', active)"><MagicStick />问 AI</button>
        <button title="取消选区" @click="select()"><Close /></button>
      </template>
      <template v-else>
        <strong>PDF</strong>
        <span v-if="view?.rotated">旋转页面仅供查看</span>
        <span v-else-if="view && !view.glyphs.length">此页没有可选文字，扫描图像仅供查看</span>
        <span v-else-if="comparing">按物理页对照版本</span>
        <span v-else>{{
          readOnly ? '拖选同一行文字后可询问 AI' : '横向拖选文字，或查找原文后按回车修改'
        }}</span>
        <small v-if="current">{{ current.width }} × {{ current.height }} pt</small>
      </template>
    </div>
  </section>
</template>
<style scoped>
.pdf-editor {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  color: var(--ink);
  background: var(--tint);
  container-type: inline-size;
}
.pdf-tools,
.pdf-foot,
.pdf-search,
.pdf-pack,
button {
  display: flex;
  align-items: center;
  gap: 5px;
}
.pdf-tools,
.pdf-foot {
  flex-wrap: wrap;
  background: var(--paper);
  padding: 8px 12px;
  color: var(--muted);
  font-size: 13px;
  gap: 8px;
  border-block: 1px solid var(--line);
}
.pdf-tools {
  border-top: 0;
}
.pdf-foot {
  border-bottom: 0;
  min-height: 48px;
}
.pdf-pack {
  gap: 2px;
}
.pdf-search {
  border: 1px solid var(--line);
  background: var(--tint);
  border-radius: 8px;
  padding-left: 9px;
  margin-left: auto;
  max-width: 100%;
  min-width: 170px;
}
input,
button {
  font: inherit;
  background: none;
  color: inherit;
  border: 0;
  min-width: 0;
  box-sizing: border-box;
}
input {
  padding: 6px 8px;
  border-radius: 6px;
  border: 1px solid var(--line);
  color: var(--ink);
  background: var(--paper);
}
.pdf-number {
  width: 44px;
  text-align: center;
}
.pdf-search input {
  flex: 1;
  width: 128px;
  min-width: 55px;
  background: none;
  border: none;
}
button {
  justify-content: center;
  border-radius: 7px;
  padding: 6px;
  cursor: pointer;
  white-space: nowrap;
}
button:disabled {
  opacity: 0.45;
  cursor: default;
}
button:not(:disabled):hover {
  background: var(--soft);
  color: var(--iris);
}
svg {
  width: 16px;
  height: 16px;
  flex: none;
}
.pdf-viewport {
  position: relative;
  overflow: auto;
  min-height: 0;
  flex: 1;
  padding: 18px 24px;
  overscroll-behavior: contain;
}
.pdf-page {
  position: relative;
  margin: auto;
  user-select: none;
  box-shadow: 0 1px 6px color-mix(in srgb, var(--ink) 14%, transparent);
  overflow: hidden;
}
.pdf-page.selectable {
  cursor: text;
  touch-action: pan-y;
}
.pdf-page img {
  position: absolute;
  width: 100%;
  height: 100%;
  inset: 0;
  pointer-events: none;
}
.pdf-reader {
  position: absolute;
  clip-path: inset(50%);
  overflow: hidden;
  width: 1px;
  height: 1px;
}
.pdf-mark {
  position: absolute;
  pointer-events: none;
  background: color-mix(in srgb, var(--iris) 14%, transparent);
  border-bottom: 2px solid var(--iris);
}
.pdf-mark.selected {
  outline: 1px solid var(--iris);
  border: 0;
  border-radius: 1px;
}
.pdf-mark.comment {
  background: color-mix(in srgb, var(--warning-color, #dc8b18) 15%, transparent);
  border-color: var(--warning-color, #dc8b18);
}
.pdf-mark button {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  border-radius: 0;
  padding: 0;
  pointer-events: auto;
}
.pdf-quote {
  font-weight: 600;
  color: var(--ink);
  text-overflow: ellipsis;
  overflow: hidden;
  white-space: nowrap;
  max-width: 26%;
}
.pdf-foot input {
  flex: 1;
  min-width: 115px;
}
.pdf-foot small {
  margin-left: auto;
  font-size: 12px;
}
.pdf-foot .primary,
.pdf-foot .primary:enabled:hover {
  background: var(--iris);
  color: var(--paper);
  padding: 7px 12px;
}
.pdf-foot strong {
  font-size: 11px;
  letter-spacing: 0.06em;
  color: var(--iris);
  padding: 3px 6px;
  background: var(--soft);
  border-radius: 4px;
}
.pdf-message {
  margin: 36px auto;
  text-align: center;
  color: var(--muted);
}
.pdf-message button {
  margin: 8px auto;
}
@container (max-width:690px) {
  .pdf-search {
    order: 3;
    flex: 1 0 100%;
    margin: 0;
  }
  .pdf-tools,
  .pdf-foot {
    padding: 6px;
    gap: 5px;
  }
  .pdf-foot small {
    display: none;
  }
  .pdf-viewport {
    padding: 10px;
  }
  .pdf-quote {
    max-width: 40%;
  }
}
</style>
