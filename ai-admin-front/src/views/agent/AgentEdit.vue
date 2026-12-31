<template>
  <WorkbenchPage class="agent-edit-page" density="compact" full-height>
    <Teleport v-if="!isNew" defer to="#breadcrumb-actions">
      <nav class="agent-links" aria-label="Agent 操作">
        <el-button v-if="activeSection !== 'config' && !codeDefined && !canWriteAgent" link :icon="EditPen" @click="activeSection = 'config'">返回配置</el-button>
        <el-button v-if="activeSection !== 'overview' && (codeDefined || !canWriteAgent)" link @click="activeSection = 'overview'">查看详情</el-button>
        <ResourceAccessButton v-if="canManageAgent" resource-type="AGENT" :id="agentId" :name="form.name" />
        <el-button link :icon="Clock" @click="showVersionSection">版本记录</el-button>
        <el-button v-if="canReadEmbed" link :icon="Connection" @click="activeSection = 'embed'">嵌入</el-button>
        <el-button v-if="canReadRuns" link :icon="DataAnalysis" @click="openRunRecords()">运行记录</el-button>
        <el-button v-if="canEvaluateAgent" link :icon="Finished" @click="openAgentEval">评测</el-button>
        <el-button v-if="canWriteAgent" link type="primary" :icon="Plus" @click="router.push({ path:'/agent/new/edit', query: independentAgent ? { scope: 'all' } : { projectId: form.projectId } })">新建 Agent</el-button>
      </nav>
    </Teleport>
    <PageHeader
      variant="entity"
      domain="agent"
      presentation="plain"
      action-presentation="inline"
      :title="form.name || (isNew ? '未命名 Agent' : agentId)"
      tag-placement="title"
      density="compact"
      :artwork="false"
    >
      <template #leading>
        <span class="app-page-header__entity-mark agent-entity-mark"><el-icon><Cpu /></el-icon></span>
      </template>
      <template v-if="editableIdentity" #title>
        <input
          v-model="form.name" class="agent-inline agent-name" aria-label="Agent 名称"
          placeholder="未命名 Agent" :disabled="identityBusy" @blur="form.name = form.name.trim()"
          @keydown.enter="finishInput"
        />
      </template>
      <template #meta>
        <div class="agent-meta" :title="form.description || undefined">
          <template v-if="editableIdentity">
            <span>
              <el-icon><Folder /></el-icon>
              <el-select
                :model-value="form.projectId ?? (independentAgent ? 'independent' : undefined)" class="agent-project" aria-label="所属范围" placeholder="请选择范围"
                filterable :disabled="identityBusy || (!slugEditable && independentAgent)"
                @change="form.projectId = $event === 'independent' ? null : $event; handleProjectChange(form.projectId)"
              >
                <el-option v-if="(slugEditable && canCreateIndependentAgent) || independentAgent" value="independent" label="独立应用（无所属项目）" />
                <el-option v-for="project in writableScanProjects" :key="project.id" :label="projectOptionLabel(project)" :value="project.id" />
                <template #label>{{ projectSummaryLabel }}</template>
              </el-select>
            </span>
            <code>
              <input
                v-if="slugEditable" v-model="form.keySlug" class="agent-inline" aria-label="唯一标识"
                placeholder="填写唯一标识" title="唯一标识，创建后不可修改" :disabled="identityBusy"
                @blur="form.keySlug = form.keySlug.trim()" @keydown.enter="finishInput"
              />
              <template v-else>{{ form.keySlug }}</template>
            </code>
            <span v-if="!independentAgent">
              <el-icon><User /></el-icon>
              <AgentRoleInput
                v-model="form.allowedRoles" class="agent-roles" placeholder="不限角色"
                collapse-tags collapse-tags-tooltip :disabled="identityBusy"
              />
            </span>
          </template>
          <template v-else>
            <span><el-icon><Folder /></el-icon>{{ projectSummaryLabel }}</span>
            <code>{{ form.keySlug }}</code>
            <span v-if="!independentAgent"><el-icon><User /></el-icon>{{ form.allowedRoles?.join('、') || '不限角色' }}</span>
          </template>
        </div>
      </template>
      <template #tags>
        <ApplicationUsageHint v-if="independentAgent && !pageLoading" kind="AGENT" :id="isNew ? undefined : agentId" />
        <el-button v-if="editableIdentity" link :disabled="identityBusy" :icon="EditPen" aria-label="基本信息" title="基本信息" @click="showConfigSection('basic')" />
        <StatusTag v-if="hasChanges && canWriteAgent" label="未保存" tone="warning" />
        <StatusTag v-if="sourceDefinition" :label="`代码定义 · ${sourceDefinition.sourceCode || form.keySlug} · r${sourceDefinition.sourceRevision}`" tone="info" />
        <StatusTag
          v-if="!form.enabled || codeDefined"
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
        <template v-if="activeSection === 'config' && !codeDefined">
          <el-button v-if="isNew" :disabled="saving" @click="router.push('/agent')">取消</el-button>
          <AiHandoffButton
            v-if="isNew && slugEditable && !independentAgent" scenario="agent-create" :context="creationContext"
            :disabled="identityBusy || !canWriteAgent || !form.projectCode"
            :title="!canWriteAgent || !form.projectCode ? '请先选择可编辑的项目' : undefined"
          />
          <AiHandoffButton v-if="!isNew && canWriteAgent && !codeDefined" scenario="agent-config" :context="{ agentId }" />
          <el-button v-if="!isNew && canDebugAgent" :icon="VideoPlay" :aria-expanded="debugOpen" @click="toggleDebug">{{ debugOpen ? '收起调试' : '调试' }}</el-button>
          <el-button v-if="isNew || canWriteAgent" :type="isNew ? 'primary' : 'default'" :disabled="!canWriteAgent || publishing || publishingLatestWorkflows || debugBusy || pageLoading" :loading="saving" @click="handleSave">保存草稿</el-button>
          <el-button v-if="!isNew && canPublishAgent" type="primary" :disabled="identityBusy || hasChanges || !draftConfig" :title="hasChanges || !draftConfig ? '请先保存草稿' : '核对草稿及 Workflow 版本后发布'" :loading="publishing" @click="handlePublish">发布配置</el-button>
        </template>
        <template v-else>
          <AiHandoffButton v-if="!isNew && canWriteAgent && !codeDefined" scenario="agent-config" :context="{ agentId }" />
          <el-button v-if="codeDefined && draftConfig && canPublishAgent" type="primary" :disabled="identityBusy || hasChanges || !draftConfig" :title="hasChanges || !draftConfig ? '请先保存草稿' : '核对草稿及 Workflow 版本后发布'" :loading="publishing" @click="handlePublish">发布配置</el-button>
          <el-button v-if="canDebugAgent" :icon="VideoPlay" @click="openDebug">调试</el-button>
          <el-button v-if="canWriteAgent" type="primary" :icon="EditPen" @click="activeSection = 'config'">返回配置</el-button>
        </template>
      </template>
    </PageHeader>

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
        需要重新发布 Agent 才会用到新版本。「更新并发布」只更新线上流程，保留草稿。
        要同时发布其他修改，请先保存草稿，再点击「发布配置」核对版本。
      </span>
      <template v-if="canPublishAgent && !codeDefined" #actions>
        <LiquidGlassButton
          size="small"
          type="warning"
          :loading="publishingLatestWorkflows"
          :disabled="saving || publishing || hasChanges || debugBusy"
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
      title="当前 Agent 处于研发模式：跳过租户匹配与工具级角色映射校验，仍校验项目归属与 Agent 允许角色"
    >
      面向业务员工正式开放前，请在「对话与决策」中切换回标准策略并重新发布。
      <template v-if="canWriteAgent" #actions>
        <LiquidGlassButton size="small" type="warning" @click="openPolicySettings">查看运行策略</LiquidGlassButton>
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
      :business-summary="businessSummary.text"
      :business-managed-by-code="codeDefined"
      :independent="independentAgent"
      :workflow-tools="generalWorkflowTools"
      :knowledge-tools="knowledgeTools"
      :agent-id="agentId"
      :can-read-runs="canReadRuns"
      :can-evaluate="canEvaluateAgent"
      :remote-agents="remoteAgentBindings"
      :handoff-agent-count="handoffAgents.length"
      :skills="skillBindings"
      :sandbox-enabled="sandboxExecutionActive"
      :sandbox-label="sandboxSummaryLabel"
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

    <HostedAgentPanel
      v-if="!isNew && canReadEmbed && independentAgent && activeSection === 'embed'"
      class="agent-overview-scroll" :agent-id="agentId" :version-id="activeConfig?.id" :config="activeConfig?.configJson"
    />
    <AgentEmbedPanel
      v-if="!isNew && canReadEmbed && !independentAgent && activeSection === 'embed'"
      class="agent-overview-scroll"
      :agent-id="agentId"
      :agent-key-slug="form.keySlug"
      :can-manage="canManageEmbed"
    />

    <AgentVersionsPanel v-if="!isNew && activeSection === 'versions'" :busy="identityBusy" />

    <AgentBasicSection v-if="!codeDefined" />
    <AgentConfigNav v-if="!codeDefined && activeSection === 'config'" />
    <div v-show="activeSection === 'config' && !codeDefined" class="agent-studio" :class="{ expanded: debugExpanded }">
      <el-form
        ref="formRef"
        class="agent-config-form"
        :model="form"
        :disabled="!isNew && !canWriteAgent"
        @submit.prevent
        label-position="top"
        v-loading="pageLoading"
      >
        <section class="agent-workbench__main" :inert="saving || publishing || publishingLatestWorkflows || pageLoading">
          <AgentDecisionSection />
          <AgentBusinessSection />
          <AgentWorkflowSection />
          <AgentSkillSection />
          <WorkbenchPanel v-if="activeConfigSection === 'plugins'" id="agent-config-plugins" density="compact">
            <AgentPluginBindings v-model="entryConfigText" :disabled="!canWriteAgent" />
          </WorkbenchPanel>
          <AgentKnowledgeSection />
          <AgentCollaborationSection v-if="!independentAgent" />
          <AgentSandboxSection />
          <WorkbenchPanel v-if="activeConfigSection === 'executor'" id="agent-config-executor" density="compact">
            <ExecutorChoice v-model="entryConfigText" :disabled="!canWriteAgent" />
          </WorkbenchPanel>
          <AgentMemorySection />
          <AgentGuardrails />
          <WorkbenchPanel v-if="activeConfigSection === 'suggestions'" id="agent-config-suggestions" density="compact">
            <AgentFlowEvolutionLink v-if="!isNew && form.projectCode && !pageLoading" :agent-id="agentId" :project-code="form.projectCode" :disabled="hasChanges || debugBusy" />
            <div v-else class="suggestion-empty">
              <el-icon><Opportunity /></el-icon>
              <strong>流程改进</strong>
              <span>{{ isNew ? '创建并发布 Agent 后，才能根据运行记录查看建议。' : '此处仅展示业务系统内嵌助手的改进建议。' }}</span>
            </div>
          </WorkbenchPanel>
        </section>

        <AgentAdvancedDrawer />
      </el-form>
      <aside v-if="debugMounted && canDebugAgent && !isNew" v-show="debugOpen" class="agent-debug-dock glass-surface-panel">
        <div class="dock-controls">
          <strong>调试</strong>
          <el-button link :icon="FullScreen" :aria-label="debugExpanded ? '还原调试' : '放大调试'" @click="debugExpanded = !debugExpanded" />
          <el-button link :icon="Close" aria-label="关闭调试" @click="toggleDebug" />
        </div>
        <span v-if="hasChanges" class="debug-warning">未保存的修改不参与调试，请先保存草稿。</span>
        <AgentDebug :key="debugRevision" embedded @busy="debugBusy = $event" />
      </aside>
    </div>

    <ProjectResourceGrantsDrawer
      v-if="codeDefined && form.projectId && form.projectCode"
      v-model="resourceGrantsDrawerVisible"
      :project-id="form.projectId"
      :project-code="form.projectCode"
      :can-write="canWriteProjectResources"
      initial-usage="definitions"
      :initial-model-alias="resourceGrantsInitialModelAlias"
      @saved="sdkReadinessRefresh++"
    />

  </WorkbenchPage>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, ref, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { Clock, Close, Connection, DataAnalysis, Finished, Folder, FullScreen, Opportunity, Plus, User } from '@element-plus/icons-vue'
import AgentGuardrails from './edit/AgentGuardrails.vue'
import ApplicationUsageHint from '@/components/common/ApplicationUsageHint.vue'
import ResourceAccessButton from '@/components/common/ResourceAccessButton.vue'
import AgentFlowEvolutionLink from './edit/AgentFlowEvolutionLink.vue'
import ExecutorChoice from './edit/ExecutorChoice.vue'
import { Cpu, EditPen, VideoPlay } from '@element-plus/icons-vue'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import AgentDetailOverview from '@/components/agent/AgentDetailOverview.vue'
import HostedAgentPanel from '@/components/agent/HostedAgentPanel.vue'
import AgentEmbedPanel from '@/components/agent/AgentEmbedPanel.vue'
import SdkAgentReadinessDetail from '@/components/agent/SdkAgentReadinessDetail.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import ProjectResourceGrantsDrawer from '@/views/registry/components/ProjectResourceGrantsDrawer.vue'
import AgentVersionsPanel from './edit/AgentVersionsPanel.vue'
import AgentConfigNav from './edit/AgentConfigNav.vue'
import AgentRoleInput from './edit/AgentRoleInput.vue'
import AgentBasicSection from './edit/AgentBasicSection.vue'
import AgentPluginBindings from '@/views/plugins/AgentPluginBindings.vue'
import AgentDecisionSection from './edit/AgentDecisionSection.vue'
import AgentBusinessSection from './edit/AgentBusinessSection.vue'
import AgentWorkflowSection from './edit/AgentWorkflowSection.vue'
import AgentKnowledgeSection from './edit/AgentKnowledgeSection.vue'
import AgentCollaborationSection from './edit/AgentCollaborationSection.vue'
import AgentSkillSection from './edit/AgentSkillSection.vue'
import AgentSandboxSection from './edit/AgentSandboxSection.vue'
import AgentMemorySection from './edit/AgentMemorySection.vue'
import AgentAdvancedDrawer from './edit/AgentAdvancedDrawer.vue'
import { provideAgentEditor, useAgentEditor } from './edit/useAgentEditor'

const AgentDebug = defineAsyncComponent(() => import('./AgentDebug.vue'))
const debugOpen = ref(false)
const debugMounted = ref(false)
const debugExpanded = ref(false)
const debugBusy = ref(false)
function toggleDebug() {
  debugMounted.value = true
  debugOpen.value = !debugOpen.value
  debugExpanded.value = false
}

const editor = useAgentEditor()
provideAgentEditor(editor)
const {
  advancedSettingsVisible,
  agentId,
  isNew,
  activeSection,
  activeConfigSection,
  formRef,
  pageLoading,
  saving,
  publishing,
  publishingLatestWorkflows,
  workflowFreshness,
  remoteAgentBindings,
  handoffAgents,
  skillBindings,
  sandboxExecutionActive,
  sandboxSummaryLabel,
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
  slugEditable,
  canCreateIndependentAgent,
  canManageAgent,
  independentAgent,
  writableScanProjects,
  handleProjectChange,
  projectOptionLabel,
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
  router,
  hasChanges,
  debugRevision,
  entryConfigText,
  handlePublish,
  openDebug,
  formatWorkflowVersionLabel,
  businessSummary,
  generalWorkflowTools,
  knowledgeTools,
  canReadRuns,
  canEvaluateAgent,
  openRunRecords,
  openAgentEval,
  openKnowledgeFromOverview,
} = editor

const editableIdentity = computed(() => activeSection.value === 'config' && (isNew || canWriteAgent.value))
const identityBusy = computed(() => pageLoading.value || saving.value || publishing.value || publishingLatestWorkflows.value || debugBusy.value)
function finishInput(event: KeyboardEvent) {
  if (!event.isComposing && event.target instanceof HTMLInputElement) event.target.blur()
}

const creationContext = computed(() => ({
  projectCode: form.projectCode,
  identity: JSON.stringify({
    name: form.name, keySlug: form.keySlug, description: form.description,
    allowedRoles: form.allowedRoles, enabled: form.enabled, visibility: form.visibility,
  }),
}))

watch(activeConfigSection, () => {
  const surface = formRef.value?.$el?.querySelector('.agent-workbench__main')
  if (surface) surface.scrollTop = 0
}, { flush: 'post' })
async function confirmLeave() {
  if (!hasChanges.value || (!isNew && !canWriteAgent.value)) return true
  return ElMessageBox.confirm('离开后将丢失尚未保存的修改。', '离开编辑页？', {
    confirmButtonText: '离开', cancelButtonText: '继续编辑', type: 'warning',
  }).then(() => true, () => false)
}
onBeforeRouteLeave(confirmLeave)
onBeforeRouteUpdate((to, from) => to.params.id === from.params.id || confirmLeave())

const sdkReadinessLoading = ref(false)
const sdkReadinessScanning = ref(false)
const resourceGrantsDrawerVisible = ref(false)
const resourceGrantsInitialModelAlias = ref('')
const canWriteProjectResources = computed(() => !!platformSessionId.value
  && [PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_WRITE].every(permission => hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants, permission, 'PROJECT', null, form.projectCode,
  )))
watch([platformSessionId, canWriteProjectResources, () => form.projectId, () => form.projectCode], () => {
  resourceGrantsDrawerVisible.value = false
}, { flush: 'sync' })

function openProjectResourceGrants(payload?: { modelAlias?: string }) {
  if (!canWriteProjectResources.value || !codeDefined.value || !form.projectId || !form.projectCode) return
  resourceGrantsInitialModelAlias.value = payload?.modelAlias || ''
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

.agent-links, .agent-meta, .agent-meta > span, .dock-controls { display:flex; align-items:center; gap:6px; }
.agent-links { flex-wrap:wrap; justify-content:flex-end; }
.agent-links :deep(.el-button) { font-size:13px; }
.agent-meta { font-size:13px; color:var(--text-on-wallpaper-secondary); flex-wrap:wrap; overflow-wrap:anywhere; }
.agent-meta code { background:none; color:inherit; padding:0 12px; border-inline:1px solid var(--border-divider); margin:0 6px; }
.agent-inline {
  field-sizing: content;
  font: inherit;
  color: inherit;
  letter-spacing: inherit;
  background: transparent;
  border: 0;
  border-radius: var(--radius-sm);
  padding: 0 3px;
  min-width: 5em;
  max-width: min(28ch, 42vw);
}
.agent-inline::placeholder { color: inherit; opacity: 1; }
.agent-inline:hover, .agent-roles:hover, .agent-meta :deep(.el-select__wrapper:hover) { background: var(--surface-hover); }
.agent-inline:focus-visible, .agent-roles:focus-within, .agent-meta :deep(.el-select__wrapper.is-focused) {
  outline: 2px solid var(--brand-primary);
  outline-offset: -2px;
  background: var(--surface-solid-control);
}
.agent-project { width: 140px; }
.agent-roles { width: 168px; }
.agent-meta .agent-roles, .agent-meta :deep(.el-select__wrapper) {
  min-height: 26px;
  padding: 2px 5px;
  font-size: inherit;
  background: transparent;
}
.agent-meta :deep(.el-select__placeholder), .agent-roles :deep(input::placeholder) { color: var(--text-on-wallpaper-secondary); }
.agent-studio { display:flex; flex:1; min-height:0; min-width:0; gap:14px; position:relative; }
.agent-config-form { container:editor / inline-size; min-width:0; }
.agent-workbench__main { flex:1; min-height:0; overflow:auto; padding:1px 2px 3px; }
.agent-workbench__main :deep(:is(#agent-config-memory, #agent-config-middleware) .workbench-panel__body) {
  width:100%;
  max-width:1060px;
  margin-inline:auto;
}
.agent-workbench__main > :deep(.workbench-panel) { min-height:100%; padding:20px 24px; }
.agent-workbench__main > :deep(#agent-config-owner) { min-height:0; margin-bottom:14px; }
.agent-workbench__main > :deep(#agent-config-owner + #agent-config-business) { min-height:0; }
.agent-workbench__main :deep(.workbench-panel) { box-sizing:border-box; --panel-padding:18px; }
.agent-workbench__main :deep(.agent-split .workbench-panel) { padding:18px 22px; }
@container editor (max-width:1050px) {
  .agent-workbench__main :deep(.agent-split .workbench-panel) { padding:14px; }
}
.agent-debug-dock { flex:0 0 clamp(380px,34%,700px); display:flex; flex-direction:column; padding:12px; border-radius:var(--radius-lg); min-width:0; min-height:0; overflow:hidden; }
.dock-controls { padding:0 6px 8px; }
.dock-controls strong { flex:1; }
.debug-warning { color:var(--status-warning); font-size:13px; }
.expanded .agent-config-form { display:none; }
.expanded .agent-debug-dock { flex:1; }
@media(max-width:1180px) {
  .agent-debug-dock { position:absolute; inset:0 0 0 auto; width:min(460px,100%); z-index:5; background:var(--surface-solid-control); }
  .expanded .agent-debug-dock { width:100%; }
  .agent-links :deep(.el-icon) { display:none; }
}
.suggestion-empty { display:grid; justify-items:center; gap:12px; padding:18vh 0 0; color:var(--text-muted); font-size:13px; }
.suggestion-empty strong { font-size:17px; color:var(--text-primary); }
.suggestion-empty .el-icon { padding:15px; border-radius:18px; font-size:26px; color:var(--brand-active); background:var(--brand-selected-bg); }

.agent-workbench__main :deep(.workbench-panel__header) {
  align-items: center;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--border-divider);
}

.agent-workbench__main :deep(.workbench-panel__title) {
  font-size: 15px;
  font-weight: 700;
  line-height: 22px;
  letter-spacing: -0.01em;
}

.agent-workbench__main :deep(.workbench-panel__description) {
  max-width: 60ch;
  margin-top: 2px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 18px;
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

</style>
