<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, type Component } from 'vue'
import { Monitor, Collection, DataBoard, Connection, Coin } from '@element-plus/icons-vue'
import { displayStatuses } from './displayInventory'
import { termTypes, type DisplayNode, type DisplayPath } from './displayPath'

const props = defineProps<{ path: DisplayPath; field: number; reverse: boolean; panel: string }>()
const emit = defineEmits<{ node: [node: DisplayNode] }>()
const pane = ref<HTMLElement>()
const width = ref(1200)
const height = ref(350)
const scale = ref(1)
const dx = ref(0)
const dy = ref(0)
const drag = ref<{ x: number; y: number; pointer: number }>()
const vertical = computed(() => width.value < 703)
const percentage = computed(() => Math.round(scale.value * 100))
const clamp = (min: number, max: number, x: number) => Math.max(min, Math.min(x, max))

function zoom(step: number, x = 0, y = 0) {
  const next = clamp(.45, 2.5, Math.round((scale.value + step * .1) * 100) / 100)
  dx.value = x + (dx.value - x) * next / scale.value
  dy.value = y + (dy.value - y) * next / scale.value
  scale.value = next
}
function fit() {
  scale.value = 1
  dx.value = dy.value = 0
}
function down(event: PointerEvent) {
  if (event.button !== 0 || !event.isPrimary || (event.target as Element).closest('button')) return
  pane.value?.setPointerCapture(event.pointerId)
  drag.value = { x: event.clientX - dx.value, y: event.clientY - dy.value, pointer: event.pointerId }
}
function move(event: PointerEvent) {
  const start = drag.value
  if (event.pointerId !== start?.pointer) return
  dx.value = clamp(-width.value, width.value, event.clientX - start.x)
  dy.value = clamp(-height.value, height.value, event.clientY - start.y)
}
function wheel(event: WheelEvent) {
  if (event.ctrlKey || event.metaKey || !pane.value || !event.deltaY) return
  event.preventDefault()
  const box = pane.value.getBoundingClientRect()
  zoom(event.deltaY < 0 ? 1 : -1, event.clientX - box.left - width.value / 2, event.clientY - box.top - height.value / 2)
}
let resize: ResizeObserver | undefined
onMounted(() => {
  if (!pane.value || typeof ResizeObserver === 'undefined') return
  resize = new ResizeObserver(([entry]) => {
    const box = entry.contentRect
    if (!box.width || !box.height) return
    width.value = Math.round(box.width)
    height.value = Math.round(box.height)
  })
  resize.observe(pane.value)
})
onBeforeUnmount(() => resize?.disconnect())
defineExpose({ fit, zoom, percentage })

interface GraphNode {
  id: DisplayNode
  icon: Component
  kind: string
  title: string
  subtitle: string
  x: number
  y: number
  w: number
  h: number
}
function connect(from: GraphNode, to: GraphNode, downwards: boolean, dashed: boolean, title: string) {
  const x1 = from.x + (downwards ? from.w / 2 : from.w)
  const y1 = from.y + (downwards ? from.h : from.h / 2)
  const x2 = to.x + (downwards ? to.w / 2 : 0)
  const y2 = to.y + (downwards ? 0 : to.h / 2)
  const x = (x1 + x2) / 2
  const y = (y1 + y2) / 2
  const d = downwards ? `M${x1} ${y1} C${x1} ${y} ${x2} ${y} ${x2} ${y2}`
    : `M${x1} ${y1} C${x + 4} ${y1} ${x - 4} ${y2} ${x2} ${y2}`
  const arrow = downwards ? `M${x2 - 3.5},${y2 - 6}L${x2},${y2 - 1}L${x2 + 3.5},${y2 - 6}`
    : `M${x2 - 6},${y2 - 3.5}L${x2 - 1},${y2}L${x2 - 6},${y2 + 3.5}`
  return { d, arrow, x, y, x1, y1, dashed, title }
}

// Only the currently selected binding is drawn. The page and glossary entry share the first column.
const scene = computed(() => {
  const w = width.value
  const h = height.value
  const v = vertical.value
  const { row, term, pageTitle, pageWarning, purpose, sources } = props.path
  const { binding, capability } = sources[props.field] ?? {}
  const mapped = row.status === 'MAPPED'
  const split = !!row.termKey && !!pageTitle
  const itemColumn = Number(!!(row.termKey || pageTitle))
  const cols = itemColumn + 1 + Number(!!binding?.path) + Number(!!binding?.qualifiedName)
  const gap = clamp(30, 115, Math.round(w * .072))
  const nodeWidth = v ? Math.min(w - 20, clamp(205, 320, w * .7)) : Math.min(272, Math.floor((w * .936 - (cols - 1) * gap) / cols))
  const nodeHeight = v ? clamp(64, 99, (h - 98) / cols) : clamp(86, w < 920 ? 100 : 119, h * .32)
  const offset = clamp(nodeHeight / 2 + 9, nodeHeight * .93, h * .244)
  const left = (w - cols * nodeWidth - gap * (cols - 1)) / 2
  const rowGap = v && cols > 1 ? clamp(16, 48, (h - cols * nodeHeight - 12) / (cols - 1)) : 0
  const graphHeight = v ? cols * nodeHeight + (cols - 1) * rowGap : (split ? 2 * offset : 0) + nodeHeight
  const nodes: GraphNode[] = []
  const links: ReturnType<typeof connect>[] = []
  function node(id: DisplayNode, col: number, icon: Component, kind: string, title: string, subtitle: string, level = 0) {
    const slot = props.reverse ? cols - 1 - col : col
    const bw = v && level ? Math.min(235, (w - 30) / 2) : nodeWidth
    const x = v ? w / 2 - bw / 2 + level * (bw / 2 + 6) : left + slot * (bw + gap)
    const y = v ? (h - graphHeight) / 2 + slot * (nodeHeight + rowGap) : (h - nodeHeight) / 2 + level * offset
    const result = { id, icon, kind, title, subtitle, x, y, w: bw, h: nodeHeight }
    nodes.push(result)
    return result
  }
  function link(a: GraphNode, b: GraphNode, dashed: boolean, label = '', back = '') {
    const title = !v && gap > 54 ? props.reverse ? back : label : ''
    links.push(props.reverse ? connect(b, a, v, dashed, title) : connect(a, b, v, dashed, title))
  }
  const page = pageTitle && node('page', 0, Monitor, '页面', pageTitle, row.routePath || row.component || row.pageKey || '', split ? -1 : 0)
  const entry = row.termKey && node('term', 0, Collection, term ? '业务词条 · ' + termTypes[term.category] : '业务词条',
    term?.term || row.termKey, term?.unit ? '单位 · ' + term.unit : props.path.association, split ? 1 : 0)
  const item = node('item', itemColumn, DataBoard, '页面数据项 · ' + purpose, row.title, row.unit ? '单位 · ' + row.unit : row.aggregation || row.scope || '')
  if (page) link(page, item, !!pageWarning)
  if (entry) link(entry, item, !term)
  const field = binding?.path && node('field', itemColumn + 1, Coin, '返回字段', binding.path, displayStatuses[row.status])
  if (field) link(item, field, !mapped, '取值于', '影响')
  if (binding?.qualifiedName) {
    const cap = node('cap', cols - 1, Connection, '业务能力', capability?.title || binding.qualifiedName, capability ? binding.qualifiedName : '当前目录未核实')
    link(field || item, cap, !capability || (!field && !mapped), '来自', field ? '返回' : '影响')
  }
  return { nodes, links, ratio: clamp(.05, 1, (h - 8) / graphHeight) }
})
</script>

<template>
  <div ref="pane" class="diagram" :class="{ held: drag }" @pointerdown="down" @pointermove="move"
    @lostpointercapture="drag = undefined" @pointerup="drag = undefined" @pointercancel="drag = undefined" @wheel="wheel" @dblclick.self="fit">
    <div class="stage" :style="{ transform: 'translate(' + dx + 'px,' + dy + 'px) scale(' + scale * scene.ratio + ')' }">
      <svg class="wires" :viewBox="'0 0 ' + width + ' ' + height" aria-hidden="true">
        <g v-for="(edge, i) in scene.links" :key="i" :class="{ hot: edge.dashed }">
          <path :d="edge.d" :stroke-dasharray="edge.dashed ? '6 5' : undefined" /><path :d="edge.arrow" />
          <rect :x="edge.x1 - 2.5" :y="edge.y1 - 2.5" width="5" height="5" rx="1" />
          <text v-if="edge.title" text-anchor="middle" :x="edge.x" :y="edge.y - 10">{{ edge.title }}</text>
        </g>
      </svg>
      <button v-for="n in scene.nodes" :key="n.id" type="button" class="node" :class="[n.id, { picked: panel === n.id }]"
        :aria-pressed="panel === n.id" :data-node="n.id" :style="{ left: n.x + 'px', top: n.y + 'px', width: n.w + 'px', height: n.h + 'px' }"
        :title="[n.title, n.subtitle].filter(Boolean).join(' · ')" @click="emit('node', n.id)">
        <span class="kind"><el-icon><component :is="n.icon" /></el-icon>{{ n.kind }}
          <span v-if="n.id === 'term' && !path.term" class="pending-link">失效</span>
        </span>
        <strong v-if="n.id === 'field'" class="code"><template v-for="(part, i) in n.title.split('.')" :key="i"><template v-if="i">.<wbr></template>{{ part }}</template></strong>
        <strong v-else>{{ n.title }}</strong>
        <small v-if="n.subtitle" :class="{ code: n.id === 'cap' }">{{ n.subtitle }}</small>
      </button>
    </div>
  </div>
</template>

<style scoped>
.diagram { flex: 1; position: relative; min-height: 0; touch-action: none; user-select: none; cursor: grab; container: diagram / inline-size; }
.diagram.held { cursor: grabbing; }
.stage,.wires { position: absolute; inset: 0; width: 100%; height: 100%; overflow: visible; pointer-events: none; }
.wires g { color: color-mix(in srgb,var(--text-secondary) 84%,var(--brand-primary)); }
.wires g.hot { color: var(--brand-on-surface); }
.wires path { fill: none; stroke: currentColor; stroke-linecap: round; stroke-linejoin: round; stroke-width: 1.6; }
.wires rect { fill: var(--brand-on-surface); }
.wires text { fill: currentColor; font-size: 12px; font-weight: 500; }
.node { position: absolute; display: flex; align-items: flex-start; text-align: left; justify-content: center; flex-direction: column; gap: 7px; padding: 10px clamp(11px,1.25cqw,20px); cursor: pointer; pointer-events: auto; border: 1px solid var(--border-readable); border-radius: 13px; background: var(--surface-solid-opaque); font: inherit; color: var(--text-primary); box-shadow: var(--shadow-panel); transition: box-shadow 140ms,border-color 140ms; }
.node:focus-visible,.node:hover,.node.picked { border-color: var(--brand-on-surface); box-shadow: var(--focus-ring),var(--shadow-glass-node); }
.node.item { border-color: var(--brand-on-surface); background: linear-gradient(120deg,color-mix(in srgb,var(--brand-primary) 10%,var(--surface-solid-opaque)),var(--surface-solid-opaque)); box-shadow: var(--shadow-panel); }
.node.item.picked,.node.item:hover { box-shadow: var(--focus-ring),var(--shadow-panel); }
.kind { display: flex; align-items: center; gap: 7px; line-height: 1.4; font-size: 13px; font-weight: 500; color: var(--brand-on-surface); }
.pending-link { color: var(--status-warning); background: color-mix(in srgb,currentColor 9%,transparent); border-radius: 5px; font-size: 11px; line-height: 1.5; padding: 0 4px; white-space: nowrap; }
.kind .el-icon { font-size: 16px; }
.field .kind,.cap .kind { color: color-mix(in srgb,var(--status-success) 64%,var(--text-primary)); }
strong { font-size: clamp(15px,1.19cqw,18px); font-weight: 650; line-height: 1.42; max-width: 100%; overflow-wrap: anywhere; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.code { font-family: 'Cascadia Mono',Consolas,monospace; }
strong.code { font-size: clamp(13px,1.02cqw,16px); letter-spacing: -.25px; }
small { font-size: 12px; max-width: 100%; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; color: var(--text-secondary); line-height: 1.5; }
@container diagram (width < 1050px) {
  .node { gap: 5px; padding: 9px 10px; }
  .kind { font-size: 12px; }
  .kind .el-icon { font-size: 15px; }
  strong { font-size: 14px; }
  small { font-size: 11px; }
}
@container diagram (width < 810px) {
  .node { gap: 4px; padding: 8px; }
  .kind { gap: 4px; }
  strong.code { font-size: 12px; }
}
@container diagram (width < 703px) {
  .node { align-items: center; text-align: center; gap: 3px; padding: 6px 9px; }
  .kind { font-size: 12px; }
  .node strong,.node strong.code { font-size: 13px; }
  .kind .el-icon { font-size: 14px; }
  .node small { display: none; }
}
@container diagram (width < 960px) {
  .term .kind:has(.pending-link) .el-icon { display: none; }
  .kind { gap: 4px; font-size: 12px; }
}
@container diagram (width < 380px) {
  .kind .el-icon { display: none; }
  .term .kind { letter-spacing: -.5px; }
  .term { padding-inline: 4px; }
}
@media (prefers-reduced-motion: reduce) {
  .node { transition: none; }
}
</style>
