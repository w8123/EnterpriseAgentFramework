<template>
  <LiquidGlassPage class="skill-center" density="compact">
    <CollapsibleHeaderRegion :collapsed="isSkillHeaderCollapsed">
      <PageHeader
        title="Skill 管理"
        :description="headerDescription"
        domain="agent"
        variant="overview"
        height-preset="compact"
        presentation="plain"
        action-presentation="inline"
        :collapsed="isSkillHeaderCollapsed"
      >
        <template #actions>
          <AiHandoffButton v-if="canImportSkills || canImportSharedOrPublic" scenario="skill-manage" />
          <LiquidGlassButton source="wallpaper" :icon="Compass" @click="openImportDialog('market')">
            精选市场
          </LiquidGlassButton>
          <LiquidGlassButton
            v-if="canImportSkills"
            source="wallpaper"
            :icon="Upload"
            @click="openImportDialog('zip')"
          >
            导入 ZIP / GitHub
          </LiquidGlassButton>
          <LiquidGlassButton
            v-if="canCaptureFromCalls"
            source="wallpaper"
            :icon="MagicStick"
            @click="navigateToCallCapture"
          >
            从调用沉淀
          </LiquidGlassButton>
          <LiquidGlassButton
            v-if="canImportSkills"
            source="wallpaper"
            type="primary"
            :icon="Plus"
            @click="createVisible = true"
          >
            新建 Skill
          </LiquidGlassButton>
        </template>
      </PageHeader>
    </CollapsibleHeaderRegion>

    <section
      v-if="pageProjectScope?.isActive?.value && !pageProjectScope.canLoadData.value"
      class="skill-scope-panel glass-surface-panel glass-workspace-adaptive"
      aria-label="Skill 项目范围"
    >
      <ProjectScopeState
        :title="pageProjectScope.status.value === 'pending' ? '正在确认项目范围' : '需要确认项目范围'"
        :message="pageProjectScope.feedbackMessage.value || '请选择项目后继续'"
        :status="pageProjectScope.status.value"
        :can-retry="pageProjectScope.recoveryAction.value === 'retry-catalog' || pageProjectScope.recoveryAction.value === 'retry-normalization'"
        :retrying="pageProjectScope.isCatalogLoading.value"
        :retry-label="pageProjectScope.recoveryLabel.value || '重试'"
        @retry="pageProjectScope.retryScope()"
      />
    </section>

    <LiquidGlassTable
      v-else
      :body-layout="viewMode === 'cards' ? 'cards' : 'table'"
      presentation="collection"
      pagination-label="Skill 分页"
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      class="skill-catalog-shell workbench-list-surface"
      density="compact"
      :loading="loading"
      :empty="Boolean(loadError) || filteredSkills.length === 0"
      empty-description="暂无符合条件的 Skill"
      :total="loadError ? 0 : filteredSkills.length"
      :page-sizes="[9, 18, 36]"
    >
      <template #toolbar>
        <LiquidGlassFilterBar
          density="compact"
          :loading="loading"
          :show-reset="false"
          @query="handleQuery"
          @reset="resetFilters"
        >
          <PageProjectScopeSelect
            v-if="pageProjectScope?.isActive?.value"
            all-label="全部可见" class="skill-filter-control is-project-scope"
          />
          <LiquidGlassInput
            v-model="search"
            clearable
            class="skill-filter-control is-keyword"
            placeholder="搜索名称、标识或简介"
            :prefix-icon="Search"
            @clear="handleQuery"
          />

          <div class="skill-scope-pills" role="group" aria-label="Skill 范围筛选">
            <button
              v-for="pill in scopePills"
              :key="pill.id"
              type="button"
              :class="['skill-scope-pill', { 'is-active': scopeFilter === pill.id }]"
              @click="selectScopeFilter(pill.id)"
            >
              <span>{{ pill.label }}</span>
              <small>{{ pill.count }}</small>
            </button>
          </div>

          <template #actions>
            <el-button
              v-if="hasActiveFilters"
              text
              class="skill-filter-clear"
              native-type="button"
              @click="resetFilters"
            >
              清空
            </el-button>
            <div class="skill-view-switch" role="group" aria-label="视图切换">
              <button
                type="button"
                :class="{ 'is-active': viewMode === 'cards' }"
                aria-label="卡片视图"
                @click="viewMode = 'cards'"
              >
                <el-icon><Grid /></el-icon>
                <span>卡片</span>
              </button>
              <button
                type="button"
                :class="{ 'is-active': viewMode === 'rows' }"
                aria-label="列表视图"
                @click="viewMode = 'rows'"
              >
                <el-icon><List /></el-icon>
                <span>列表</span>
              </button>
            </div>
            <LiquidGlassButton type="primary" native-type="submit" :icon="Search" :loading="loading">
              搜索
            </LiquidGlassButton>
          </template>
        </LiquidGlassFilterBar>
      </template>

      <div v-if="!loadError && viewMode === 'cards' && pagedSkills.length" class="skill-card-grid">
        <SkillCatalogCard
          v-for="skill in pagedSkills"
          :key="skill.id"
          :skill="skill"
          @open="openDetail"
        />
      </div>

      <el-table
        v-else-if="!loadError && pagedSkills.length"
        :data="pagedSkills"
        row-key="id"
        class="skill-row-table"
        @row-click="openDetail"
      >
        <el-table-column label="Skill" min-width="260">
          <template #default="{ row }">
            <div class="skill-row-identity">
              <strong>{{ row.displayName || row.name }}</strong>
              <code>{{ row.publisher }}/{{ row.name }}</code>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="简介" min-width="260" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="skill-row-desc">{{ row.description || '尚未填写简介' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="范围" width="160">
          <template #default="{ row }">
            <span class="skill-row-scope">{{ displaySkillScopeLabel(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="版本" width="130">
          <template #default="{ row }">
            <span class="skill-row-version">
              <code>{{ row.defaultVersion || row.latestVersion || '—' }}</code>
              <small>共 {{ row.versionCount }} 版</small>
            </span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="104">
          <template #default="{ row }">
            <StatusTag
              v-if="row.latestVersionStatus"
              :label="skillStatusLabel(row.latestVersionStatus)"
              :tone="skillStatusTone(row.latestVersionStatus)"
            />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="104" align="right">
          <template #default="{ row }">
            <el-button text size="small" @click.stop="openDetail(row)">查看详情</el-button>
          </template>
        </el-table-column>
      </el-table>

      <template #empty>
        <LiquidGlassEmptyState
          v-if="loadError"
          :title="loadErrorForbidden ? '无权查看 Skill 目录' : 'Skill 目录加载失败'"
          :description="loadError"
        >
          <LiquidGlassButton type="primary" :loading="loading" @click="loadSkills">重试</LiquidGlassButton>
        </LiquidGlassEmptyState>
        <LiquidGlassEmptyState
          v-else
          title="没有匹配的 Skill"
          description="可以直接在线新建 Skill、上传 ZIP、从 GitHub 仓库检查引入，或从成功调用记录沉淀。"
        >
          <LiquidGlassButton v-if="hasActiveFilters" @click="resetFilters">清空筛选</LiquidGlassButton>
          <LiquidGlassButton @click="openImportDialog('market')">精选市场</LiquidGlassButton>
          <LiquidGlassButton v-if="canImportSkills" @click="openImportDialog('zip')">导入 ZIP / GitHub</LiquidGlassButton>
          <LiquidGlassButton v-if="canImportSkills" type="primary" :icon="Plus" @click="createVisible = true">
            新建 Skill
          </LiquidGlassButton>
          <small v-else>当前账号为只读权限；请联系管理员授予 skill:import 后创建或导入。</small>
        </LiquidGlassEmptyState>
      </template>
    </LiquidGlassTable>

    <SkillCreateDialog
      :can-create-independent="canCreateIndependent(platformSessionUser, 'skill:import')"
      v-model="createVisible"
      :scan-projects="scanProjects"
      :default-project-code="activeProjectCode"
      :can-import-shared-or-public="canImportSharedOrPublic"
      @created="handleCreated"
    />

    <SkillImportDialog
      :can-create-independent="canCreateIndependent(platformSessionUser, 'skill:import')"
      v-model="importVisible"
      :scan-projects="scanProjects"
      :skill-access="skillAccess"
      :default-project-code="activeProjectCode"
      :initial-tab="importInitialTab"
      @imported="handleImported"
    />
  </LiquidGlassPage>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Compass, Grid, List, MagicStick, Plus, Search, Upload } from '@element-plus/icons-vue'
import { useRoute, useRouter } from 'vue-router'
import CollapsibleHeaderRegion from '@/components/common/CollapsibleHeaderRegion.vue'
import {
  LiquidGlassButton,
  LiquidGlassEmptyState,
  LiquidGlassFilterBar,
  LiquidGlassInput,
  LiquidGlassPage,
  LiquidGlassTable,
} from '@/components/common/liquid-glass'
import PageHeader from '@/components/common/PageHeader.vue'
import PageProjectScopeSelect from '@/components/common/PageProjectScopeSelect.vue'
import ProjectScopeState from '@/components/common/ProjectScopeState.vue'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import { useCollapsiblePageHeader } from '@/composables/useCollapsiblePageHeader'
import { usePageProjectScope } from '@/composables/usePageProjectScope'
import {
  getAgentSkillAccess,
  listAgentSkills,
} from '@/api/skill'
import { getScanProjects } from '@/api/scanProject'
import type { AgentSkillImportResult, AgentSkillSummary } from '@/types/skill'
import type { ScanProject } from '@/types/scanProject'
import { skillStatusLabel, skillStatusTone } from '@/utils/skillLabels'
import { usePlatformCan } from '@/auth/usePlatformCan'
import {
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_ALL,
  PLATFORM_PERMISSION_MCP_HUB_READ,
  PLATFORM_PERMISSION_RUNOPS_READ,
} from '@/auth/platformAccess'
import { platformSessionUser } from '@/auth/platformSession'
import { canCreateIndependent } from '@/auth/independentResources'
import SkillCatalogCard from './components/SkillCatalogCard.vue'
import SkillCreateDialog from './components/SkillCreateDialog.vue'
import SkillImportDialog, { type SkillImportTab } from './components/SkillImportDialog.vue'

const route = useRoute()
const router = useRouter()
const pageProjectScope = usePageProjectScope()
const { can } = usePlatformCan()

const loading = ref(false)
const loadError = ref<string | null>(null)
const loadErrorForbidden = ref(false)
let skillsReqSeq = 0
const allSkills = ref<AgentSkillSummary[]>([])
const scanProjects = ref<ScanProject[]>([])
const defaultSkillAccess = {
  canImport: false,
  canImportSharedOrPublic: false,
  maxPackageBytes: 20 * 1024 * 1024,
  maxExpandedBytes: 100 * 1024 * 1024,
  maxSingleFileBytes: 20 * 1024 * 1024,
  maxFiles: 1024,
  maxInstructionBytes: 256 * 1024,
  scriptExecutionEnabled: false,
}
const skillAccess = ref({ ...defaultSkillAccess })
const search = ref(typeof route.query.skill === 'string' ? route.query.skill : '')
const scopeFilter = ref('ALL')
const viewMode = ref<'cards' | 'rows'>('cards')
const currentPage = ref(1)
const pageSize = ref(9)
const createVisible = ref(false)
const importVisible = ref(false)
const importInitialTab = ref<SkillImportTab>('zip')

function openImportDialog(tab: SkillImportTab) {
  importInitialTab.value = tab
  importVisible.value = true
}

const activeProjectCode = computed(() => pageProjectScope?.requestParams.value?.projectCode || null)
const activeProjectName = computed(() => {
  if (!activeProjectCode.value) return ''
  const matched = scanProjects.value.find(p => p.projectCode === activeProjectCode.value)
  return matched?.name || activeProjectCode.value
})

const headerDescription = computed(() => activeProjectCode.value
  ? `管理「${activeProjectName.value}」专属工作手册与平台共享 Skill；项目级发布后员工个人页可见，本项目 Agent 可精确绑定。`
  : '查看包内文档、在线编写与维护工作手册，并统一管理 Agent 绑定、员工自助下载与 ZIP 包导出。')

const canImportSkills = computed(() => skillAccess.value.canImport)
const canImportSharedOrPublic = computed(() => skillAccess.value.canImportSharedOrPublic)

const canReadMcpHub = computed(() => can(PLATFORM_PERMISSION_MCP_HUB_READ))
const canReadRunOps = computed(() => {
  if (can(PLATFORM_PERMISSION_RUNOPS_READ)) return true
  const grants = platformSessionUser.value?.permissionGrants
  if (activeProjectCode.value) {
    return hasPlatformResourcePermission(grants, PLATFORM_PERMISSION_RUNOPS_READ, 'PROJECT', null, activeProjectCode.value)
  }
  return (grants ?? []).some(
    g => g.permissionCode === PLATFORM_PERMISSION_ALL || g.permissionCode === PLATFORM_PERMISSION_RUNOPS_READ,
  )
})
const canCaptureFromCalls = computed(() => canImportSkills.value && (canReadMcpHub.value || canReadRunOps.value))

function navigateToCallCapture() {
  if (canReadMcpHub.value) {
    void router.push('/mcp-hub/call-logs')
  } else if (canReadRunOps.value) {
    void router.push('/runops')
  }
}

function displaySkillScopeLabel(skill: AgentSkillSummary): string {
  if (skill.visibility === 'PROJECT') {
    return skill.projectCode ? `项目内 · ${skill.projectCode}` : '项目内'
  }
  if (skill.visibility === 'INDEPENDENT') return '独立授权'
  if (skill.visibility === 'PRIVATE') return '私有（仅自己）'
  if (skill.visibility === 'PUBLIC') return '全平台公开'
  if (skill.visibility === 'SHARED') return '全平台共享'
  return skill.visibility
}

const inScopeSkills = computed(() => {
  if (!activeProjectCode.value) return allSkills.value
  return allSkills.value.filter(skill =>
    (skill.visibility === 'PROJECT' && skill.projectCode === activeProjectCode.value)
    || skill.visibility === 'SHARED'
    || skill.visibility === 'PUBLIC',
  )
})

const scopePills = computed(() => {
  const list = inScopeSkills.value
  const pending = list.filter(item => ['REVIEW_PENDING', 'REJECTED'].includes(item.latestVersionStatus || '')).length
  const sharedCount = list.filter(i => i.visibility === 'SHARED').length
  if (activeProjectCode.value) {
    const pills = [
      { id: 'ALL', label: '当前可用', count: list.length },
      { id: 'THIS_PROJECT', label: '项目内', count: list.filter(i => i.visibility === 'PROJECT').length },
      { id: 'PUBLIC', label: '全平台公开', count: list.filter(i => i.visibility === 'PUBLIC').length },
    ]
    if (sharedCount > 0) pills.push({ id: 'SHARED', label: '全平台共享', count: sharedCount })
    pills.push({ id: 'PENDING', label: '待审核', count: pending })
    return pills
  }
  const pills = [
    { id: 'ALL', label: '全部', count: list.length },
    { id: 'INDEPENDENT', label: '独立授权', count: list.filter(i => i.visibility === 'INDEPENDENT').length },
    { id: 'PRIVATE', label: '私有（仅自己）', count: list.filter(i => i.visibility === 'PRIVATE').length },
    { id: 'PROJECT', label: '项目内', count: list.filter(i => i.visibility === 'PROJECT').length },
    { id: 'PUBLIC', label: '全平台公开', count: list.filter(i => i.visibility === 'PUBLIC').length },
  ]
  if (sharedCount > 0) pills.push({ id: 'SHARED', label: '全平台共享', count: sharedCount })
  pills.push({ id: 'PENDING', label: '待审核', count: pending })
  return pills
})

const filteredSkills = computed(() => {
  const keyword = search.value.trim().toLowerCase()
  return inScopeSkills.value.filter(skill => {
    if (scopeFilter.value === 'THIS_PROJECT' && !(skill.visibility === 'PROJECT' && skill.projectCode === activeProjectCode.value)) {
      return false
    }
    if (scopeFilter.value === 'PENDING' && !['REVIEW_PENDING', 'REJECTED'].includes(skill.latestVersionStatus || '')) {
      return false
    }
    if (['PROJECT', 'SHARED', 'PUBLIC', 'PRIVATE', 'INDEPENDENT'].includes(scopeFilter.value) && skill.visibility !== scopeFilter.value) {
      return false
    }
    if (!keyword) return true
    return [skill.displayName, skill.name, skill.publisher, skill.description, skill.projectCode, `${skill.publisher}/${skill.name}`]
      .filter(Boolean)
      .join(' ')
      .toLowerCase()
      .includes(keyword)
  })
})

const hasActiveFilters = computed(() => Boolean(search.value.trim() || scopeFilter.value !== 'ALL'))
const pagedSkills = computed(() => {
  const start = (currentPage.value - 1) * pageSize.value
  return filteredSkills.value.slice(start, start + pageSize.value)
})

const {
  collapsed: isSkillHeaderCollapsed,
  refreshScrollTargets: refreshSkillHeaderScrollTargets,
} = useCollapsiblePageHeader({
  rootSelector: '.skill-center',
})

watch([() => filteredSkills.value.length, pageSize], () => {
  const lastPage = Math.max(1, Math.ceil(filteredSkills.value.length / pageSize.value))
  if (currentPage.value > lastPage) currentPage.value = lastPage
})

watch(activeProjectCode, () => {
  scopeFilter.value = 'ALL'
  currentPage.value = 1
})

async function loadSkillAccess() {
  try {
    const { data } = await getAgentSkillAccess()
    skillAccess.value = { ...defaultSkillAccess, ...data }
  } catch {
    skillAccess.value = { ...defaultSkillAccess }
  }
}

function isForbiddenError(err: unknown): boolean {
  const candidate = err as { status?: unknown; code?: unknown; response?: { status?: unknown } } | null | undefined
  return Number(candidate?.status) === 403 || Number(candidate?.code) === 403 || Number(candidate?.response?.status) === 403
}

async function loadSkills() {
  const seq = ++skillsReqSeq
  loading.value = true
  loadError.value = null
  loadErrorForbidden.value = false
  try {
    const { data } = await listAgentSkills()
    if (seq !== skillsReqSeq) return
    allSkills.value = Array.isArray(data) ? data : []
  } catch (err) {
    if (seq !== skillsReqSeq) return
    allSkills.value = []
    loadErrorForbidden.value = isForbiddenError(err)
    loadError.value = loadErrorForbidden.value
      ? '当前账号无权查看 Skill 目录，请联系管理员核对访问权限。'
      : (err instanceof Error && err.message.trim()
          ? `Skill 目录加载失败：${err.message.trim()}`
          : 'Skill 目录加载失败，请检查网络连接后重试。')
  } finally {
    if (seq === skillsReqSeq) {
      loading.value = false
      await nextTick()
      refreshSkillHeaderScrollTargets()
    }
  }
}

async function loadProjects() {
  try {
    const { data } = await getScanProjects()
    scanProjects.value = Array.isArray(data) ? data : []
  } catch {
    scanProjects.value = []
  }
}

function handleQuery() {
  currentPage.value = 1
  if (loadError.value) {
    void loadSkills()
  }
}

function selectScopeFilter(id: string) {
  scopeFilter.value = id
  currentPage.value = 1
}

function resetFilters() {
  search.value = ''
  scopeFilter.value = 'ALL'
  currentPage.value = 1
}

function openDetail(skill: AgentSkillSummary) {
  router.push({ name: 'SkillDetail', params: { skillId: String(skill.id) } })
}

function handleCreated(result: AgentSkillImportResult) {
  router.push({
    name: 'SkillDetail',
    params: { skillId: String(result.skill.id) },
    query: { versionId: String(result.version.id), edit: '1' },
  })
}

function handleImported(payload: { skillId: number; versionId?: number | null }) {
  router.push({
    name: 'SkillDetail',
    params: { skillId: String(payload.skillId) },
    query: payload.versionId ? { versionId: String(payload.versionId) } : undefined,
  })
}

watch(() => route.query.source, async source => {
  if (source !== 'market') return
  await nextTick()
  if (route.query.source !== 'market') return
  openImportDialog('market')
  const query = { ...route.query }
  delete query.source
  await router.replace({ query, hash: route.hash })
}, { immediate: true })

onMounted(async () => {
  await Promise.all([loadSkills(), loadProjects(), loadSkillAccess()])
})

onBeforeUnmount(() => {
  skillsReqSeq += 1
})
</script>

<style scoped lang="scss">
.skill-center {
  min-width: 0;
}

.skill-card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 310px), 1fr));
  align-items: stretch;
  gap: 14px;
}

.skill-scope-pills {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.skill-scope-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-control);
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: background-color 0.14s ease, border-color 0.14s ease, color 0.14s ease;

  small {
    font-family: var(--font-family-mono);
    font-size: 11px;
    opacity: 0.8;
  }

  &:hover {
    border-color: rgb(var(--brand-primary-rgb) / 0.35);
    color: var(--text-primary);
  }

  &.is-active {
    border-color: var(--brand-primary);
    background: var(--brand-primary);
    color: var(--text-on-brand);
  }
}

.skill-view-switch {
  display: inline-flex;
  padding: 2px;
  gap: 2px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);

  button {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    padding: 5px 9px;
    border: 0;
    border-radius: 7px;
    background: transparent;
    color: var(--text-muted);
    font-size: 12px;
    cursor: pointer;

    &.is-active {
      background: var(--surface-solid-control);
      color: var(--text-primary);
      font-weight: 500;
      box-shadow: var(--shadow-panel);
    }
  }
}

.skill-row-table {
  :deep(.el-table__row) {
    cursor: pointer;
  }
}

.skill-row-identity {
  display: grid;
  gap: 2px;

  strong {
    color: var(--text-primary);
    font-size: 13.5px;
  }

  code {
    color: var(--text-muted);
    font-size: 11px;
  }
}

.skill-row-desc {
  color: var(--text-secondary);
  font-size: 12.5px;
}

.skill-row-scope {
  display: inline-block;
  padding: 2px 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-glass-inset);
  color: var(--text-primary);
  font-size: 11.5px;
}

.skill-row-version {
  display: inline-flex;
  align-items: baseline;
  gap: 6px;

  code {
    color: var(--text-primary);
    font-size: 12px;
    font-weight: 600;
  }

  small {
    color: var(--text-muted);
    font-size: 11px;
  }
}

@media (max-width: 760px) {
  .skill-card-grid {
    grid-template-columns: 1fr;
  }
}
</style>
