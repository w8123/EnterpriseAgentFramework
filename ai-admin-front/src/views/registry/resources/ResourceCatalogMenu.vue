<script setup lang="ts">
import { Grid, List, MoreFilled, Refresh } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassDropdown } from '@/components/common/liquid-glass'

defineProps<{ cards?: boolean; loading?: boolean }>()
const emit = defineEmits<{ refresh: []; toggleView: []; command: [value: string] }>()

function handleCommand(value: string) {
  if (value === 'refresh') emit('refresh')
  else if (value === 'view') emit('toggleView')
  else emit('command', value)
}
</script>

<template>
  <LiquidGlassDropdown trigger="click" placement="bottom-end" @command="handleCommand">
    <LiquidGlassButton link :icon="MoreFilled" aria-label="更多" title="更多" class="catalog-more" />
    <template #dropdown>
      <el-dropdown-menu>
        <el-dropdown-item command="refresh" :icon="Refresh" :disabled="loading">刷新目录</el-dropdown-item>
        <el-dropdown-item command="view" :icon="cards ? List : Grid">{{ cards ? '列表视图' : '卡片视图' }}</el-dropdown-item>
        <slot />
      </el-dropdown-menu>
    </template>
  </LiquidGlassDropdown>
</template>

<style scoped>
.catalog-more { width: var(--control-height); height: var(--control-height); font-size: 18px; }
</style>
