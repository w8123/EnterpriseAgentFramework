<script setup lang="ts">
import { densityClass, type WorkbenchDensity } from './glassWorkbench'

const props = withDefaults(defineProps<{ density?: WorkbenchDensity }>(), {
  density: 'comfortable',
})

const emit = defineEmits<{ query: [] }>()
</script>

<template>
  <form
    :class="['filter-bar', 'glass-surface-control', densityClass(props.density)]"
    data-presentation="inline"
    novalidate
    @submit.prevent="emit('query')"
  >
    <div class="filter-bar__fields">
      <slot />
    </div>

    <div class="filter-bar__actions">
      <slot name="actions" />
    </div>
  </form>
</template>

<style scoped lang="scss">
.filter-bar {
  display: flex;
  align-items: flex-end;
  gap: var(--section-gap);
  min-width: 0;
  color: var(--text-primary);
}

.filter-bar__fields {
  display: flex;
  flex: 1;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: calc(var(--section-gap) / 2);
  min-width: 0;
}

.filter-bar[data-presentation='inline'] {
  padding: 0;
  border: 0;
  border-radius: 0;
  background: transparent;
  box-shadow: none;
}

.filter-bar__actions {
  display: flex;
  flex: 0 0 auto;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: calc(var(--section-gap) / 2);
}

@media (max-width: 720px) {
  .filter-bar {
    align-items: stretch;
    flex-direction: column;
  }

  .filter-bar__actions {
    justify-content: flex-start;
  }
}
</style>
