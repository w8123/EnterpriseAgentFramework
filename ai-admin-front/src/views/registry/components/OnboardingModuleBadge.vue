<script setup lang="ts">
defineProps<{ badge: { label: string; tone: string } }>()
</script>
<template>
  <span class="module-card__badge" :data-tone="badge.tone">{{ badge.label }}</span>
</template>
<style scoped lang="scss">
.module-card__badge {
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  font-size: 11px;
  font-weight: 600;
  background: var(--status-neutral-soft);
  color: var(--text-muted);

  &[data-tone='brand'] {
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
  }

  &[data-tone='success'] {
    background: var(--status-success-soft);
    color: var(--status-success);
  }

  &[data-tone='warning'] {
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }
}
</style>
