<template>
  <aside
    class="palette-island glass-surface-shell liquid-glass-host"
    aria-label="节点操作"
    @mousedown.stop
    @click.stop
  >
    <LiquidGlassLayer :bezel="12" :depth="20" />
    <el-tooltip content="添加节点" placement="right">
      <button
        class="island-add-btn"
        type="button"
        aria-label="添加节点"
        :disabled="readOnly"
        @click="emit('open-search')"
      >
        <el-icon><Plus /></el-icon>
        <span>添加节点</span>
      </button>
    </el-tooltip>
  </aside>
</template>

<script setup lang="ts">
import { Plus } from '@element-plus/icons-vue'
import LiquidGlassLayer from '@/components/common/LiquidGlassLayer.vue'

defineProps<{
  readOnly: boolean
}>()

const emit = defineEmits<{
  'open-search': []
}>()
</script>

<style scoped lang="scss">
.palette-island {
  position: absolute;
  top: 16px;
  left: 16px;
  z-index: 8;
  display: inline-flex;
  align-items: center;
  padding: 0;
  border-radius: 10px;
}

.island-add-btn {
  position: relative;
  z-index: 1;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 36px;
  padding: 0 12px 0 10px;
  border: 0;
  border-radius: inherit;
  background: transparent;
  color: var(--brand-primary);
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1;
  cursor: pointer;
  white-space: nowrap;
  transition: background var(--transition-fast), color var(--transition-fast);
}

.island-add-btn .el-icon {
  font-size: 15px;
}

.island-add-btn:hover:not(:disabled) {
  background: color-mix(in srgb, var(--brand-primary) 10%, transparent);
}

.island-add-btn:focus-visible {
  outline: 2px solid var(--border-focus);
  outline-offset: 2px;
}

.island-add-btn:disabled {
  color: var(--text-disabled);
  opacity: 0.52;
  cursor: not-allowed;
}

@media (prefers-reduced-motion: reduce) {
  .island-add-btn {
    transition: none;
  }
}
</style>
