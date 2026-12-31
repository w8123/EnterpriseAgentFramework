<script setup lang="ts">
import { type Component } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElIcon } from 'element-plus'
import { ChatDotRound, DataAnalysis, DocumentChecked, Memo, TrendCharts } from '@element-plus/icons-vue'
import type { MobileNavItem } from '@/utils/mobileShell'

defineProps<{
  items: MobileNavItem[]
}>()

const route = useRoute()
const router = useRouter()

const iconMap: Record<MobileNavItem['key'], Component> = {
  chat: ChatDotRound,
  approvals: DocumentChecked,
  usage: TrendCharts,
  overview: DataAnalysis,
  memories: Memo,
}

function isActive(item: MobileNavItem): boolean {
  if (item.path === '/me') return ['/me','/me/apps','/me/conversations'].includes(route.path)
  return route.path === item.path || route.path.startsWith(`${item.path}/`)
}
</script>

<template>
  <nav class="mobile-tabbar glass-surface-frost" aria-label="手机端主导航" data-testid="mobile-tabbar">
    <button
      v-for="item in items"
      :key="item.key"
      type="button"
      class="mobile-tabbar__item"
      :class="{ 'is-active': isActive(item) }"
      :aria-current="isActive(item) ? 'page' : undefined"
      @click="router.push(item.path)"
    >
      <el-icon :size="19"><component :is="iconMap[item.key]" /></el-icon>
      <span>{{ item.label }}</span>
    </button>
  </nav>
</template>

<style scoped lang="scss">
.mobile-tabbar {
  position: sticky;
  bottom: 0;
  z-index: 20;
  display: grid;
  grid-auto-flow: column;
  grid-auto-columns: 1fr;
  align-items: center;
  min-height: 56px;
  padding: 4px 6px calc(4px + env(safe-area-inset-bottom, 0px));
  border-top: 1px solid var(--border-subtle);
}
.mobile-tabbar__item {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 3px;
  min-height: 46px;
  padding: 4px 2px;
  border: none;
  border-radius: var(--radius-md);
  color: var(--text-secondary);
  background: transparent;
  font-size: 11px;
  font-weight: 500;
  cursor: pointer;
}
.mobile-tabbar__item.is-active {
  color: var(--brand-primary);
  font-weight: 650;
}
</style>
