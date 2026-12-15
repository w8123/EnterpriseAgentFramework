<template>
  <div v-if="notes.length" class="studio-sticky-note-layer" aria-label="画布便签层">
    <div class="studio-sticky-note-viewport" :style="viewportTransformStyle">
      <article
        v-for="note in notes"
        :key="note.id"
        class="studio-sticky-note nopan nodrag nowheel"
        :class="[`is-${note.color || 'yellow'}`, { 'is-dragging': draggingId === note.id }]"
        :style="noteStyle(note)"
        @pointerdown.stop
        @mousedown.stop
        @click.stop
        @wheel.stop
      >
        <header
          class="sticky-note-head"
          :class="{ 'is-draggable': !readOnly }"
          @pointerdown="startDrag($event, note)"
        >
          <span class="sticky-note-title">便签</span>
          <div v-if="!readOnly" class="sticky-note-tools" @pointerdown.stop>
            <button
              v-for="swatch in NOTE_COLORS"
              :key="swatch.value"
              type="button"
              class="sticky-color-dot"
              :class="[`is-${swatch.value}`, { 'is-active': (note.color || 'yellow') === swatch.value }]"
              :title="`切换为${swatch.label}`"
              :aria-label="`切换为${swatch.label}`"
              @click="emit('update-note', { id: note.id, color: swatch.value })"
            />
            <button
              type="button"
              class="sticky-delete-btn"
              title="删除便签"
              aria-label="删除便签"
              @click="emit('delete-note', note.id)"
            >
              ×
            </button>
          </div>
        </header>
        <textarea
          class="sticky-note-textarea"
          :value="note.text"
          :readonly="readOnly"
          placeholder="记录节点分工、边界假设或待办说明..."
          aria-label="便签内容"
          @input="handleTextInput(note.id, $event)"
          @keydown.stop
        />
      </article>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, type CSSProperties } from 'vue'
import { useVueFlow } from '@vue-flow/core'
import type { CanvasNote, CanvasNoteColor } from '@/types/studio'

defineOptions({ name: 'StudioStickyNoteLayer' })

const props = defineProps<{
  notes: CanvasNote[]
  readOnly?: boolean
}>()

const emit = defineEmits<{
  'update-note': [patch: Partial<CanvasNote> & { id: string }]
  'delete-note': [noteId: string]
}>()

const NOTE_COLORS: Array<{ value: CanvasNoteColor; label: string }> = [
  { value: 'yellow', label: '琥珀黄' },
  { value: 'blue', label: '科技蓝' },
  { value: 'green', label: '翡翠绿' },
  { value: 'rose', label: '珊瑚红' },
  { value: 'purple', label: '丁香紫' },
]

const { viewport } = useVueFlow()

const viewportTransformStyle = computed<CSSProperties>(() => ({
  transform: `translate(${viewport.value.x}px, ${viewport.value.y}px) scale(${viewport.value.zoom})`,
}))

function noteStyle(note: CanvasNote): CSSProperties {
  return {
    transform: `translate(${Math.round(note.position.x)}px, ${Math.round(note.position.y)}px)`,
    width: `${note.width || 240}px`,
    minHeight: `${note.height || 148}px`,
  }
}

const draggingId = ref<string | null>(null)
let dragStartClientX = 0
let dragStartClientY = 0
let dragStartNoteX = 0
let dragStartNoteY = 0

function stopDrag() {
  draggingId.value = null
  window.removeEventListener('pointermove', onPointerMove)
  window.removeEventListener('pointerup', stopDrag)
  window.removeEventListener('pointercancel', stopDrag)
  window.removeEventListener('blur', stopDrag)
}

function startDrag(event: PointerEvent, note: CanvasNote) {
  if (props.readOnly || event.button !== 0) return
  event.preventDefault()
  event.stopPropagation()
  stopDrag()
  draggingId.value = note.id
  dragStartClientX = event.clientX
  dragStartClientY = event.clientY
  dragStartNoteX = note.position.x
  dragStartNoteY = note.position.y
  window.addEventListener('pointermove', onPointerMove)
  window.addEventListener('pointerup', stopDrag)
  window.addEventListener('pointercancel', stopDrag)
  window.addEventListener('blur', stopDrag)
}

function onPointerMove(event: PointerEvent) {
  if (!draggingId.value) return
  const zoom = viewport.value.zoom || 1
  const dx = (event.clientX - dragStartClientX) / zoom
  const dy = (event.clientY - dragStartClientY) / zoom
  emit('update-note', {
    id: draggingId.value,
    position: {
      x: Math.round(dragStartNoteX + dx),
      y: Math.round(dragStartNoteY + dy),
    },
  })
}

onBeforeUnmount(() => {
  stopDrag()
})

function handleTextInput(id: string, event: Event) {
  if (props.readOnly) return
  const target = event.target as HTMLTextAreaElement
  emit('update-note', { id, text: target.value })
}
</script>

<style scoped lang="scss">
.studio-sticky-note-layer {
  position: absolute;
  inset: 0;
  // 必须高于 .vue-flow__viewport (z-index: 4)，否则画布拖拽层会吞掉便签的点击、输入与拖动事件；同时低于 MiniMap (6) 与浮岛 (8)。
  z-index: 5;
  overflow: hidden;
  pointer-events: none;
}

.studio-sticky-note-viewport {
  position: absolute;
  top: 0;
  left: 0;
  transform-origin: 0 0;
}

.studio-sticky-note {
  --note-accent: var(--status-warning);
  position: absolute;
  top: 0;
  left: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid color-mix(in srgb, var(--note-accent) 42%, var(--border-glass-edge));
  border-radius: 14px;
  background: color-mix(in srgb, var(--note-accent) 13%, var(--surface-solid-panel));
  box-shadow: var(--shadow-glass-node);
  pointer-events: auto;
  transition: box-shadow 0.14s ease, border-color 0.14s ease;
}

.studio-sticky-note.is-dragging {
  box-shadow: var(--shadow-glass-frost);
  border-color: var(--note-accent);
  z-index: 2;
}

.studio-sticky-note.is-yellow { --note-accent: var(--status-warning); }
.studio-sticky-note.is-blue { --note-accent: var(--status-info); }
.studio-sticky-note.is-green { --note-accent: var(--status-success); }
.studio-sticky-note.is-rose { --note-accent: var(--status-danger); }
.studio-sticky-note.is-purple { --note-accent: var(--brand-primary); }

.sticky-note-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 7px 10px;
  border-bottom: 1px solid color-mix(in srgb, var(--note-accent) 22%, transparent);
  user-select: none;
}

.sticky-note-head.is-draggable {
  cursor: grab;
}

.sticky-note-head.is-draggable:active {
  cursor: grabbing;
}

.sticky-note-title {
  color: color-mix(in srgb, var(--note-accent) 85%, var(--text-primary));
  font-size: 11px;
  font-weight: 800;
  letter-spacing: 0.03em;
}

.sticky-note-tools {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.sticky-color-dot {
  width: 11px;
  height: 11px;
  padding: 0;
  border: 1.5px solid transparent;
  border-radius: 999px;
  cursor: pointer;
  transition: transform 0.12s ease;
}

.sticky-color-dot:hover {
  transform: scale(1.2);
}

.sticky-color-dot.is-active {
  border-color: var(--text-primary);
}

.sticky-color-dot.is-yellow { background: var(--status-warning); }
.sticky-color-dot.is-blue { background: var(--status-info); }
.sticky-color-dot.is-green { background: var(--status-success); }
.sticky-color-dot.is-rose { background: var(--status-danger); }
.sticky-color-dot.is-purple { background: var(--brand-primary); }

.sticky-delete-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  margin-left: 2px;
  padding: 0;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--text-muted);
  font-size: 14px;
  line-height: 1;
  cursor: pointer;
}

.sticky-delete-btn:hover {
  background: color-mix(in srgb, var(--status-danger) 14%, transparent);
  color: var(--status-danger);
}

.sticky-note-textarea {
  flex: 1;
  width: 100%;
  min-height: 108px;
  padding: 9px 10px;
  border: 0;
  outline: 0;
  resize: none;
  background: transparent;
  color: var(--text-primary);
  font-family: inherit;
  font-size: 12px;
  line-height: 1.55;
  box-sizing: border-box;
}

.sticky-note-textarea::placeholder {
  color: var(--text-muted);
}
</style>
