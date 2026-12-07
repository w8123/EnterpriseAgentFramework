<template>
  <div class="studio-json-tree" :class="{ 'is-compact': compact, 'is-nested': depth > 0 }">
    <template v-if="isExpandable">
      <div class="sjt-branch-head">
        <button
          type="button"
          class="sjt-toggle"
          :aria-expanded="expanded"
          @click="expanded = !expanded"
        >
          <span class="sjt-caret" :class="{ 'is-open': expanded }">▸</span>
          <span v-if="keyName !== undefined" class="sjt-key">{{ keyName }}:</span>
          <span class="sjt-summary">{{ branchSummary }}</span>
        </button>
        <div class="sjt-actions">
          <button
            v-if="currentPath"
            type="button"
            class="sjt-action-btn"
            :title="`复制路径 ${currentPath}`"
            @click.stop="copyToClipboard(currentPath, '路径')"
          >
            路径
          </button>
          <button
            type="button"
            class="sjt-action-btn"
            title="复制 JSON"
            @click.stop="copyToClipboard(serializedValue, 'JSON')"
          >
            复制
          </button>
        </div>
      </div>
      <div v-if="expanded" class="sjt-children">
        <div v-for="entry in childEntries" :key="entry.key" class="sjt-child-row">
          <StudioJsonTree
            :value="entry.val"
            :key-name="entry.key"
            :root-path="entry.path"
            :depth="depth + 1"
            :initial-expand-depth="initialExpandDepth"
            :compact="compact"
          />
        </div>
      </div>
    </template>

    <div v-else class="sjt-leaf-row">
      <span v-if="keyName !== undefined" class="sjt-key">{{ keyName }}:</span>
      <span class="sjt-value" :class="`is-${valueKind}`">
        {{ displayPrimitive }}
      </span>
      <button
        v-if="isLongString"
        type="button"
        class="sjt-more-btn"
        @click.stop="stringExpanded = !stringExpanded"
      >
        {{ stringExpanded ? '收起' : '展开' }}
      </button>
      <div class="sjt-actions">
        <button
          v-if="currentPath"
          type="button"
          class="sjt-action-btn"
          :title="`复制路径 ${currentPath}`"
          @click.stop="copyToClipboard(currentPath, '路径')"
        >
          路径
        </button>
        <button
          type="button"
          class="sjt-action-btn"
          title="复制值"
          @click.stop="copyToClipboard(rawCopyText, '值')"
        >
          复制
        </button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'

defineOptions({ name: 'StudioJsonTree' })

const STRING_TRUNCATE_LIMIT = 160

const props = withDefaults(defineProps<{
  value: unknown
  keyName?: string
  rootPath?: string
  depth?: number
  initialExpandDepth?: number
  compact?: boolean
}>(), {
  rootPath: '',
  depth: 0,
  initialExpandDepth: 2,
  compact: false,
})

const expanded = ref(props.depth < props.initialExpandDepth)
const stringExpanded = ref(false)

watch(
  () => props.value,
  () => {
    stringExpanded.value = false
  },
)

const isArray = computed(() => Array.isArray(props.value))
const isObject = computed(
  () => props.value !== null && typeof props.value === 'object' && !Array.isArray(props.value),
)

const childEntries = computed(() => {
  if (isArray.value) {
    return (props.value as unknown[]).map((val, idx) => ({
      key: `[${idx}]`,
      val,
      path: props.rootPath ? `${props.rootPath}[${idx}]` : `[${idx}]`,
    }))
  }
  if (isObject.value) {
    return Object.entries(props.value as Record<string, unknown>).map(([key, val]) => ({
      key,
      val,
      path: props.rootPath ? `${props.rootPath}.${key}` : key,
    }))
  }
  return []
})

const isExpandable = computed(() => (isArray.value || isObject.value) && childEntries.value.length > 0)

const currentPath = computed(() => props.rootPath || '')

const branchSummary = computed(() => {
  if (isArray.value) return `Array(${childEntries.value.length})`
  return `{ ${childEntries.value.length} 项 }`
})

const valueKind = computed(() => {
  if (props.value === null || props.value === undefined) return 'null'
  if (Array.isArray(props.value)) return 'empty'
  if (typeof props.value === 'object') return 'empty'
  if (typeof props.value === 'string') return 'string'
  if (typeof props.value === 'number') return 'number'
  if (typeof props.value === 'boolean') return 'boolean'
  return 'other'
})

const isLongString = computed(
  () => typeof props.value === 'string' && props.value.length > STRING_TRUNCATE_LIMIT,
)

const displayPrimitive = computed(() => {
  if (props.value === null) return 'null'
  if (props.value === undefined) return 'undefined'
  if (Array.isArray(props.value)) return '[]'
  if (typeof props.value === 'object') return '{}'
  if (typeof props.value === 'string') {
    if (isLongString.value && !stringExpanded.value) {
      return `"${props.value.slice(0, STRING_TRUNCATE_LIMIT)}…"`
    }
    return JSON.stringify(props.value)
  }
  return String(props.value)
})

const serializedValue = computed(() => {
  try {
    return JSON.stringify(props.value, null, 2)
  } catch {
    return String(props.value)
  }
})

const rawCopyText = computed(() => {
  if (typeof props.value === 'string') return props.value
  return serializedValue.value
})

async function copyToClipboard(text: string, label: string) {
  try {
    if (navigator?.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
    }
    ElMessage.success(`已复制${label}`)
  } catch {
    ElMessage.warning(`无法复制${label}`)
  }
}
</script>

<style scoped lang="scss">
.studio-json-tree {
  font-family: 'Cascadia Code', 'Fira Code', ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-primary);
}

.studio-json-tree.is-compact {
  font-size: 11.5px;
  line-height: 1.45;
}

.sjt-branch-head,
.sjt-leaf-row {
  display: flex;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 6px;
  padding: 2px 4px;
  border-radius: 6px;
}

.sjt-branch-head:hover,
.sjt-leaf-row:hover {
  background: color-mix(in srgb, var(--brand-primary) 6%, transparent);
}

.sjt-toggle {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0;
  border: 0;
  background: transparent;
  color: inherit;
  font: inherit;
  cursor: pointer;
  text-align: left;
}

.sjt-caret {
  display: inline-block;
  width: 12px;
  color: var(--text-muted);
  transition: transform 0.12s ease;
}

.sjt-caret.is-open {
  transform: rotate(90deg);
}

.sjt-key {
  color: var(--text-secondary);
  font-weight: 700;
}

.sjt-summary {
  padding: 0 6px;
  border-radius: 999px;
  background: var(--surface-glass-inset);
  color: var(--text-muted);
  font-size: 10.5px;
  font-weight: 600;
}

.sjt-children {
  margin-left: 14px;
  padding-left: 8px;
  border-left: 1px dashed var(--border-glass-edge);
}

.sjt-value {
  word-break: break-word;
  white-space: pre-wrap;
}

.sjt-value.is-string { color: var(--status-success); }
.sjt-value.is-number { color: var(--brand-on-surface); }
.sjt-value.is-boolean { color: var(--status-warning); font-weight: 700; }
.sjt-value.is-null,
.sjt-value.is-empty { color: var(--text-muted); font-style: italic; }

.sjt-more-btn {
  padding: 0 5px;
  border: 1px solid var(--border-subtle);
  border-radius: 4px;
  background: var(--surface-solid-control);
  color: var(--brand-on-surface);
  font-size: 10px;
  cursor: pointer;
}

.sjt-actions {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-left: auto;
  opacity: 0;
  transition: opacity 0.12s ease;
}

.sjt-branch-head:hover .sjt-actions,
.sjt-leaf-row:hover .sjt-actions,
.sjt-branch-head:focus-within .sjt-actions,
.sjt-leaf-row:focus-within .sjt-actions {
  opacity: 1;
}

.sjt-action-btn {
  padding: 1px 6px;
  border: 1px solid var(--border-glass-edge);
  border-radius: 5px;
  background: var(--surface-solid-panel);
  color: var(--text-secondary);
  font-family: inherit;
  font-size: 10px;
  cursor: pointer;
}

.sjt-action-btn:hover {
  border-color: var(--brand-primary);
  color: var(--brand-on-surface);
}
</style>
