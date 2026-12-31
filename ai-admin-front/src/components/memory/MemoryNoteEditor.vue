<template>
  <div class="note-editor">
    <AppDialog
      v-model="expanded"
      class="note-editor-dialog"
      title="编辑笔记"
      fullscreen
      destroy-on-close
      @opened="restoreFocus"
      @closed="restoreFocus"
    >
      <div ref="host" class="note-editor__host" />
    </AppDialog>
    <!-- Keep one textarea when expanding so the selection and unsaved draft stay together. -->
    <Teleport :to="host ?? 'body'" :disabled="!expanded || !host">
      <div class="note-editor__surface" :class="{ 'is-expanded': expanded }">
        <div class="note-editor__bar">
          <div v-if="!preview" class="note-editor__tools" role="group" aria-label="笔记格式">
            <button
              v-for="tool in tools" :key="tool" type="button" :disabled="disabled"
              :title="tool === '加粗' ? '加粗 (Ctrl+B)' : tool"
              @mousedown.prevent @click="format(tool)"
            >{{ tool }}</button>
          </div>
          <div class="note-editor__actions">
            <button type="button" @click="changePreview">
              <el-icon aria-hidden="true"><EditPen v-if="preview" /><View v-else /></el-icon>
              {{ preview ? '编辑' : '预览' }}
            </button>
            <button type="button" @click="expanded = !expanded">
              <el-icon aria-hidden="true"><Close v-if="expanded" /><FullScreen v-else /></el-icon>
              {{ expanded ? '返回表单' : '全屏' }}
            </button>
          </div>
        </div>
        <div v-if="preview" class="note-editor__preview" aria-label="笔记预览">
          <MemoryNoteContent :content="content" />
        </div>
        <textarea
          v-show="!preview" ref="input" v-model="content" :disabled="disabled" :maxlength="LIMIT"
          aria-label="笔记内容" rows="6" placeholder="写下工作背景或常用资料，请勿存入密码或密钥。"
          @keydown="shortcut" @input="overflow = false"
        />
        <div class="note-editor__caption">
          <span v-if="overflow" role="alert">添加格式后将超出字数限制</span>
          <span v-else>支持 Markdown</span>
          <span>{{ content.length }} / {{ LIMIT }}</span>
        </div>
      </div>
    </Teleport>
  </div>
</template>

<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { Close, EditPen, FullScreen, View } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import MemoryNoteContent from './MemoryNoteContent.vue'

const LIMIT = 16_000
const tools = ['标题', '加粗', '列表', '引用', '表格', '代码'] as const
type Tool = typeof tools[number]
const props = defineProps<{ disabled?: boolean }>()
const content = defineModel<string>({ required: true })
const input = ref<HTMLTextAreaElement>()
const host = ref<HTMLElement>()
const preview = ref(false)
const expanded = ref(false)
const overflow = ref(false)

function restoreFocus() {
  if (!preview.value) input.value?.focus({ preventScroll: true })
}

function focus() {
  preview.value = false
  void nextTick(restoreFocus)
}
defineExpose({ focus })

function changePreview() {
  preview.value = !preview.value
  if (!preview.value) void nextTick(restoreFocus)
}

function shortcut(event: KeyboardEvent) {
  if (event.isComposing || event.key.toLowerCase() !== 'b' || !(event.ctrlKey || event.metaKey)) return
  event.preventDefault()
  format('加粗')
}

async function format(tool: Tool) {
  const field = input.value
  if (!field || props.disabled) return
  const { value, selectionStart: start, selectionEnd: end } = field
  const selected = value.slice(start, end)
  let text = selected || tool
  let left = ''
  let right = ''
  if (tool === '加粗') {
    left = right = '**'
  } else {
    const before = value.slice(0, start)
    const after = value.slice(end)
    left = before && !before.endsWith('\n') ? '\n' : ''
    right = after && !after.startsWith('\n') ? '\n' : ''
    if (tool === '表格' || tool === '代码') {
      if (before) left += '\n'
      if (after) right += '\n'
      if (tool === '表格') {
        left += '| '
        text = (selected || '项目').replace(/\r?\n/g, ' ').replace(/\|/g, '\\|')
        right = ' | 说明 |\n| --- | --- |\n| 内容 | 详情 |' + right
      } else {
        const fence = '`'.repeat(Math.max(2, ...(selected.match(/`+/g) || []).map(s => s.length)) + 1)
        left += fence + '\n'
        right = '\n' + fence + right
      }
    } else {
      const marker = tool === '列表' ? '- ' : tool === '引用' ? '> ' : '## '
      left += marker
      text = text.split('\n').join('\n' + marker)
    }
  }
  const insertion = left + text + right
  overflow.value = value.length - selected.length + insertion.length > LIMIT
  if (overflow.value) return
  content.value = value.slice(0, start) + insertion + value.slice(end)
  await nextTick()
  field.focus()
  field.setSelectionRange(start + left.length, start + left.length + text.length)
}
</script>

<style scoped lang="scss">
.note-editor, .note-editor__host { width: 100%; min-width: 0; }
.note-editor__surface {
  display: flex;
  flex-direction: column;
  color: var(--text-primary);
  font-size: 14px;
  line-height: 1.5;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-readable);
  background: var(--surface-solid-control);
  overflow: hidden;
  &:focus-within { border-color: var(--border-focus); box-shadow: var(--focus-ring); }
}
.note-editor__bar, .note-editor__tools, .note-editor__actions, .note-editor__caption {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
}
.note-editor__bar {
  padding: 5px 6px;
  border-bottom: 1px solid var(--border-divider);
  background: var(--surface-hover);
}
.note-editor__actions { margin-inline-start: auto; color: var(--brand-on-surface); }
.note-editor__bar button {
  color: inherit;
  background: none;
  border: 0;
  border-radius: var(--radius-sm);
  font: inherit;
  font-size: 13px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  min-height: 30px;
  padding-inline: 7px;
  cursor: pointer;
  &:hover:not(:disabled) { background: var(--surface-pressed); color: var(--brand-on-surface); }
  &:focus-visible { outline: 2px solid var(--border-focus); }
  &:disabled { cursor: not-allowed; color: var(--text-disabled); }
}
.note-editor__surface textarea, .note-editor__preview {
  display: block;
  width: 100%;
  min-height: 9em;
  max-height: 42dvh;
  box-sizing: border-box;
  font: inherit;
  line-height: 1.7;
  color: inherit;
  padding: 12px;
  border: 0;
  outline: none;
  background: transparent;
  resize: vertical;
  overflow: auto;
  overscroll-behavior: contain;
}
.note-editor__surface textarea::placeholder { color: var(--text-muted); }
.note-editor__caption {
  justify-content: space-between;
  gap: 4px;
  color: var(--text-muted);
  font-size: 12px;
  padding: 4px 12px 8px;
  font-variant-numeric: tabular-nums;
  [role='alert'] { color: var(--status-danger); }
}
:global(.app-dialog.el-dialog.note-editor-dialog .el-dialog__body) {
  display: flex;
}
.note-editor__host { display: flex; justify-content: center; }
.note-editor__surface.is-expanded {
  width: min(100%, 960px);
  min-height: 0;
  textarea, .note-editor__preview { flex: 1; max-height: none; min-height: 0; resize: none; padding: var(--panel-padding); }
}
@media (pointer: coarse) {
  .note-editor__bar button { min-height: 40px; }
  .note-editor__surface textarea { font-size: 16px; }
}
</style>
