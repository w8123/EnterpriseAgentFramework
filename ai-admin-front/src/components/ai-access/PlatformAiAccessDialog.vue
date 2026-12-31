<template>
  <AppDialog
    :model-value="modelValue"
    width="840px"
    align-center
    destroy-on-close
    class="platform-ai-access-dialog"
    title="AI 工具接入"
    description="接入凭据的权限以签发时的范围为上限。账号权限收回后立即生效，新增权限需手动同步。"
    @update:model-value="emit('update:modelValue', $event)"
    @close="handleClose"
  >
    <div class="platform-ai-access-dialog__body">
      <LiquidGlassTabs v-model="tab" source="backdrop">
        <el-tab-pane label="接入与体验" name="setup">
          <template #label><el-icon aria-hidden="true"><Connection /></el-icon>接入与体验</template>
          <PlatformAiSetupPanel :access="access" card-source="backdrop" />
        </el-tab-pane>

        <el-tab-pane label="访问凭据" name="credentials">
          <template #label><el-icon aria-hidden="true"><Key /></el-icon>访问凭据</template>
          <PlatformAiCredentialTable :access="access" :active="modelValue && tab === 'credentials'" />
        </el-tab-pane>
      </LiquidGlassTabs>
    </div>
    <PlatformAiCredentialEditDialog :access="access" />

    <template #footer>
      <div class="platform-ai-access-dialog__footer">
        <LiquidGlassButton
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
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useSidebarWorkspace } from '@/composables/useSidebarWorkspace'
import { Connection, Key } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassTabs } from '@/components/common/liquid-glass'
import PlatformAiCredentialTable from './PlatformAiCredentialTable.vue'
import PlatformAiCredentialEditDialog from './PlatformAiCredentialEditDialog.vue'
import PlatformAiSetupPanel from './PlatformAiSetupPanel.vue'
import { usePlatformAiAccess } from './usePlatformAiAccess'

const props = defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  changed: []
}>()

const router = useRouter()
const { currentWorkspace } = useSidebarWorkspace()
const tab = ref<'setup' | 'credentials'>('setup')
const access = usePlatformAiAccess({
  workspaceKey: computed(() => currentWorkspace.value.key),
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
    handleClose()
  }
}, { immediate: true })

watch(access.ownerId, (owner, previous) => {
  if (props.modelValue && owner !== null && owner !== previous) {
    void Promise.all([access.loadConnections(), access.loadCapabilities()])
  }
})

onBeforeUnmount(() => {
  handleClose()
})

function handleClose() {
  access.clearCreated()
  access.closeEdit()
}

function openFullPage() {
  handleClose()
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
