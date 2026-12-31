<script setup lang="ts">
import type { Evidence } from '@/api/projectSemantics'
import { describeEvidence } from './semanticEditing'

defineProps<{ items?: Evidence[] }>()
</script>

<template>
  <details v-if="items?.length" class="semantic-evidence">
    <summary>查看依据（{{ items.length }}）</summary>
    <div v-for="(item, index) in items" :key="index">{{ describeEvidence(item) }}</div>
  </details>
</template>

<style scoped>
.semantic-evidence { color: var(--text-secondary); font-size: 12px; line-height: 1.65; overflow-wrap: anywhere; min-width: 0; }
summary { cursor: pointer; width: fit-content; }
</style>
