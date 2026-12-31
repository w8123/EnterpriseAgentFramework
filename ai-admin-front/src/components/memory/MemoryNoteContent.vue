<template>
  <div v-if="html.trim()" class="note-content" v-html="html" />
  <p v-else class="note-content__empty">暂无可预览的内容</p>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { renderMemoryNote } from './memoryMarkdown'

const props = defineProps<{ content: string }>()
const html = computed(() => renderMemoryNote(props.content))
</script>

<style scoped lang="scss">
.note-content {
  font-size: 14px;
  line-height: 1.8;
  color: var(--text-primary);
  overflow-wrap: anywhere;
  min-width: 0;
  :deep(:is(p, blockquote, ul, ol, pre, table)) { margin: 0.65em 0; }
  :deep(:is(h1, h2, h3, h4, h5, h6)) {
    margin: 1.3em 0 0.4em;
    line-height: 1.5;
    font-size: 1.1em;
    font-weight: 650;
  }
  :deep(h1) { font-size: 1.45em; }
  :deep(h2) { font-size: 1.26em; }
  :deep(:is(ul, ol)) { padding-inline-start: 1.6em; }
  :deep(ul) { list-style: disc; }
  :deep(ol) { list-style: decimal; }
  :deep(li > p) { margin-block: 0; }
  :deep(blockquote) {
    padding: 0.15em 1em;
    border-inline-start: 3px solid var(--brand-on-surface);
    background: var(--surface-hover);
    color: var(--text-secondary);
  }
  :deep(a) { color: var(--text-link); text-decoration: underline; }
  :deep(code), :deep(pre) {
    font-family: var(--font-family-mono);
    background: var(--code-surface);
    color: var(--code-text);
    border-radius: var(--radius-sm);
  }
  :deep(code) { padding: 0.1em 0.3em; }
  :deep(pre) { overflow-x: auto; padding: 0.8em 1em; line-height: 1.6; }
  :deep(pre code) { padding: 0; }
  :deep(table) { display: block; overflow-x: auto; border-collapse: collapse; }
  :deep(th), :deep(td) {
    border: 1px solid var(--border-readable);
    padding: 0.4em 0.85em;
    min-width: 5em;
    text-align: left;
    vertical-align: top;
  }
  :deep(th) { background: var(--surface-hover); }
  :deep(hr) { border: 0; border-block-start: 1px solid var(--border-readable); }
  :deep(> :first-child) { margin-block-start: 0; }
  :deep(> :last-child) { margin-block-end: 0; }
}
.note-content__empty { color: var(--text-muted); }
</style>
