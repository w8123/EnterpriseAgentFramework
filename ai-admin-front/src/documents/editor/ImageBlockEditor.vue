<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { parseDataUrlImage } from '../office/binary'
import type { Block } from '../types'

const props = defineProps<{
  block: Block
  readOnly: boolean
  isActive: boolean
  flashed: boolean
}>()

const emit = defineEmits<{
  (e: 'update-block', payload: { blockId: string; patch: Partial<Block> }): void
  (e: 'remove-block', blockId: string): void
  (e: 'activate', blockId: string): void
  (e: 'measure'): void
}>()

const fileInputRef = ref<HTMLInputElement | null>(null)
const urlDraft = ref(props.block.image ?? '')
function isEmbeddedImage(source: string): boolean {
  try {
    parseDataUrlImage(source)
    return true
  } catch {
    return false
  }
}
const imageSource = computed(() => props.block.image && isEmbeddedImage(props.block.image) ? props.block.image : '')
const sourceError = ref('')
const editingSource = ref(!props.block.image)
const isComposingCaption = ref(false)

watch(
  () => props.block.image,
  (next) => {
    urlDraft.value = next ?? ''
    if (next) editingSource.value = false
  },
)

function triggerFileSelect() {
  if (props.readOnly) return
  fileInputRef.value?.click()
}

function handleFileChange(event: Event) {
  if (props.readOnly) return
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  const reader = new FileReader()
  reader.onload = () => {
    const dataUrl = typeof reader.result === 'string' ? reader.result : ''
    if (props.readOnly) return
    if (!isEmbeddedImage(dataUrl)) {
      sourceError.value = '请选择支持的内嵌图片'
      return
    }
    sourceError.value = ''
    emit('update-block', {
      blockId: props.block.id,
      patch: {
        image: dataUrl,
        text: props.block.text || file.name.replace(/\.[^.]+$/, ''),
      },
    })
    editingSource.value = false
  }
  reader.readAsDataURL(file)
  input.value = ''
}

function applyUrlSource() {
  if (props.readOnly) return
  const trimmed = urlDraft.value.trim()
  if (!isEmbeddedImage(trimmed)) {
    sourceError.value = '仅支持内嵌光栅图片 Data URI'
    return
  }
  sourceError.value = ''
  emit('update-block', {
    blockId: props.block.id,
    patch: { image: trimmed },
  })
  editingSource.value = false
}

function handleCaptionInput(event: Event) {
  if (props.readOnly || isComposingCaption.value) return
  const target = event.target as HTMLInputElement
  emit('update-block', {
    blockId: props.block.id,
    patch: { text: target.value },
  })
}

function handleCaptionCompositionEnd(event: CompositionEvent) {
  isComposingCaption.value = false
  if (props.readOnly) return
  const target = event.target as HTMLInputElement
  emit('update-block', {
    blockId: props.block.id,
    patch: { text: target.value },
  })
}

function setAlign(align: 'left' | 'center' | 'right') {
  if (props.readOnly) return
  emit('update-block', { blockId: props.block.id, patch: { align } })
}
</script>

<template>
  <figure
    class="doc-image-block"
    :class="[
      `doc-image-block--${block.align ?? 'center'}`,
      { 'is-active': isActive, 'is-flashed': flashed },
    ]"
    :data-block-id="block.id"
    @click="emit('activate', block.id)"
  >
    <input
      ref="fileInputRef"
      type="file"
      accept="image/png,image/jpeg,image/webp,image/gif"
      class="doc-image-block__file"
      aria-hidden="true"
      tabindex="-1"
      @change="handleFileChange"
    />

    <div v-if="isActive && !readOnly" class="doc-image-toolbar" role="toolbar" aria-label="图片操作">
      <button
        type="button"
        class="doc-image-toolbar__btn"
        :aria-pressed="(block.align ?? 'center') === 'left'"
        @click.stop="setAlign('left')"
      >
        左对齐
      </button>
      <button
        type="button"
        class="doc-image-toolbar__btn"
        :aria-pressed="(block.align ?? 'center') === 'center'"
        @click.stop="setAlign('center')"
      >
        居中
      </button>
      <button
        type="button"
        class="doc-image-toolbar__btn"
        :aria-pressed="(block.align ?? 'center') === 'right'"
        @click.stop="setAlign('right')"
      >
        右对齐
      </button>
      <span class="doc-image-toolbar__sep" aria-hidden="true" />
      <button type="button" class="doc-image-toolbar__btn" @click.stop="triggerFileSelect">
        上传图片
      </button>
      <button
        type="button"
        class="doc-image-toolbar__btn"
        @click.stop="editingSource = !editingSource"
      >
        图片地址
      </button>
      <button
        type="button"
        class="doc-image-toolbar__btn doc-image-toolbar__btn--danger"
        aria-label="删除图片"
        @click.stop="emit('remove-block', block.id)"
      >
        删除
      </button>
    </div>

    <div v-if="!imageSource || (editingSource && !readOnly)" class="doc-image-placeholder">
      <template v-if="!readOnly">
        <div class="doc-image-placeholder__actions">
          <button type="button" class="doc-image-placeholder__upload" @click.stop="triggerFileSelect">
            选择本地图片
          </button>
          <div class="doc-image-placeholder__url-row">
            <input
              v-model="urlDraft"
              type="text"
              class="doc-image-placeholder__url-input"
              placeholder="或粘贴内嵌图片 Data URI..."
              aria-label="图片地址"
              @keydown.enter.prevent="applyUrlSource"
            />
            <button
              type="button"
              class="doc-image-placeholder__confirm"
              :disabled="!urlDraft.trim()"
              @click.stop="applyUrlSource"
            >
              确定
            </button>
          </div>
        </div>
        <span v-if="sourceError" role="alert">{{ sourceError }}</span>
      </template>
      <span v-else class="doc-image-placeholder__empty">未设置图片内容</span>
    </div>

    <div v-if="imageSource" class="doc-image-frame">
      <img
        :src="imageSource"
        :alt="block.text || '文档图片'"
        class="doc-image-frame__img"
        @load="emit('measure')"
        @error="emit('measure')"
      />
    </div>

    <figcaption v-if="!readOnly || block.text" class="doc-image-caption">
      <input
        v-if="!readOnly"
        type="text"
        class="doc-image-caption__input"
        :value="block.text"
        placeholder="添加图注说明（可选）..."
        aria-label="图片说明"
        @focus="emit('activate', block.id)"
        @compositionstart="isComposingCaption = true"
        @compositionend="handleCaptionCompositionEnd"
        @input="handleCaptionInput"
      />
      <span v-else class="doc-image-caption__text">{{ block.text }}</span>
    </figcaption>
  </figure>
</template>

<style scoped lang="scss">
.doc-image-block {
  margin: 8px 0;
  padding: 6px;
  border-radius: var(--radius-md);
  border: 1px solid transparent;

  &.is-active {
    border-color: var(--border-readable);
    background: color-mix(in srgb, var(--brand-primary) 3%, transparent);
  }

  &.is-flashed {
    box-shadow: var(--focus-ring);
  }

  &--left .doc-image-frame {
    justify-content: flex-start;
  }

  &--center .doc-image-frame {
    justify-content: center;
  }

  &--right .doc-image-frame {
    justify-content: flex-end;
  }
}

.doc-image-block__file {
  display: none;
}

.doc-image-toolbar {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  margin-bottom: 8px;
  padding: 4px 8px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-readable);
  background: var(--surface-solid-control);
}

.doc-image-toolbar__btn {
  padding: 3px 8px;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-primary);
  font-size: 12px;
  cursor: pointer;

  &[aria-pressed='true'] {
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
    font-weight: 600;
  }

  &:hover {
    background: var(--surface-hover);
  }

  &--danger {
    color: var(--status-danger);
  }
}

.doc-image-toolbar__sep {
  width: 1px;
  height: 14px;
  background: var(--border-divider);
}

.doc-image-placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  min-height: 96px;
  padding: 16px;
  border-radius: var(--radius-md);
  border: 1px dashed var(--border-readable);
  background: var(--surface-reading-stripe);
}

.doc-image-placeholder__actions {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  width: 100%;
  max-width: 420px;
}

.doc-image-placeholder__upload {
  padding: 6px 14px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-readable);
  background: var(--surface-solid-control);
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;

  &:hover {
    border-color: var(--border-focus);
  }
}

.doc-image-placeholder__url-row {
  display: flex;
  gap: 6px;
  width: 100%;
}

.doc-image-placeholder__url-input {
  flex: 1;
  min-width: 0;
  padding: 5px 10px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-readable);
  background: var(--surface-solid-control);
  color: var(--text-primary);
  font-size: 12.5px;
  outline: none;

  &:focus {
    border-color: var(--border-focus);
  }
}

.doc-image-placeholder__confirm {
  padding: 5px 12px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-readable);
  background: var(--surface-reading-current);
  color: var(--brand-on-surface);
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;

  &:disabled {
    opacity: 0.5;
    cursor: not-allowed;
  }
}

.doc-image-placeholder__empty {
  color: var(--text-muted);
  font-size: 13px;
}

.doc-image-frame {
  display: flex;
  width: 100%;
}

.doc-image-frame__img {
  display: block;
  max-width: 100%;
  max-height: 520px;
  height: auto;
  border-radius: var(--radius-sm);
  object-fit: contain;
}

.doc-image-caption {
  margin-top: 6px;
  text-align: center;
}

.doc-image-caption__input {
  width: 100%;
  padding: 2px 6px;
  border: 0;
  background: transparent;
  color: var(--text-muted);
  font-size: 12.5px;
  text-align: center;
  outline: none;

  &:focus {
    color: var(--text-primary);
  }
}

.doc-image-caption__text {
  color: var(--text-muted);
  font-size: 12.5px;
}
</style>
