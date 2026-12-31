<template>
  <div class="registry-detail-page project-workbench-page workbench-page--list">
    <PageHeader
      variant="entity"
      domain="project"
      presentation="plain"
      action-presentation="inline"
      tag-placement="title"
      :title="project?.name || projectCode"
    >
      <template #leading>
        <span class="project-mark" aria-hidden="true"><img :src="projectCube" alt="" /></span>
      </template>
      <template #tags>
        <el-tag v-if="project?.environment" type="info" effect="plain">{{ project.environment }}</el-tag>
      </template>
      <template #meta>
        <div v-if="project && isCurrentRouteProject" class="project-meta">
          <button type="button" title="复制项目编码" :aria-label="'复制项目编码 ' + canonicalCode" @click="copyText(canonicalCode, '项目编码')">
            {{ canonicalCode }} <el-icon><DocumentCopy /></el-icon>
          </button>
          <span title="接入方式"><el-icon><Box /></el-icon>{{ kindLabel }}<template v-if="sdkLabel"> · {{ sdkLabel }}</template></span>
          <span title="可见性">
            <el-icon><Lock v-if="project.visibility === 'PRIVATE'" /><View v-else /></el-icon>
            {{ project.visibility ? formatVisibilityLabel(project.visibility) : '未标注' }}
          </span>
          <span title="负责人"><el-icon><User /></el-icon>{{ project.owner || '未指定负责人' }}</span>
        </div>
        <HeaderMetaList v-else :items="headerMetaItems" />
      </template>
      <template #actions>
        <div class="project-header-actions">
          <LiquidGlassButton
            v-if="isCurrentRouteProject && businessPageUrl"
            class="business-system-entry"
            source="wallpaper"
            tag="a"
            :href="businessPageUrl"
            target="_blank"
            rel="noopener noreferrer"
            :icon="TopRight"
          >打开业务系统</LiquidGlassButton>
          <el-tooltip
            v-else-if="isCurrentRouteProject"
            :content="canWriteProject ? '填写业务系统的前端页面地址，保存后即可跳转。' : '请联系项目管理员填写业务系统页面地址。'"
            placement="top"
          >
            <span class="business-system-entry-wrap">
              <LiquidGlassButton source="wallpaper" :icon="Link" :disabled="!canWriteProject" @click="openEditDialog('connect')">
                {{ canWriteProject ? '配置系统地址' : '系统地址未配置' }}
              </LiquidGlassButton>
            </span>
          </el-tooltip>
          <AiHandoffButton
            v-if="isCurrentRouteProject && project?.projectCode"
            scenario="doctor-project"
            type="primary"
            :context="{ projectCode: project.projectCode }"
          />
          <el-tooltip content="刷新" placement="top">
            <LiquidGlassButton source="wallpaper" circle :icon="Refresh" :loading="loading" aria-label="刷新" @click="refresh" />
          </el-tooltip>
          <LiquidGlassDropdown
            v-if="isCurrentRouteProject"
            source="wallpaper"
            trigger="click"
            placement="bottom-end"
            @command="handleProjectCommand"
          >
            <LiquidGlassButton source="wallpaper" circle :icon="MoreFilled" :loading="deleteLoading" aria-label="更多操作" />
            <template #dropdown>
              <el-dropdown-menu>
                <template v-if="canWriteProject">
                  <el-dropdown-item command="edit" :icon="EditPen">编辑项目</el-dropdown-item>
                  <el-dropdown-item command="connect" :icon="Link">配置系统地址</el-dropdown-item>
                  <el-dropdown-item command="coding" :icon="Key">AI Coding 接入</el-dropdown-item>
                  <el-dropdown-item command="delete" :icon="Delete" divided class="project-delete">删除项目</el-dropdown-item>
                </template>
                <el-dropdown-item v-else command="view" :icon="Document">查看项目资料</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </LiquidGlassDropdown>
        </div>
      </template>
    </PageHeader>

    <ProjectRouteMissingState v-if="projectMissing" :project-code="projectCode" />
    <ProjectWorkbenchLoadErrorState
      v-else-if="loadError"
      title="项目详情加载失败"
      :message="loadError"
      :loading="loading"
      @retry="refresh"
    />
    <template v-else-if="project && isCurrentRouteProject">
      <LiquidGlassNotice v-if="projectDetailLoadError" type="warning" :title="projectDetailLoadError" />
      <ProjectCodeAgentNotice
        v-if="canReadSdkProject"
        :project-id="project.id"
        :project-code="canonicalCode"
        :refresh-trigger="sdkReadinessRefresh"
        compact
        @availability-change="canViewCodeAgents = $event"
        @agent-count="noticeAgentCount = $event"
        @open-detail="codeAgentDrawerVisible = true"
        @open-resource-grants="openResourceGrants"
      />
      <ProjectWorkbenchGrid
        :groups="workbenchGroups"
        :instances="instances"
        :loading-instances="loadingInstances"
        :instances-load-error="instancesLoadError"
        :module-count="moduleCount"
        :capability-count="capabilityCount"
        :agent-count="agentCount"
        :workflow-count="workflowCount"
        :pending-changes="pendingChanges"
        @instances="activityRef?.showInstances()"
        @changes="pendingChanges && goBusinessResources('changes')"
      />
      <ProjectDetailActivity
        :key="project.id"
        ref="activityRef"
        :project-id="project.id"
        :project-code="canonicalCode"
        :instances="instances"
        :instances-observed-at="instancesObservedAt"
        :loading-instances="loadingInstances"
        :instances-load-error="instancesLoadError"
        :offline-instance-count="offlineInstanceCount"
        :purging-offline="purgingOffline"
        :changing-instances="changingInstances"
        :can-write-project="canWriteProject"
        :refresh-trigger="sdkReadinessRefresh"
        :can-read-indexes="canReadIndexes"
        :can-open-access="canReadSdkProject"
        @open-access="goSdkAccessWizard"
        @manage-indexes="goBizIndexes"
        @refresh-instances="loadInstances"
        @purge-offline="purgeOfflineInstances"
        @set-instance-status="setInstanceStatus"
      />
      <AppDrawer v-if="!canWriteProject" v-model="profileVisible" title="项目资料" :description="project.name" size="560px" destroy-on-close>
        <ProjectBackgroundCard
          :project-background="project.projectBackground"
          :can-write="false"
          :detail-unavailable="isProjectBackgroundDetailUnavailable"
          :reset-key="canonicalCode"
        />
      </AppDrawer>
    </template>
    <el-skeleton v-else-if="loading" animated :rows="5" />

    <GlassDialog
      v-if="canWriteProject && isCurrentRouteProject"
      v-model="aiCodingDialogVisible"
      title="AI Coding 接入信息"
      description="让 Codex、Cursor、Trae、Claude Code 安全接入当前项目。"
      :status="aiCodingAccessEnabled ? '已启用' : '已关闭'"
      :status-tone="aiCodingAccessEnabled ? 'success' : 'neutral'"
      width="920px"
      class="ai-coding-dialog"
      destroy-on-close
      @open="aiCodingDialogTab = 'overview'"
    >
      <template #icon>
        <el-icon><Connection /></el-icon>
      </template>

      <section class="ai-coding-security-note glass-surface-control">
        <el-icon><Lock /></el-icon>
        <div>
          <strong>秘钥只用于本机 AI 编程工具</strong>
          <span>请通过请求头发送，勿提交到 Git、前端构建产物或聊天上下文。</span>
        </div>
      </section>

      <LiquidGlassTabs v-model="aiCodingDialogTab" class="ai-coding-dialog__tabs">
        <el-tab-pane name="overview">
          <template #label>
            <span class="ai-coding-tab-label">接入概览</span>
          </template>

          <LiquidGlassNotice
            v-if="aiCodingAccessLoadError"
            :title="aiCodingAccessLoadError"
            type="error"
            source="backdrop"
            class="ai-coding-load-alert"
          >
            <template #actions>
              <LiquidGlassButton size="small" :loading="credentialPolicyLoading" @click="reloadAiCodingSettings">
                重新加载
              </LiquidGlassButton>
            </template>
          </LiquidGlassNotice>

          <section
            class="ai-coding-access-card glass-surface-control"
            :class="{ 'is-enabled': aiCodingAccessEnabled }"
          >
            <div class="ai-coding-key-head">
              <GlassSectionHeader
                title="项目级统一秘钥"
                description="控制外部 AI 工具是否可免平台登录访问项目接口。"
              >
                <template #icon><el-icon><Lock /></el-icon></template>
              </GlassSectionHeader>
              <el-switch
                v-model="aiCodingAccessEnabled"
                active-text="启用"
                inactive-text="关闭"
                :disabled="credentialPolicyLoading || Boolean(aiCodingAccessLoadError)"
              />
            </div>
            <div class="ai-coding-key-form">
              <el-input
                v-model="aiCodingAccessKey"
                :disabled="
                  credentialPolicyLoading
                    || Boolean(aiCodingAccessLoadError)
                    || !aiCodingAccessEnabled
                "
                show-password
                placeholder="保存时为空会自动生成；清空并关闭后 AI 工具无法连接"
              >
                <template #prefix>
                  <el-icon><Key /></el-icon>
                </template>
              </el-input>
              <el-tooltip content="复制秘钥" placement="top">
                <el-button
                  circle
                  :icon="DocumentCopy"
                  :disabled="
                    Boolean(aiCodingAccessLoadError)
                      || !aiCodingAccessEnabled
                      || !aiCodingAccessKey.trim()
                  "
                  aria-label="复制秘钥"
                  @click="copyText(aiCodingAccessKey, 'AI Coding 接入秘钥')"
                />
              </el-tooltip>
              <el-button
                :loading="aiCodingAccessSaving"
                :disabled="credentialPolicyLoading || Boolean(aiCodingAccessLoadError)"
                type="primary"
                @click="saveAiCodingAccess"
              >
                保存
              </el-button>
              <el-button
                type="danger"
                plain
                :disabled="credentialPolicyLoading || Boolean(aiCodingAccessLoadError)"
                @click="clearAiCodingAccess"
              >
                清空并关闭
              </el-button>
            </div>
          </section>

          <section class="ai-coding-identity-section">
            <GlassSectionHeader
              title="项目身份"
              description="AI 工具识别当前 ReachAI 项目所需的基础信息。"
              :meta="`${aiCodingProjectInfoRows.length} 项`"
            >
              <template #icon><el-icon><Postcard /></el-icon></template>
            </GlassSectionHeader>

            <div class="ai-coding-identity-grid">
              <GlassInfoItem
                v-for="(row, index) in aiCodingProjectInfoRows"
                :key="row.label"
                class="ai-coding-identity-card"
                :class="{ 'is-wide': index === 0 }"
                :label="row.label"
                :value="row.displayValue"
                :muted="!row.copyValue"
              >
                <template #leading>
                  <el-icon><component :is="aiCodingInfoIcon(row.label)" /></el-icon>
                </template>
                <template #trailing>
                  <el-tooltip :content="row.copyValue ? `复制${row.label}` : `${row.label}暂无可复制内容`" placement="top">
                    <el-button
                      circle
                      :icon="DocumentCopy"
                      :disabled="!row.copyValue"
                      :aria-label="`复制${row.label}`"
                      @click="copyText(row.copyValue, row.label)"
                    />
                  </el-tooltip>
                </template>
              </GlassInfoItem>
            </div>
          </section>
        </el-tab-pane>

        <el-tab-pane name="endpoints">
          <template #label>
            <span class="ai-coding-tab-label">
              完整接口
              <i>{{ aiCodingEndpointRows.length }}</i>
            </span>
          </template>

          <section class="ai-coding-endpoint-section">
            <GlassSectionHeader
              title="接口与请求头"
              description="用于 manifest 获取、SDK 接入、Agent 与 Workflow 编排接口。"
              :meta="`${aiCodingEndpointRows.length} 项`"
            >
              <template #icon><el-icon><Link /></el-icon></template>
            </GlassSectionHeader>

            <div class="ai-coding-endpoint-list">
              <GlassInfoItem
                v-for="(row, index) in aiCodingEndpointRows"
                :key="row.label"
                class="ai-coding-endpoint-row"
                :label="row.label"
                :value="row.displayValue"
                compact
              >
                <template #leading>{{ String(index + 1).padStart(2, '0') }}</template>
                <template #trailing>
                  <el-button
                    class="ai-coding-endpoint-copy"
                    :icon="DocumentCopy"
                    :disabled="!row.copyValue"
                    @click="copyText(row.copyValue, row.label)"
                  >
                    复制
                  </el-button>
                </template>
              </GlassInfoItem>
            </div>
          </section>
        </el-tab-pane>

        <el-tab-pane name="credentials">
          <template #label>
            <span class="ai-coding-tab-label">任务凭据</span>
          </template>

          <section
            class="ai-coding-credential-policy glass-surface-control"
            v-loading="credentialPolicyLoading"
          >
            <GlassSectionHeader
              title="交接与任务 Token"
              description="控制新建 AI Coding 任务的交接窗口和回传凭据有效期。"
              :meta="
                credentialPolicyLoadError
                  ? '加载失败'
                  : credentialPolicyCustomized
                    ? '项目自定义'
                    : '平台默认'
              "
            >
              <template #icon><el-icon><Timer /></el-icon></template>
            </GlassSectionHeader>

            <LiquidGlassNotice
              v-if="credentialPolicyLoadError"
              :title="credentialPolicyLoadError"
              type="error"
              source="backdrop"
              class="ai-coding-load-alert"
            >
              <template #actions>
                <LiquidGlassButton size="small" :loading="credentialPolicyLoading" @click="reloadAiCodingSettings">
                  重新加载
                </LiquidGlassButton>
              </template>
            </LiquidGlassNotice>

            <div class="ai-coding-credential-grid">
              <label>
                <span>
                  <strong>领取码有效期</strong>
                  <small>领取码只能成功使用一次，超时后需要重新生成。</small>
                </span>
                <span class="ai-coding-duration-control">
                  <el-input-number
                    v-model="handoffActivationTtlHours"
                    :min="1"
                    :max="168"
                    :disabled="Boolean(credentialPolicyLoadError)"
                    controls-position="right"
                  />
                  <em>小时</em>
                </span>
              </label>

              <label>
                <span>
                  <strong>任务连接有效期</strong>
                  <small>AI 工具领取任务后，可在有效期内回传进度、问题和结果。</small>
                </span>
                <span class="ai-coding-duration-control">
                  <el-input-number
                    v-model="taskTokenTtlHours"
                    :min="1"
                    :max="720"
                    :disabled="Boolean(credentialPolicyLoadError)"
                    controls-position="right"
                  />
                  <em>小时</em>
                </span>
              </label>
            </div>

            <div class="ai-coding-credential-actions">
              <p>
                保存后只影响新生成的领取码或新建立的任务连接。连接到期后需要重新领取。
              </p>
              <el-button
                type="primary"
                :loading="credentialPolicySaving"
                :disabled="credentialPolicyLoading || Boolean(credentialPolicyLoadError)"
                @click="saveCredentialPolicy"
              >
                保存任务凭据设置
              </el-button>
            </div>
          </section>
        </el-tab-pane>
      </LiquidGlassTabs>

      <template #hint>
        <el-icon><WarningFilled /></el-icon>
        <span>复制全部会包含当前启用的接入秘钥</span>
      </template>
      <template #footer>
        <LiquidGlassButton @click="aiCodingDialogVisible = false">关闭</LiquidGlassButton>
        <LiquidGlassButton
          type="primary"
          :icon="DocumentCopy"
          :disabled="credentialPolicyLoading || Boolean(aiCodingAccessLoadError)"
          @click="copyAiCodingBundle"
        >
          复制全部接入信息
        </LiquidGlassButton>
      </template>
    </GlassDialog>

    <ProjectEditDrawer
      v-if="project && isCurrentRouteProject && canWriteProject"
      v-model="editDialogVisible"
      :initial-section="editInitialSection"
      :project="project"
      :form="editForm"
      :credentials="editCredentialForm"
      :sdk="isEditingSdkProject"
      :saving="editSaving"
      :background-unavailable="isProjectBackgroundDetailUnavailable"
      :pages="pageRegistry"
      :actions="pageActions"
      :upload="handleEditOpenApiFile"
      :save="saveEditProject"
      @copy-code="copyText($event, '项目编码')"
    />

    <AppDrawer
      v-model="codeAgentDrawerVisible"
      title="代码 Agent 接入状态"
      description="核对代码声明的 Agent 修订、模型授权、Workflow 线上版本及业务方法契约接纳状态。"
      size="680px"
      destroy-on-close
    >
      <SdkAgentReadinessPanel
        v-if="codeAgentDrawerVisible && canReadSdkProject && project"
        presentation="plain"
        :project-id="project.id"
        :project-code="canonicalCode"
        :show-resource-grants-action="canWriteProject"
        :refresh-trigger="sdkReadinessRefresh"
        @open-resource-grants="openResourceGrants"
      />
    </AppDrawer>

    <ProjectResourceGrantsDrawer
      v-if="canReadSdkProject && project"
      v-model="resourceGrantsDrawerVisible"
      :project-id="project.id"
      :project-code="canonicalCode"
      :can-write="canWriteProject"
      initial-usage="definitions"
      :initial-model-alias="resourceGrantsInitialModelAlias"
      @saved="sdkReadinessRefresh++"
    />

  </div>
</template>

<script setup lang="ts">
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import GlassDialog from '@/components/common/GlassDialog.vue'
import GlassInfoItem from '@/components/common/GlassInfoItem.vue'
import GlassSectionHeader from '@/components/common/GlassSectionHeader.vue'
import { computed, onMounted, ref, watch } from 'vue'
import {
  MoreFilled,
  User,
  View,
  Document,
  Box,
  Connection,
  Delete,
  DocumentCopy,
  EditPen,
  Grid,
  Key,
  Link,
  Lock,
  Monitor,
  Postcard,
  Refresh,
  Tickets,
  Timer,
  TopRight,
  WarningFilled,
} from '@element-plus/icons-vue'
import PageHeader from '@/components/common/PageHeader.vue'
import HeaderMetaList, { type HeaderMetaItem } from '@/components/common/HeaderMetaList.vue'
import projectCube from '@/assets/project/cube.svg'
import ProjectWorkbenchGrid from './components/ProjectWorkbenchGrid.vue'
import ProjectDetailActivity from './components/ProjectDetailActivity.vue'
import { useProjectDetailSummary } from './composables/useProjectDetailSummary'
import {
  LiquidGlassButton,
  LiquidGlassDropdown,
  LiquidGlassNotice,
  LiquidGlassTabs,
} from '@/components/common/liquid-glass'
import {
  formatProjectKindLabel,
  formatVisibilityLabel,
} from '@/utils/projectLabels'
import { useRegistryProjectAiCodingAccess } from '@/views/registry/composables/useRegistryProjectAiCodingAccess'
import { useRegistryProjectDetailActions, type ProjectEditSection } from '@/views/registry/composables/useRegistryProjectDetailActions'
import { useRegistryProjectDetailData } from '@/views/registry/composables/useRegistryProjectDetailData'
import { useRegistryProjectDetailNavigation } from '@/views/registry/composables/useRegistryProjectDetailNavigation'
import { useRegistryProjectDetailUiState } from '@/views/registry/composables/useRegistryProjectDetailUiState'
import { useRegistryProjectWorkbench } from '@/views/registry/composables/useRegistryProjectWorkbench'
import ProjectRouteMissingState from '@/views/registry/components/ProjectRouteMissingState.vue'
import ProjectCodeAgentNotice from '@/views/registry/components/ProjectCodeAgentNotice.vue'
import SdkAgentReadinessPanel from '@/views/registry/components/SdkAgentReadinessPanel.vue'
import ProjectResourceGrantsDrawer from '@/views/registry/components/ProjectResourceGrantsDrawer.vue'
import ProjectWorkbenchLoadErrorState from '@/views/registry/components/ProjectWorkbenchLoadErrorState.vue'
import ProjectEditDrawer from '@/views/registry/components/ProjectEditDrawer.vue'
import ProjectBackgroundCard from '@/views/registry/components/ProjectBackgroundCard.vue'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { normalizeBusinessPageUrl } from '@/utils/businessPageUrl'
import {
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_KNOWLEDGE_READ,
  PLATFORM_PERMISSION_READ,
  PLATFORM_PERMISSION_WRITE,
} from '@/auth/platformAccess'

// 管理人员等只读角色能查看项目，但看不到编辑、删除和 AI Coding 秘钥。
const canWriteProject = computed(() => !!platformSessionId.value && isCurrentRouteProject.value && hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants,
  PLATFORM_PERMISSION_WRITE,
  'PROJECT',
  null,
  project.value?.projectCode || projectCode.value,
))
const canManageProjectMembers = computed(() => !!platformSessionId.value && isCurrentRouteProject.value
  && hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants,
    'project:member:manage', 'PROJECT', null, project.value?.projectCode,
  ))
const canReadIndexes = computed(() => isCurrentRouteProject.value && !!project.value?.projectCode && hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants,
  PLATFORM_PERMISSION_KNOWLEDGE_READ,
  'PROJECT',
  null,
  project.value.projectCode,
))

const editInitialSection = ref<ProjectEditSection>('basic')
const aiCodingDialogTab = ref<'overview' | 'endpoints' | 'credentials'>('overview')
const activityRef = ref<InstanceType<typeof ProjectDetailActivity>>()
const canViewCodeAgents = ref(false)
const noticeAgentCount = ref<number>()
const profileVisible = ref(false)
const codeAgentDrawerVisible = ref(false)
const resourceGrantsDrawerVisible = ref(false)
const resourceGrantsInitialModelAlias = ref('')
const sdkReadinessRefresh = ref(0)

function openResourceGrants(payload: { modelAlias?: string }) {
  if (!canReadSdkProject.value || !canWriteProject.value) return
  resourceGrantsInitialModelAlias.value = payload?.modelAlias || ''
  resourceGrantsDrawerVisible.value = true
}

const {
  projectCode,
  project,
  instances,
  instancesObservedAt,
  pageRegistry,
  pageActions,
  loading,
  loadingInstances,
  projectMissing,
  loadError,
  projectDetailLoadError,
  instancesLoadError,
  offlineInstanceCount,
  isSdkBackedProject,
  resetProject,
  refresh: refreshProject,
  loadInstances,
  loadPageCatalog,
} = useRegistryProjectDetailData()
const businessPageUrl = computed(() => normalizeBusinessPageUrl(project.value?.businessPageUrl))
const isCurrentRouteProject = computed(() => {
  const current = project.value
  if (!current?.id || !projectCode.value) return false
  return current.projectCode === projectCode.value
})
const canonicalCode = computed(() => project.value?.projectCode || projectCode.value)
const canReadSdkProject = computed(() => isCurrentRouteProject.value && isSdkBackedProject.value && !!project.value?.projectCode
  && !!platformSessionId.value && hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_READ, 'PROJECT', null, project.value.projectCode,
  ))
const { moduleCount, capabilityCount, pendingChanges, agentCount, workflowCount, canReadAgents, canReadWorkflows } = useProjectDetailSummary(
  computed(() => isCurrentRouteProject.value ? project.value : null),
  sdkReadinessRefresh,
  computed(() => canReadSdkProject.value ? noticeAgentCount.value : null),
)
const kindLabel = computed(() => project.value?.projectKind ? formatProjectKindLabel(project.value.projectKind) : '未标注')
const sdkLabel = computed(() => project.value?.sdkVersion || '')

async function refresh() {
  const previous = project.value?.id
  await refreshProject()
  if (previous && previous === project.value?.id) sdkReadinessRefresh.value++
}

const isProjectBackgroundDetailUnavailable = computed(() =>
  Boolean(projectDetailLoadError.value) && project.value?.projectBackground === undefined,
)

const {
  editDialogVisible,
  editSaving,
  deleteLoading,
  purgingOffline,
  editAccessLockedToSdk,
  editForm,
  editCredentialForm,
  isEditingSdkProject,
} = useRegistryProjectDetailUiState()

const {
  aiCodingAccessSaving,
  aiCodingAccessEnabled,
  aiCodingAccessKey,
  aiCodingDialogVisible,
  credentialPolicyLoading,
  credentialPolicySaving,
  aiCodingAccessLoadError,
  credentialPolicyLoadError,
  handoffActivationTtlHours,
  taskTokenTtlHours,
  credentialPolicyCustomized,
  aiCodingInfoRows,
  saveAiCodingAccess,
  clearAiCodingAccess,
  saveCredentialPolicy,
  openAiCodingDialog: showAiCodingDialog,
  copyText,
  copyAiCodingBundle,
  resetAiCodingAccess,
  loadAiCodingAccess,
} = useRegistryProjectAiCodingAccess({
  project,
  projectCode,
})

function openAiCodingDialog() {
  if (!canWriteProject.value || !isCurrentRouteProject.value) return
  reloadAiCodingSettings()
  showAiCodingDialog()
}

function reloadAiCodingSettings() {
  if (canWriteProject.value && isCurrentRouteProject.value && project.value?.id) {
    void loadAiCodingAccess(project.value.id)
  }
}

function handleProjectCommand(command: string) {
  if (!isCurrentRouteProject.value) return
  if (command === 'view') profileVisible.value = true
  if (!canWriteProject.value) return
  if (command === 'edit') openEditDialog()
  if (command === 'connect') openEditDialog('connect')
  if (command === 'coding') openAiCodingDialog()
  if (command === 'delete') void handleDeleteProject()
}

const aiCodingProjectInfoRows = computed(() =>
  aiCodingInfoRows.value.filter((row) => row.category === 'identity'),
)
const aiCodingEndpointRows = computed(() =>
  aiCodingInfoRows.value.filter((row) => row.category === 'endpoint'),
)

function aiCodingInfoIcon(label: string) {
  if (label === 'ReachAI 平台地址') return Monitor
  if (label === '项目 ID') return Tickets
  if (label === '项目编码') return Grid
  if (label === '项目名称') return Postcard
  return Link
}

const {
  goCapability,
  goWorkflowList,
  goBusinessResources,
  goBizIndexes,
  goSdkAccessWizard,
  goCapabilityRetrofit,
  goProjectMembers,
} = useRegistryProjectDetailNavigation({
  project,
  projectCode,
})

const {
  changingInstances,
  purgeOfflineInstances,
  setInstanceStatus,
  openEditDialog: prepareProjectEdit,
  saveEditProject,
  handleEditOpenApiFile,
  handleDeleteProject,
} = useRegistryProjectDetailActions({
  project,
  projectCode,
  canWriteProject,
  offlineInstanceCount,
  refresh,
  loadInstances,
  editDialogVisible,
  editSaving,
  deleteLoading,
  purgingOffline,
  editAccessLockedToSdk,
  editForm,
  editCredentialForm,
  isEditingSdkProject,
})

const { workbenchGroups } = useRegistryProjectWorkbench({
  isSdkBackedProject,
  canManageProjectMembers,
  canWriteProject,
  canViewCodeAgents,
  canReadAgents,
  canReadWorkflows,
  openAiCodingDialog,
  openCodeAgents: () => { codeAgentDrawerVisible.value = true },
  canReadIndexes,
  goCapability,
  goWorkflowList,
  goBusinessResources,
  goBizIndexes,
  goSdkAccessWizard,
  goCapabilityRetrofit,
  goProjectMembers,
})

function openEditDialog(section: ProjectEditSection = 'basic') {
  if (!isCurrentRouteProject.value || !canWriteProject.value || editSaving.value || editDialogVisible.value) return
  editInitialSection.value = section
  prepareProjectEdit()
}

watch(editDialogVisible, (visible) => {
  if (visible && canWriteProject.value && !isProjectBackgroundDetailUnavailable.value) {
    void loadPageCatalog()
  }
})

const headerMetaItems = computed<HeaderMetaItem[]>(() => {
  if (projectMissing.value) {
    return [{
      key: 'status',
      label: '状态',
      value: '项目不存在',
      tone: 'danger',
    }]
  }
  if (loadError.value) {
    return [{
      key: 'status',
      label: '状态',
      value: '数据不可用',
      tone: 'danger',
    }]
  }
  if (!project.value) {
    return [{
      key: 'status',
      label: '状态',
      value: loading.value ? '正在加载' : '尚未加载',
      tone: 'info',
    }]
  }
  return []
})

watch([projectCode, platformSessionId], () => {
  resetProject()
  profileVisible.value = false
  resetAiCodingAccess()
  codeAgentDrawerVisible.value = false
  resourceGrantsDrawerVisible.value = false
  if (platformSessionId.value) void refreshProject()
}, { flush: 'sync' })
watch(canWriteProject, () => {
  resourceGrantsDrawerVisible.value = false
  resetAiCodingAccess()
  profileVisible.value = false
})
watch(aiCodingDialogVisible, visible => {
  if (!visible) resetAiCodingAccess()
})
watch(canReadSdkProject, visible => {
  if (visible) return
  resourceGrantsDrawerVisible.value = false
  canViewCodeAgents.value = false
  noticeAgentCount.value = undefined
  codeAgentDrawerVisible.value = false
})

onMounted(refresh)
</script>

<style scoped lang="scss">
@use './styles/RegistryProjectDetail.scss';
</style>

<style lang="scss">
@use './styles/RegistryProjectDetail.global.scss';
</style>
