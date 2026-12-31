<script setup lang="ts">
import type { PersonalConversation } from '@/api/personalConversations'
import { usePersonalWork } from '@/store/personalWork'
import SystemIcon from './SystemIcon.vue'
import { formatTime } from './labels'
defineProps<{ items: PersonalConversation[] }>()
const work = usePersonalWork()
</script>
<template>
  <RouterLink v-for="item in items" :key="item.id" class="recent-chat"
      :to="{ path:'/me/conversations', query:{ id:item.id, projectCode:item.projectCode } }" @click="work.searching=false">
    <SystemIcon :code="item.projectCode" />
    <span><strong>{{ item.title }}</strong><small>{{ work.systemName(item.projectCode) }} · {{ item.agentName || item.agentId || '业务助手' }}</small></span>
    <time>{{ formatTime(item.updatedAt) }}</time>
  </RouterLink>
</template>
<style scoped>
.recent-chat { --icon-size:32px; min-height:60px; display:flex; align-items:center; gap:12px; text-decoration:none; color:var(--text-primary); }
.recent-chat + .recent-chat { border-top:1px solid var(--border-divider); }
.recent-chat:hover strong { color:var(--brand-on-surface); }
.recent-chat > span:nth-child(2) { min-width:0; flex:1; display:grid; gap:4px; }
small,strong { line-height:1.45; white-space:nowrap; text-overflow:ellipsis; overflow:hidden; }
strong { font-size:13px; font-weight:600; }
small,time { font-size:12px; color:var(--text-muted); }
</style>
