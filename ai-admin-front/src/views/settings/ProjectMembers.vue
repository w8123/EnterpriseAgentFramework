<template>
  <LiquidGlassPage class="project-members-page">
    <PageHeader
      variant="overview"
      height-preset="compact"
      presentation="plain"
      action-presentation="inline"
      domain="platform"
      title="项目成员"
      description="管理业务系统的成员、访问状态和自动授权规则。"
    >
      <template #meta>
        <MetricStrip
          presentation="inline"
          source="wallpaper"
          :items="metrics"
          aria-label="项目成员概览"
        />
      </template>
      <template #actions>
        <span v-if="lastRefreshedAt" class="refresh-time">更新于 {{ lastRefreshedAt }}</span>
        <el-tooltip content="刷新项目列表与当前项目成员数据" placement="top">
          <LiquidGlassButton
            source="wallpaper"
            circle
            :icon="Refresh"
            :loading="projectsLoading || detailLoading"
            aria-label="刷新项目成员"
            @click="reloadAll"
          />
        </el-tooltip>
      </template>
    </PageHeader>

    <section class="project-members-workbench workbench-list-surface" aria-label="项目成员工作区">
      <LiquidGlassNotice
        v-if="projectsError"
        type="error"
        title="可管理项目列表加载失败"
        :description="projectsError"
        source="wallpaper"
      >
        <template #actions>
          <LiquidGlassButton :loading="projectsLoading" @click="reloadAll">重试</LiquidGlassButton>
        </template>
      </LiquidGlassNotice>

      <LiquidGlassEmptyState
        v-else-if="projectsLoaded && projects.length === 0"
        :icon="FolderOpened"
        title="暂无可管理的项目"
        description="当前账号尚未拥有任何项目的成员管理权限。如需管理项目成员，请联系平台管理员授予项目管理员权限。"
        source="wallpaper"
      >
        <LiquidGlassButton :loading="projectsLoading" @click="reloadAll">重新检查</LiquidGlassButton>
      </LiquidGlassEmptyState>

      <template v-else>
        <div class="project-scope-bar glass-surface-frost glass-workspace-adaptive" aria-label="项目切换栏">
          <div class="project-scope-bar__selector">
            <span class="scope-caption">当前项目</span>
            <LiquidGlassSelect
              :model-value="selectedProjectCode"
              class="project-switcher"
              :disabled="projectsLoading || !projects.length"
              placeholder="选择要管理的项目"
              dropdown-title="切换可管理项目"
              aria-label="切换管理项目"
              @update:model-value="handleProjectSwitch"
            >
              <el-option
                v-for="project in projects"
                :key="project.code"
                :label="`${project.name} (${project.code})`"
                :value="project.code"
              />
            </LiquidGlassSelect>
          </div>

          <div v-if="currentProject" class="project-scope-bar__badges">
            <code class="project-code-badge">{{ currentProject.code }}</code>
            <el-tag
              v-if="detail"
              size="small"
              :type="detail.platformAdmin ? 'primary' : 'info'"
              effect="light"
            >{{ detail.platformAdmin ? '平台管理员视角' : '项目管理员视角' }}</el-tag>
          </div>
        </div>

        <LiquidGlassNotice
          v-if="detailError"
          type="error"
          title="当前项目成员数据加载失败"
          :description="detailError"
          source="wallpaper"
        >
          <template #actions>
            <LiquidGlassButton
              :loading="detailLoading"
              @click="reloadCurrentDetail"
            >重试加载</LiquidGlassButton>
          </template>
        </LiquidGlassNotice>

        <LiquidGlassTabs
          v-model="activeTab"
          source="wallpaper"
          class="project-members-tabs"
        >
          <el-tab-pane name="members">
            <template #label>
              <span class="tab-label">
                <el-icon><User /></el-icon>
                项目成员
                <em>{{ detail?.members.length ?? 0 }}</em>
              </span>
            </template>
            <ProjectMemberListPanel
              :detail="detail"
              :project-code="selectedProjectCode"
              :loading="projectsLoading || detailLoading"
              :submitting="submitting"
              @open-add="openAddMemberDialog"
              @open-manage="openManageMemberDialog"
              @request-remove-grant="openQuickRemoveConfirm"
              @request-toggle-suspend="openToggleSuspendConfirm"
            />
          </el-tab-pane>

          <el-tab-pane name="rules">
            <template #label>
              <span class="tab-label">
                <el-icon><Connection /></el-icon>
                自动授权规则
                <em>{{ detail?.rules.length ?? 0 }}</em>
              </span>
            </template>
            <ProjectAutoRulePanel
              :detail="detail"
              :project-code="selectedProjectCode"
              :project-name="currentProjectLabel"
              :loading="projectsLoading || detailLoading"
              :submitting="submitting"
              @open-create-rule="openCreateRuleDialog"
              @open-edit-rule="openEditRuleDialog"
              @request-toggle-rule="openToggleRuleConfirm"
            />
          </el-tab-pane>
        </LiquidGlassTabs>
      </template>
    </section>

    <ProjectGrantDialog
      :key="'ProjectGrantDialog-' + selectedProjectCode"
      v-model="grantDialogOpen"
      :mode="grantDialogMode"
      :detail="detail"
      :target-member="managingMember"
      :submitting="submitting"
      @submit-add="handleGrantAdd"
      @submit-remove="handleGrantRemoveFromDialog"
    />

    <ProjectRuleDialog
      :key="'ProjectRuleDialog-' + selectedProjectCode"
      v-model="ruleDialogOpen"
      :editing-rule="editingRule"
      :detail="detail"
      :submitting="submitting"
      @submit="handleRuleSave"
    />

    <ProjectActionConfirmDialog
      :key="'ProjectActionConfirmDialog-' + selectedProjectCode"
      v-model="confirmDialogOpen"
      :intent="confirmIntent"
      :project-label="currentProjectLabel"
      :submitting="submitting"
      @confirm="handleConfirmSubmit"
    />
  </LiquidGlassPage>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Connection, FolderOpened, Refresh, User } from '@element-plus/icons-vue'
import MetricStrip from '@/components/common/MetricStrip.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import type { MetricStripItem } from '@/components/common/glassWorkbench'
import {
  LiquidGlassButton,
  LiquidGlassEmptyState,
  LiquidGlassNotice,
  LiquidGlassPage,
  LiquidGlassSelect,
  LiquidGlassTabs,
} from '@/components/common/liquid-glass'
import ProjectActionConfirmDialog, {
  type ProjectConfirmIntent,
} from './personnel/ProjectActionConfirmDialog.vue'
import ProjectAutoRulePanel from './personnel/ProjectAutoRulePanel.vue'
import ProjectGrantDialog from './personnel/ProjectGrantDialog.vue'
import ProjectMemberListPanel from './personnel/ProjectMemberListPanel.vue'
import ProjectRuleDialog from './personnel/ProjectRuleDialog.vue'
import {
  buildMemberViewRows,
  buildRulePayload,
  canGrantProjectRole,
  canGrantByRule,
  getProjectMembersDetail,
  listManagedProjects,
  parseLocalDateTime,
  resolveRoleName,
  resolveRuleState,
  submitProjectMemberChange,
  type ProjectAutoGrantRule,
  type ProjectMemberChangeCommand,
  type ProjectMemberGrant,
  type ProjectMemberProject,
  type ProjectMembersDetail,
  type ProjectMemberViewRow,
  type ProjectRulePayload,
} from './personnel/projectMembers'

const route = useRoute()
const router = useRouter()
const activeTab = ref<'members' | 'rules'>('members')
const projects = ref<ProjectMemberProject[]>([])
const projectsLoaded = ref(false)
const projectsLoading = ref(false)
const projectsError = ref('')

const selectedProjectCode = ref('')
const detail = ref<ProjectMembersDetail | null>(null)
const detailLoading = ref(false)
const detailError = ref('')
const lastRefreshedAt = ref('')

const submitting = ref(false)
const grantDialogOpen = ref(false)
const grantDialogMode = ref<'add' | 'manage'>('add')
const managingMemberId = ref<number | null>(null)

const ruleDialogOpen = ref(false)
const editingRule = ref<ProjectAutoGrantRule | null>(null)

const confirmDialogOpen = ref(false)
const confirmIntent = ref<ProjectConfirmIntent | null>(null)

let projectsRequestToken = 0
let detailRequestToken = 0
let unmounted = false

onBeforeUnmount(() => {
  unmounted = true
  projectsRequestToken += 1
  detailRequestToken += 1
})

const currentProject = computed<ProjectMemberProject | null>(() => (
  projects.value.find((item) => item.code === selectedProjectCode.value) ?? null
))

const currentProjectLabel = computed(() => (
  currentProject.value
    ? `${currentProject.value.name} (${currentProject.value.code})`
    : selectedProjectCode.value
))

const memberViewRows = computed<ProjectMemberViewRow[]>(() => (
  detail.value ? buildMemberViewRows(detail.value) : []
))

const managingMember = computed<ProjectMemberViewRow | null>(() => (
  managingMemberId.value == null
    ? null
    : memberViewRows.value.find((row) => row.userId === managingMemberId.value) ?? null
))

const metrics = computed<MetricStripItem[]>(() => {
  if (!detail.value) {
    return [
      { key: 'projects', label: '可管理项目', value: projectsLoaded.value ? projects.value.length : '—', hint: '具备成员管理权限的项目数' },
      { key: 'members', label: '项目成员', value: '—', hint: '包含直接授权与自动规则成员' },
      { key: 'suspended', label: '已暂停访问', value: '—', hint: '暂停后项目内角色暂时冻结' },
      { key: 'rules', label: '生效规则', value: '—', hint: '按组织、岗位、团队自动授权' },
    ]
  }
  const rows = memberViewRows.value
  const activeMembers = rows.filter((row) => row.accessState.code === 'ACTIVE').length
  const suspendedMembers = rows.filter((row) => row.suspended).length
  const activeRules = detail.value.rules.filter((rule) => resolveRuleState(rule).code === 'ACTIVE').length

  return [
    {
      key: 'projects',
      label: '可管理项目',
      value: projects.value.length,
      hint: currentProject.value ? `当前：${currentProject.value.name}` : '已授权项目范围',
    },
    {
      key: 'members',
      label: '生效成员',
      value: activeMembers,
      hint: `共 ${rows.length} 位项目成员`,
    },
    {
      key: 'suspended',
      label: '已暂停',
      value: suspendedMembers,
      tone: suspendedMembers > 0 ? 'warning' : undefined,
      hint: '可随时恢复项目访问',
    },
    {
      key: 'rules',
      label: '生效规则',
      value: activeRules,
      hint: `共 ${detail.value.rules.length} 条自动授权规则`,
    },
  ]
})

// 首次无项目参数时才选首项，后续刷新不能将已失效的选择切换到另一项目。
let initialProjectCode: string | undefined

async function syncRouteProject() {
  const requested = route.query.projectCode
  if (initialProjectCode === undefined && projects.value.length) {
    initialProjectCode = requested === undefined ? projects.value[0].code : ''
  }
  const code = requested === undefined ? initialProjectCode : requested
  const nextCode = typeof code === 'string' && projects.value.some(item => item.code === code) ? code : ''
  if (!nextCode || nextCode !== selectedProjectCode.value) {
    detailRequestToken += 1
    detailLoading.value = false
    closeAllPendingOverlays()
    selectedProjectCode.value = nextCode
    detail.value = null
  }
  if (!nextCode) {
    detailError.value = projects.value.length ? '指定项目不存在或已无管理权限，请重新选择项目' : ''
    return
  }
  await loadProjectDetail(nextCode)
}

watch(() => route.query.projectCode, () => {
  if (projectsLoaded.value) void syncRouteProject()
}, { flush: 'sync' })

function closeAllPendingOverlays() {
  grantDialogOpen.value = false
  managingMemberId.value = null
  ruleDialogOpen.value = false
  editingRule.value = null
  confirmDialogOpen.value = false
  confirmIntent.value = null
}

function extractErrorMessage(error: unknown, fallback: string): string {
  if (error && typeof error === 'object') {
    const candidate = error as { response?: { data?: { message?: unknown } }; message?: unknown }
    if (typeof candidate.response?.data?.message === 'string' && candidate.response.data.message) {
      return candidate.response.data.message
    }
    if (typeof candidate.message === 'string' && candidate.message) {
      return candidate.message
    }
  }
  return fallback
}

async function reloadAll() {
  const token = ++projectsRequestToken
  projectsLoading.value = true
  projectsError.value = ''

  try {
    const response = await listManagedProjects({ errorFeedback: 'local' })
    if (unmounted || token !== projectsRequestToken) return

    const list = Array.isArray(response.data) ? response.data : []
    projects.value = list
    projectsLoaded.value = true

    await syncRouteProject()
    if (!list.length) lastRefreshedAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
  } catch (error) {
    if (unmounted || token !== projectsRequestToken) return
    projectsError.value = extractErrorMessage(error, '无法获取可管理项目列表，请稍后重试')
  } finally {
    if (!unmounted && token === projectsRequestToken) {
      projectsLoading.value = false
    }
  }
}

async function loadProjectDetail(projectCode: string) {
  if (!projectCode) return
  const token = ++detailRequestToken
  detailLoading.value = true
  detailError.value = ''

  try {
    const response = await getProjectMembersDetail(projectCode, { errorFeedback: 'local' })
    if (unmounted || token !== detailRequestToken || projectCode !== selectedProjectCode.value) {
      return
    }
    const data = response.data
    if (!Array.isArray(data.rules) || data.rules.some(rule => !Array.isArray(rule.matchedIds))) {
      throw new Error('自动授权规则缺少匹配名单，请重新加载')
    }
    if (data.rules.some(rule => rule.expiresAt != null && !parseLocalDateTime(rule.expiresAt))
        || data.members.some(member => member.grants.some(grant => grant.expiresAt != null && !parseLocalDateTime(grant.expiresAt)))) {
      throw new Error('授权期限无效，请重新加载并核对')
    }
    detail.value = data
    lastRefreshedAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
  } catch (error) {
    if (unmounted || token !== detailRequestToken || projectCode !== selectedProjectCode.value) {
      return
    }
    detail.value = null
    closeAllPendingOverlays()
    detailError.value = extractErrorMessage(error, '项目成员详情加载失败，请重试')
  } finally {
    if (!unmounted && token === detailRequestToken) {
      detailLoading.value = false
    }
  }
}

async function reloadCurrentDetail() {
  if (!selectedProjectCode.value) {
    await reloadAll()
    return
  }
  await loadProjectDetail(selectedProjectCode.value)
}

function handleProjectSwitch(nextCode: string) {
  if (!nextCode || nextCode === selectedProjectCode.value || !projects.value.some(item => item.code === nextCode)) return
  void router.replace({ query: { ...route.query, projectCode: nextCode } })
}

function openAddMemberDialog() {
  if (!detail.value) return
  grantDialogMode.value = 'add'
  managingMemberId.value = null
  grantDialogOpen.value = true
}

function openManageMemberDialog(row: ProjectMemberViewRow) {
  if (!detail.value) return
  grantDialogMode.value = 'manage'
  managingMemberId.value = row.userId
  grantDialogOpen.value = true
}

function openQuickRemoveConfirm(payload: { row: ProjectMemberViewRow; grant: ProjectMemberGrant }) {
  if (!detail.value || !payload.grant.editable) return
  confirmIntent.value = {
    kind: 'REMOVE',
    userId: payload.row.userId,
    memberName: payload.row.displayName,
    roleCode: payload.grant.roleCode,
    roleName: payload.grant.roleName || resolveRoleName(payload.grant.roleCode, detail.value.roles),
  }
  confirmDialogOpen.value = true
}

function openToggleSuspendConfirm(row: ProjectMemberViewRow) {
  if (!detail.value) return
  confirmIntent.value = {
    kind: row.suspended ? 'RESUME' : 'SUSPEND',
    userId: row.userId,
    memberName: row.displayName,
  }
  confirmDialogOpen.value = true
}

function openCreateRuleDialog() {
  if (!detail.value) return
  editingRule.value = null
  ruleDialogOpen.value = true
}

function openEditRuleDialog(rule: ProjectAutoGrantRule) {
  if (!detail.value) return
  if (!canGrantByRule(rule.roleCode)) {
    ElMessage.warning('规则只能授予项目观察者或项目编辑者')
    return
  }
  editingRule.value = rule
  ruleDialogOpen.value = true
}

function openToggleRuleConfirm(rule: ProjectAutoGrantRule) {
  if (!detail.value) return
  if (!canGrantByRule(rule.roleCode)) {
    ElMessage.warning('规则只能授予项目观察者或项目编辑者')
    return
  }
  confirmIntent.value = {
    kind: 'TOGGLE_RULE',
    rule,
    nextEnabled: !rule.enabled,
  }
  confirmDialogOpen.value = true
}

async function executeChange(
  buildCommand: (projectCode: string, revision: string) => ProjectMemberChangeCommand,
  successMessage: string,
  onSuccessClose: () => void,
) {
  if (submitting.value || !detail.value || !selectedProjectCode.value) return
  const targetProjectCode = selectedProjectCode.value
  const currentRevision = detail.value.revision
  const command = buildCommand(targetProjectCode, currentRevision)

  submitting.value = true
  try {
    await submitProjectMemberChange(command)
    if (unmounted || selectedProjectCode.value !== targetProjectCode) return
    onSuccessClose()
    ElMessage.success(successMessage)
    await loadProjectDetail(targetProjectCode)
  } finally {
    if (!unmounted) {
      submitting.value = false
    }
  }
}

async function handleGrantAdd(payload: {
  userId: number
  roleCode: string
  expiresAt: string | null
  reason: string
}) {
  if (!canGrantProjectRole(payload.roleCode, Boolean(detail.value?.platformAdmin))) {
    ElMessage.warning('当前人员无权直接授予该角色')
    return
  }
  await executeChange(
    (projectCode, revision) => ({
      projectCode,
      revision,
      reason: payload.reason,
      action: 'ADD',
      userId: payload.userId,
      roleCode: payload.roleCode,
      expiresAt: payload.expiresAt,
    }),
    grantDialogMode.value === 'add' ? '已添加项目成员并授予角色' : '已更新项目角色授权',
    () => {
      grantDialogOpen.value = false
    },
  )
}

async function handleGrantRemoveFromDialog(payload: {
  userId: number
  roleCode: string
  roleName: string
  reason: string
}) {
  await executeChange(
    (projectCode, revision) => ({
      projectCode,
      revision,
      reason: payload.reason,
      action: 'REMOVE',
      userId: payload.userId,
      roleCode: payload.roleCode,
    }),
    `已移除角色「${payload.roleName}」`,
    () => {
      grantDialogOpen.value = false
    },
  )
}

async function handleRuleSave(payload: { rule: ProjectRulePayload; reason: string }) {
  if (!canGrantByRule(payload.rule.roleCode)) {
    ElMessage.warning('规则只能授予项目观察者或项目编辑者')
    return
  }
  const isEdit = payload.rule.id != null
  await executeChange(
    (projectCode, revision) => ({
      projectCode,
      revision,
      reason: payload.reason,
      action: 'RULE',
      rule: payload.rule,
    }),
    isEdit ? '自动授权规则已更新' : '自动授权规则已创建',
    () => {
      ruleDialogOpen.value = false
      editingRule.value = null
    },
  )
}

async function handleConfirmSubmit(reason: string) {
  const intent = confirmIntent.value
  if (!intent) return

  if (intent.kind === 'REMOVE') {
    await executeChange(
      (projectCode, revision) => ({
        projectCode,
        revision,
        reason,
        action: 'REMOVE',
        userId: intent.userId,
        roleCode: intent.roleCode,
      }),
      `已移除 ${intent.memberName} 的角色「${intent.roleName}」`,
      () => {
        confirmDialogOpen.value = false
        confirmIntent.value = null
      },
    )
    return
  }

  if (intent.kind === 'SUSPEND' || intent.kind === 'RESUME') {
    const action = intent.kind
    await executeChange(
      (projectCode, revision) => ({
        projectCode,
        revision,
        reason,
        action,
        userId: intent.userId,
      }),
      action === 'SUSPEND' ? `已暂停 ${intent.memberName} 的项目访问` : `已恢复 ${intent.memberName} 的项目访问`,
      () => {
        confirmDialogOpen.value = false
        confirmIntent.value = null
      },
    )
    return
  }

  if (intent.kind === 'TOGGLE_RULE') {
    const toggledPayload = buildRulePayload(
      {
        name: intent.rule.name,
        orgId: intent.rule.orgId,
        positionId: intent.rule.positionId,
        teamId: intent.rule.teamId,
        includeChildren: intent.rule.includeChildren,
        roleCode: intent.rule.roleCode,
        expiresAt: intent.rule.expiresAt,
        enabled: intent.nextEnabled,
      },
      intent.rule.id,
    )
    await executeChange(
      (projectCode, revision) => ({
        projectCode,
        revision,
        reason,
        action: 'RULE',
        rule: toggledPayload,
      }),
      intent.nextEnabled ? `已启用规则「${intent.rule.name}」` : `已停用规则「${intent.rule.name}」`,
      () => {
        confirmDialogOpen.value = false
        confirmIntent.value = null
      },
    )
  }
}

onMounted(reloadAll)
</script>

<style scoped lang="scss">
.project-members-page {
  color: var(--text-primary);
}

.refresh-time {
  color: var(--text-on-wallpaper-secondary);
  font-size: 12px;
  white-space: nowrap;
}

.project-members-workbench {
  position: relative;
  display: flex;
  flex: 1;
  min-width: 0;
  min-height: 0;
  flex-direction: column;
  gap: var(--layout-section-gap);
}

.project-scope-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--layout-control-gap) var(--layout-section-gap);
  padding: 10px var(--layout-panel-padding);
  border-radius: var(--radius-lg);
}

.project-scope-bar__selector {
  display: flex;
  flex: 1 1 320px;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--layout-control-gap);
}

.scope-caption {
  color: var(--text-secondary);
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
}

.project-switcher {
  width: min(360px, 100%);
}

.project-scope-bar__badges {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--layout-control-gap);
}

.project-code-badge {
  padding: 3px 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--code-surface);
  color: var(--code-text);
  font-family: var(--font-family-mono);
  font-size: 12px;
}

.project-members-tabs {
  display: flex;
  flex: 1;
  min-height: 0;
  flex-direction: column;
}

.project-members-tabs :deep(.el-tabs__header) {
  flex: 0 0 auto;
  margin-bottom: var(--layout-section-gap);
}

.project-members-tabs :deep(.el-tabs__content) {
  display: flex;
  flex: 1;
  min-height: 0;
  flex-direction: column;
  overflow-y: auto;
  padding-bottom: var(--layout-list-page-end);
}

.project-members-tabs :deep(.el-tab-pane) {
  display: flex;
  flex: 1 0 auto;
  flex-direction: column;
}

.project-members-tabs :deep(.el-tab-pane > *) {
  flex: 1 0 auto;
}

.tab-label {
  display: inline-flex;
  align-items: center;
  gap: 7px;

  em {
    display: inline-grid;
    min-width: 20px;
    height: 20px;
    place-items: center;
    padding: 0 5px;
    border-radius: 10px;
    background: color-mix(in srgb, currentColor 14%, transparent);
    font-size: 11px;
    font-style: normal;
  }
}

@media (max-width: 760px) {
  .project-members-workbench,
  .project-members-tabs,
  .project-members-tabs :deep(.el-tabs__content) {
    flex: 0 0 auto;
    overflow: visible;
  }

  .project-switcher {
    width: 100%;
  }
}

@media (max-width: 720px) {
  .project-members-tabs :deep(.el-tabs__item) {
    padding: 0 10px !important;
  }

  .tab-label > .el-icon {
    display: none;
  }
}
</style>
