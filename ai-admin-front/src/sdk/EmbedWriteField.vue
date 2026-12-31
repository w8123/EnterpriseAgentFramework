<script setup lang="ts">
import { computed } from 'vue'
import type { WriteField } from '../views/me/businessWriteFields'

const props = defineProps<{ field: WriteField; label?: string; value?: unknown; en: boolean }>()
const emit = defineEmits<{ change: [value: unknown] }>()
const obj = computed(() => (props.value ?? {}) as Record<string, unknown>)
const items = computed(() => Array.isArray(props.value) ? props.value : [])
const choices = computed(() => props.field.enum ?? (props.field.type === 'boolean' ? [true, false] : []))
function change(index: number, value: unknown) {
  const next = items.value.slice()
  next[index] = value
  emit('change', next)
}
</script>

<template>
  <div class="entry-field">
    <strong v-if="label">{{ label }}</strong>
    <small v-if="field.description">{{ field.description }}</small>
    <template v-if="field.type === 'object'">
      <EmbedWriteField v-for="(child, key) in field.properties" :key="key" :en="en" :field="child"
        :label="(child.title || String(key)) + (field.required?.includes(String(key)) ? ' *' : '')"
        :value="Object.prototype.hasOwnProperty.call(obj, key) ? obj[key] : undefined"
        @change="emit('change', { ...obj, [key]: $event })" />
    </template>
    <template v-else-if="field.type === 'array' && field.items">
      <div v-for="(item, index) in items" :key="index">
        <EmbedWriteField :field="field.items" :en="en" :value="item" @change="change(index, $event)" />
        <button type="button" @click="emit('change', items.filter((_, i) => i !== index))">{{ en ? 'Remove' : '移除' }}</button>
      </div>
      <button type="button" @click="emit('change', [...items, undefined])">{{ en ? 'Add item' : '添加一项' }}</button>
    </template>
    <select v-else-if="choices.length" :aria-label="label" :value="choices.findIndex(item => item === value)"
      @change="emit('change', choices[Number(($event.target as HTMLSelectElement).value)])">
      <option value="-1">—</option>
      <option v-for="(item, i) in choices" :key="i" :value="i">{{ String(item) }}</option>
    </select>
    <input v-else :value="String(value ?? '')" :aria-label="label" maxlength="16000"
      @input="emit('change', ($event.target as HTMLInputElement).value)" />
  </div>
</template>
<style scoped>
.entry-field {display:grid;gap:4px;margin-block:5px;min-width:0}
.entry-field .entry-field .entry-field {padding-inline-start:10px;border-inline-start:1px solid currentColor}
</style>
