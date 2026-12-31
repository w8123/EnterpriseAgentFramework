<template>
  <div class="option-picker">
    <input v-if="searchable" v-model="query" type="search" autocomplete="off" maxlength="128"
      :disabled="disabled" :aria-label="'搜索' + label" placeholder="搜索名称或分组"
      @keydown.enter="(!$event.isComposing && $event.keyCode !== 229) && $event.preventDefault()">
    <div v-if="!needle && path.length" class="trail">
      <button type="button" :disabled="disabled" @click="path = []">全部</button>
      <button v-for="(group, i) in path" :key="i" type="button" :disabled="disabled"
        :aria-current="i === path.length - 1 ? 'location' : undefined"
        @click="path = path.slice(0, i + 1)">{{ group }}</button>
    </div>
    <div v-if="otherSelections.length" class="trail">
      <span>其他已选</span>
      <button v-for="option in otherSelections" :key="option.value" type="button" :disabled="disabled"
        :aria-label="'取消选择' + fullLabel(option)" @click="toggle(option.value)">{{ fullLabel(option) }} ×</button>
    </div>
    <div class="choices" :class="{ cards: searchable }">
      <button v-for="[group, count] in groups" :key="'g-' + group" type="button" class="group"
        :disabled="disabled" @click="path = [...path, group]">{{ group }} <span>{{ count }} ›</span></button>
      <button v-for="option in shown" :key="'v-' + option.value" type="button"
        :disabled="disabled || multiple && atLimit && !selected.includes(option.value)"
        :aria-pressed="selected.includes(option.value)" @click="toggle(option.value)">
        {{ option.label }}
        <small v-if="needle && option.group">{{ option.group }}</small>
      </button>
    </div>
    <small v-if="!groups.size && !shown.length" role="status">没有匹配项，请更换关键词。</small>
    <small v-else-if="multiple" role="status">已选 {{ selected.length }} 项 · {{ limitText }}</small>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { selectedOptions, type InputHint, type InputOption } from '../renderers/typedInput'

const props = defineProps<{ label: string; hint: InputHint; value: string; disabled: boolean }>()
const emit = defineEmits<{ edit: [value: string] }>()
const multiple = computed(() => props.hint.kind === 'multiSelect')
const options = computed<InputOption[]>(() => props.hint.kind === 'boolean'
  ? [{ label: '是', value: 'true' }, { label: '否', value: 'false' }] : props.hint.options || [])
const selected = computed(() => selectedOptions(props.hint, props.value))
const maximum = computed(() => Math.min(props.hint.maxItems ?? 24, options.value.length))
const atLimit = computed(() => selected.value.length >= maximum.value)
const limitText = computed(() => {
  const minimum = props.hint.minItems ?? 1
  if (minimum === maximum.value) return '请选择 ' + minimum + ' 项'
  return '可选 ' + minimum + ' 至 ' + maximum.value + ' 项'
})
const searchable = computed(() => options.value.length > 6 || options.value.some(o => o.group))
const query = ref('')
const path = ref<string[]>([])
const needle = computed(() => query.value.trim().toLocaleLowerCase())
const fullLabel = (option: InputOption) => [option.group, option.label].filter(Boolean).join(' / ')
watch(() => props.hint, () => {
  path.value = []
  query.value = ''
})

// Only traverse and filter the bounded candidate snapshot in this interaction.
// Neither browser-entered text nor a group label can become a business identifier.
const branch = computed(() => {
  const groups = new Map<string, number>()
  const leaves: InputOption[] = []
  for (const opt of options.value) {
    if (needle.value) {
      if (fullLabel(opt).toLocaleLowerCase().includes(needle.value)) leaves.push(opt)
      continue
    }
    const parents = opt.group?.split(' / ').map(group => group.trim()).filter(Boolean) ?? []
    if (!path.value.every((group, i) => parents[i] === group)) continue
    const child = parents[path.value.length]
    if (child) groups.set(child, (groups.get(child) || 0) + 1)
    else leaves.push(opt)
  }
  return { groups, leaves }
})
const groups = computed(() => branch.value.groups)
const shown = computed(() => branch.value.leaves)
const otherSelections = computed(() => options.value.filter(option =>
  selected.value.includes(option.value) && !shown.value.includes(option)))
function toggle(value: string) {
  if (props.disabled) return
  const picked = selected.value.includes(value)
  if (!multiple.value) return emit('edit', picked ? '' : value)
  if (!picked && atLimit.value) return
  const next = picked ? selected.value.filter(item => item !== value) : [...selected.value, value]
  emit('edit', next.length ? JSON.stringify(next) : '')
}
</script>

<style scoped>
.option-picker { display: grid; min-width: 0; gap: 6px; }
.choices, .trail { display: flex; gap: 6px; min-width: 0; flex-wrap: wrap; }
.choices button { flex: 1 1 auto; }
.trail { align-items: center; font-size: 12px; }
.trail button[aria-current] { border-color: var(--reachai-chat-primary); font-weight: 600; }
.choices.cards { display: grid; grid-template-columns: minmax(0, 1fr); max-height: 14rem; overflow: auto; padding: 3px; }
.cards button { text-align: start; }
.cards small { display: block; }
.group { display: flex; justify-content: space-between; gap: 8px; }
.group span { flex: none; }
.option-picker small { font-size: 12px; color: var(--reachai-chat-text-secondary); }
</style>
