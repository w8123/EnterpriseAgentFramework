<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { Close, Paperclip } from '@element-plus/icons-vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { readSample, type Sample } from '../playground'

const props = defineProps<{ accept: string[], disabled?: boolean, label: string }>()
const sample = defineModel<Sample>()
const reading = defineModel<boolean>('reading', { required: true })
const input = ref<HTMLInputElement>()
const error = ref('')
let seq = 0

function invalidate() {
  seq++
  reading.value = false
  error.value = ''
}
watch(() => props.accept.join(','), invalidate)
onBeforeUnmount(invalidate)

async function upload() {
  const file = input.value?.files?.[0]
  if (!file || !input.value || props.disabled) return
  input.value.value = ''
  const request = ++seq
  reading.value = true
  error.value = ''
  try {
    const result = await readSample(file, props.accept)
    if (seq === request) sample.value = result
  } catch (e) {
    if (seq === request) error.value = (e as Error).message
  } finally {
    if (seq === request) reading.value = false
  }
}
</script>

<template>
  <div class="sample">
    <input ref="input" type="file" hidden :accept="accept.join(',')" @change="upload" />
    <LiquidGlassButton v-if="!sample" link :disabled="disabled || reading" :icon="Paperclip" @click="input?.click()">
      {{ reading ? '正在读取' : label }}
    </LiquidGlassButton>
    <template v-else>
      <img v-if="sample.type.startsWith('image/')" :src="sample.url" alt="所选样图" />
      <audio v-else-if="sample.type.startsWith('audio/')" :src="sample.url" controls />
      <span :title="sample.name">{{ sample.name }}</span>
      <LiquidGlassButton link :icon="Close" aria-label="移除附件" :disabled="disabled" @click="sample = undefined" />
    </template>
    <small v-if="error" role="alert">{{ error }}</small>
  </div>
</template>

<style scoped>
.sample { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; max-width: 100%; min-width: 0; }
.sample span { max-width: 150px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; color: var(--text-secondary); font-size: 12px; }
.sample img { max-width: 84px; height: 38px; object-fit: contain; border-radius: var(--radius-sm); }
.sample audio { width: min(240px, 100%); height: 34px; }
.sample small { font-size: 12px; color: var(--status-danger); }
</style>
