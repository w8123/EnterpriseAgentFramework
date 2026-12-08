<template>
  <AppDialog
    :model-value="modelValue"
    width="840px"
    align-center
    destroy-on-close
    class="platform-ai-access-dialog"
    title="AI 工具接入"
    description="接入一次，所有功能共用。按你当前的平台账号权限实时授权。"
    @update:model-value="emit('update:modelValue', $event)"
    @close="access.clearCreated()"
  >
    <div class="platform-ai-access-dialog__body">
      <LiquidGlassTabs v-model="tab" source="backdrop">
        <el-tab-pane label="接入与体验" name="setup">
          <template #label><el-icon aria-hidden="true"><Connection /></el-icon>接入与体验</template>
          <PlatformAiSetupPanel :access="access" card-source="backdrop" />
        </el-tab-pane>

        <el-tab-pane label="访问凭据" name="credentials">
          <template #label><el-icon aria-hidden="true"><Key /></el-icon>访问凭据</template>
          <AiCredentialTable
            :rows="access.credentialRows.value"
            :loading="access.loading.value"
            :error="access.error.value"
            :busy-id="access.revokingId.value"
            @revoke="access.disconnect"
          />
        </el-tab-pane>
      </LiquidGlassTabs>
    </div>

    <template #footer>
      <div class="platform-ai-access-dialog__footer">
        <LiquidGlassButton
          v-if="router"
          link
          source="backdrop"
          class="platform-ai-access-dialog__full-link"
          data-testid="platform-ai-full-page"
          @click="openFullPage"
        >打开完整管理页</LiquidGlassButton>
        <LiquidGlassButton
          type="primary"
          source="backdrop"
          data-testid="platform-ai-close"
          @click="emit('update:modelValue', false)"
        >完成</LiquidGlassButton>
      </div>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { inject, onBeforeUnmount, ref, watch } from 'vue'
import { routerKey } from 'vue-router'
import { Connection, Key } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassTabs } from '@/components/common/liquid-glass'
import AiCredentialTable from './AiCredentialTable.vue'
import PlatformAiSetupPanel from './PlatformAiSetupPanel.vue'
import { usePlatformAiAccess } from './usePlatformAiAccess'

const props = defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  changed: []
}>()

const router = routerKey ? inject(routerKey, null) : null
const tab = ref<'setup' | 'credentials'>('setup')
const access = usePlatformAiAccess({
  includeTelemetry: false,
  autoLoad: false,
  onChanged: () => emit('changed'),
})

watch(() => props.modelValue, (open) => {
  if (open) {
    tab.value = 'setup'
    access.clientId.value = null
    access.clearCreated()
    void Promise.all([access.loadConnections(), access.loadCapabilities()])
  } else {
    access.clearCreated()
  }
}, { immediate: true })

watch(access.ownerId, (owner, previous) => {
  if (props.modelValue && owner !== null && owner !== previous) {
    void Promise.all([access.loadConnections(), access.loadCapabilities()])
  }
})

onBeforeUnmount(() => {
  access.clearCreated()
})

function openFullPage() {
  if (!router) return
  access.clearCreated()
  emit('update:modelValue', false)
  void router.push('/me/ai-connections')
}
</script>

<style scoped lang="scss">
.platform-ai-access-dialog__body {
  min-width: 0;

  :deep(.el-tabs__header) { margin-bottom: 16px; }
  :deep(.el-tabs__item) { gap: 7px; }
}

.platform-ai-access-dialog__footer {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
}

.platform-ai-access-dialog__full-link {
  margin-inline-end: auto;
}
</style>
