<template>
  <div v-if="frames.length" class="studio-loop-container-layer" aria-label="循环容器层">
    <div class="studio-loop-container-viewport" :style="viewportTransformStyle">
      <div
        v-for="frame in frames"
        :key="frame.loopNodeId"
        class="loop-container-frame"
        :class="{ 'is-empty': frame.bodyNodeIds.length === 0 }"
        :style="{
          transform: `translate(${frame.x}px, ${frame.y}px)`,
          width: `${frame.width}px`,
          height: `${frame.height}px`,
        }"
      >
        <div class="loop-container-head" @mousedown.stop @click.stop>
          <div class="loop-container-meta">
            <span class="loop-container-badge">
              {{ frame.mode === 'WHILE' ? '条件循环' : '遍历循环' }}
            </span>
            <strong class="loop-container-title">{{ frame.label }}</strong>
            <span class="loop-container-count">{{ frame.bodyNodeIds.length }} 个循环体节点</span>
          </div>
          <button
            v-if="!readOnly"
            type="button"
            class="loop-container-add-btn"
            @click.stop="emit('add-body-node', frame.loopNodeId)"
          >
            + 添加循环体节点
          </button>
        </div>

        <div v-if="frame.bodyNodeIds.length === 0" class="loop-container-empty-hint">
          将节点拖入此区域，或点击右上角「+ 添加循环体节点」
        </div>

        <svg
          v-if="frame.entryPath || frame.returnPath"
          class="loop-container-svg"
          :width="frame.width"
          :height="frame.height"
          :viewBox="`0 0 ${frame.width} ${frame.height}`"
        >
          <path
            v-if="frame.entryPath"
            :d="frame.entryPath"
            class="loop-connector-path is-entry"
            fill="none"
          />
          <path
            v-if="frame.returnPath"
            :d="frame.returnPath"
            class="loop-connector-path is-return"
            fill="none"
          />
        </svg>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, type CSSProperties } from 'vue'
import { useVueFlow } from '@vue-flow/core'
import type { LoopContainerFrame } from '@/utils/studioLoop'

defineOptions({ name: 'StudioLoopContainerLayer' })

defineProps<{
  frames: LoopContainerFrame[]
  readOnly?: boolean
}>()

const emit = defineEmits<{
  'add-body-node': [loopNodeId: string]
}>()

const { viewport } = useVueFlow()

const viewportTransformStyle = computed<CSSProperties>(() => ({
  transform: `translate(${viewport.value.x}px, ${viewport.value.y}px) scale(${viewport.value.zoom})`,
}))
</script>

<style scoped lang="scss">
.studio-loop-container-layer {
  position: absolute;
  inset: 0;
  z-index: 2;
  overflow: hidden;
  pointer-events: none;
}

.studio-loop-container-viewport {
  position: absolute;
  top: 0;
  left: 0;
  transform-origin: 0 0;
}

.loop-container-frame {
  position: absolute;
  top: 0;
  left: 0;
  border: 1.5px dashed color-mix(in srgb, var(--brand-primary) 42%, transparent);
  border-radius: 22px;
  background: color-mix(in srgb, var(--brand-primary) 5%, transparent);
  pointer-events: none;
  box-sizing: border-box;
  transition: border-color 0.16s ease, background-color 0.16s ease;
}

.loop-container-head {
  position: relative;
  z-index: 2;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 9px 14px;
  border-bottom: 1px dashed color-mix(in srgb, var(--brand-primary) 24%, transparent);
  pointer-events: auto;
}

.loop-container-meta {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.loop-container-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--brand-primary) 16%, var(--surface-solid-panel));
  color: var(--brand-on-surface);
  font-size: 11px;
  font-weight: 800;
  white-space: nowrap;
}

.loop-container-title {
  color: var(--text-primary);
  font-size: 12px;
  font-weight: 800;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.loop-container-count {
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
}

.loop-container-add-btn {
  flex-shrink: 0;
  padding: 3px 10px;
  border: 1px solid color-mix(in srgb, var(--brand-primary) 36%, transparent);
  border-radius: 999px;
  background: var(--surface-solid-panel);
  color: var(--brand-on-surface);
  font-size: 11px;
  font-weight: 700;
  cursor: pointer;
  transition: background-color 0.14s ease, color 0.14s ease, border-color 0.14s ease;
}

.loop-container-add-btn:hover {
  border-color: var(--brand-primary);
  background: var(--brand-primary);
  color: var(--surface-solid-panel);
}

.loop-container-empty-hint {
  position: absolute;
  right: 26px;
  top: 56%;
  transform: translateY(-50%);
  max-width: 220px;
  padding: 12px 14px;
  border: 1px dashed color-mix(in srgb, var(--brand-primary) 30%, transparent);
  border-radius: 12px;
  background: color-mix(in srgb, var(--surface-solid-panel) 72%, transparent);
  color: var(--text-muted);
  font-size: 11px;
  line-height: 1.5;
  text-align: center;
}

.loop-container-svg {
  position: absolute;
  inset: 0;
  overflow: visible;
  pointer-events: none;
}

.loop-connector-path {
  stroke-width: 1.8;
  stroke-dasharray: 5 4;
}

.loop-connector-path.is-entry {
  stroke: color-mix(in srgb, var(--brand-primary) 62%, transparent);
}

.loop-connector-path.is-return {
  stroke: color-mix(in srgb, var(--status-info) 58%, transparent);
}
</style>
