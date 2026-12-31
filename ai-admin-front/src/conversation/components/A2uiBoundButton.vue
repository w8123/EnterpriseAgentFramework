<template>
  <button :type="submit ? 'submit' : 'button'" :data-catalog-component="button.component"
    :class="{ 'is-primary': button.variant === 'primary' }" :disabled="disabled"
    @click="!disabled && !submit && emit('activate')">{{ text.text }}</button>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { catalogAction } from '../renderers/boundCatalog'
const props = defineProps<{ label: string; index: number; primary?: boolean; disabled?: boolean; submit?: boolean }>()
const emit = defineEmits<{ activate: [] }>()
const nodes = computed(() => catalogAction(props.index, props.label, props.primary))
const text = computed(() => nodes.value[0])
const button = computed(() => nodes.value[1])
</script>
