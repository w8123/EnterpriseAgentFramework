<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Clock, MagicStick } from '@element-plus/icons-vue'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import type { OnboardingCheckpointStage } from '@/api/projectOnboardingCheckpoint'
import AiHandoffPanel from '@/components/ai-access/AiHandoffPanel.vue'
import AiHandoffDialog from '@/components/ai-access/AiHandoffDialog.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import HeaderModeSwitch from '@/components/common/HeaderModeSwitch.vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassNotice } from '@/components/common/liquid-glass'
import OnboardingModuleClosedLoopPanel from './components/OnboardingModuleClosedLoopPanel.vue'
import { onboardingPreview, onboardingStage, onboardingStages } from './resources/resourceOnboarding'

const route = useRoute()
const router = useRouter()
const projectCode = computed(() => String(route.params.projectCode || ''))
const canWrite = computed(() => Boolean(platformSessionId.value && projectCode.value && hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_WRITE, 'PROJECT', null, projectCode.value,
)))
function queryString(key: string) {
  const raw = route.query[key]
  const first = Array.isArray(raw) ? raw[0] : raw
  return typeof first === 'string' ? first.trim() : ''
}
const panel = ref<InstanceType<typeof OnboardingModuleClosedLoopPanel>>()
const liveStage = ref<OnboardingCheckpointStage | null>(null)
const selectedStage = ref('')
const handoff = ref(false)
const batch = computed(() => {
  const view = panel.value?.currentCheckpoint
  return view?.project.projectCode === projectCode.value ? view : null
})
const currentStage = computed(() => {
  if (!batch.value) return null
  const stage = onboardingStage(liveStage.value ?? batch.value.stage)
  return onboardingStages.find(option => option.value === stage)
})
const preview = computed(() => currentStage.value && batch.value && selectedStage.value
  ? onboardingPreview(selectedStage.value, currentStage.value.value, batch.value) : null)
watch([currentStage, () => batch.value?.batchId, projectCode, platformSessionId, canWrite], () => {
  selectedStage.value = ''
  handoff.value = false
})
function back() {
  void router.push({ name: 'ProjectBusinessResources', params: { projectCode: projectCode.value } })
}
</script>

<template>
  <main class="project-workbench-page workbench-page--list resource-onboarding">
    <PageHeader title="业务资源接入" domain="project" variant="workbench" presentation="plain"
      action-presentation="inline" show-back back-label="返回业务资源管理" @back="back">
      <template #meta>{{ batch?.project.projectName || projectCode }}</template>
      <template #mode>
        <HeaderModeSwitch v-if="currentStage" class="sdk-stage-switch" :options="[...onboardingStages]"
          :model-value="preview ? selectedStage : currentStage.value" aria-label="接入阶段"
          @update:model-value="selectedStage = $event" />
      </template>
      <template #actions>
        <LiquidGlassButton source="wallpaper" link :icon="Clock"
          @click="router.push({ name: 'ProjectRetrofitRecords', params: { projectCode } })">改造记录</LiquidGlassButton>
        <LiquidGlassButton v-if="canWrite && currentStage?.value === 'published'" source="wallpaper"
          :icon="MagicStick" @click="handoff = true">接入新资源</LiquidGlassButton>
      </template>
    </PageHeader>
    <section class="resource-batch">
      <LiquidGlassCard v-if="preview && currentStage" class="resource-preview" data-testid="stage-preview">
        <span>当前阶段 · {{ currentStage.label }}</span>
        <h2>{{ preview.title }}</h2>
        <p>{{ preview.text }}</p>
        <LiquidGlassButton type="primary" @click="selectedStage = ''">返回当前阶段</LiquidGlassButton>
      </LiquidGlassCard>
      <!-- Preserve drafts, ongoing reads and revision checks when previewing other stages. -->
      <div v-show="!preview">
        <OnboardingModuleClosedLoopPanel v-if="projectCode" ref="panel" :key="JSON.stringify([platformSessionId, projectCode])"
          :project-code="projectCode" :can-write="canWrite" :work-batch="queryString('workBatch')"
          :initial-expand-module="queryString('expandModule')" :project-online="batch?.project.instanceOnline === true"
          :connection-state="batch?.project.instanceOnline == null ? 'unknown' : batch.project.instanceOnline ? 'connected' : 'disconnected'"
          :heartbeat-label="batch?.project.instanceOnline == null ? '在线状态待核对' : batch.project.instanceOnline ? '业务服务在线' : '业务服务离线'"
          @stage-change="liveStage = $event">
          <template #start>
            <LiquidGlassCard v-if="canWrite" source="backdrop" class="resource-start">
              <h2>用 AI 盘点业务资源</h2>
              <p>在业务代码仓库中识别模块、页面和接口。确认范围后，AI 会接入所选资源并补齐业务语义，发布前还需单独核对。</p>
              <AiHandoffPanel :active="!preview" scenario="business-resource-onboarding" :context="{ projectCode }" />
            </LiquidGlassCard>
            <LiquidGlassNotice v-else title="暂无业务资源接入任务" description="项目管理员发起接入后，可在这里查看改造进度。" />
          </template>
        </OnboardingModuleClosedLoopPanel>
      </div>
    </section>
    <AiHandoffDialog v-if="canWrite && handoff" v-model="handoff" scenario="business-resource-onboarding"
      :context="{ projectCode }" />
  </main>
</template>

<style scoped lang="scss">
.resource-onboarding {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.resource-batch { container: sdk-access / inline-size; min-width: 0; }
.resource-start, .resource-preview {
  h2 { margin: 0 0 8px; font-size: 20px; }
  p { margin: 0 0 20px; line-height: 1.7; color: var(--el-text-color-regular); }
}
.resource-preview h2 { margin-top: 12px; }
</style>
