<template>
  <div
    class="wf-file-field"
    :class="{ 'is-dragging': isDragging, 'is-disabled': disabled }"
    @dragover.prevent="onDragOver"
    @dragleave.prevent="isDragging = false"
    @drop.prevent="onDrop"
  >
    <div class="wf-file-dropbar">
      <label class="wf-file-picker" :class="{ 'is-disabled': disabled }">
        <span>{{ hasFile ? '更换本地文件' : '上传本地文件 / 拖拽到此处' }}</span>
        <input
          type="file"
          class="wf-file-native-input"
          :disabled="disabled"
          :accept="accept"
          @change="onNativeChange"
        />
      </label>
      <span class="wf-file-limit">支持 PDF / Word / Excel / PPT / 图片 / 文本（最大 {{ maxMb }}MB）</span>
      <el-button
        v-if="hasFile || modelValue"
        link
        type="danger"
        size="small"
        :disabled="disabled"
        @click="clearValue"
      >
        清除
      </el-button>
    </div>

    <div v-if="isInlineDataUri" class="wf-file-preview">
      <img
        v-if="isImageDataUri"
        :src="modelValue"
        :alt="fileLabel || '已上传图片'"
        class="wf-file-thumb"
      />
      <div class="wf-file-meta">
        <strong>{{ fileLabel || inferredLabel }}</strong>
        <span>已编码为 Base64 Data URI，可直接供文档提取、多模态 LLM 或 HTTP 表单上传节点使用</span>
      </div>
    </div>

    <el-input
      v-else
      :model-value="modelValue"
      :disabled="disabled"
      :placeholder="placeholder || '或直接粘贴文件 / 图片 URL'"
      clearable
      @update:model-value="emit('update:modelValue', String($event ?? ''))"
    />

    <p v-if="errorText" class="wf-file-error" role="alert">{{ errorText }}</p>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'

const props = withDefaults(defineProps<{
  modelValue: string
  disabled?: boolean
  placeholder?: string
  accept?: string
  maxBytes?: number
}>(), {
  disabled: false,
  placeholder: '',
  accept: '.pdf,.doc,.docx,.xls,.xlsx,.ppt,.pptx,.txt,.md,.csv,.json,.html,image/*',
  maxBytes: 8 * 1024 * 1024,
})

const emit = defineEmits<{
  'update:modelValue': [value: string]
}>()

const isDragging = ref(false)
const fileLabel = ref('')
const errorText = ref('')

const maxMb = computed(() => Math.max(1, Math.round(props.maxBytes / (1024 * 1024))))
const isInlineDataUri = computed(() => /^data:[^;,]+;base64,/i.test((props.modelValue || '').trim()))
const isImageDataUri = computed(() => /^data:image\/[a-z0-9.+-]+;base64,/i.test((props.modelValue || '').trim()))
const hasFile = computed(() => Boolean(fileLabel.value || isInlineDataUri.value))

const inferredLabel = computed(() => {
  const match = (props.modelValue || '').trim().match(/^data:([^;,]+);base64,(.*)$/i)
  if (!match) return ''
  const approxBytes = Math.floor((match[2].length * 3) / 4)
  return `${match[1]} (${formatBytes(approxBytes)})`
})

watch(() => props.modelValue, (val) => {
  if (!val) {
    fileLabel.value = ''
  }
})

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

function readLocalFile(file: File) {
  errorText.value = ''
  if (file.size > props.maxBytes) {
    errorText.value = `文件「${file.name}」超过 ${maxMb.value}MB 上限`
    return
  }
  const reader = new FileReader()
  reader.onload = () => {
    if (typeof reader.result === 'string') {
      fileLabel.value = `${file.name} (${formatBytes(file.size)})`
      emit('update:modelValue', reader.result)
    }
  }
  reader.onerror = () => {
    errorText.value = `读取文件「${file.name}」失败`
  }
  reader.readAsDataURL(file)
}

function onNativeChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (file) readLocalFile(file)
}

function onDragOver() {
  if (!props.disabled) isDragging.value = true
}

function onDrop(event: DragEvent) {
  isDragging.value = false
  if (props.disabled) return
  const file = event.dataTransfer?.files?.[0]
  if (file) readLocalFile(file)
}

function clearValue() {
  errorText.value = ''
  fileLabel.value = ''
  emit('update:modelValue', '')
}
</script>

<style scoped>
.wf-file-field {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 12px;
  border: 1px dashed var(--el-border-color);
  border-radius: 10px;
  background: var(--el-fill-color-lighter);
  transition: border-color 0.16s ease, background-color 0.16s ease;
}

.wf-file-field.is-dragging {
  border-color: var(--el-color-primary);
  background: color-mix(in srgb, var(--el-color-primary) 8%, var(--el-fill-color-lighter));
}

.wf-file-dropbar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.wf-file-picker {
  position: relative;
  display: inline-flex;
  align-items: center;
  padding: 4px 10px;
  border-radius: 8px;
  border: 1px solid var(--el-color-primary-light-5);
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}

.wf-file-picker.is-disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.wf-file-native-input {
  position: absolute;
  width: 1px;
  height: 1px;
  opacity: 0;
  pointer-events: none;
}

.wf-file-limit {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  flex: 1;
  min-width: 160px;
}

.wf-file-preview {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid var(--el-border-color-lighter);
  background: var(--el-bg-color);
}

.wf-file-thumb {
  width: 44px;
  height: 44px;
  border-radius: 6px;
  object-fit: cover;
  border: 1px solid var(--el-border-color-lighter);
  flex-shrink: 0;
}

.wf-file-meta {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  font-size: 12px;
}

.wf-file-meta strong {
  color: var(--el-text-color-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.wf-file-meta span {
  color: var(--el-text-color-secondary);
}

.wf-file-error {
  margin: 0;
  font-size: 12px;
  color: var(--el-color-danger);
}
</style>
