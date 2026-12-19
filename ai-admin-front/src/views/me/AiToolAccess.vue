<template>
  <WorkbenchPage class="ai-tool-access" layout="list">
    <PageHeader
      variant="standard"
      presentation="plain"
      action-presentation="inline"
      domain="agent"
      title="AI 工具接入"
      :description="workspaceDescription"
    />

    <LiquidGlassTabs v-model="tab" source="wallpaper">
      <el-tab-pane label="接入与体验" name="setup">
        <template #label><el-icon aria-hidden="true"><Connection /></el-icon>接入与体验</template>
        <PlatformAiSetupPanel :access="access" />
      </el-tab-pane>

      <el-tab-pane label="我能办的事" name="capabilities">
        <template #label><el-icon aria-hidden="true"><Grid /></el-icon>我能办的事</template>
        <LiquidGlassCard source="wallpaper">
          <AiCapabilityList
            :key="access.ownerId.value ?? 'signed-out'"
            :groups="access.capabilityGroups.value"
            :loading="access.capabilitiesLoading.value"
            :error="access.capabilitiesError.value"
            empty-description="你的账号还没有可以交给 AI 的平台权限。"
          />
        </LiquidGlassCard>
      </el-tab-pane>

      <el-tab-pane label="访问凭据" name="credentials">
        <template #label><el-icon aria-hidden="true"><Key /></el-icon>访问凭据</template>
        <LiquidGlassCard source="wallpaper">
          <AiCredentialTable
            :rows="access.credentialRows.value"
            :loading="access.loading.value"
            :error="access.error.value"
            :busy-id="access.revokingId.value"
            :busy-action="access.busyAction.value"
            allow-enable
            allow-edit
            allow-delete
            allow-sync-permissions
            @revoke="access.disconnect"
            @sync-permissions="access.syncPermissions"
            @enable="access.enable"
            @edit="access.openEdit"
            @delete="access.remove"
          />
        </LiquidGlassCard>
      </el-tab-pane>

      <el-tab-pane label="任务记录" name="records">
        <template #label><el-icon aria-hidden="true"><Clock /></el-icon>任务记录</template>
        <LiquidGlassCard source="wallpaper">
          <AiCallRecords
            :records="access.callRecords.value"
            :loading="access.callsLoading.value"
            :error="access.callsError.value"
            @refresh="access.loadCalls"
          />
        </LiquidGlassCard>
      </el-tab-pane>
    </LiquidGlassTabs>
    <AiAccessStatusBar v-if="tab !== 'setup'" :items="access.statusItems.value" />
    <PlatformAiCredentialEditDialog :access="access" />
  </WorkbenchPage>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { Clock, Connection, Grid, Key } from '@element-plus/icons-vue'
import { useSidebarWorkspace } from '@/composables/useSidebarWorkspace'
import PageHeader from '@/components/common/PageHeader.vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import { LiquidGlassCard, LiquidGlassTabs } from '@/components/common/liquid-glass'
import AiAccessStatusBar from '@/components/ai-access/AiAccessStatusBar.vue'
import AiCapabilityList from '@/components/ai-access/AiCapabilityList.vue'
import AiCredentialTable from '@/components/ai-access/AiCredentialTable.vue'
import AiCallRecords from '@/components/ai-access/AiCallRecords.vue'
import PlatformAiCredentialEditDialog from '@/components/ai-access/PlatformAiCredentialEditDialog.vue'
import PlatformAiSetupPanel from '@/components/ai-access/PlatformAiSetupPanel.vue'
import { usePlatformAiAccess } from '@/components/ai-access/usePlatformAiAccess'

// 管理端的「AI 工具接入」：和员工门户同一套界面，授权范围是 ReachAI 平台本身。
const { currentWorkspace } = useSidebarWorkspace()
const workspaceDescription = computed(() => ({
  developer: '用你习惯的 AI 工具，协助接入业务系统、改造项目和开发智能体。',
  manager: '用你习惯的 AI 工具，协助了解使用情况、运营智能体和处理管理工作。',
  project: '用你习惯的 AI 工具，查看授权项目并协助维护项目内的智能体和工作流。',
  admin: '用你习惯的 AI 工具，协助检查和管理 ReachAI 平台。',
  my: '用你习惯的 AI 工具，连接 ReachAI，让 AI 协助你完成工作。',
  all: '用你习惯的 AI 工具，连接 ReachAI，让 AI 协助你完成工作。',
})[currentWorkspace.value.key])

const tab = ref<'setup' | 'capabilities' | 'credentials' | 'records'>('setup')
const access = usePlatformAiAccess({
  includeTelemetry: true,
  autoLoad: true,
  workspaceKey: computed(() => currentWorkspace.value.key),
})
</script>

<style scoped lang="scss">
.ai-tool-access :deep(.liquid-glass-tabs) {
  display: flex;
  flex: 1 0 auto;
  flex-direction: column;
  min-height: 0;
}
.ai-tool-access :deep(.el-tabs__header) { margin-bottom: 16px; }
.ai-tool-access :deep(.el-tabs__item) { gap: 7px; }
.ai-tool-access :deep(.el-tabs__content) {
  display: flex;
  flex: 1 0 auto;
  flex-direction: column;
  min-height: 0;
}
.ai-tool-access :deep(.el-tab-pane) {
  display: flex;
  flex: 1 0 auto;
  flex-direction: column;
  min-height: 0;
}
.ai-tool-access :deep(.el-tab-pane > .liquid-glass-card) {
  flex: 1 0 auto;
}
</style>
