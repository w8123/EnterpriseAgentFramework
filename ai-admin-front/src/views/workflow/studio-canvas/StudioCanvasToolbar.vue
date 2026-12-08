<template>
  <div
    class="canvas-operator-panel glass-surface-shell liquid-glass-host"
    role="toolbar"
    aria-label="画布视图与编辑工具"
    @mousedown.stop
    @click.stop
  >
    <LiquidGlassLayer :bezel="14" :depth="24" />
    <el-tooltip content="缩小画布" placement="top">
      <el-button :icon="ZoomOut" circle aria-label="缩小画布" @click="emit('zoom-out')" />
    </el-tooltip>
    <el-tooltip content="适应画布 Ctrl+1" placement="top">
      <button type="button" class="zoom-readout" aria-label="当前缩放比例，点击适应画布" @click="emit('fit')">
        {{ zoomPercent }}%
      </button>
    </el-tooltip>
    <el-tooltip content="放大画布" placement="top">
      <el-button :icon="ZoomIn" circle aria-label="放大画布" @click="emit('zoom-in')" />
    </el-tooltip>
    <el-divider direction="vertical" />
    <el-tooltip content="聚焦画布 Ctrl+1" placement="top">
      <el-button :icon="Aim" circle aria-label="聚焦画布" @click="emit('fit')" />
    </el-tooltip>
    <el-tooltip content="自动整理 Ctrl+O" placement="top">
      <el-button :icon="Rank" circle aria-label="自动整理" :loading="layoutRunning" @click="emit('layout')" />
    </el-tooltip>
    <el-tooltip content="添加画布便签" placement="top">
      <el-button :icon="EditPen" circle aria-label="添加画布便签" :disabled="readOnly" @click="emit('add-note')" />
    </el-tooltip>
    <el-tooltip :content="relHighlightActive ? '取消上下游链路高亮' : '高亮选中节点的上下游依赖链路'" placement="top">
      <el-button
        :icon="Connection"
        circle
        :class="{ 'is-active': relHighlightActive }"
        :disabled="!hasSelectedNode && !relHighlightActive"
        aria-label="高亮上下游依赖链路"
        @click="emit('toggle-rel-highlight')"
      />
    </el-tooltip>
    <el-divider direction="vertical" />
    <el-tooltip content="撤销 Ctrl+Z" placement="top">
      <el-button :icon="RefreshLeft" circle aria-label="撤销" :disabled="readOnly || !canUndo" @click="emit('undo')" />
    </el-tooltip>
    <el-tooltip content="重做 Ctrl+Y" placement="top">
      <el-button :icon="RefreshRight" circle aria-label="重做" :disabled="readOnly || !canRedo" @click="emit('redo')" />
    </el-tooltip>
    <template v-if="hasSelectedNode || canPaste">
      <el-divider direction="vertical" class="node-edit-divider" />
      <el-tooltip content="复制 Ctrl+C" placement="top">
        <el-button class="node-edit-btn" :icon="CopyDocument" circle aria-label="复制节点" :disabled="!canCopy" @click="emit('copy')" />
      </el-tooltip>
      <el-tooltip content="粘贴 Ctrl+V" placement="top">
        <el-button class="node-edit-btn" :icon="Files" circle aria-label="粘贴节点" :disabled="readOnly || !canPaste" @click="emit('paste')" />
      </el-tooltip>
      <el-tooltip content="折叠/展开节点" placement="top">
        <el-button class="node-edit-btn" :icon="Operation" circle aria-label="折叠或展开节点" :disabled="!hasSelectedNode" @click="emit('toggle-collapse')" />
      </el-tooltip>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { Aim, Connection, CopyDocument, EditPen, Files, Operation, Rank, RefreshLeft, RefreshRight, ZoomIn, ZoomOut } from '@element-plus/icons-vue'
import LiquidGlassLayer from '@/components/common/LiquidGlassLayer.vue'

/** Bottom-left floating viewport and history controls; mirrors Studio keyboard shortcuts. */
const props = defineProps<{
  readOnly: boolean
  canUndo: boolean
  canRedo: boolean
  canCopy: boolean
  canPaste: boolean
  hasSelectedNode: boolean
  layoutRunning: boolean
  relHighlightActive?: boolean
  zoom?: number
}>()

const zoomPercent = computed(() => Math.round((props.zoom ?? 0.9) * 100))

const emit = defineEmits<{
  'add-note': []
  'toggle-rel-highlight': []
  undo: []
  redo: []
  copy: []
  paste: []
  'toggle-collapse': []
  layout: []
  fit: []
  'zoom-out': []
  'zoom-in': []
}>()
</script>

<style scoped lang="scss">
.canvas-operator-panel {
  position: absolute;
  left: 16px;
  bottom: 16px;
  z-index: 8;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  height: 40px;
  padding: 0 6px;
  border-radius: 12px;
  max-width: calc(100% - 32px);
  overflow-x: auto;
  overflow-y: hidden;
  transition: box-shadow var(--transition-fast), background var(--transition-fast);
}

.canvas-operator-panel .el-button {
  flex-shrink: 0;
  width: 28px;
  height: 28px;
  margin-left: 0;
  border-color: transparent;
  border-radius: 7px;
  background: transparent;
  box-shadow: none;
  color: var(--text-secondary);
}

.canvas-operator-panel .el-button:not(.is-disabled):hover,
.canvas-operator-panel .el-button.is-active {
  background: var(--el-color-primary-light-9);
  color: var(--brand-primary);
}

.canvas-operator-panel .el-button.is-disabled {
  color: var(--text-disabled);
}

.canvas-operator-panel .el-button:focus-visible,
.zoom-readout:focus-visible {
  outline: 2px solid var(--border-focus);
  outline-offset: -1px;
}

.zoom-readout {
  flex-shrink: 0;
  min-width: 44px;
  height: 28px;
  padding: 0 6px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--text-secondary);
  font-family: inherit;
  font-size: 11.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  cursor: pointer;
  transition: background var(--transition-fast), color var(--transition-fast);
}

.zoom-readout:hover {
  background: var(--el-fill-color-light);
  color: var(--text-primary);
}

.canvas-operator-panel :deep(.el-divider) {
  height: 14px;
  margin: 0 3px;
  border-color: var(--border-divider);
}

@media (max-width: 1120px) {
  .node-edit-divider,
  .node-edit-btn {
    display: none;
  }
}

@media (max-width: 760px) {
  .canvas-operator-panel {
    bottom: 64px;
  }
}
</style>
