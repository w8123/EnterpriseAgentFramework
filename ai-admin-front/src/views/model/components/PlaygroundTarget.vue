<script setup lang="ts">
import { ArrowDown, Plus } from '@element-plus/icons-vue'
import type { ModelInstance } from '@/types/model'
import { modelSource } from '../playground'
import ModelProviderIcon from './ModelProviderIcon.vue'

defineProps<{ item?: ModelInstance, disabled?: boolean }>()
defineEmits<{ pick: [] }>()
</script>

<template>
  <button type="button" class="target" :disabled="disabled" @click="$emit('pick')"
    :aria-label="item ? '切换模型，当前为' + item.name : '选择模型'">
    <template v-if="item">
      <ModelProviderIcon :provider="item.provider" :size="36" aria-hidden="true" />
      <span class="identity">
        <strong :title="item.name">{{ item.name }}</strong>
        <small :title="modelSource(item)">{{ modelSource(item) }}</small>
      </span>
      <el-icon aria-hidden="true"><ArrowDown /></el-icon>
    </template>
    <template v-else><el-icon aria-hidden="true"><Plus /></el-icon>选择模型</template>
  </button>
</template>

<style scoped>
.target {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  padding: 5px 8px;
  border: none;
  border-radius: var(--radius-md);
  background: transparent;
  color: var(--text-primary);
  font: inherit;
  font-size: 14px;
  text-align: left;
  cursor: pointer;
}
.target:disabled { cursor: default; }
.target:hover:not(:disabled) { background: var(--surface-reading-hover); }
.target:focus-visible { outline: 2px solid var(--border-focus); }
.identity { min-width: 0; display: grid; gap: 3px; }
.identity strong, .identity small { overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.identity strong { font-size: 15px; font-weight: 650; }
.identity small { color: var(--text-secondary); font-size: 12px; }
</style>
