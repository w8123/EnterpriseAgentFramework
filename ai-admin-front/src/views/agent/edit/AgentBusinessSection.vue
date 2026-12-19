<template>
  <WorkbenchPanel v-show="activeConfigSection === 'business'" id="agent-config-business" density="compact"
    title="项目业务能力" description="选择可直接调用的接口和页面。调用受员工权限和项目审批规则约束。">
    <template v-if="settings && useProjectCapabilities && form.projectCode && !projectMismatch" #actions>
      <el-button v-if="catalog?.canPreview && catalog.opened" :icon="User" :aria-expanded="previewOpen"
        @click="previewOpen ? closePreview() : previewOpen = true">员工预览</el-button>
      <el-button :icon="Operation" data-testid="business-settings" @click="drawer = true">
        加载与检索 · {{ strategyNames[settings.strategy] }}
      </el-button>
    </template>
    <p v-if="!settings" class="notice" role="alert">请先在高级运行设置中修正业务能力配置，原选择已保留。</p>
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
      <div v-if="!useProjectCapabilities" class="notice">已停用直接调用，原选择仍保留。已绑定的 Workflow 和 Skill 不受影响。</div>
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
          <span class="secondary" v-if="mode === 'ALL'">{{ scope.follow === 'READ' ? '跟随后续开放的只读能力' : '跟随后续开放的能力，含写操作' }}</span>
          <span v-else class="secondary">跟随 {{ Object.keys(scope.modules).length }} 个模块 · 单选 {{ scope.include.length }} 项 · 排除 {{ scope.exclude.length }} 项</span>
        </div>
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
          {{ catalog.opened ? '还没有可用的接口和已审核页面。' : '请先在 MCP 互联中心为本项目发布能力并开启员工使用。' }}
          <el-button text :icon="Refresh" @click="refresh()">刷新</el-button>
        </div>
        <template v-else-if="catalog">
          <p v-if="!catalog.modulesComplete" class="notice" role="alert">模块或分类读取不完整，暂时无法核对选择范围。<el-button text @click="refresh()">重试</el-button></p>
          <p v-else-if="!businessEntries.some(f => settings?.[f.key])" class="notice">三个入口均已关闭，选择一种能力类型后可继续配置。</p>
          <AgentBusinessPicker v-else :key="form.projectCode" :catalog="catalog" :scope="scope" :settings="settings"
            :preview="!!preview" :editable="editable && !loading" :bindings="workflowTools" :selected-count="selected.length"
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
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowDown, Operation, Refresh, User } from '@element-plus/icons-vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import AgentBusinessDiscovery from './AgentBusinessDiscovery.vue'
import AgentBusinessPicker from './AgentBusinessPicker.vue'
import { useAgentEditorContext } from './useAgentEditor'
import { useBusinessCatalog } from './useBusinessCatalog'
import {
  businessEntries, discoveryConfig, emptyScope, entryEnabled, isSelected, loadingPreview, selection,
  strategyNames, updateDiscovery, type BusinessScope,
} from './businessDiscovery'

const { agentId, activeConfigSection, activeSection, useProjectCapabilities, entryConfigText, form, canWriteAgent,
  workflowTools, saving, publishing } = useAgentEditorContext()
const { catalog, loading, error, refresh, preview, previewError, withWorkflow, byId, canSwitchIdentifier, embedIdentifier } = useBusinessCatalog()
const settings = computed(() => discoveryConfig(entryConfigText.value)?.settings)
const scope = computed(() => settings.value?.scope ?? emptyScope(form.projectCode || ''))
const mode = computed(() => useProjectCapabilities.value ? scope.value.mode : 'OFF')
const options = computed(() => [{ label: '项目全部', value: 'ALL' },
  { label: '自定义', value: 'CUSTOM', disabled: !form.projectCode || !form.projectId }, { label: '不启用', value: 'OFF' }])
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
  if (editable.value && value.projectCode === form.projectCode) entryConfigText.value = updateDiscovery(entryConfigText.value, 'scope', value)
}
function disableAndClear() {
  entryConfigText.value = updateDiscovery(entryConfigText.value, 'scope', '')
  useProjectCapabilities.value = false
}
function setMode(value: string | number | boolean) {
  if (!editable.value) return
  if (form.projectCode && (value === 'ALL' || value === 'CUSTOM')) updateScope({ ...scope.value, mode: value })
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
