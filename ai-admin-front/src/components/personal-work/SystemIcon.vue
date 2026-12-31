<script setup lang="ts">
import { computed } from 'vue'
import { Box, Document, Grid, User, Wallet, ChatDotRound } from '@element-plus/icons-vue'
const props = defineProps<{ code?: string | null }>()
const index = computed(() => {
  const key = props.code?.toLowerCase()
  if (!key) return 5
  const standard = ['erp', 'crm', 'oa', 'finance', 'collaboration'].findIndex(n => key.includes(n))
  return standard < 0 ? Array.from(key).reduce((v, c) => v + c.charCodeAt(0), 0) % 5 : standard
})
</script>
<template>
  <span aria-hidden="true" class="system-icon" :class="'tone-' + index">
    <component :is="[Box,User,Document,Wallet,Grid,ChatDotRound][index]" />
  </span>
</template>
<style scoped>
.system-icon {
  --tone: var(--brand-on-surface);
  flex: none; display: grid; place-items: center; width: var(--icon-size,36px); aspect-ratio: 1;
  color: var(--tone); border-radius: 31%; border: 1px solid var(--border-glass-edge);
  background: linear-gradient(140deg, color-mix(in srgb, var(--tone) 6%, var(--surface-solid-control)), color-mix(in srgb, var(--tone) 20%, var(--surface-solid-control)));
  box-shadow: var(--inner-highlight);
}
.system-icon svg { width: 62%; }
.tone-0 { --tone: var(--status-info); }
.tone-1 { --tone: var(--status-success); }
.tone-2 { --tone: var(--status-warning); }
.tone-3 { --tone: var(--status-danger); }
</style>
