<script setup lang="ts">
import { computed } from 'vue'
import type { PersonalWorkItem } from '@/api/personalWork'
import AppDialog from '@/components/common/AppDialog.vue'
import BusinessWriteDialog from './BusinessWriteDialog.vue'
import McpApprovalDialog from './McpApprovalDialog.vue'
import PlatformApprovalDialog from './PlatformApprovalDialog.vue'
import WorkflowApprovalDialog from './WorkflowApprovalDialog.vue'

const props = defineProps<{ item: PersonalWorkItem }>()
const emit = defineEmits<{ changed: []; close: [] }>()
const mcpId = computed(() => Number(props.item.ref))
const review = computed(() => props.item.kind === 'review' && props.item.state === 'todo'
  && !!props.item.projectCode && /^\d+$/.test(props.item.step ?? ''))
</script>

<template>
  <PlatformApprovalDialog v-if="item.kind === 'platform' && item.state === 'todo'" :key="item.id" :id="item.ref"
    @changed="emit('changed')" @close="emit('close')" />
  <McpApprovalDialog v-else-if="item.kind === 'mcp' && item.state === 'todo' && Number.isSafeInteger(mcpId) && mcpId > 0"
    :key="item.id" :id="mcpId" @changed="emit('changed')" @close="emit('close')" />
  <WorkflowApprovalDialog v-else-if="item.kind === 'workflow' && item.ref" :key="item.id" :focus-interaction-id="item.ref"
    @changed="emit('changed')" @close="emit('close')" />
  <BusinessWriteDialog v-else-if="item.kind === 'business' || review" :key="item.id" :plan-id="item.ref"
    :review="review" :project-code="review ? item.projectCode ?? undefined : undefined"
    :step="review ? item.step ?? undefined : undefined" @changed="emit('changed')" @close="emit('close')" />
  <AppDialog v-else :model-value="true" title="处理状态" width="min(460px, 94vw)"
    @update:model-value="!$event && emit('close')">
    <p>{{ item.status }}，当前无需处理。</p>
  </AppDialog>
</template>
