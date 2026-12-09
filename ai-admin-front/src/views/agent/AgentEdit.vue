<template>
  <WorkbenchPage class="agent-edit-page" density="compact" full-height>
    <PageHeader
      :variant="isNew ? 'standard' : 'entity'"
      domain="agent"
      presentation="plain"
      action-presentation="inline"
      :title="isNew ? '新建 Agent' : (form.name || agentId || 'Agent 配置')"
      tag-placement="title"
      :description="isNew ? '创建一个能够理解需求并调用企业流程的 Agent。' : (form.description || '尚未填写职责说明')"
      density="compact"
      :artwork="false"
    >
      <template v-if="!isNew" #leading>
        <span class="app-page-header__entity-mark agent-entity-mark"><el-icon><Cpu /></el-icon></span>
      </template>
      <template v-if="!isNew" #tags>
        <StatusTag v-if="sourceDefinition" :label="`代码定义 · ${sourceDefinition.sourceCode || form.keySlug} · r${sourceDefinition.sourceRevision}`" tone="info" />
        <StatusTag
          :label="form.enabled !== false ? '已启用' : '已停用'"
          :tone="form.enabled !== false ? 'success' : 'info'"
        />
        <StatusTag
          v-if="!isNew && activeConfig"
          :label="`线上 v${activeConfig.versionNo}`"
          tone="info"
        />
        <StatusTag v-if="!isNew && draftConfig" :label="`草稿 v${draftConfig.versionNo} 待发布`" tone="warning" />
      </template>
      <template #actions>
        <template v-if="isNew">
          <el-button type="primary" :loading="saving" @click="handleSave">保存</el-button>
        </template>
        <template v-else-if="activeSection === 'config'">
          <AiHandoffButton v-if="!isNew && canWriteAgent && !codeDefined" scenario="agent-config" :context="{ agentId }" />
          <el-button v-if="canDebugAgent && canWriteAgent" :icon="VideoPlay" :loading="saving" @click="handleSaveAndDebug">保存并调试</el-button>
          <el-button v-else-if="canDebugAgent" :icon="VideoPlay" @click="openDebug">调试</el-button>
          <el-button v-if="canWriteAgent" :loading="saving" @click="handleSave">保存草稿</el-button>
          <el-button v-if="canPublishAgent && (!codeDefined || draftConfig)" type="primary" :loading="publishing" @click="handlePublish">发布配置</el-button>
        </template>
        <template v-else>
          <AiHandoffButton v-if="!isNew && canWriteAgent && !codeDefined" scenario="agent-config" :context="{ agentId }" />
          <el-button v-if="codeDefined && draftConfig && canPublishAgent" type="primary" :loading="publishing" @click="handlePublish">发布配置</el-button>
          <el-button v-if="canDebugAgent" :icon="VideoPlay" @click="openDebug">调试</el-button>
          <el-button v-if="canWriteAgent" type="primary" :icon="EditPen" @click="activeSection = 'config'">编辑配置</el-button>
        </template>
      </template>
    </PageHeader>

    <LiquidGlassNav v-if="!isNew" source="wallpaper" class="agent-detail-tabs" aria-label="Agent 详情分区">
      <button type="button" :class="{ 'is-active': activeSection === 'overview' }" @click="activeSection = 'overview'">概览</button>
      <button v-if="!codeDefined" type="button" :class="{ 'is-active': activeSection === 'config' }" @click="activeSection = 'config'">配置</button>
      <button type="button" :class="{ 'is-active': activeSection === 'versions' }" @click="showVersionSection">版本记录</button>
      <button v-if="canReadEmbed" type="button" :class="{ 'is-active': activeSection === 'embed' }" @click="activeSection = 'embed'">嵌入</button>
      <button v-if="canReadRuns" type="button" class="is-link" @click="openRunRecords()">运行记录<el-icon><TopRight /></el-icon></button>
      <button v-if="canEvaluateAgent" type="button" class="is-link" @click="openAgentEval">评测<el-icon><TopRight /></el-icon></button>
    </LiquidGlassNav>

    <LiquidGlassNotice
      v-if="!isNew && staleWorkflowTools.length"
      class="agent-workflow-freshness-alert"
      type="warning"
      :title="`${staleWorkflowTools.length} 个 Workflow 有新发布版本，线上配置 v${workflowFreshness?.activeConfigVersionNo ?? '-'} 仍在使用旧版本`"
    >
      <span class="agent-workflow-freshness-alert__detail">
        <span v-for="tool in staleWorkflowTools" :key="tool.workflowId">
          {{ tool.workflowName || tool.workflowKeySlug || tool.workflowId }}：当前 {{ formatWorkflowVersionLabel(tool.pinnedWorkflowVersion) }} · 最新 {{ formatWorkflowVersionLabel(tool.latestWorkflowVersion) }}
        </span>
      </span>
      <span v-if="codeDefined" class="agent-workflow-freshness-alert__detail">
        要使用新版 Workflow，请在业务代码中提高 Agent 修订号，登记后核对并发布新草稿。
      </span>
      <span v-else class="agent-workflow-freshness-alert__detail">
        需要重新发布 Agent 才会用到新版本。点击「发布配置」会同时发布草稿并改用最新 Workflow 版本；
        「更新并发布」只更新 Workflow 版本，其余线上配置保持不变，未发布的草稿不受影响。
      </span>
      <template v-if="canPublishAgent && !codeDefined" #actions>
        <LiquidGlassButton
          size="small"
          type="warning"
          :loading="publishingLatestWorkflows"
          :disabled="publishing"
          @click="handlePublishLatestWorkflows"
        >
          更新并发布
        </LiquidGlassButton>
      </template>
    </LiquidGlassNotice>

    <LiquidGlassNotice
      v-if="!isNew && isDevelopmentPolicy"
      class="agent-workflow-freshness-alert"
      type="warning"
      title="这个 Agent 使用研发模式：运行时不检查租户和权限角色"
    >
      给业务用户使用前，请在「高级运行设置」里改为标准策略，保存后先调试草稿再发布。
      <template v-if="canWriteAgent" #actions>
        <LiquidGlassButton size="small" type="warning" @click="openPolicySettings">打开高级运行设置</LiquidGlassButton>
      </template>
    </LiquidGlassNotice>

    <LiquidGlassNotice v-if="codeDefined && (activeSection === 'overview' || activeSection === 'config')"
      type="info" title="定义由项目代码维护">
      <span v-if="sourceDependencies.workflows.length">声明的 Workflow：{{ sourceDependencies.workflows.join('、') }}。发布时固定已上线版本。</span>
      <span v-else>修改定义后启动业务项目，ReachAI 会同步新修订。</span>
      <span v-if="sourceDependencies.executor">托管执行器：{{ sourceDependencies.executor }}。</span>
    </LiquidGlassNotice>
    <AgentDetailOverview
      v-if="!isNew && (activeSection === 'overview' || (codeDefined && activeSection === 'config'))"
      class="agent-overview-scroll"
      :model-name="selectedModelLabel"
      :system-prompt="supervisor.systemPrompt"
      :workflow-tools="generalWorkflowTools"
      :knowledge-tools="knowledgeTools"
      :agent-id="agentId"
      :can-read-runs="canReadRuns"
      :can-evaluate="canEvaluateAgent"
      :remote-agents="remoteAgentBindings"
      :skills="skillBindings"
      :active-version-no="activeConfig?.versionNo"
      :draft-version-no="draftConfig?.versionNo"
      :project-label="projectSummaryLabel"
      :allowed-roles="form.allowedRoles || []"
      :can-debug="canDebugAgent"
      :can-write="canWriteAgent"
      @edit-section="showConfigSection"
      @edit-prompt="openSystemPromptEditor"
      @advanced="advancedSettingsVisible = true"
      @add-workflow="openWorkflowPicker"
      @add-remote="openA2aBindingDialog"
      @add-skill="openSkillPicker()"
      @debug="openDebug"
      @show-versions="showVersionSection"
      @add-knowledge="openKnowledgeFromOverview"
      @open-run="openRunRecords"
      @open-runs="openRunRecords()"
      @open-eval="openAgentEval"
    >
      <template v-if="codeDefined && form.projectId && form.projectCode" #before-main>
        <WorkbenchPanel
          class="overview-panel sdk-readiness-panel"
          title="代码定义依赖与发布核对"
          description="核对当前代码修订所需的模型授权、Workflow 线上版本、业务方法契约与在线实例覆盖率。"
          density="compact"
        >
          <template #actions>
            <LiquidGlassButton
              size="small"
              :loading="sdkReadinessLoading"
              :disabled="sdkReadinessScanning"
              @click="sdkReadinessRefresh++"
            >
              刷新依赖状态
            </LiquidGlassButton>
          </template>
          <SdkAgentReadinessDetail
            :agent-id="agentId"
            :project-id="form.projectId"
            :project-code="form.projectCode"
            :show-agent-link="false"
            :show-resource-grants-action="canWriteProjectResources"
            :refresh-trigger="sdkReadinessRefresh"
            @open-resource-grants="openProjectResourceGrants"
            @loading-change="sdkReadinessLoading = $event"
            @scanning-change="sdkReadinessScanning = $event"
          />
        </WorkbenchPanel>
      </template>
    </AgentDetailOverview>

    <AgentEmbedPanel
      v-if="!isNew && canReadEmbed && activeSection === 'embed'"
      class="agent-overview-scroll"
      :agent-id="agentId"
      :agent-key-slug="form.keySlug"
      :can-manage="canManageEmbed"
    />

    <AgentVersionsPanel v-if="!isNew && activeSection === 'versions'" />

    <el-form
      v-show="!codeDefined && (isNew || activeSection === 'config')"
      ref="formRef"
      class="agent-config-form"
      :model="form"
      :rules="rules"
      label-position="top"
      v-loading="pageLoading"
    >
      <main class="workbench-layout" :class="{ 'has-section-nav': !isNew }">
        <AgentConfigNav />
        <section class="agent-workbench__main">
          <div class="agent-foundation-grid" :class="{ 'is-single': !isNew }">
            <AgentBasicSection />

            <AgentDecisionSection />
          </div>

        <AgentWorkflowSection />

        <AgentKnowledgeSection />

        <AgentCollaborationSection />

        <AgentSkillSection />

        <AgentMemorySection />

        </section>

      </main>

      <AgentAdvancedDrawer />
    </el-form>

    <ProjectResourceGrantsDrawer
      v-if="codeDefined && form.projectId && form.projectCode"
      v-model="resourceGrantsDrawerVisible"
      :project-id="form.projectId"
      :project-code="form.projectCode"
      :can-write="canWriteProjectResources"
      :initial-model-alias="resourceGrantsInitialModelAlias"
      :initial-executor-alias="resourceGrantsInitialExecutorAlias"
      @saved="sdkReadinessRefresh++"
    />

  </WorkbenchPage>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { Cpu, EditPen, TopRight, VideoPlay } from '@element-plus/icons-vue'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import AgentDetailOverview from '@/components/agent/AgentDetailOverview.vue'
import AgentEmbedPanel from '@/components/agent/AgentEmbedPanel.vue'
import SdkAgentReadinessDetail from '@/components/agent/SdkAgentReadinessDetail.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import { LiquidGlassButton, LiquidGlassNav, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { platformSessionUser } from '@/auth/platformSession'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import ProjectResourceGrantsDrawer from '@/views/registry/components/ProjectResourceGrantsDrawer.vue'
import AgentVersionsPanel from './edit/AgentVersionsPanel.vue'
import AgentConfigNav from './edit/AgentConfigNav.vue'
import AgentBasicSection from './edit/AgentBasicSection.vue'
import AgentDecisionSection from './edit/AgentDecisionSection.vue'
import AgentWorkflowSection from './edit/AgentWorkflowSection.vue'
import AgentKnowledgeSection from './edit/AgentKnowledgeSection.vue'
import AgentCollaborationSection from './edit/AgentCollaborationSection.vue'
import AgentSkillSection from './edit/AgentSkillSection.vue'
import AgentMemorySection from './edit/AgentMemorySection.vue'
import AgentAdvancedDrawer from './edit/AgentAdvancedDrawer.vue'
import { provideAgentEditor, useAgentEditor } from './edit/useAgentEditor'

const editor = useAgentEditor()
provideAgentEditor(editor)
const {
  advancedSettingsVisible,
  agentId,
  isNew,
  activeSection,
  formRef,
  pageLoading,
  saving,
  publishing,
  publishingLatestWorkflows,
  workflowFreshness,
  remoteAgentBindings,
  skillBindings,
  supervisor,
  canWriteAgent,
  codeDefined,
  sdkReadinessRefresh,
  sourceDefinition,
  sourceDependencies,
  canDebugAgent,
  canPublishAgent,
  canReadEmbed,
  canManageEmbed,
  openSystemPromptEditor,
  isDevelopmentPolicy,
  openPolicySettings,
  form,
  rules,
  activeConfig,
  draftConfig,
  staleWorkflowTools,
  handlePublishLatestWorkflows,
  selectedModelLabel,
  projectSummaryLabel,
  showConfigSection,
  showVersionSection,
  openWorkflowPicker,
  openA2aBindingDialog,
  openSkillPicker,
  handleSave,
  handleSaveAndDebug,
  handlePublish,
  openDebug,
  formatWorkflowVersionLabel,
  generalWorkflowTools,
  knowledgeTools,
  canReadRuns,
  canEvaluateAgent,
  openRunRecords,
  openAgentEval,
  openKnowledgeFromOverview,
} = editor

const sdkReadinessLoading = ref(false)
const sdkReadinessScanning = ref(false)
const resourceGrantsDrawerVisible = ref(false)
const resourceGrantsInitialModelAlias = ref('')
const resourceGrantsInitialExecutorAlias = ref('')
const canWriteProjectResources = computed(() => hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants,
  PLATFORM_PERMISSION_WRITE,
  'PROJECT',
  null,
  form.projectCode,
))

function openProjectResourceGrants(payload?: { modelAlias?: string; executorAlias?: string }) {
  resourceGrantsInitialModelAlias.value = payload?.modelAlias || ''
  resourceGrantsInitialExecutorAlias.value = payload?.executorAlias || ''
  resourceGrantsDrawerVisible.value = true
}
</script>

<style scoped lang="scss">
.agent-edit-page {
  height: 100%;
  max-height: 100%;
  min-height: 0;
  overflow: hidden;
}

.agent-edit-page :deep(.app-page-header) {
  flex: 0 0 auto;
}

.agent-entity-mark {
  color: var(--brand-active);
  background: var(--brand-selected-bg);
  font-size: 28px;
}

.agent-detail-tabs {
  flex: 0 0 auto;
  align-self: flex-start;
}

.agent-detail-tabs button.is-link {
  color: var(--text-muted);
}

.agent-detail-tabs button.is-link .el-icon {
  font-size: 12px;
}

.agent-overview-scroll,
.agent-version-section {
  min-height: 0;
  flex: 1 1 auto;
  overflow-x: hidden;
  overflow-y: auto;
  padding: 1px 2px 2px 1px;
  scrollbar-gutter: stable;
}

.agent-config-form {
  display: flex;
  min-height: 0;
  flex: 1 1 auto;
  flex-direction: column;
  overflow: hidden;
}

.workbench-layout {
  display: grid;
  min-height: 0;
  flex: 1 1 auto;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--section-gap);
  overflow-x: hidden;
  overflow-y: auto;
  padding-right: 2px;
  scrollbar-gutter: stable;
}

.workbench-layout.has-section-nav {
  grid-template-columns: 220px minmax(0, 1fr);
  align-items: start;
}

.agent-workbench__main,
.form-grid {
  min-width: 0;
}

.agent-workbench__main {
  display: grid;
  gap: var(--section-gap);
}

.agent-foundation-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.08fr) minmax(0, 0.92fr);
  gap: 12px;
  align-items: start;
}

.agent-foundation-grid.is-single {
  grid-template-columns: minmax(0, 1fr);
}

.agent-foundation-grid :deep(.agent-core-panel) {
  min-height: 0;
}

.agent-workbench__main :deep(.workbench-panel__description) {
  max-width: 52ch;
}

.agent-config-form :deep(.el-form-item__label) {
  padding-bottom: 6px;
  color: var(--text-secondary);
  font-weight: 650;
  line-height: 20px;
}

.agent-config-form :deep(.el-input__wrapper),
.agent-config-form :deep(.el-select__wrapper),
.agent-config-form :deep(.el-textarea__inner) {
  border-radius: 8px;
}

.config-asset-card__actions .el-button {
  padding: 6px;
}

.agent-workflow-freshness-alert {
  flex: 0 0 auto;
}

.sdk-readiness-panel {
  border: 1px solid var(--border-divider);
  background: var(--surface-glass-panel);
  box-shadow: var(--shadow-panel);
}

.sdk-readiness-panel :deep(.workbench-panel__header) {
  padding-bottom: 10px;
  border-bottom: 1px solid var(--border-divider);
}

.sdk-readiness-panel :deep(.workbench-panel__title) {
  margin: 0;
  color: var(--text-primary);
  font-size: 15px;
  line-height: 22px;
}

.agent-workflow-freshness-alert__detail {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  margin: 2px 0 4px;
  font-size: 12px;
}

@media (max-width: 1280px) {
  .agent-foundation-grid {
      grid-template-columns: minmax(0, 1fr);
    }

  .workbench-layout.has-section-nav {
      grid-template-columns: 196px minmax(0, 1fr);
    }
}

@media (max-width: 960px) {
  .workbench-layout.has-section-nav {
      grid-template-columns: minmax(0, 1fr);
    }

  .workflow-tool-zero-state .el-button {
      width: 100%;
    }
}
</style>
