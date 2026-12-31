<template>
  <AiCredentialTable
    :rows="access.credentialRows.value"
    :loading="access.loading.value"
    :error="access.error.value"
    :busy-id="access.revokingId.value"
    :busy-action="access.busyAction.value"
    allow-enable allow-edit allow-delete allow-sync-permissions
    @revoke="access.disconnect"
    @sync-permissions="access.syncPermissions"
    @enable="access.enable"
    @edit="access.openEdit"
    @delete="access.remove"
  >
    <template #activeAction="{ row }">
      <LiquidGlassButton
        link type="primary"
        :disabled="!canReview"
        :aria-label="`对话审批，连接 #${row.id}，${row.name}`"
        @click="open(row)"
      >对话审批</LiquidGlassButton>
    </template>
  </AiCredentialTable>
  <PlatformAiReviewSessionDialog
    v-if="selected"
    :key="selected.id"
    :row="selected"
    @close="selected = null"
  />
</template>

<script setup lang="ts">
import { computed, inject, shallowRef, watch } from 'vue'
import { routeLocationKey } from 'vue-router'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import AiCredentialTable from './AiCredentialTable.vue'
import PlatformAiReviewSessionDialog from './PlatformAiReviewSessionDialog.vue'
import type { AiCredentialRow } from './aiAccess'
import type { UsePlatformAiAccessReturn } from './usePlatformAiAccess'

const props = defineProps<{ access: UsePlatformAiAccessReturn; active: boolean }>()
const route = inject(routeLocationKey, null)
const selected = shallowRef<AiCredentialRow | null>(null)
const canReview = computed(() => props.active && props.access.ownerId.value != null
  && !props.access.loading.value && !props.access.error.value && props.access.revokingId.value == null)

function open(row: AiCredentialRow) {
  if (selected.value || !canReview.value || row.status !== 'ACTIVE') return
  if (props.access.credentialRows.value.includes(row)) selected.value = row
}

watch([canReview, () => props.access.ownerId.value, () => props.access.credentialRows.value, () => route?.fullPath],
  () => { selected.value = null }, { flush: 'sync' })
</script>
