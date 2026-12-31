<script setup lang="ts">
import { labels } from './labels'
import type { WorkTab } from '@/api/personalWork'
import { usePersonalWork } from '@/store/personalWork'
const work = usePersonalWork()
const emit = defineEmits<{ 'update:modelValue': [tab:WorkTab] }>()
defineProps<{ compact?: boolean; modelValue?: WorkTab }>()
const tabs = Object.keys(labels) as WorkTab[]
</script>
<template>
  <div class="work-tabs" role="group" aria-label="工作分类">
    <button v-for="key in compact ? tabs.slice(0,3) : tabs" :key="key" type="button" :aria-pressed="key === modelValue" @click="emit('update:modelValue',key)">
      {{ labels[key] }} <small v-if="work.summary">{{ work.summary.counts[key === 'report' ? 'unread' : key] }}</small>
    </button>
  </div>
</template>
<style scoped>
.work-tabs { display:flex; gap:clamp(12px,2vw,27px); border-bottom:1px solid var(--border-divider); overflow:auto; }
button { color:var(--text-muted); font-weight:600; font-size:14px; cursor:pointer; background:none; padding:13px 2px; border:none; white-space:nowrap; border-bottom:2px solid transparent; }
button[aria-pressed=true],button:hover { color:var(--brand-on-surface); border-color:currentColor; }
small { font-weight:500; }
</style>
