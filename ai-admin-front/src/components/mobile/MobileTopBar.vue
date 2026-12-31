<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElIcon } from 'element-plus'
import { SwitchButton } from '@element-plus/icons-vue'
import WorkBell from '@/components/personal-work/WorkBell.vue'
import { logoutPlatform } from '@/api/platformAuth'
import { imClientLabel, type ImClientKind } from '@/utils/mobileShell'

const props = defineProps<{
  displayName: string
  imClient: ImClientKind | null
}>()

const route = useRoute()
const router = useRouter()

const pageTitle = computed(() => {
  const raw = route.meta.title
  const resolved = typeof raw === 'function' ? raw(route) : raw
  return typeof resolved === 'string' && resolved ? resolved : 'ReachAI'
})

const imBadge = computed(() => imClientLabel(props.imClient))

async function handleLogout() {
  try {
    await logoutPlatform()
  } finally {
    await router.replace({ path: '/login', query: { im_skip: '1' } })
  }
}
</script>

<template>
  <header class="mobile-topbar glass-surface-frost" data-testid="mobile-topbar">
    <div class="mobile-topbar__brand">
      <img src="/reachai-logo-tile.png" alt="" width="28" height="28" class="mobile-topbar__logo" />
      <span class="mobile-topbar__title">{{ pageTitle }}</span>
      <span v-if="imBadge" class="mobile-topbar__badge">{{ imBadge }}</span>
    </div>
    <div class="mobile-topbar__user">
      <WorkBell mobile />
      <span class="mobile-topbar__name">{{ displayName }}</span>
      <button type="button" class="mobile-topbar__logout" aria-label="退出登录" title="退出登录" @click="handleLogout">
        <el-icon><SwitchButton /></el-icon>
      </button>
    </div>
  </header>
</template>

<style scoped lang="scss">
.mobile-topbar {
  position: sticky;
  top: 0;
  z-index: 20;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  min-height: 50px;
  padding: env(safe-area-inset-top, 0px) 14px 0;
  border-bottom: 1px solid var(--border-subtle);
}
.mobile-topbar__brand {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.mobile-topbar__logo {
  flex-shrink: 0;
  border-radius: var(--radius-sm);
}
.mobile-topbar__title {
  color: var(--text-primary);
  font-size: 15px;
  font-weight: 650;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.mobile-topbar__badge {
  flex-shrink: 0;
  padding: 2px 7px;
  border-radius: var(--radius-pill, 999px);
  color: var(--brand-primary);
  background: var(--surface-elevated);
  font-size: 11px;
  font-weight: 600;
}
.mobile-topbar__user {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}
.mobile-topbar__name {
  max-width: 96px;
  color: var(--text-secondary);
  font-size: 12px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.mobile-topbar__logout {
  display: grid;
  place-items: center;
  width: 32px;
  height: 32px;
  border: none;
  border-radius: var(--radius-sm);
  color: var(--text-secondary);
  background: transparent;
  cursor: pointer;
}
.mobile-topbar__logout:active {
  background: var(--surface-elevated);
}
</style>
