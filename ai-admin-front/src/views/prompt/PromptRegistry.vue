<template>
  <LiquidGlassPage class="prompt-registry" density="compact">
    <CollapsibleHeaderRegion :collapsed="isHeaderCollapsed">
      <PageHeader
        title="提示词库"
        :description="headerDescription"
        domain="agent"
        variant="overview"
        height-preset="compact"
        presentation="plain"
        action-presentation="inline"
        :collapsed="isHeaderCollapsed"
      >
        <template #actions>
          <LiquidGlassButton
            source="wallpaper"
            :icon="Refresh"
            :loading="loading"
            :disabled="!scopeReady"
            @click="loadTemplates()"
          >
            刷新
          </LiquidGlassButton>
          <LiquidGlassButton
            v-if="canWritePrompts"
            source="wallpaper"
            type="primary"
            :icon="Plus"
            :disabled="!scopeReady"
            @click="openCreateDialog"
          >
            新建提示词
          </LiquidGlassButton>
        </template>
      </PageHeader>
    </CollapsibleHeaderRegion>

    <section
      v-if="pageProjectScope?.isActive?.value && !pageProjectScope.canLoadData.value"
      class="prompt-scope-panel glass-surface-panel glass-workspace-adaptive"
      aria-label="提示词库项目范围"
    >
      <ProjectScopeState
        all-label="独立授权"
        quick-pick
        :title="pageProjectScope.status.value === 'pending' ? '正在确认项目范围' : '请选择业务系统项目'"
        :message="pageProjectScope.feedbackMessage.value || '提示词模板按项目隔离，请先选择一个已授权项目'"
        :status="pageProjectScope.status.value"
        :can-retry="pageProjectScope.recoveryAction.value === 'retry-catalog' || pageProjectScope.recoveryAction.value === 'retry-normalization'"
        :retrying="pageProjectScope.isCatalogLoading.value"
        :retry-label="pageProjectScope.recoveryLabel.value || '重试'"
        @retry="pageProjectScope.retryScope()"
      />
    </section>

    <LiquidGlassTable
      v-else
      body-layout="table"
      presentation="collection"
      pagination-label="提示词模板分页"
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      class="prompt-catalog-shell workbench-list-surface"
      density="compact"
      :loading="loading"
      :empty="Boolean(loadError) || !scopeReady || filteredTemplates.length === 0"
      :empty-description="tableEmptyDescription"
      :total="loadError || !scopeReady ? 0 : filteredTemplates.length"
      :page-sizes="[10, 20, 50]"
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
            all-label="独立授权"
            placeholder="请选择项目"
            class="prompt-filter-control is-project-scope"
          />
          <LiquidGlassInput
            v-model="keyword"
            clearable
            class="prompt-filter-control is-keyword"
            placeholder="搜索 promptKey、名称或说明"
            :prefix-icon="Search"
            @clear="handleQuery"
          />
          <LiquidGlassSelect
            v-model="labelFilter"
            clearable
            class="prompt-filter-control is-label"
            placeholder="全部环境标签"
            @change="handleQuery"
          >
            <el-option label="已绑定 production" value="production" />
            <el-option label="已绑定 staging" value="staging" />
            <el-option label="已绑定 canary" value="canary" />
            <el-option label="未分配环境标签" value="__unlabeled__" />
          </LiquidGlassSelect>

          <template #actions>
            <el-button
              v-if="hasActiveFilters"
              text
              native-type="button"
              @click="resetFilters"
            >
              清空筛选
            </el-button>
          </template>
        </LiquidGlassFilterBar>
      </template>

      <el-table
        v-if="!loadError && scopeReady"
        :data="pagedTemplates"
        :row-key="independentMode ? 'templateId' : 'promptKey'"
        class="prompt-row-table"
        @row-click="openDetail"
      >
        <el-table-column label="模板名称 / 标识" min-width="240">
          <template #default="{ row }">
            <div class="prompt-identity">
              <strong>{{ row.name || row.promptKey }}</strong>
              <code>{{ row.promptKey }}{{ independentMode ? ' #' + row.templateId : '' }}</code>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="说明" min-width="240">
          <template #default="{ row }">
            <span class="prompt-desc">{{ row.description || '—' }}</span>
          </template>
        </el-table-column>

        <el-table-column label="最新版本" width="110">
          <template #default="{ row }">
            <code class="version-pill">v{{ row.latestVersion }}</code>
          </template>
        </el-table-column>

        <el-table-column label="环境标签指针" min-width="220">
          <template #default="{ row }">
            <div class="label-tags">
              <el-tag
                v-for="(ver, label) in row.labels || {}"
                :key="label"
                :type="promptLabelTagType(String(label))"
                size="small"
                effect="plain"
              >
                {{ label }}: v{{ ver }}
              </el-tag>
              <span v-if="!row.labels || !Object.keys(row.labels).length" class="muted-cell">未绑定标签</span>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="最近更新" width="190">
          <template #default="{ row }">
            <div class="updated-meta">
              <span>{{ formatDateTime(row.updatedAt) }}</span>
              <small>{{ row.updatedBy || 'system' }}</small>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="操作" :width="independentMode ? 230 : 150" fixed="right">
          <template #default="{ row }">
            <ResourceAccessButton v-if="independentMode && row.resourceActions?.includes('MANAGE')" resource-type="PROMPT" :id="row.templateId" :name="row.name" />
            <el-button link type="primary" @click.stop="openDetail(row)">
              版本与渲染
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <template #empty>
        <LiquidGlassEmptyState
          v-if="loadError"
          :title="loadErrorForbidden ? '无权查看当前项目的提示词模板' : '提示词模板加载失败'"
          :description="loadError"
        >
          <LiquidGlassButton type="primary" :loading="loading" @click="loadTemplates()">重试</LiquidGlassButton>
        </LiquidGlassEmptyState>
        <template v-else-if="!scopeReady">
          <ProjectScopeState
            v-if="pageProjectScope?.isActive?.value"
            all-label="独立授权"
            quick-pick
            status="blocked"
            title="请先选择业务系统项目"
            message="选定项目后，可以查看提示词，有编辑权限时还可以新建。"
          />
          <LiquidGlassEmptyState
            v-else
            title="请先选择业务系统项目"
            description="提示词模板按项目隔离管理，请先选择一个业务系统项目后再查看或新建。"
          />
        </template>
        <LiquidGlassEmptyState
          v-else-if="templates.length === 0"
          title="当前项目暂无提示词模板"
          :description="canWritePrompts
            ? '试试把「每条结论附上合同条款编号」保存为审核规则，再到助手或流程中引用。'
            : '当前项目尚未创建提示词模板，当前账号仅有查看权限，请联系项目编辑人员创建。'"
        >
          <LiquidGlassButton
            v-if="canWritePrompts"
            type="primary"
            :icon="Plus"
            @click="openCreateDialog"
          >
            新建提示词
          </LiquidGlassButton>
        </LiquidGlassEmptyState>
        <LiquidGlassEmptyState
          v-else
          title="没有匹配的提示词模板"
          description="尝试调整搜索关键词或环境标签筛选条件。"
        >
          <LiquidGlassButton v-if="hasActiveFilters" @click="resetFilters">清空筛选</LiquidGlassButton>
        </LiquidGlassEmptyState>
      </template>
    </LiquidGlassTable>

    <PromptPublishDialog
      v-if="scopeReady"
      v-model="publishVisible"
      :project-code="activeProjectCode"
      :project-id="activeProjectId"
      :seed-version="forkSeedVersion"
      :independent="independentMode"
      :template-id="forkSeedVersion ? activeTemplate?.templateId : undefined"
      @published="handleVersionPublished"
    />

    <PromptDetailDrawer
      v-if="scopeReady"
      ref="detailDrawerRef"
      v-model="detailVisible"
      :project-code="activeProjectCode"
      :template-summary="activeTemplate"
      :key="independentMode ? activeTemplate?.templateId : activeProjectCode"
      :can-write="independentMode ? !!activeTemplate?.resourceActions?.includes('WRITE') && activeTemplate.resourceActions.includes('PUBLISH') : canWritePrompts"
      :can-publish="independentMode ? !!activeTemplate?.resourceActions?.includes('PUBLISH') : canWritePrompts"
      @updated="loadTemplates()"
      @fork-version="openForkDialog"
    />
  </LiquidGlassPage>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Plus, Refresh, Search } from '@element-plus/icons-vue'
import CollapsibleHeaderRegion from '@/components/common/CollapsibleHeaderRegion.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import PageProjectScopeSelect from '@/components/common/PageProjectScopeSelect.vue'
import ProjectScopeState from '@/components/common/ProjectScopeState.vue'
import {
  LiquidGlassButton,
  LiquidGlassEmptyState,
  LiquidGlassFilterBar,
  LiquidGlassInput,
  LiquidGlassPage,
  LiquidGlassSelect,
  LiquidGlassTable,
} from '@/components/common/liquid-glass'
import { platformSessionUser } from '@/auth/platformSession'
import {
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_AGENT_WRITE,
  PLATFORM_PERMISSION_WORKFLOW_WRITE,
  PLATFORM_PERMISSION_WRITE,
} from '@/auth/platformAccess'
import { useCollapsiblePageHeader } from '@/composables/useCollapsiblePageHeader'
import { usePageProjectScope } from '@/composables/usePageProjectScope'
import { listPromptTemplates, listIndependentPromptTemplates } from '@/api/prompt'
import ResourceAccessButton from '@/components/common/ResourceAccessButton.vue'
import { canCreateIndependent } from '@/auth/independentResources'
import type { PromptTemplateSummary, PromptVersionView } from '@/types/prompt'
import { formatDateTime } from '@/utils/dateTime'
import { promptLabelTagType } from './promptRegistryHelpers'
import PromptDetailDrawer from './components/PromptDetailDrawer.vue'
import PromptPublishDialog from './components/PromptPublishDialog.vue'

const pageProjectScope = usePageProjectScope()
const { collapsed: isHeaderCollapsed } = useCollapsiblePageHeader({ rootSelector: '.prompt-registry' })

const loading = ref(false)
const loadError = ref<string | null>(null)
const loadErrorForbidden = ref(false)
const templates = ref<PromptTemplateSummary[]>([])
const keyword = ref('')
const labelFilter = ref('')
const currentPage = ref(1)
const pageSize = ref(10)

const publishVisible = ref(false)
const forkSeedVersion = ref<PromptVersionView | null>(null)
const detailVisible = ref(false)
const activeTemplate = ref<PromptTemplateSummary | null>(null)
const detailDrawerRef = ref<InstanceType<typeof PromptDetailDrawer> | null>(null)

const activeProjectCode = computed(() => pageProjectScope?.requestParams.value?.projectCode || '')
const activeProjectId = computed(() => pageProjectScope?.requestParams.value?.projectId ?? null)

const independentMode = computed(() => !activeProjectCode.value && !!pageProjectScope?.canLoadData?.value
  && pageProjectScope.resolution?.value?.kind === 'all')
const scopeReady = computed(() => !!activeProjectCode.value || independentMode.value)

const headerDescription = computed(() => independentMode.value
  ? '独立提示词按模板 ID 复用。将使用权授予指定智能体或工作流后，可在编辑器中引用。'
  :
  activeProjectCode.value
    ? '在 Agent 的「工作要求」或 Workflow 的大模型节点中点击「引用提示词」，选择固定版本或跟随生产版。'
    : '把常用的回答规范、审核规则保存为模板，供同一项目的 Agent、Workflow 和业务代码复用。',
)

const canWritePrompts = computed(() => {
  const proj = activeProjectCode.value
  if (!proj) return independentMode.value && [PLATFORM_PERMISSION_WORKFLOW_WRITE, PLATFORM_PERMISSION_AGENT_WRITE, PLATFORM_PERMISSION_WRITE]
    .some(perm => canCreateIndependent(platformSessionUser.value, perm))
  const grants = platformSessionUser.value?.permissionGrants
  return [
    PLATFORM_PERMISSION_WORKFLOW_WRITE,
    PLATFORM_PERMISSION_AGENT_WRITE,
    PLATFORM_PERMISSION_WRITE,
  ].some((perm) => hasPlatformResourcePermission(grants, perm, 'PROJECT', null, proj))
})

const tableEmptyDescription = computed(() => {
  if (independentMode.value) return '暂无可查看的独立提示词。'
  if (!activeProjectCode.value) {
    return '提示词模板按项目隔离管理，请先选择一个业务系统项目后再查看或新建。'
  }
  return canWritePrompts.value
    ? '当前项目暂无提示词模板，可新建第一个不可变版本。'
    : '当前项目暂无提示词模板。'
})

const hasActiveFilters = computed(() => Boolean(keyword.value.trim() || labelFilter.value))

const filteredTemplates = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return templates.value.filter((item) => {
    if (labelFilter.value === '__unlabeled__') {
      if (item.labels && Object.keys(item.labels).length > 0) return false
    } else if (labelFilter.value) {
      if (!item.labels || !(labelFilter.value in item.labels)) return false
    }
    if (!kw) return true
    return [item.promptKey, item.name, item.description]
      .some((text) => String(text || '').toLowerCase().includes(kw))
  })
})

const pagedTemplates = computed(() => {
  const start = (currentPage.value - 1) * pageSize.value
  return filteredTemplates.value.slice(start, start + pageSize.value)
})

let requestSeq = 0

function isForbiddenError(err: unknown): boolean {
  const candidate = err as { status?: unknown; code?: unknown; response?: { status?: unknown } } | null | undefined
  return Number(candidate?.status) === 403 || Number(candidate?.code) === 403 || Number(candidate?.response?.status) === 403
}

async function loadTemplates() {
  const proj = activeProjectCode.value
  if (!scopeReady.value) {
    requestSeq += 1
    loading.value = false
    loadError.value = null
    loadErrorForbidden.value = false
    return
  }
  const seq = ++requestSeq
  loadError.value = null
  loadErrorForbidden.value = false
  loading.value = true
  try {
    const res = independentMode.value ? await listIndependentPromptTemplates() : await listPromptTemplates(proj)
    if (seq !== requestSeq || activeProjectCode.value !== proj) return
    const rows = res.data
    templates.value = Array.isArray(rows) ? rows.filter(row => !independentMode.value ||
      (!row.projectCode && Number.isSafeInteger(row.templateId) && Number(row.templateId) > 0)) : []
    if (activeTemplate.value) {
      activeTemplate.value = templates.value.find((t) => independentMode.value
        ? t.templateId === activeTemplate.value?.templateId : t.promptKey === activeTemplate.value?.promptKey) || null
    }
  } catch (err) {
    if (seq !== requestSeq) return
    templates.value = []
    loadErrorForbidden.value = isForbiddenError(err)
    loadError.value = loadErrorForbidden.value
      ? independentMode.value ? '当前账号无权读取独立提示词，请联系模板负责人。' : '当前账号无权读取该项目的提示词模板，请切换项目范围或联系项目管理员。'
      : (err instanceof Error && err.message.trim()
          ? `提示词模板列表加载失败：${err.message.trim()}`
          : '提示词模板列表加载失败，请稍后重试。')
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

function handleQuery() {
  currentPage.value = 1
}

function resetFilters() {
  keyword.value = ''
  labelFilter.value = ''
  currentPage.value = 1
}

function openCreateDialog() {
  forkSeedVersion.value = null
  publishVisible.value = true
}

function openForkDialog(seed: PromptVersionView) {
  forkSeedVersion.value = seed
  publishVisible.value = true
}

function openDetail(row: PromptTemplateSummary) {
  activeTemplate.value = row
  detailVisible.value = true
}

async function handleVersionPublished() {
  await loadTemplates()
  if (detailVisible.value) {
    await detailDrawerRef.value?.reload()
  }
}

watch(
  [activeProjectCode, independentMode],
  () => {
    currentPage.value = 1
    detailVisible.value = false
    publishVisible.value = false
    templates.value = []
    activeTemplate.value = null
    void loadTemplates()
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  requestSeq += 1
})
</script>

<style scoped lang="scss">
.prompt-registry {
  min-width: 0;
}

.prompt-filter-control.is-keyword {
  min-width: 220px;
}

.prompt-filter-control.is-label {
  width: 170px;
}

.prompt-row-table {
  :deep(.el-table__row) {
    cursor: pointer;
  }
}

.prompt-identity {
  display: grid;
  gap: 2px;

  strong {
    color: var(--text-primary);
    font-size: 13.5px;
  }

  code {
    color: var(--text-muted);
    font-size: 11.5px;
  }
}

.prompt-desc {
  color: var(--text-secondary);
  font-size: 12.5px;
}

.version-pill {
  display: inline-block;
  padding: 2px 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-glass-inset);
  color: var(--text-primary);
  font-size: 12px;
  font-weight: 600;
}

.label-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.muted-cell {
  font-size: 12px;
  color: var(--text-muted);
}

.updated-meta {
  display: grid;
  gap: 2px;
  font-size: 12px;
  color: var(--text-secondary);

  small {
    font-size: 11px;
    color: var(--text-muted);
  }
}
</style>
