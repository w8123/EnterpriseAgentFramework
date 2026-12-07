<template>
  <g
    class="studio-edge-group"
    :class="{ 'is-error-edge': isErrorEdge, 'is-hovered': hovered, 'is-selected': selected }"
  >
    <BaseEdge
      :id="id"
      :path="edgePath"
      :marker-end="markerEnd"
      :style="computedEdgeStyle"
      :interaction-width="interactionWidth ?? 20"
    />
    <path
      :d="edgePath"
      fill="none"
      stroke="transparent"
      stroke-width="24"
      class="studio-edge-hover-zone"
      @mouseenter="enterHover"
      @mouseleave="leaveHover"
    />
    <EdgeLabelRenderer>
      <div
        class="studio-edge-overlay"
        :class="{ 'is-error': isErrorEdge, 'is-visible': showActions, 'has-label': Boolean(labelText) }"
        :style="labelTransformStyle"
        @mouseenter="enterHover"
        @mouseleave="leaveHover"
      >
        <span v-if="labelText" class="studio-edge-label" :class="{ 'is-error': isErrorEdge }">
          {{ labelText }}
        </span>
        <div v-if="showActions && !readOnly" class="studio-edge-actions" @mousedown.stop>
          <button
            type="button"
            class="studio-edge-action-btn is-insert"
            title="在此连线中插入节点"
            aria-label="在此连线中插入节点"
            @click.stop="emit('insert-node', id)"
          >
            +
          </button>
          <button
            type="button"
            class="studio-edge-action-btn is-delete"
            title="删除连线"
            aria-label="删除连线"
            @click.stop="emit('delete-edge', id)"
          >
            ×
          </button>
        </div>
      </div>
    </EdgeLabelRenderer>
  </g>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, type CSSProperties } from 'vue'
import { BaseEdge, EdgeLabelRenderer, getSmoothStepPath, type Position } from '@vue-flow/core'
import { isErrorEdgeCondition } from '@/utils/studio'

defineOptions({ name: 'StudioEdge', inheritAttrs: false })

const props = defineProps<{
  id: string
  sourceX: number
  sourceY: number
  targetX: number
  targetY: number
  sourcePosition: Position
  targetPosition: Position
  markerEnd?: string
  style?: CSSProperties
  label?: unknown
  selected?: boolean
  interactionWidth?: number
  condition?: string
  readOnly?: boolean
}>()

const emit = defineEmits<{
  'insert-node': [edgeId: string]
  'delete-edge': [edgeId: string]
}>()

const hovered = ref(false)
let hoverCloseTimer: ReturnType<typeof setTimeout> | null = null

function enterHover() {
  if (hoverCloseTimer) {
    clearTimeout(hoverCloseTimer)
    hoverCloseTimer = null
  }
  hovered.value = true
}

function leaveHover() {
  if (hoverCloseTimer) clearTimeout(hoverCloseTimer)
  hoverCloseTimer = setTimeout(() => {
    hovered.value = false
    hoverCloseTimer = null
  }, 120)
}

onBeforeUnmount(() => {
  if (hoverCloseTimer) clearTimeout(hoverCloseTimer)
})

const pathTuple = computed(() =>
  getSmoothStepPath({
    sourceX: props.sourceX,
    sourceY: props.sourceY,
    sourcePosition: props.sourcePosition,
    targetX: props.targetX,
    targetY: props.targetY,
    targetPosition: props.targetPosition,
    borderRadius: 12,
  }),
)

const edgePath = computed(() => pathTuple.value[0])
const labelX = computed(() => pathTuple.value[1])
const labelY = computed(() => pathTuple.value[2])

const labelText = computed(() => (typeof props.label === 'string' ? props.label.trim() : ''))
const isErrorEdge = computed(() => isErrorEdgeCondition(props.condition))
const showActions = computed(() => hovered.value || Boolean(props.selected))

const computedEdgeStyle = computed<CSSProperties>(() => ({
  ...(props.style || {}),
  ...(isErrorEdge.value
    ? {
        stroke: 'var(--status-danger)',
        strokeDasharray: '6 4',
      }
    : {}),
}))

const labelTransformStyle = computed<CSSProperties>(() => ({
  position: 'absolute',
  transform: `translate(-50%, -50%) translate(${labelX.value}px, ${labelY.value}px)`,
  pointerEvents: 'all',
}))
</script>

<style scoped lang="scss">
.studio-edge-hover-zone {
  cursor: pointer;
}

.studio-edge-overlay {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  z-index: 4;
}

.studio-edge-label {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border: 1px solid var(--border-glass-edge);
  border-radius: 999px;
  background: var(--surface-solid-panel);
  color: var(--text-secondary);
  font-size: 11px;
  font-weight: 700;
  line-height: 1.35;
  box-shadow: var(--shadow-glass-node);
  white-space: nowrap;
}

.studio-edge-label.is-error {
  border-color: color-mix(in srgb, var(--status-danger) 42%, transparent);
  background: color-mix(in srgb, var(--status-danger) 12%, var(--surface-solid-panel));
  color: var(--status-danger);
}

.studio-edge-actions {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px;
  border: 1px solid var(--border-glass-edge);
  border-radius: 999px;
  background: var(--surface-solid-panel);
  box-shadow: var(--shadow-glass-frost);
}

.studio-edge-action-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  padding: 0;
  border: 0;
  border-radius: 999px;
  background: transparent;
  font-size: 13px;
  font-weight: 800;
  line-height: 1;
  cursor: pointer;
  transition: background-color 0.12s ease, color 0.12s ease;
}

.studio-edge-action-btn.is-insert {
  color: var(--brand-primary);
}

.studio-edge-action-btn.is-insert:hover {
  background: var(--brand-primary);
  color: var(--surface-solid-panel);
}

.studio-edge-action-btn.is-delete {
  color: var(--text-muted);
}

.studio-edge-action-btn.is-delete:hover {
  background: color-mix(in srgb, var(--status-danger) 14%, transparent);
  color: var(--status-danger);
}
</style>
