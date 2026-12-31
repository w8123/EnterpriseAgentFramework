<script setup lang="ts">
import { computed } from 'vue'
import type { WriteField } from './businessWriteFields'

const props = defineProps<{ field: WriteField; value?: unknown; label?: string }>()
const emit = defineEmits<{ change: [value: unknown] }>()
const object = computed<Record<string, unknown>>(() => (props.value ?? {}) as Record<string, unknown>)
const items = computed<unknown[]>(() => Array.isArray(props.value) ? props.value : [])
const choices = computed(() => props.field.enum ?? (props.field.type === 'boolean' ? [true, false] : []))
function replace(index: number, value: unknown) {
  const next = items.value.slice()
  next[index] = value
  emit('change', next)
}
</script>

<template>
  <div class="fields">
    <span v-if="label">{{ label }}</span>
    <small v-if="field.description">{{ field.description }}</small>
    <template v-if="field.type === 'object'">
      <BusinessWriteFields v-for="(nested, key) in field.properties" :key="key" :field="nested"
        :label="(nested.title || String(key)) + (field.required?.includes(String(key)) ? ' *' : '')"
        :value="Object.prototype.hasOwnProperty.call(object, key) ? object[key] : undefined"
        @change="emit('change', { ...object, [key]: $event })" />
    </template>
    <template v-else-if="field.type === 'array' && field.items">
      <div v-for="(item, index) in items" :key="index">
        <BusinessWriteFields :field="field.items" :value="item" :label="'第 ' + (index + 1) + ' 项'" @change="replace(index, $event)" />
        <el-button link type="danger" @click="emit('change', items.filter((_, i) => i !== index))">移除此项</el-button>
      </div>
      <el-button @click="emit('change', [...items, undefined])">添加一项</el-button>
    </template>
    <el-select v-else-if="choices.length" :model-value="value as string | number | boolean | undefined"
      :aria-label="label" clearable @update:model-value="emit('change', $event)">
      <el-option v-for="choice in choices" :key="String(choice)" :value="choice"
        :label="choice === true ? '是' : choice === false ? '否' : String(choice)" />
    </el-select>
    <el-input v-else :model-value="String(value ?? '')" :aria-label="label" maxlength="16000"
      :placeholder="field.type === 'integer' ? '请输入整数' : field.type === 'number' ? '请输入数值' : '请输入'"
      @update:model-value="emit('change', $event)" />
  </div>
</template>
<style scoped>
.fields { display:grid; min-width:0; gap:6px; }
.fields .fields { padding-block:4px; }
.fields .fields .fields { padding-left:12px; border-left:1px solid var(--border-divider); }
small { color:var(--text-secondary); }
</style>
