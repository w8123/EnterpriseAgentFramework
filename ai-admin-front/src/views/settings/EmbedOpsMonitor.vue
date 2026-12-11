<template>
  <LiquidGlassPage class="embed-ops-page project-workbench-page">
    <PageHeader
      variant="overview"
      presentation="plain"
      action-presentation="inline"
      domain="project"
      title="前端页面管理"
      description="管理当前项目已接入的业务页面、页面动作、嵌入授权和会话审计。"
    >
      <template #meta>
        <MetricStrip presentation="inline" source="wallpaper" :items="metricItems" aria-label="页面接入指标" />
      </template>
      <template #actions>
        <LiquidGlassButton source="wallpaper" :icon="Monitor" @click="goPageAccessCenter">页面接入中心</LiquidGlassButton>
        <LiquidGlassButton source="wallpaper" :icon="ChatDotRound" @click="goSessionAudit">嵌入式会话审计</LiquidGlassButton>
        <LiquidGlassButton source="wallpaper" :icon="Lock" @click="openCredentialDrawer">嵌入授权</LiquidGlassButton>
      </template>
    </PageHeader>

    <LiquidGlassTable
      class="embed-ops-shell workbench-list-surface"
      body-layout="cards"
      :loading="catalogLoading"
      :empty="filteredPages.length === 0"
      empty-description="暂无匹配页面"
      :show-pagination="false"
    >
      <template #toolbar>
        <LiquidGlassFilterBar
          :loading="catalogLoading"
          @query="loadCatalog"
          @reset="resetCatalogFilters"
        >
          <LiquidGlassInput
            v-model="catalogFilters.pageKey"
            clearable
            :prefix-icon="Search"
            placeholder="搜索 pageKey / 路由"
            aria-label="页面"
          />
          <LiquidGlassInput
            v-model="catalogFilters.actionKeyword"
            class="embed-ops-filter__action"
            clearable
            placeholder="动作标题 / actionKey"
            aria-label="动作"
          />
          <LiquidGlassSelect v-model="catalogFilters.status" class="embed-ops-filter__status" clearable placeholder="全部状态" dropdown-title="页面状态" aria-label="页面状态">
            <el-option label="已启用" value="ACTIVE" />
            <el-option label="已移除" value="REMOVED" />
            <el-option label="已禁用" value="DISABLED" />
          </LiquidGlassSelect>
        </LiquidGlassFilterBar>
      </template>

      <div class="project-list-card-grid">
        <article
          v-for="page in filteredPages"
          :key="page.pageKey"
          class="project-list-card"
          :class="{
            'is-active': page.pageKey === selectedPageKey && actionDrawerVisible,
            'is-unonboarded-page': isUnonboardedPage(page),
          }"
          @click="selectPage(page.pageKey)"
        >
          <div class="project-list-card__header">
            <div class="project-list-card__icon">
              <el-icon :size="20"><Monitor /></el-icon>
            </div>
            <div class="project-list-card__identity">
              <h3>{{ page.name || page.pageKey }}</h3>
              <code>{{ page.pageKey }}</code>
            </div>
            <el-tag v-if="isUnonboardedPage(page)" type="warning" effect="plain" size="small">该页面未接入</el-tag>
            <CommonStatusTag v-else :status="page.status" />
          </div>

          <p class="project-list-card__description">
            {{ page.routePattern || '未登记路由' }}
          </p>

          <div class="project-list-card__metrics">
            <span>
              <strong>{{ actionCount(page.pageKey) }}</strong>
              <small>动作</small>
            </span>
            <span>
              <strong class="embed-ops-card-time">{{ isUnonboardedPage(page) ? '仅扫描建档' : formatRelativeTime(page.lastSeenAt) }}</strong>
              <small>{{ isUnonboardedPage(page) ? '接入状态' : '最近上报' }}</small>
            </span>
          </div>

          <div class="project-list-card__footer">
            <template v-if="isUnonboardedPage(page)">
              <el-button link type="primary" size="small" @click.stop="goOnboardingForPage(page)">去工作台接入</el-button>
              <el-button link type="primary" size="small" @click.stop="goPageAccessCenterForPage(page)">页面接入中心</el-button>
            </template>
            <template v-else>
              <el-button link type="primary" size="small" @click.stop="selectPage(page.pageKey)">动作详情</el-button>
              <el-button link type="primary" size="small" @click.stop="previewPage(page)">预览</el-button>
            </template>
            <el-button
              v-if="canWriteProject"
              link
              type="danger"
              size="small"
              :loading="deletingPageId === page.id"
              @click.stop="confirmDeletePage(page)"
            >
              删除
            </el-button>
          </div>
        </article>
      </div>
    </LiquidGlassTable>

    <AppDrawer
      v-model="actionDrawerVisible"
      size="640px"
      :title="selectedPage?.name || selectedPage?.pageKey || '页面动作'"
      destroy-on-close
    >
      <div v-if="selectedPage" class="drawer-page-summary">
        <div>
          <span>页面标识</span>
          <strong>{{ selectedPage.pageKey }}</strong>
        </div>
        <div>
          <span>路由</span>
          <strong>{{ selectedPage.routePattern || '-' }}</strong>
        </div>
        <div>
          <span>最近上报</span>
          <strong>{{ formatRelativeTime(selectedPage.lastSeenAt) }}</strong>
        </div>
        <div>
          <span>状态</span>
          <strong>
            <CommonStatusTag :status="selectedPage.status" />
          </strong>
        </div>
      </div>
      <div class="drawer-section-title">
        <span>页面动作</span>
        <el-tag effect="plain">{{ selectedPageActions.length }} 个动作</el-tag>
      </div>
      <el-table v-if="selectedPageActions.length" :data="selectedPageActions" size="small" class="drawer-action-table">
        <el-table-column prop="title" label="动作标题" width="120" show-overflow-tooltip>
          <template #default="{ row }">{{ row.title || '-' }}</template>
        </el-table-column>
        <el-table-column prop="actionKey" label="actionKey" min-width="150" show-overflow-tooltip />
        <el-table-column prop="status" label="状态" width="96">
          <template #default="{ row }">
            <CommonStatusTag :status="row.status" />
          </template>
        </el-table-column>
        <el-table-column label="允许智能体" min-width="130" show-overflow-tooltip>
          <template #default="{ row }">{{ formatJsonArray(row.allowedAgentIdsJson) || '-' }}</template>
        </el-table-column>
        <el-table-column label="确认方式" width="100">
          <template #default="{ row }">{{ row.confirmRequired ? '二次确认' : '免确认' }}</template>
        </el-table-column>
        <el-table-column label="最近上报" width="120">
          <template #default="{ row }">{{ formatRelativeTime(row.lastSeenAt) }}</template>
        </el-table-column>
        <el-table-column prop="description" label="描述" min-width="170" show-overflow-tooltip />
        <el-table-column label="引用" width="96" fixed="right" align="center">
          <template #default="{ row }">
            <el-button link type="primary" @click="openActionReferences(row)">Workflow</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-else description="当前页面暂无匹配动作" :image-size="88" />
    </AppDrawer>

    <AppDialog
      v-model="referenceDialogVisible"
      title="页面动作 Workflow 引用"
      width="980px"
      destroy-on-close
    >
      <div class="reference-head">
        <span>
          <b>{{ referenceAction?.title || referenceAction?.actionKey || '-' }}</b>
          <small>{{ referenceAction?.pageKey || '-' }} / {{ referenceAction?.actionKey || '-' }}</small>
        </span>
        <el-button size="small" :loading="referenceLoading" @click="reloadActionReferences">刷新</el-button>
      </div>
      <el-table
        v-loading="referenceLoading"
        :data="actionReferences"
        row-key="referenceKey"
        size="small"
      >
        <el-table-column label="Workflow" min-width="210" show-overflow-tooltip>
          <template #default="{ row }">
            <strong>{{ row.workflowName || row.workflowKeySlug || row.workflowId || '-' }}</strong>
            <div class="reference-sub">{{ row.workflowKeySlug || row.workflowId || '-' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="来源 Agent" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <span>{{ row.agentName || row.agentKeySlug || row.agentId || '-' }}</span>
            <div class="reference-sub">{{ row.agentKeySlug || row.agentId || '-' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="节点" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <span>{{ row.nodeName || row.nodeId || '-' }}</span>
            <div class="reference-sub">{{ row.nodeId || '-' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="版本/来源" width="150">
          <template #default="{ row }">
            <span>{{ row.workflowVersion || '-' }}</span>
            <div class="reference-sub">{{ row.graphSource || '-' }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="workflowStatus" label="状态" width="100">
          <template #default="{ row }">
            <CommonStatusTag :status="row.workflowStatus || '-'" />
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-if="!referenceLoading && !actionReferences.length" description="暂无 Workflow 引用" :image-size="88" />
    </AppDialog>

    <AppDrawer
      v-model="credentialDrawerVisible"
      title="嵌入授权策略"
      size="920px"
      destroy-on-close
    >
      <div class="drawer-section-title">
        <span>授权策略</span>
        <el-button size="small" :loading="credentialLoading" @click="loadCredentialPolicies">刷新</el-button>
      </div>
      <el-table
        v-loading="credentialLoading"
        :data="credentialPolicies"
        row-key="id"
        size="small"
      >
        <el-table-column prop="appKey" label="接入密钥" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <el-button v-if="canManageEmbed" link type="primary" @click="editCredentialPolicy(row)">{{ row.appKey }}</el-button>
            <span v-else>{{ row.appKey }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="allowedOriginsJson" label="允许来源" min-width="260" show-overflow-tooltip>
          <template #default="{ row }">{{ formatOriginPolicy(row.allowedOriginsJson) }}</template>
        </el-table-column>
        <el-table-column prop="allowedAgentIdsJson" label="允许智能体" min-width="180" show-overflow-tooltip />
        <el-table-column prop="tokenTtlSeconds" label="令牌 TTL" width="90" />
        <el-table-column prop="status" label="状态" width="100">
          <template #default="{ row }">
            <CommonStatusTag :status="row.status" />
          </template>
        </el-table-column>
        <el-table-column v-if="canManageEmbed" label="操作" width="96" fixed="right" align="center">
          <template #default="{ row }">
            <el-button link type="primary" @click="editCredentialPolicy(row)">编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
    </AppDrawer>

    <AppDialog
      v-model="credentialDialogVisible"
      title="编辑嵌入授权策略"
      width="720px"
      destroy-on-close
    >
      <el-form label-width="110px">
        <el-form-item label="接入密钥">
          <el-input :model-value="editingCredentialKey" disabled />
        </el-form-item>
        <el-form-item label="允许来源">
          <el-input v-model="credentialOriginsText" type="textarea" :rows="2" placeholder="留空时仅允许 localhost / 127.0.0.1 / ::1；生产环境请填写 https://app.example.com" />
        </el-form-item>
        <el-form-item label="允许智能体">
          <el-input v-model="credentialAgentsText" placeholder="agent-a,agent-b" />
        </el-form-item>
        <el-form-item label="令牌 TTL">
          <el-input-number v-model="credentialTtlSeconds" :min="60" :max="3600" />
        </el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="credentialDialogVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="credentialSaving" @click="saveCredentialPolicy">保存策略</LiquidGlassButton>
      </template>
    </AppDialog>
  </LiquidGlassPage>
</template>

<script setup lang="ts">
import AppDialog from '@/components/common/AppDialog.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import MetricStrip from '@/components/common/MetricStrip.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import {
  LiquidGlassButton,
  LiquidGlassFilterBar,
  LiquidGlassInput,
  LiquidGlassPage,
  LiquidGlassSelect,
  LiquidGlassTable,
} from '@/components/common/liquid-glass'
import type { MetricStripItem } from '@/components/common/glassWorkbench'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ChatDotRound, Lock, Monitor, Search } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import CommonStatusTag from '@/components/CommonStatusTag.vue'
import { formatRelativeTime } from '@/utils/relativeTime'
import {
  deletePageRegistry,
  listEmbedCredentialPolicies,
  listPageActionReferences,
  listPageActionCatalog,
  listPageRegistry,
  updateEmbedCredentialPolicy,
  type EmbedCredentialPolicyView,
  type PageActionReferenceView,
  type PageActionRegistryView,
  type PageRegistryView,
} from '@/api/embedOps'
import { usePlatformCan } from '@/auth/usePlatformCan'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_EMBED_MANAGE, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import { platformSessionUser } from '@/auth/platformSession'

const route = useRoute()
const router = useRouter()
const catalogLoading = ref(false)
const credentialLoading = ref(false)
const credentialSaving = ref(false)
const referenceLoading = ref(false)
const deletingPageId = ref<number | null>(null)
const pageRegistry = ref<PageRegistryView[]>([])
const pageActionCatalog = ref<PageActionRegistryView[]>([])
const actionReferences = ref<PageActionReferenceView[]>([])
const selectedPageKey = ref('')
const actionDrawerVisible = ref(false)
const referenceDialogVisible = ref(false)
const referenceAction = ref<PageActionRegistryView | null>(null)
const credentialPolicies = ref<EmbedCredentialPolicyView[]>([])
const credentialDrawerVisible = ref(false)
const credentialDialogVisible = ref(false)
const currentProjectCode = computed(() => String(route.params.projectCode || route.query.projectCode || ''))
const { can } = usePlatformCan()
const canManageEmbed = computed(() => can(PLATFORM_PERMISSION_EMBED_MANAGE))
const canWriteProject = computed(() => hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_WRITE, 'PROJECT', null, currentProjectCode.value,
))
const editingCredentialId = ref<number | null>(null)
const editingCredentialKey = ref('')
const credentialOriginsText = ref('')
const credentialAgentsText = ref('')
const credentialTtlSeconds = ref(600)
const catalogFilters = reactive({
  pageKey: String(route.query.pageKey || ''),
  actionKeyword: '',
  status: '',
})

const filteredActions = computed(() => {
  const keyword = catalogFilters.actionKeyword.trim().toLowerCase()
  const status = catalogFilters.status
  return pageActionCatalog.value.filter((action) => {
    const matchedKeyword = !keyword || [
      action.actionKey,
      action.title,
      action.description,
      action.allowedAgentIdsJson,
    ].some((value) => String(value || '').toLowerCase().includes(keyword))
    const matchedStatus = !status || action.status === status
    return matchedKeyword && matchedStatus
  })
})

const filteredPages = computed(() => {
  const keyword = catalogFilters.pageKey.trim().toLowerCase()
  const shouldMatchAction = Boolean(catalogFilters.actionKeyword.trim() || catalogFilters.status)
  return pageRegistry.value.filter((page) => {
    const matchedPage = !keyword || [
      page.pageKey,
      page.name,
      page.routePattern,
      page.currentPageInstanceId,
    ].some((value) => String(value || '').toLowerCase().includes(keyword))
    const matchedAction = !shouldMatchAction || filteredActions.value.some((action) => action.pageKey === page.pageKey)
    return matchedPage && matchedAction
  })
})

const selectedPage = computed(() => {
  return filteredPages.value.find((page) => page.pageKey === selectedPageKey.value) || null
})

const selectedPageActions = computed(() => {
  if (!selectedPage.value) return []
  return filteredActions.value.filter((action) => action.pageKey === selectedPage.value?.pageKey)
})

const activeActionCount = computed(() => {
  return pageActionCatalog.value.filter((action) => action.status === 'ACTIVE').length
})

function parsePageMeta(page: PageRegistryView): Record<string, unknown> {
  if (!page.metadataJson) return {}
  try {
    const parsed = JSON.parse(page.metadataJson)
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, unknown>) : {}
  } catch {
    return {}
  }
}

function isUnonboardedPage(page: PageRegistryView): boolean {
  const meta = parsePageMeta(page)
  if (meta.onboarded === false) return true
  return meta.sourceType === 'AI_SCAN' && actionCount(page.pageKey) === 0
}

const onboardedPageCount = computed(() => {
  return pageRegistry.value.filter((page) => !isUnonboardedPage(page)).length
})

const unonboardedPageCount = computed(() => {
  return pageRegistry.value.filter((page) => isUnonboardedPage(page)).length
})

const lastSeenAt = computed(() => {
  const values = [
    ...pageRegistry.value.map((page) => page.lastSeenAt),
    ...pageActionCatalog.value.map((action) => action.lastSeenAt),
  ].filter(Boolean) as string[]
  if (!values.length) return '-'
  values.sort()
  return values[values.length - 1] || '-'
})

const metricItems = computed<MetricStripItem[]>(() => [
  {
    key: 'pages',
    label: '已接入页面',
    value: onboardedPageCount.value,
    iconKey: 'agent-page',
    tone: 'brand',
  },
  ...(unonboardedPageCount.value > 0
    ? [{
        key: 'unonboarded-pages',
        label: '未接入（仅扫描）',
        value: unonboardedPageCount.value,
        iconKey: 'agent-page' as const,
        tone: 'warning' as const,
      }]
    : []),
  {
    key: 'actions',
    label: '页面动作',
    value: pageActionCatalog.value.length,
    iconKey: 'ai-semantic',
    tone: 'info',
  },
  {
    key: 'active-actions',
    label: '已启用动作',
    value: activeActionCount.value,
    iconKey: 'agent-ready',
    tone: 'success',
  },
  {
    key: 'last-seen',
    label: '最近上报',
    value: formatRelativeTime(lastSeenAt.value === '-' ? null : lastSeenAt.value),
    iconKey: 'sdk',
    tone: 'warning',
  },
])

watch(filteredPages, (pages) => {
  if (!pages.length || !pages.some((page) => page.pageKey === selectedPageKey.value)) {
    selectedPageKey.value = ''
    actionDrawerVisible.value = false
  }
})

async function loadCatalog() {
  catalogLoading.value = true
  try {
    const params = Object.fromEntries(Object.entries({
      projectCode: currentProjectCode.value,
      pageKey: catalogFilters.pageKey,
    }).filter(([, value]) => value))
    const [pages, actions] = await Promise.all([
      listPageRegistry(params),
      listPageActionCatalog(params),
    ])
    pageRegistry.value = pages.data || []
    pageActionCatalog.value = actions.data || []
  } finally {
    catalogLoading.value = false
  }
}

function resetCatalogFilters() {
  catalogFilters.pageKey = ''
  catalogFilters.actionKeyword = ''
  catalogFilters.status = ''
  void loadCatalog()
}

async function loadCredentialPolicies() {
  credentialLoading.value = true
  try {
    const params = currentProjectCode.value ? { projectCode: currentProjectCode.value } : {}
    const { data } = await listEmbedCredentialPolicies(params)
    credentialPolicies.value = data || []
  } finally {
    credentialLoading.value = false
  }
}

async function openCredentialDrawer() {
  credentialDrawerVisible.value = true
  await loadCredentialPolicies()
}

function editCredentialPolicy(row: EmbedCredentialPolicyView) {
  editingCredentialId.value = row.id
  editingCredentialKey.value = row.appKey
  credentialTtlSeconds.value = row.tokenTtlSeconds || 600
  credentialOriginsText.value = parseJsonArray(row.allowedOriginsJson).join(',')
  credentialAgentsText.value = parseJsonArray(row.allowedAgentIdsJson).join(',')
  credentialDialogVisible.value = true
}

async function saveCredentialPolicy() {
  if (!editingCredentialId.value) return
  credentialSaving.value = true
  try {
    await updateEmbedCredentialPolicy(editingCredentialId.value, {
      allowedOrigins: splitCsv(credentialOriginsText.value),
      allowedAgentIds: splitCsv(credentialAgentsText.value),
      tokenTtlSeconds: credentialTtlSeconds.value,
      status: 'ACTIVE',
    })
    await loadCredentialPolicies()
    credentialDialogVisible.value = false
  } finally {
    credentialSaving.value = false
  }
}

async function openActionReferences(row: PageActionRegistryView) {
  referenceAction.value = row
  referenceDialogVisible.value = true
  await reloadActionReferences()
}

async function reloadActionReferences() {
  if (!referenceAction.value?.id) return
  referenceLoading.value = true
  try {
    const { data } = await listPageActionReferences(referenceAction.value.id)
    actionReferences.value = (data || []).map((item, index) => ({
      ...item,
      referenceKey: `${item.workflowId || 'workflow'}-${item.workflowVersionId || 'version'}-${item.nodeId || index}`,
    })) as PageActionReferenceView[]
  } catch (error) {
    actionReferences.value = []
    ElMessage.error(error instanceof Error ? error.message : '加载 Workflow 引用失败')
  } finally {
    referenceLoading.value = false
  }
}

function goSessionAudit() {
  router.push({
    name: 'EmbedSessionAudit',
    params: { projectCode: currentProjectCode.value },
  })
}

function goPageAccessCenter() {
  if (!currentProjectCode.value) return
  router.push({
    name: 'PageAssistantWizard',
    params: { projectCode: currentProjectCode.value },
  })
}

function goPageAccessCenterForPage(page: PageRegistryView) {
  if (!currentProjectCode.value) return
  router.push({
    name: 'PageAssistantWizard',
    params: { projectCode: currentProjectCode.value },
    query: page.id ? { pageId: String(page.id) } : undefined,
  })
}

function goOnboardingForPage(page: PageRegistryView) {
  if (!currentProjectCode.value) return
  const meta = parsePageMeta(page)
  const moduleKey = typeof meta.moduleKey === 'string' && meta.moduleKey.trim() ? meta.moduleKey.trim() : undefined
  router.push({
    name: 'SdkAccessWizard',
    params: { projectCode: currentProjectCode.value },
    query: moduleKey ? { expandModule: moduleKey } : undefined,
  })
}

function selectPage(pageKey: string) {
  selectedPageKey.value = pageKey
  actionDrawerVisible.value = true
}

function previewPage(page: PageRegistryView) {
  const routePath = page.routePattern || ''
  const origin = page.origin || ''
  const url = origin ? `${origin.replace(/\/$/, '')}${routePath.startsWith('/') ? routePath : `/${routePath}`}` : routePath
  if (url) {
    window.open(url, '_blank', 'noopener,noreferrer')
  }
}

async function confirmDeletePage(page: PageRegistryView) {
  const pageLabel = page.name || page.pageKey
  try {
    await ElMessageBox.confirm(
      `确认删除页面「${pageLabel}」吗？将同时删除该页面的动作目录、嵌入式会话绑定及页面助手接入进度，此操作不可恢复。`,
      '删除确认',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  deletingPageId.value = page.id
  try {
    await deletePageRegistry(page.id)
    if (selectedPageKey.value === page.pageKey) {
      selectedPageKey.value = ''
      actionDrawerVisible.value = false
    }
    ElMessage.success('页面及关联数据已删除')
    await loadCatalog()
  } finally {
    deletingPageId.value = null
  }
}

function actionCount(pageKey: string): number {
  return filteredActions.value.filter((action) => action.pageKey === pageKey).length
}

function splitCsv(value: string): string[] {
  return value.split(',').map((item) => item.trim()).filter(Boolean)
}

function parseJsonArray(value?: string): string[] {
  if (!value) return []
  try {
    const parsed = JSON.parse(value)
    return Array.isArray(parsed) ? parsed.map((item) => String(item)) : []
  } catch {
    return []
  }
}

function formatJsonArray(value?: string): string {
  return parseJsonArray(value).join(', ')
}

function formatOriginPolicy(value?: string): string {
  const origins = parseJsonArray(value)
  return origins.length ? origins.join(', ') : '开发默认：localhost / 127.0.0.1 / ::1'
}

onMounted(loadCatalog)
</script>

<style scoped lang="scss">
.embed-ops-shell {
  min-height: 0;
}

.embed-ops-shell :deep(.filter-bar__fields > .liquid-glass-control.embed-ops-filter__status) {
  flex: 1 1 140px;
  max-width: 180px;
}

// 页面卡片放在磨砂列表面板里：用内嵌玻璃面代替原来的实色卡，避免深色壁纸上出现白块。
.embed-ops-shell :deep(.project-list-card) {
  min-height: 0;
  border-color: var(--border-glass-edge);
  background: var(--surface-glass-inset);
  box-shadow: var(--glass-rim-double);
}

.embed-ops-shell :deep(.project-list-card.is-active) {
  border-color: var(--border-focus);
  box-shadow: var(--glass-rim-double), inset 3px 0 0 var(--brand-on-surface);
}

.embed-ops-shell :deep(.project-list-card.is-unonboarded-page) {
  border-style: dashed;
  border-color: color-mix(in srgb, var(--status-warning) 35%, var(--border-glass-edge));
  background: color-mix(in srgb, var(--surface-glass-inset) 88%, var(--status-warning) 4%);
}

.embed-ops-card-time {
  font-size: 13px !important;
  font-weight: 650 !important;
  letter-spacing: -0.01em;
}

.drawer-page-summary {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 18px;
  padding: 14px;
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-lg);
  background: var(--surface-glass-inset);
}

.drawer-page-summary > div {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.drawer-page-summary span,
.drawer-section-title span {
  color: var(--text-muted);
  font-size: 12px;
}

.drawer-page-summary strong {
  overflow: hidden;
  color: var(--text-primary);
  font-size: 14px;
  font-weight: 650;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.drawer-section-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
}

.drawer-section-title span {
  color: var(--text-primary);
  font-size: 14px;
  font-weight: 700;
}

.drawer-action-table {
  border: 1px solid var(--border-subtle);
  border-radius: 10px;
  overflow: hidden;
}

.reference-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
  padding: 12px 14px;
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-lg);
  background: var(--surface-glass-inset);
}

.reference-head span {
  min-width: 0;
  display: grid;
  gap: 4px;
}

.reference-head b {
  overflow: hidden;
  color: var(--text-primary);
  font-size: 14px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.reference-head small,
.reference-sub {
  overflow: hidden;
  color: var(--text-muted);
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

@media (max-width: 980px) {
  .drawer-page-summary {
    grid-template-columns: 1fr;
  }
}
</style>
