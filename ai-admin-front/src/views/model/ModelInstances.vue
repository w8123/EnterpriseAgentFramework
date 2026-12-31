<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  ArrowDown, Close, Filter, Grid, List, Plus, Refresh, Search,
} from '@element-plus/icons-vue'
import CollapsibleHeaderRegion from '@/components/common/CollapsibleHeaderRegion.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import AiHandoffDialog from '@/components/ai-access/AiHandoffDialog.vue'
import {
  LiquidGlassButton,
  LiquidGlassDropdown,
  LiquidGlassEmptyState,
  LiquidGlassFilterBar,
  LiquidGlassInput,
  LiquidGlassNav,
  LiquidGlassPage,
  LiquidGlassSelect,
  LiquidGlassTable,
} from '@/components/common/liquid-glass'
import {
  getModelInstances,
  registerModelAccess,
  testModelInstance,
  updateModelInstance,
} from '@/api/model'
import type { ModelInstance, ModelType } from '@/types/model'
import { useCollapsiblePageHeader } from '@/composables/useCollapsiblePageHeader'
import { isSupportedModelType } from '@/utils/modelSelection'
import ModelCapabilityDialog from './components/ModelCapabilityDialog.vue'
import ModelInstanceCard from './components/ModelInstanceCard.vue'
import ModelCatalogSettingsDialog from './components/ModelCatalogSettingsDialog.vue'
import ModelOnboardingDialog from './components/ModelOnboardingDialog.vue'
import {
  buildStatusUpdateRequest,
  featureLabels,
  filterModelInstances,
  instanceFeatures,
  MODEL_TYPES,
  modelTestFailureHint,
  modelTypeLabel,
  normalizeListPayload,
  providerDisplayName,
  runtimeStatusLabel,
  testStatusLabel,
  type RuntimeStatusFilter,
  type TestStatusFilter,
  uniqueProviders,
} from './modelCenterUi'
import { confirmModelDisable } from './modelReferences'
import { platformSessionUser } from '@/auth/platformSession'
import { allowsModelAction, managesModelCatalog } from './modelCenterUi'
const canManageModels = computed(() => managesModelCatalog(platformSessionUser.value?.permissionGrants))
function editable(item: ModelInstance) {
  return allowsModelAction(platformSessionUser.value?.permissionGrants, item, 'WRITE')
}
async function registerAccess(item: ModelInstance) {
  if (item.projectCode || item.resourceRegistered !== false || !canManageModels.value) return
  try {
    await ElMessageBox.confirm('将「' + item.name + '」登记为独立资源。登记后还需在授权中选择可使用它的人员或应用。', '登记模型授权')
  } catch { return }
  if (!canManageModels.value) return
  await registerModelAccess(item.id)
  await loadInstances()
}

const route = useRoute()
const router = useRouter()
const instances = ref<ModelInstance[]>([])
const loading = ref(false)
const loadFailed = ref(false)
const testingId = ref('')
const togglingId = ref('')
const onboardingVisible = ref(false)
const catalogSettingsVisible = ref(false)
const onboardingModelType = ref<ModelType | ''>('')

const handoffVisible = ref(false)
const filtersExpanded = ref(false)
const compact = ref(false)
const filters = reactive({
  keyword: '',
  modelType: '' as ModelType | '',
  provider: '',
  feature: '',
  account: '',
  runtimeStatus: 'current' as RuntimeStatusFilter,
  testStatus: '' as TestStatusFilter,
})

const featureOptions: Record<string, string> = { unrecognized: '能力待识别', dynamic: '动态路由', ...featureLabels }
const providerOptions = computed(() => uniqueProviders(instances.value))
const accounts = computed(() => [...new Set(instances.value.map(i => i.providerAccountName).filter(Boolean))] as string[])
const activeFilters = computed(() => {
  const labels = {
    provider: filters.provider && providerDisplayName(filters.provider),
    feature: filters.feature && featureOptions[filters.feature],
    account: filters.account,
    runtimeStatus: filters.runtimeStatus !== 'current' && runtimeStatusLabel(filters.runtimeStatus),
    testStatus: filters.testStatus && testStatusLabel(filters.testStatus),
  }
  return (Object.keys(labels) as Array<keyof typeof labels>)
    .filter(key => labels[key])
    .map(key => ({ key, label: labels[key] }))
})

const {
  collapsed: isModelHeaderCollapsed,
  refreshScrollTargets: refreshModelHeaderScrollTargets,
} = useCollapsiblePageHeader({
  rootSelector: '.model-center',
})

const capabilityDialog = ref(false)
const initialModel = ref('')
function inspect(item?: ModelInstance) {
  if (item && !editable(item)) return
  initialModel.value = item?.id || ''
  capabilityDialog.value = true
}

function matchesFeature(item: ModelInstance, feature: string) {
  if (!feature) return true
  if (feature === 'dynamic') return item.capabilityMode === 'DYNAMIC'
  if (feature === 'unrecognized') {
    return item.modelType === 'LLM' && !['DECISION', 'DYNAMIC'].includes(item.capabilityMode || '')
      && !instanceFeatures(item).some(key => key !== 'chat')
  }
  return instanceFeatures(item).includes(feature)
}

// 先按搜索词和展开区条件过滤，类型计数始终覆盖可切换的全部结果。
const matched = computed(() => filterModelInstances(instances.value, {
  keyword: filters.keyword,
  provider: filters.provider,
  runtimeStatus: filters.runtimeStatus,
  testStatus: filters.testStatus,
}).filter(item => (!filters.account || filters.account === item.providerAccountName)
  && matchesFeature(item, filters.feature)))

const typeFilters = computed(() => [
  { value: '' as const, label: '全部', count: matched.value.length },
  ...MODEL_TYPES.map(value => ({
    value,
    label: modelTypeLabel(value),
    count: matched.value.filter(item => item.modelType === value).length,
  })).filter(item => item.count > 0 || item.value === filters.modelType),
])

const filteredInstances = computed(() => filters.modelType
  ? matched.value.filter(item => item.modelType === filters.modelType)
  : matched.value)
const inspectable = computed(() => filteredInstances.value.filter(editable))
const canInspect = computed(() => inspectable.value.some(item =>
  item.modelType === 'LLM' && item.status !== 'ARCHIVED' && item.capabilityMode !== 'DECISION'))

const showEmpty = computed(() => !loading.value && filteredInstances.value.length === 0)
const showEmptySystem = computed(() => filters.runtimeStatus === 'current'
  && !instances.value.some(item => item.status !== 'ARCHIVED'))

async function loadInstances() {
  loading.value = true
  loadFailed.value = false
  try {
    const { data } = await getModelInstances({ includeArchived: true, includeReferences: true })
    instances.value = normalizeListPayload<ModelInstance>(data)
  } catch {
    instances.value = []
    loadFailed.value = true
  } finally {
    loading.value = false
    await nextTick()
    refreshModelHeaderScrollTargets()
  }
}

function clearFilter(key: typeof activeFilters.value[number]['key']) {
  if (key === 'runtimeStatus') filters.runtimeStatus = 'current'
  else filters[key] = ''
}

function resetFilters() {
  filters.keyword = ''
  filters.modelType = ''
  filters.provider = ''
  filters.account = ''
  filters.feature = ''
  filters.runtimeStatus = 'current'
  filters.testStatus = ''
}

function openOnboarding(modelType: ModelType | '' = '') {
  if (!canManageModels.value) return
  onboardingModelType.value = modelType
  onboardingVisible.value = true
}

function consumeModelCreationRoute() {
  if (!canManageModels.value || route.query.create !== '1') return
  const rawModelType = Array.isArray(route.query.modelType)
    ? route.query.modelType[0]
    : route.query.modelType
  const modelType = isSupportedModelType(rawModelType) ? rawModelType : ''
  if (modelType) filters.modelType = modelType
  openOnboarding(modelType)

  const query = { ...route.query }
  delete query.create
  delete query.modelType
  void router.replace({ query })
}

function debug(instance: ModelInstance) {
  void router.push({ name: 'ModelPlayground', query: { instance: instance.id, mode: 'probe' } })
}
function openDetail(instance: ModelInstance) {
  router.push({ name: 'ModelInstanceDetail', params: { id: instance.id } })
}

async function handleTest(instance: ModelInstance) {
  if (!editable(instance)) return
  if (instance.modelType === 'ASR') return debug(instance)
  testingId.value = instance.id
  try {
    const { data } = await testModelInstance(instance.id)
    const result = data
    if (result.success) {
      ElMessage.success('测试通过')
    } else {
      ElMessage.warning(modelTestFailureHint(result.message))
    }
    await loadInstances()
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '测试失败')
  } finally {
    testingId.value = ''
  }
}

async function handleToggle(instance: ModelInstance) {
  if (!editable(instance) || instance.status === 'ARCHIVED') return
  const nextStatus = instance.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  if (nextStatus === 'ACTIVE' && instance.lastTestStatus !== 'SUCCESS') {
    try {
      await ElMessageBox.confirm(
        `当前测试状态为「${instance.lastTestStatus === 'FAILED' ? '测试失败' : '未测试'}」，仍要启用吗？启用只表示运行开关，不代表测试通过。`,
        '启用确认',
        { type: 'warning', confirmButtonText: '仍然启用', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
  }

  if (nextStatus === 'DISABLED' && !await confirmModelDisable(instance)) return
  if (!editable(instance)) return

  togglingId.value = instance.id
  try {
    await updateModelInstance(instance.id, buildStatusUpdateRequest(instance, nextStatus))
    ElMessage.success(nextStatus === 'ACTIVE' ? '已启用' : '已停用')
    await loadInstances()
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '更新状态失败')
  } finally {
    togglingId.value = ''
  }
}

watch(
  () => [route.query.create, route.query.modelType],
  consumeModelCreationRoute,
  { immediate: true },
)

onMounted(loadInstances)
</script>

<template>
  <LiquidGlassPage class="model-center">
    <CollapsibleHeaderRegion :collapsed="isModelHeaderCollapsed">
      <PageHeader
        variant="overview"
        presentation="plain"
        action-presentation="inline"
        domain="platform"
        title="模型中心"
        description="查看模型能力和测试结果。"
        :collapsed="isModelHeaderCollapsed"
      >
        <template v-if="canManageModels" #actions>
          <LiquidGlassDropdown trigger="click" placement="bottom-end" source="wallpaper">
            <LiquidGlassButton link source="wallpaper" aria-label="更多操作">
              更多<el-icon class="el-icon--right"><ArrowDown /></el-icon>
            </LiquidGlassButton>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item v-if="canInspect" @click="inspect()">能力检测</el-dropdown-item>
                <el-dropdown-item @click="router.push('/model/operations')">用量与限额</el-dropdown-item>
                <el-dropdown-item @click="catalogSettingsVisible = true">目录设置</el-dropdown-item>
                <el-dropdown-item divided @click="handoffVisible = true">交给我的 AI</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </LiquidGlassDropdown>
          <LiquidGlassButton source="wallpaper" type="primary" :icon="Plus" @click="openOnboarding()">接入模型</LiquidGlassButton>
        </template>
      </PageHeader>
    </CollapsibleHeaderRegion>

    <LiquidGlassTable
      body-layout="cards"
      presentation="collection"
      class="model-center__shell workbench-list-surface"
      :loading="loading"
      :empty="showEmpty"
      :show-pagination="false"
    >
      <template #toolbar>
        <div class="model-center__toolbar">
          <LiquidGlassNav class="model-center__type-tabs" aria-label="模型类型">
            <button
              v-for="item in typeFilters"
              :key="item.value"
              type="button"
              :aria-pressed="filters.modelType === item.value"
              @click="filters.modelType = item.value"
            >
              {{ item.label }} <span>{{ item.count }}</span>
            </button>
          </LiquidGlassNav>

          <LiquidGlassFilterBar class="model-center-filter-bar">
            <LiquidGlassInput
              v-model="filters.keyword"
              clearable
              placeholder="搜索模型、供应商或账号"
              aria-label="搜索模型"
              :prefix-icon="Search"
            />
            <template #actions>
              <LiquidGlassSelect
                v-model="filters.modelType" class="model-type-select" aria-label="模型类型"
                dropdown-title="模型类型" :empty-values="[null, undefined]"
              >
                <el-option v-for="item in typeFilters" :key="item.value" :value="item.value"
                  :label="(item.value ? item.label : '全部类型') + ' ' + item.count" />
              </LiquidGlassSelect>
              <LiquidGlassButton
                link :icon="Filter" aria-controls="model-filters" :aria-expanded="filtersExpanded"
                @click="filtersExpanded = !filtersExpanded"
              >
                {{ filtersExpanded ? '收起筛选' : '筛选' }}
              </LiquidGlassButton>
              <el-tooltip :content="compact ? '切换到卡片视图' : '切换到列表视图'" placement="top">
                <LiquidGlassButton
                  link class="tool-icon view-toggle" :icon="compact ? Grid : List"
                  :aria-label="compact ? '切换到卡片视图' : '切换到列表视图'" @click="compact = !compact"
                />
              </el-tooltip>
              <el-tooltip content="刷新" placement="top" :disabled="loading">
                <LiquidGlassButton link class="tool-icon" :icon="Refresh" :loading="loading" aria-label="刷新" @click="loadInstances" />
              </el-tooltip>
            </template>
          </LiquidGlassFilterBar>
        </div>

        <div v-show="filtersExpanded" id="model-filters" class="model-filters" role="group" aria-label="筛选条件">
          <LiquidGlassSelect v-model="filters.provider" clearable value-on-clear="" placeholder="供应商" aria-label="供应商">
            <el-option v-for="provider in providerOptions" :key="provider" :label="providerDisplayName(provider)" :value="provider" />
          </LiquidGlassSelect>
          <LiquidGlassSelect v-if="accounts.length || filters.account" v-model="filters.account" clearable value-on-clear="" placeholder="厂商账号" aria-label="厂商账号">
            <el-option v-for="name in accounts" :key="name" :value="name" :label="name" />
          </LiquidGlassSelect>
          <LiquidGlassSelect v-model="filters.feature" clearable value-on-clear="" placeholder="模型能力" aria-label="模型能力">
            <el-option v-for="(name, key) in featureOptions" :key="key" :value="key" :label="name" />
          </LiquidGlassSelect>
          <LiquidGlassSelect v-model="filters.runtimeStatus" placeholder="运行状态" aria-label="运行状态">
            <el-option label="当前模型" value="current" />
            <el-option label="启用" value="ACTIVE" />
            <el-option label="停用" value="DISABLED" />
            <el-option label="已归档" value="ARCHIVED" />
          </LiquidGlassSelect>
          <LiquidGlassSelect v-model="filters.testStatus" clearable value-on-clear="" placeholder="测试状态" aria-label="测试状态">
            <el-option label="全部" value="" />
            <el-option label="测试通过" value="SUCCESS" />
            <el-option label="测试失败" value="FAILED" />
            <el-option label="未测试" value="UNKNOWN" />
          </LiquidGlassSelect>
          <LiquidGlassButton link @click="resetFilters">重置</LiquidGlassButton>
        </div>
        <div v-if="!filtersExpanded && activeFilters.length" class="filter-summary" role="group" aria-label="已选条件">
          <button
            v-for="{ key, label } in activeFilters" :key="key" type="button" class="filter-chip"
            :aria-label="'移除筛选 ' + label"
            @click="clearFilter(key)"
          >
            <span>{{ label }}</span><el-icon aria-hidden="true"><Close /></el-icon>
          </button>
          <LiquidGlassButton link @click="resetFilters">重置</LiquidGlassButton>
        </div>
      </template>

      <div v-if="!showEmpty" class="model-center__grid" :class="{ compact }">
        <ModelInstanceCard
          v-for="item in filteredInstances"
          :key="item.id"
          :instance="item"
          :compact="compact"
          :editable="editable(item)"
          :can-register="canManageModels"
          @debug="debug"
          :testing="testingId === item.id"
          :toggling="togglingId === item.id"
          @register="registerAccess"
          @manage="openDetail"
          @test="handleTest"
          @toggle="handleToggle"
          @inspect="inspect"
        />
      </div>

      <template #empty>
        <LiquidGlassEmptyState v-if="loadFailed" title="模型列表加载失败">
          <LiquidGlassButton :icon="Refresh" @click="loadInstances">重试</LiquidGlassButton>
        </LiquidGlassEmptyState>
        <LiquidGlassEmptyState
          v-else-if="showEmptySystem"
          title="尚未接入模型"
          description="接入第一个模型后，Agent、Workflow、知识库和业务索引就能选用它。"
        >
          <LiquidGlassButton v-if="canManageModels" type="primary" :icon="Plus" @click="openOnboarding()">接入第一个模型</LiquidGlassButton>
        </LiquidGlassEmptyState>
        <LiquidGlassEmptyState v-else title="没有匹配的模型" description="换个关键词，或清除筛选查看全部模型。">
          <LiquidGlassButton @click="resetFilters">清除筛选</LiquidGlassButton>
        </LiquidGlassEmptyState>
      </template>
    </LiquidGlassTable>

    <ModelOnboardingDialog v-if="canManageModels"
      v-model="onboardingVisible"
      :initial-model-type="onboardingModelType"
      @created="loadInstances"
    />
    <ModelCapabilityDialog v-if="canInspect" v-model="capabilityDialog" :items="inspectable" :initial="initialModel" @refresh="loadInstances" />
    <ModelCatalogSettingsDialog v-model="catalogSettingsVisible" />
    <AiHandoffDialog v-if="canManageModels" v-model="handoffVisible" scenario="model-manage" />
  </LiquidGlassPage>
</template>

<style scoped lang="scss">
.model-center__toolbar, .model-filters, .filter-summary {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--layout-control-gap);
  min-width: 0;
}
.model-center__toolbar { container-type: inline-size; justify-content: space-between; }
.model-type-select { display: none; }
.model-center__type-tabs {
  --control-height: 34px;
  border-radius: var(--radius-xl);
  white-space: nowrap;

  :deep(.liquid-glass-nav__items > button) {
    gap: 7px;
    padding-inline: 13px;
  }
  span {
    color: var(--text-on-wallpaper-secondary);
    font-size: 12px;
    font-variant-numeric: tabular-nums;
  }
}

.model-center-filter-bar {
  flex: 1 1 365px;
  max-width: 524px;
  flex-direction: row;
  align-items: center;

  :deep(.filter-bar__fields) { flex: 1 1 0; }
  :deep(.filter-bar__actions) { gap: 6px; }
  :deep(.el-button) { margin-left: 0; min-height: 34px; }
  :deep(.tool-icon) { width: 34px; font-size: 17px; }
  :deep(.el-button[aria-expanded="true"]) { color: var(--brand-on-surface); }
}

.model-filters, .filter-summary { margin-top: 12px; }
.model-filters {
  :deep(.liquid-glass-select) { flex: 1 1 140px; }
  :deep(.el-select) { width: 100%; }
}
.filter-summary {
  gap: 6px;
  .filter-chip {
    display: inline-flex;
    align-items: center;
    min-width: 0;
    max-width: 100%;
    gap: 6px;
    padding: 4px 10px;
    color: var(--text-on-wallpaper);
    background: var(--surface-glass-inset);
    border: 1px solid var(--border-glass-edge);
    border-radius: var(--radius-pill);
    font: inherit;
    font-size: 12px;
    cursor: pointer;

    &:hover { border-color: var(--border-focus); }
    span { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  }
}
.model-center__toolbar :deep(button:focus-visible),
.model-filters :deep(button:focus-visible),
.filter-summary :deep(button:focus-visible) {
  outline: 2px solid var(--border-focus);
  outline-offset: 2px;
}

.model-center__grid.compact {
  grid-template-columns: minmax(0,1fr);
  gap: 6px;
}

.model-center__grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  align-content: start;
  gap: 16px;
}

@media (max-width: 1280px) {
  .model-center__grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@container (max-width: 1100px) {
  .model-center__type-tabs :deep(.liquid-glass-nav__items > button) {
    padding-inline: 8px;
    gap: 4px;
  }
}

@container (max-width: 990px) {
  .model-center__type-tabs { display: none; }
  .model-center-filter-bar { max-width: none; }
  .model-type-select { display: grid; width: 180px; }
}

@container (max-width: 555px) {
  .model-center-filter-bar {
    flex-direction: column;
    align-items: stretch;
    :deep(.filter-bar__fields) { flex: none; }
    :deep(.filter-bar__actions) { justify-content: space-between; }
  }
  .model-type-select { flex: 1 1 100px; }
}

@media (max-width: 860px) {
  .model-center__grid { grid-template-columns: 1fr; }
  .model-center-filter-bar :deep(.view-toggle) { display: none; }
}

@media (max-width: 760px) {
  .model-center :deep(.collapsible-header-region) { position: relative; }
  .model-center__shell.liquid-glass-table {
    flex-basis: auto;
    min-height: auto;
  }
  .model-center__shell :deep(.data-table-shell__body),
  .model-center__shell :deep(.data-table-shell__empty) { min-height: 260px; }
  .model-filters { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
