<template>
  <WorkbenchPanel v-if="activeConfigSection === 'market'" id="agent-config-market"
    title="API 市场" density="compact" description="选择已授权的市场服务，核对用途、环境和调用参数。">
    <p v-if="independentAgent && !hasSystems && workflowTools.some(t => t.enabled !== false)" class="notice">
      如果绑定的流程会读取项目数据，请选择无参数或管理员预设参数的服务。保存和发布时会核对实际流程版本。
    </p>
    <p v-if="!marketTools" role="alert">市场 API 配置格式无效，请联系应用维护者核对来源配置。</p>
    <MarketBindingPicker v-else app-kind="AGENT" :app-id="isNew ? '' : agentId" :bindings="marketTools"
      :controlled="!independentAgent || hasSystems"
      :disabled="!editable" @update="updateMarketTools" />
  </WorkbenchPanel>
  <WorkbenchPanel v-if="!independentAgent" v-show="activeConfigSection === 'business'" id="agent-config-owner" density="compact"
    title="所属项目" description="选择本项目的接口和页面。实际调用受员工权限、操作确认和项目审批规则约束。">
    <template #actions>
      <el-button plain @click="jumpToLinked">关联项目 ↓</el-button>
      <template v-if="settings && useProjectCapabilities && form.projectCode && !projectMismatch">
        <el-button v-if="catalog?.canPreview && catalog.opened" :icon="User" :aria-expanded="previewOpen"
          @click="previewOpen ? closePreview() : previewOpen = true">员工预览</el-button>
        <el-button :icon="Operation" data-testid="business-settings" @click="drawer = true">
          加载与检索 · {{ strategyNames[settings.strategy] }}
        </el-button>
      </template>
    </template>
    <p v-if="missingPublishedScope" class="notice" role="alert">
      线上 v{{ activeConfig?.versionNo }} 未固定本项目能力，无法直接调用本项目接口和页面。请核对范围后重新发布。
    </p>
    <p v-if="!settings" class="notice" role="alert">业务能力配置无效，请联系应用维护者修正。原选择已保留。</p>
    <div v-else-if="projectMismatch" class="notice" role="alert">
      当前能力范围属于其他项目，不能用于本项目。
      <el-button v-if="editable && form.projectCode" @click="updateScope({ ...emptyScope(form.projectCode), mode: 'CUSTOM' })">清空原选择并重新配置</el-button>
      <el-button v-if="editable" @click="disableAndClear">清空原选择并停用</el-button>
    </div>
    <template v-else>
      <div class="scope-bar">
        <div class="inline">
          <strong>使用范围</strong>
          <el-segmented aria-label="使用范围" :model-value="mode" :disabled="!editable" :options="options" @change="setMode" />
          <el-checkbox v-if="mode === 'ALL'" :disabled="!editable" :model-value="scope.follow === 'READ'"
            @change="updateScope({ ...scope, follow: $event ? 'READ' : 'ALL' })">仅只读</el-checkbox>
        </div>
        <span v-if="useProjectCapabilities" class="secondary">{{ summary }}</span>
      </div>
      <div v-if="!form.projectCode && !form.projectId" class="notice">独立应用仅使用已绑定的资源，不直接调用项目接口或页面。</div>
      <div v-else-if="!useProjectCapabilities" class="notice">已停用直接调用，原选择仍保留。<template v-if="carrySelection">如需改为自定义，请先切回「项目范围」加载原有选择。</template>已绑定的 Workflow 和 Skill 不受影响。</div>
      <p v-else-if="!form.projectCode || !form.projectId" class="notice">在页头选择所属项目后，可按模块配置接口和页面。</p>
      <template v-else>
        <div class="scope-bar entries">
          <div class="inline">
            <el-checkbox v-for="flag in businessEntries" :key="flag.key" :model-value="settings[flag.key]" :disabled="!editable"
              @change="entryConfigText = updateDiscovery(entryConfigText, flag.key, Boolean($event))">{{ flag.title }}</el-checkbox>
            <el-dropdown v-if="canSwitchIdentifier && (settings.pages || settings.actions)" trigger="click"
              @command="byId = $event === 'id'">
              <el-button text size="small" :title="embedIdentifier">页面标识 · {{ byId ? 'Agent ID' : '唯一标识' }} <el-icon><ArrowDown /></el-icon></el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="slug">唯一标识 · {{ form.keySlug }}</el-dropdown-item>
                  <el-dropdown-item command="id">Agent ID · {{ agentId }}</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </div>
          <span class="secondary" v-if="mode === 'ALL'">{{ scope.follow === 'READ' ? '项目只读能力' : '只读能力与页面草稿' }}<template v-if="carrySelection && selected.length"> · 切到自定义会保留当前已选的只读能力和页面草稿</template></span>
          <span v-else class="secondary">已选 {{ Object.keys(scope.modules).length }} 个分组 · 按项选择 {{ scope.include.length }} 项 · 排除 {{ scope.exclude.length }} 项</span>
        </div>
        <div v-if="scope.pins" class="notice">
          已固定 {{ Object.keys(scope.pins).length }} 项。目录新增不会自动授权，版本变化后需重新核对。
          <el-button v-if="editable" text type="primary" :disabled="!catalog?.modulesComplete || loading" @click="updateScope(scope)">按当前目录重新选择</el-button>
        </div>
        <p v-else class="secondary">
          新版本固定发布时核对的能力。真实写入需在「自定义」中逐项勾选或按筛选结果批量添加，发布前请核对写入清单。
        </p>
        <div v-if="previewOpen" class="preview">
          <div class="inline">
            <el-input v-model="employee" clearable maxlength="128" aria-label="员工业务账号 ID" placeholder="员工业务账号 ID" class="employee"
              @keydown.enter.prevent="employee.trim() && refresh(employee)" />
            <el-button :disabled="!employee.trim() || loading" type="primary" plain @click="refresh(employee)">预览权限</el-button>
            <el-button text @click="closePreview">退出预览</el-button>
          </div>
          <span v-if="previewError" role="alert">{{ previewError }}</span>
          <span v-else-if="estimate" aria-live="polite">
            {{ preview }} · 范围内 {{ selected.length }} 项 → 员工可用 {{ estimate.count }} 项 → 预计{{ estimate.text }}
          </span>
          <small v-else>按当前企业已同步的账号和授权预估，不会调用业务接口。实际结果还受会话与运行护栏限制。</small>
        </div>
        <div v-if="error" class="notice" role="alert">{{ error }} <el-button :icon="Refresh" @click="refresh()">重试</el-button></div>
        <p v-else-if="loading && !catalog" class="notice" role="status">正在读取项目能力…</p>
        <div v-else-if="catalog && (!catalog.opened || !items.length)" class="notice">
          {{ catalog.opened ? '还没有可用的接口和已审核页面。' : '请在当前项目的「业务能力 → 配置开放」中开放所需能力。' }}
          <el-button text :icon="Refresh" @click="refresh()">刷新</el-button>
        </div>
        <template v-else-if="catalog">
          <p v-if="!catalog.modulesComplete" class="notice" role="alert">业务模块读取不完整，暂时无法核对选择范围。<el-button text @click="refresh()">重试</el-button></p>
          <p v-else-if="!businessEntries.some(f => settings?.[f.key])" class="notice">三个入口均已关闭，选择一种能力类型后可继续配置。</p>
          <AgentBusinessPicker v-else :key="form.projectCode" :catalog="catalog" :scope="scope" :settings="settings"
            :preview="!!preview" :editable="editable && !loading && !scope.pins" :bindings="workflowTools" :selected-count="selected.length"
            @change="updateScope" @refresh="refresh(preview)" />
          <p v-if="withWorkflow" class="secondary footnote">
            取消直接调用不影响已绑定的 Workflow。
            {{ catalog.references?.complete ? '列表标出了已绑定流程直接引用的业务接口。' : '流程引用信息不完整，请在流程调用中核对。' }}
          </p>
        </template>
      </template>
    </template>
    <AppDrawer v-model="drawer" title="加载与检索" size="min(630px, 100vw)" append-to-body
      description="这些设置只改变模型获得能力说明的方式。修改随 Agent 草稿保存，发布后生效。">
      <el-form :disabled="!editable" label-position="top" @submit.prevent>
        <AgentBusinessDiscovery v-if="drawer" v-model="entryConfigText" :project-code="form.projectCode" />
      </el-form>
      <template #footer><el-button type="primary" @click="drawer = false">完成</el-button></template>
    </AppDrawer>
  </WorkbenchPanel>
  <WorkbenchPanel v-if="activeConfigSection === 'business'" id="agent-config-business"
    title="关联项目" density="compact" description="选择其他项目已开放的查询，或逐项声明需要办理的业务。">
    <AgentBusinessSystems v-model="entryConfigText" :agent-id="isNew ? '' : agentId" :editable="editable"
      :owner-code="independentAgent ? undefined : form.projectCode || undefined"
      :conflict="skillBindings.some(row => row.enabled !== false) || remoteAgentBindings.some(row => row.enabled !== false)" />
    <AgentWriteRequests v-if="!isNew" v-model="entryConfigText" :editable="editable" :version="draftConfig?.id"
      :owner-code="independentAgent ? undefined : form.projectCode || undefined" />
  </WorkbenchPanel>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowDown, Operation, Refresh, User } from '@element-plus/icons-vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import AgentBusinessDiscovery from './AgentBusinessDiscovery.vue'
import AgentBusinessPicker from './AgentBusinessPicker.vue'
import AgentWriteRequests from './AgentWriteRequests.vue'
import AgentBusinessSystems from './AgentBusinessSystems.vue'
import MarketBindingPicker from '@/views/api/market/MarketBindingPicker.vue'
import { readConfigObject } from './agentPolicy'
import { readMarketTools } from '@/utils/marketBinding'
import type { MarketBinding } from '@/types/httpApiMarket'
import { useAgentEditorContext } from './useAgentEditor'
import { useBusinessCatalog } from './useBusinessCatalog'
import {
  businessEntries, discoveryConfig, emptyScope, entryEnabled, isSelected, loadingPreview, realWrite, selection,
  strategyNames, updateDiscovery, type BusinessScope,
} from './businessDiscovery'

const { agentId, independentAgent, isNew, activeConfigSection, activeSection, useProjectCapabilities, entryConfigText, form, canWriteAgent,
  workflowTools, skillBindings, remoteAgentBindings, draftConfig, activeConfig, saving, publishing } = useAgentEditorContext()
function jumpToLinked() {
  document.getElementById('agent-config-business')?.scrollIntoView({ block: 'start' })
}
const hasSystems = computed(() => {
  const cfg = discoveryConfig(entryConfigText.value)?.root.businessDiscovery
  return !!(cfg?.systems?.length || cfg?.writeRequests?.length)
})
const marketTools = computed(() => {
  try { return readMarketTools(readConfigObject(entryConfigText.value, '扩展配置').marketTools) }
  catch { return null }
})
function updateMarketTools(bindings: MarketBinding[]) {
  if (isNew || !editable.value || !marketTools.value) return
  const root = readConfigObject(entryConfigText.value, '扩展配置')
  if (bindings.length) root.marketTools = readMarketTools(bindings)
  else delete root.marketTools
  entryConfigText.value = JSON.stringify(root, null, 2)
}
const { catalog, loading, error, refresh, preview, previewError, withWorkflow, byId, canSwitchIdentifier, embedIdentifier } = useBusinessCatalog()
const settings = computed(() => discoveryConfig(entryConfigText.value)?.settings)
const scope = computed(() => settings.value?.scope ?? emptyScope(form.projectCode || ''))
const missingPublishedScope = computed(() => {
  if (activeConfig.value?.toolCatalogMode !== 'PROJECT_CAPABILITIES') return false
  const active = discoveryConfig(activeConfig.value.configJson || '{}')
  return active?.root.businessDiscovery?.ownerEnabled !== false && !active?.settings.scope?.pins
})
const mode = computed(() => useProjectCapabilities.value ? scope.value.mode : 'OFF')
// Seed the first custom selection from the existing project scope. An earlier custom list takes precedence.
const carrySelection = computed(() => {
  const s = settings.value?.scope
  return s?.mode === 'ALL' && (mode.value === 'ALL' || !!s.pins) && !s.include.length && !s.exclude.length
    && !Object.keys(s.modules).length && !Object.keys(s.writes ?? {}).length
})
const waitForCatalog = computed(() => carrySelection.value && (loading.value || !catalog.value?.modulesComplete || !!error.value))
const options = computed(() => [{ label: '项目范围', value: 'ALL', disabled: !form.projectCode || !form.projectId },
  { label: '自定义', value: 'CUSTOM', disabled: !form.projectCode || !form.projectId || waitForCatalog.value }, { label: '不启用', value: 'OFF' }])
const drawer = ref(false)
const previewOpen = ref(false)
const employee = ref('')
const editable = computed(() => canWriteAgent.value && !saving.value && !publishing.value)
const projectMismatch = computed(() => !!settings.value?.scope && scope.value.projectCode !== form.projectCode)
const summary = computed(() => {
  const s = settings.value
  return s ? [strategyNames[s.strategy], s.strategy === 'AUTO' ? '全量上限 ' + s.threshold + ' 项' : '',
    '每次检索最多 ' + s.limit + ' 项'].filter(Boolean).join(' · ') : ''
})
const items = computed(() => catalog.value?.items ?? [])
const selected = computed(() => {
  const source = selection(scope.value)
  const config = settings.value
  return config && useProjectCapabilities.value ? items.value.filter(i => entryEnabled(i, config) && isSelected(source(i))) : []
})
const estimate = computed(() => settings.value && preview.value && catalog.value
  ? loadingPreview(selected.value, settings.value, catalog.value.maxBytes) : null)

function updateScope(value: BusinessScope) {
  if (editable.value && value.projectCode === form.projectCode)
    entryConfigText.value = updateDiscovery(entryConfigText.value, 'scope', { ...value, pins: undefined })
}
function disableAndClear() {
  entryConfigText.value = updateDiscovery(entryConfigText.value, 'scope', '')
  useProjectCapabilities.value = false
}
function setMode(value: string | number | boolean) {
  if (!editable.value || (value === 'CUSTOM' && waitForCatalog.value)) return
  if (form.projectCode && (value === 'ALL' || value === 'CUSTOM') && value !== scope.value.mode) {
    const include = value === 'CUSTOM' && carrySelection.value
      ? [...new Set(selected.value.filter(item => !realWrite(item)).map(item => item.key))]
      : scope.value.include
    updateScope({ ...scope.value, mode: value, include })
  }
  useProjectCapabilities.value = value !== 'OFF'
}
function closePreview() {
  previewOpen.value = false
  employee.value = ''
  if (preview.value || loading.value || previewError.value) void refresh()
}
watch([activeConfigSection, activeSection, () => form.projectCode, useProjectCapabilities], () => {
  drawer.value = false
  previewOpen.value = false
  employee.value = ''
})
</script>

<style scoped>
h3 { margin: 0 0 8px; font-size: 15px; }
.scope-bar,.inline,.notice,.preview { display:flex; align-items:center; flex-wrap:wrap; gap:8px 16px; }
.scope-bar { justify-content:space-between; padding-top:2px; font-size:14px; }
.scope-bar .el-checkbox { margin-right:0; }
.entries { border:0; padding:6px 0 12px; }
.secondary,.notice,small { color:var(--text-secondary); font-size:13px; line-height:1.65; }
.notice,.preview { padding:16px; background:var(--surface-hover); border-radius:var(--radius-md); margin:12px 0; }
.preview { margin:0 0 12px; font-size:13px; background:var(--surface-reading-current); }
.preview .inline { flex:0 1 424px; gap:8px 12px; }
.preview .el-button + .el-button { margin-left:0; }
.employee { width:200px; max-width:100%; }
.footnote { margin:12px 0 0; }
@container editor (max-width:650px) {
  .scope-bar strong { width:100%; }
  .scope-bar .inline { gap:5px 12px; }
  .preview { padding:10px; }
}
</style>
