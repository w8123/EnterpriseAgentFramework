<template>
  <AppDrawer
    :model-value="modelValue"
    :title="route.query.changes === 'history' ? '变更记录' : '契约变更确认'"
    size="min(880px, 96vw)"
    class="capability-changes-drawer"
    append-to-body
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
  >
    <CapabilityReviewPanel
      v-if="projectCode"
      :project-code="projectCode"
      :method-titles="methodTitles"
      presentation="panel"
      @close="emit('update:modelValue', false)"
      @summary-change="emit('summaryChange', $event)"
      @catalog-change="emit('catalogChange')"
    />
    <p v-else class="capability-changes-drawer__empty" role="status">请先选择已配置项目编码的项目查看变更记录。</p>
  </AppDrawer>
</template>

<script setup lang="ts">
import { useRoute } from 'vue-router'
import AppDrawer from '@/components/common/AppDrawer.vue'
import CapabilityReviewPanel from '@/views/registry/components/CapabilityReviewPanel.vue'

defineProps<{
  modelValue: boolean
  projectCode: string
  methodTitles?: ReadonlyMap<string, string>
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  summaryChange: [summary: { pending: number; attention: number; state: 'unselected' | 'loading' | 'ready' | 'error' }]
  catalogChange: []
}>()

const route = useRoute()
</script>

<style scoped lang="scss">
.capability-changes-drawer :deep(.capability-review-panel) {
  padding: 4px 0 0;
}
.capability-changes-drawer__empty {
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.7;
}
</style>
