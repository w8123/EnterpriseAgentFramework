<script setup lang="ts">
import { usePersonalWork } from '@/store/personalWork'
import SystemIcon from './SystemIcon.vue'
const work = usePersonalWork()
</script>
<template>
  <nav class="systems" aria-label="我的业务系统">
    <RouterLink to="/me?systems=1" class="systems-title">我的业务系统<span>管理</span></RouterLink>
    <RouterLink v-for="system in work.systems.slice(0,6)" :key="system.code"
      :to="{ path: '/me/conversations', query: { projectCode: system.code } }" :title="system.name">
      <SystemIcon :code="system.code" /><span>{{ system.name }}</span>
    </RouterLink>
    <RouterLink v-if="!work.systems.length" to="/me?connectHelp=1">＋ 连接业务系统</RouterLink>
  </nav>
</template>
<style scoped>
.systems { margin: 12px 10px; padding-top: 10px; border-top: 1px solid var(--border-divider); --icon-size: 24px; }
.systems a { display:flex; align-items:center; gap:12px; min-height:42px; padding: 0 10px; font-size:14px; text-decoration:none; color:var(--text-secondary); border-radius:var(--radius-lg); }
.systems a:hover { background:var(--surface-reading-hover); color:var(--brand-on-surface); }
.systems span { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.systems .systems-title { font-size:12px; justify-content:space-between; font-weight:600; color:var(--text-muted); }
</style>
