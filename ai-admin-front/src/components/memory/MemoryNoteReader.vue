<template>
  <AppDrawer
    v-model="visible" title="笔记详情" :size="expanded ? '100%' : '660px'" destroy-on-close
    :class="{ 'note-reader--full': expanded }"
  >
    <template #header="{ titleId, titleClass }">
      <div class="note-reader__header">
        <span :id="titleId" :class="titleClass">笔记详情</span>
        <LiquidGlassButton source="backdrop" link @click="raw = !raw">
          {{ raw ? '阅读' : '查看原文' }}
        </LiquidGlassButton>
        <LiquidGlassButton source="backdrop" link :icon="FullScreen" @click="expanded = !expanded">
          {{ expanded ? '退出全屏' : '全屏' }}
        </LiquidGlassButton>
      </div>
    </template>
    <article v-if="item" class="note-reader">
      <header>
        <span v-if="location" class="note-reader__location">{{ location }}</span>
        <h2 v-if="item.title">{{ item.title }}</h2>
        <div class="note-reader__meta">
          <span v-if="source">{{ source }}</span>
          <span v-if="item.updatedAt">更新于 {{ formatTime(item.updatedAt) }}</span>
          <span v-if="item.expiresAt">有效至 {{ formatTime(item.expiresAt) }}</span>
        </div>
      </header>
      <pre v-if="raw" class="note-reader__source">{{ item.content }}</pre>
      <MemoryNoteContent v-else :content="item.content" />
    </article>
    <template #footer>
      <LiquidGlassButton source="backdrop" @click="visible = false">关闭</LiquidGlassButton>
      <LiquidGlassButton v-if="item" source="backdrop" type="primary" :icon="EditPen" @click="edit">编辑笔记</LiquidGlassButton>
    </template>
  </AppDrawer>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { EditPen, FullScreen } from '@element-plus/icons-vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { PersonalMemory } from '@/types/memory'
import MemoryNoteContent from './MemoryNoteContent.vue'

const visible = defineModel<boolean>({ required: true })
const props = defineProps<{ item?: PersonalMemory | null; location?: string; source?: string }>()
const emit = defineEmits<{ edit: [item: PersonalMemory] }>()
const expanded = ref(false)
const raw = ref(false)

watch([visible, () => props.item?.id], () => {
  if (visible.value) {
    expanded.value = false
    raw.value = false
  }
})

function formatTime(value: string) {
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

function edit() {
  if (!props.item) return
  visible.value = false
  emit('edit', props.item)
}
</script>

<style scoped lang="scss">
:global(.app-drawer.el-drawer.rtl.note-reader--full) {
  inset: 0;
  width: 100vw !important;
  max-inline-size: none;
  max-block-size: none;
  border-radius: 0;
}
.note-reader__header, .note-reader__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 12px;
}
.note-reader__header {
  flex: 1;
  margin-inline-end: 12px;
  > span { margin-inline-end: auto; }
}
.note-reader {
  max-width: 780px;
  margin-inline: auto;
  color: var(--text-primary);
  overflow-wrap: anywhere;
  header {
    padding-block-end: var(--section-gap);
    border-block-end: 1px solid var(--border-divider);
    margin-block-end: var(--section-gap);
  }
  h2 { margin: 8px 0; font-size: 21px; line-height: 1.45; }
}
.note-reader__meta { font-size: 12px; color: var(--text-muted); line-height: 1.65; }
.note-reader__location { font-size: 13px; color: var(--brand-on-surface); }
.note-reader__source {
  margin: 0;
  font-family: var(--font-family-mono);
  line-height: 1.8;
  white-space: pre-wrap;
}
</style>
