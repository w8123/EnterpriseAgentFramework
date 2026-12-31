<template>
  <el-popover
    v-model:visible="open"
    placement="bottom-end"
    trigger="click"
    :width="320"
    :disabled="effectiveDisabled"
    popper-class="studio-variable-insert-popover app-frosted-overlay"
  >
    <template #reference>
      <el-button size="small" plain :disabled="effectiveDisabled" class="var-insert-trigger">
        <code>{x}</code>
        <span>{{ label }}</span>
      </el-button>
    </template>
    <div class="var-insert-body">
      <el-input
        v-model="keyword"
        size="small"
        clearable
        placeholder="搜索变量名称或路径..."
      />
      <div class="var-insert-list">
        <div v-for="group in grouped" :key="group.group" class="var-insert-group">
          <div class="var-insert-group-title">{{ group.group }}</div>
          <button
            v-for="item in group.options"
            :key="item.value"
            type="button"
            class="var-insert-item"
            :disabled="effectiveDisabled"
            @click="pick(item.value)"
          >
            <div class="var-insert-item-head">
              <strong>{{ item.label }}</strong>
              <span class="var-type-pill" :class="`is-${item.valueType || 'any'}`">
                {{ formatVariableTypeBadge(item.valueType) }}
              </span>
            </div>
            <code>{{ item.value }}</code>
          </button>
        </div>
        <div v-if="!grouped.length" class="var-insert-empty">没有匹配的变量</div>
      </div>
    </div>
  </el-popover>
</template>

<script setup lang="ts">
import { computed, inject, ref } from 'vue'
import { formContextKey } from 'element-plus'
import type { StudioVariableOption } from '@/types/studio'
import { formatVariableTypeBadge, groupStudioVariableOptions } from './variableOptions'

const props = withDefaults(defineProps<{
  variableOptions?: Array<string | StudioVariableOption>
  label?: string
  disabled?: boolean
}>(), {
  label: '插入变量',
  disabled: false,
})

const emit = defineEmits<{
  insert: [value: string]
}>()

const formContext = inject(formContextKey, undefined)
const effectiveDisabled = computed(() => Boolean(props.disabled || formContext?.disabled))
const open = ref(false)
const keyword = ref('')

const grouped = computed(() => groupStudioVariableOptions(
  props.variableOptions,
  keyword.value,
))

function pick(path: string) {
  if (effectiveDisabled.value) return
  emit('insert', '{{ ' + path + ' }}')
  open.value = false
  keyword.value = ''
}
</script>

<style scoped lang="scss">
.var-insert-trigger {
  gap: 5px;
  code {
    color: var(--brand-primary);
    font-family: Consolas, Monaco, monospace;
    font-size: 11px;
    font-weight: 700;
  }
}

.var-insert-body {
  display: grid;
  gap: 10px;
}

.var-insert-list {
  display: grid;
  gap: 10px;
  max-height: 280px;
  overflow-y: auto;
  padding-right: 2px;
}

.var-insert-group {
  display: grid;
  gap: 4px;
}

.var-insert-group-title {
  padding: 2px 4px;
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 700;
}

.var-insert-item {
  display: grid;
  gap: 2px;
  width: 100%;
  padding: 6px 8px;
  border: 1px solid transparent;
  border-radius: 6px;
  background: transparent;
  color: var(--text-primary);
  text-align: left;
  cursor: pointer;

  &:hover {
    border-color: var(--border-readable);
    background: var(--surface-glass-selected);
  }

  strong {
    font-size: 12px;
    font-weight: 600;
    line-height: 1.35;
  }

  .var-insert-item-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
  }

  .var-type-pill {
    flex-shrink: 0;
    padding: 0 5px;
    border-radius: 4px;
    background: var(--surface-glass-inset);
    color: var(--text-muted);
    font-family: Consolas, Monaco, monospace;
    font-size: 10px;
    font-weight: 700;
    line-height: 16px;
  }

  .var-type-pill.is-string {
    color: var(--brand-primary);
    background: color-mix(in srgb, var(--brand-primary) 12%, transparent);
  }

  .var-type-pill.is-array {
    color: var(--status-warning);
    background: color-mix(in srgb, var(--status-warning) 14%, transparent);
  }

  .var-type-pill.is-object,
  .var-type-pill.is-file {
    color: var(--status-success);
    background: color-mix(in srgb, var(--status-success) 12%, transparent);
  }

  code {
    color: var(--brand-primary);
    font-family: Consolas, Monaco, monospace;
    font-size: 11px;
    overflow-wrap: anywhere;
  }
}

.var-insert-empty {
  padding: 16px 8px;
  color: var(--text-muted);
  font-size: 12px;
  text-align: center;
}
</style>
