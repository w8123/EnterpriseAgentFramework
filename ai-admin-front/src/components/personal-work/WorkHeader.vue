<script setup lang="ts">
import { Search, Plus, Setting } from '@element-plus/icons-vue'
import PageHeader from '@/components/common/PageHeader.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { usePersonalWork } from '@/store/personalWork'
import { useMobileShell } from '@/utils/mobileShell'
import { useRouter } from 'vue-router'
defineProps<{ title: string }>()
const work = usePersonalWork()
const mobile = useMobileShell()
const router = useRouter()
</script>
<template>
  <PageHeader :class="{ 'mobile-work-header':mobile }" :title="title" presentation="plain" action-presentation="inline" :artwork="false">
    <template #actions>
      <button type="button" class="work-search" aria-label="搜索工作与对话" @click="work.searching=true">
        <Search /><span>搜索工作与对话</span><kbd>Ctrl K</kbd>
      </button>
      <LiquidGlassButton circle aria-label="汇报设置" title="汇报设置" @click="work.settings=true"><Setting /></LiquidGlassButton>
      <slot name="new-action">
        <LiquidGlassButton source="wallpaper" type="primary" @click="router.push('/me/conversations?new=1')"><Plus aria-hidden="true" />新对话</LiquidGlassButton>
      </slot>
    </template>
  </PageHeader>
</template>
<style scoped>
.work-search { color:var(--text-muted); display:flex; align-items:center; gap:8px; padding:0 14px; border:1px solid var(--border-glass-edge); border-radius:999px; background:var(--surface-glass-inset); height:39px; box-shadow:var(--glass-rim-double); cursor:pointer; font-size:13px; width:min(22vw,286px); }
.work-search:hover { color:var(--brand-on-surface); }
svg { width:17px; }
kbd { margin-left:auto; font:inherit; font-size:11px; padding:2px 6px; border-radius:5px; border:1px solid var(--border-divider); }
@media(max-width:510px){ .mobile-work-header .work-search.work-search span {display:none} }
@media(max-width:960px){ .work-search { width:39px; padding:0; justify-content:center; } span,kbd {display:none} }
.mobile-work-header :deep(.app-page-header__main) { position:absolute; width:1px; height:1px; clip-path:inset(50%); overflow:hidden; }
.mobile-work-header .work-search { flex:1; width:auto; padding:0 16px; justify-content:flex-start; }
.mobile-work-header .work-search span { display:inline; }
.mobile-work-header :deep(.app-page-header__action-dock),.mobile-work-header :deep(.app-page-header__actions) { width:100%; display:flex; }
</style>
