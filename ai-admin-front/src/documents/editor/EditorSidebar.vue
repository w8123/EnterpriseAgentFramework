<script setup lang="ts">
import { computed, ref } from 'vue'
import { Files, List } from '@element-plus/icons-vue'
import type { Block, DocComment, Suggestion } from '../types'
import type { PageSheet } from './pagination'

const props = defineProps<{
  pages: PageSheet[]
  blocks: Block[]
  comments: DocComment[]
  suggestions: Suggestion[]
  showRevisions: boolean
  currentPage: number
  activeBlockId: string | null
}>()

const emit = defineEmits<{
  (e: 'select-page', page: number): void
  (e: 'locate-block', blockId: string): void
}>()

const activeTab = ref<'pages' | 'outline'>('pages')

const blockPageMap = computed(() => {
  const map = new Map<string, number>()
  for (const sheet of props.pages) {
    for (const item of sheet.items) {
      map.set(item.block.id, sheet.page)
    }
  }
  return map
})

const outlineItems = computed(() =>
  props.blocks
    .filter((b) => b.kind === 'title' || b.kind === 'heading')
    .map((b) => ({
      id: b.id,
      kind: b.kind,
      text: b.text.trim() || (b.kind === 'title' ? '（未命名标题）' : '（未命名章节）'),
      page: blockPageMap.value.get(b.id) ?? 1,
    })),
)

function pageStats(sheet: PageSheet): { revisions: number; comments: number } {
  const ids = new Set(sheet.items.map((i) => i.block.id))
  const revisions = props.showRevisions
    ? props.suggestions.filter((s) => s.status === 'pending' && ids.has(s.blockId)).length
    : 0
  const comments = props.comments.filter((c) => !c.resolved && ids.has(c.blockId)).length
  return { revisions, comments }
}
</script>

<template>
  <aside class="doc-sidebar glass-surface-panel" aria-label="文档导航侧栏">
    <div class="doc-sidebar__tabs" role="tablist" aria-label="导航视图切换">
      <button
        type="button"
        role="tab"
        class="doc-sidebar__tab"
        :aria-selected="activeTab === 'pages'"
        :class="{ 'is-active': activeTab === 'pages' }"
        @click="activeTab = 'pages'"
      >
        <i class="rd-icon"><Files /></i>
        <span>页面 ({{ pages.length }})</span>
      </button>
      <button
        type="button"
        role="tab"
        class="doc-sidebar__tab"
        :aria-selected="activeTab === 'outline'"
        :class="{ 'is-active': activeTab === 'outline' }"
        @click="activeTab = 'outline'"
      >
        <i class="rd-icon"><List /></i>
        <span>大纲 ({{ outlineItems.length }})</span>
      </button>
    </div>

    <!-- 页面缩略图列表 -->
    <div v-if="activeTab === 'pages'" class="doc-sidebar__body" role="tabpanel">
      <button
        v-for="sheet in pages"
        :key="sheet.page"
        type="button"
        class="doc-thumb-item"
        :class="{ 'is-current': sheet.page === currentPage }"
        :aria-label="`跳转到第 ${sheet.page} 页`"
        :aria-current="sheet.page === currentPage ? 'page' : undefined"
        @click="emit('select-page', sheet.page)"
      >
        <div class="doc-thumb-sheet">
          <div
            v-for="placement in sheet.items.slice(0, 10)"
            :key="placement.block.id"
            class="doc-thumb-block"
            :class="`doc-thumb-block--${placement.block.kind}`"
          >
            <template v-if="placement.block.kind === 'table'">
              <span class="doc-thumb-grid" />
            </template>
            <template v-else-if="placement.block.kind === 'image'">
              <span class="doc-thumb-img" />
            </template>
            <template v-else-if="placement.block.kind !== 'pageBreak'">
              <span class="doc-thumb-text">{{ placement.block.text.slice(0, 26) }}</span>
            </template>
          </div>
        </div>
        <div class="doc-thumb-meta">
          <span class="doc-thumb-meta__page">第 {{ sheet.page }} 页</span>
          <span class="doc-thumb-meta__badges">
            <i
              v-if="pageStats(sheet).revisions > 0"
              class="doc-thumb-dot doc-thumb-dot--revision"
              :title="`${pageStats(sheet).revisions} 处待处理修订`"
            />
            <i
              v-if="pageStats(sheet).comments > 0"
              class="doc-thumb-dot doc-thumb-dot--comment"
              :title="`${pageStats(sheet).comments} 条批注`"
            />
          </span>
        </div>
      </button>
    </div>

    <!-- 文档大纲树 -->
    <div v-else class="doc-sidebar__body" role="tabpanel">
      <div v-if="outlineItems.length === 0" class="doc-sidebar__empty">
        暂无标题或章节大纲
      </div>
      <button
        v-for="item in outlineItems"
        :key="item.id"
        type="button"
        class="doc-outline-item"
        :class="[
          `doc-outline-item--${item.kind}`,
          { 'is-active': item.id === activeBlockId },
        ]"
        @click="emit('locate-block', item.id)"
      >
        <span class="doc-outline-item__title">{{ item.text }}</span>
        <span class="doc-outline-item__page">P{{ item.page }}</span>
      </button>
    </div>
  </aside>
</template>

<style scoped lang="scss">
.doc-sidebar {
  display: flex;
  flex-direction: column;
  width: 196px;
  min-width: 164px;
  max-width: 220px;
  flex-shrink: 0;
  border-top: 0;
  border-bottom: 0;
  border-left: 0;
  border-radius: 0;
  overflow: hidden;
}

.doc-sidebar__tabs {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 4px;
  padding: 6px 8px;
  border-bottom: 1px solid var(--border-divider);
}

.doc-sidebar__tab {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  height: 28px;
  padding: 0 6px;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;

  &:hover {
    background: var(--surface-hover);
    color: var(--text-primary);
  }

  &.is-active {
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
    font-weight: 600;
  }
}

.doc-sidebar__body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 10px 8px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.doc-thumb-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 5px;
  padding: 8px 6px;
  border: 1px solid transparent;
  border-radius: var(--radius-md);
  background: transparent;
  cursor: pointer;
  text-align: left;

  &:hover {
    background: var(--surface-hover);
  }

  &.is-current {
    border-color: var(--border-focus);
    background: var(--surface-reading-current);
  }
}

.doc-thumb-sheet {
  width: 108px;
  height: 152px;
  padding: 10px 11px;
  box-sizing: border-box;
  border-radius: 4px;
  border: 1px solid var(--border-readable);
  background: var(--surface-solid-opaque);
  box-shadow: var(--shadow-panel);
  overflow: hidden;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.doc-thumb-block {
  width: 100%;
  overflow: hidden;

  &--title .doc-thumb-text {
    display: block;
    font-size: 7.5px;
    font-weight: 700;
    color: var(--text-primary);
    text-align: center;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  &--heading .doc-thumb-text {
    display: block;
    font-size: 7px;
    font-weight: 700;
    color: var(--text-primary);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  &--paragraph .doc-thumb-text {
    display: block;
    font-size: 6px;
    line-height: 1.35;
    color: var(--text-muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
}

.doc-thumb-grid {
  display: block;
  width: 100%;
  height: 16px;
  border: 1px solid var(--border-readable);
  background: var(--surface-reading-header);
  border-radius: 2px;
}

.doc-thumb-img {
  display: block;
  width: 100%;
  height: 22px;
  border-radius: 2px;
  background: var(--surface-reading-stripe);
  border: 1px dashed var(--border-readable);
}

.doc-thumb-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 108px;
  font-size: 11.5px;
  color: var(--text-secondary);
}

.doc-thumb-meta__badges {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.doc-thumb-dot {
  width: 7px;
  height: 7px;
  border-radius: var(--radius-pill);

  &--revision {
    background: var(--status-danger);
  }

  &--comment {
    background: var(--status-warning);
  }
}

.doc-sidebar__empty {
  padding: 24px 8px;
  text-align: center;
  color: var(--text-muted);
  font-size: 12.5px;
}

.doc-outline-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  width: 100%;
  padding: 6px 8px;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-primary);
  font-size: 12.5px;
  text-align: left;
  cursor: pointer;

  &--title {
    font-weight: 700;
  }

  &--heading {
    padding-left: 16px;
    font-weight: 500;
    color: var(--text-secondary);
  }

  &:hover {
    background: var(--surface-hover);
  }

  &.is-active {
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
  }
}

.doc-outline-item__title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.doc-outline-item__page {
  flex-shrink: 0;
  padding: 1px 5px;
  border-radius: var(--radius-pill);
  background: var(--surface-hover);
  color: var(--text-muted);
  font-size: 11px;
}
</style>
