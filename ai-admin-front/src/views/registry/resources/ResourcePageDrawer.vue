<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useDesktopProjectLink } from './useDesktopProjectLink'
import { MagicStick, Setting, TopRight } from '@element-plus/icons-vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassNotice, LiquidGlassTabs } from '@/components/common/liquid-glass'
import { getWorkbenchPageReadiness } from '@/api/pageWorkbench'
import type { BusinessResource, ResourceWorkspace } from '@/api/projectBusinessResources'
import type { ProjectPage, PageIntegrationReadiness } from '@/types/pageWorkbench'
import { normalizeBusinessPageUrl } from '@/utils/businessPageUrl'
import PageWorkbenchActionPanel from '../components/page-workbench/PageWorkbenchActionPanel.vue'
import PageWorkbenchResourcePanel from '../components/page-workbench/PageWorkbenchResourcePanel.vue'
import PageWorkbenchDebugPanel from '../components/page-workbench/PageWorkbenchDebugPanel.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import PageWorkbenchDiagnosticsPanel from '../components/page-workbench/PageWorkbenchDiagnosticsPanel.vue'
import ResourceUsage from './ResourceUsage.vue'
import ResourceHostReport from './ResourceHostReport.vue'
import { moduleName, projectError, resolveBusinessPageOpenUrl, resourceStatus, sourceLabels } from './resourceModel'

const props = defineProps<{ workspace: ResourceWorkspace; row: BusinessResource; page: ProjectPage;
  initialPanel: string; initialAction: string }>()
const emit = defineEmits<{ close: []; assign: []; handoff: []; reviewed: []; deleted: []; manual: [] }>()
const { openDesktop, linkLabel } = useDesktopProjectLink()
const panels = { overview: '概览与动作', diagnostics: '接入诊断', references: '使用引用', settings: '页面维护' }
function normalizePanel(raw: string) {
  return Object.keys(panels).includes(raw) ? raw : 'overview'
}
const panel = ref(normalizePanel(props.initialPanel))
const actionKey = ref(props.initialAction || props.page.actions[0]?.actionKey || '')
const action = computed(() => props.page.actions.find(item => item.actionKey === actionKey.value))
const localTool = ref<'resources' | 'debug'>()
const readiness = ref<PageIntegrationReadiness>()
const loading = ref(false)
const error = ref('')
const hostOrigin = ref<string>()
const url = computed(() => resolveBusinessPageOpenUrl(props.page, hostOrigin.value, normalizeBusinessPageUrl(props.workspace.businessPageUrl)))
let request = 0
async function diagnose() {
  const seq = ++request
  const { id, pageKey, projectCode } = props.page
  loading.value = true
  readiness.value = undefined
  error.value = ''
  try {
    const { data } = await getWorkbenchPageReadiness(projectCode, id)
    if (seq !== request) return
    if (data.projectCode !== projectCode || data.pageId !== id || data.pageKey !== pageKey) throw new Error('Page mismatch')
    readiness.value = data
  } catch (cause) {
    if (seq === request) error.value = projectError(cause, '未取得当前页面的诊断记录，请重新检查。')
  } finally {
    if (seq === request) loading.value = false
  }
}
watch(panel, value => {
  if (value === 'diagnostics') void diagnose()
  else { request++; loading.value = false }
}, { immediate: true })
onBeforeUnmount(() => { request++ })
function openRetrofit() {
  void openDesktop({ name: 'ProjectRetrofitRecords', params: { projectCode: props.workspace.projectCode } })
}
function openOnboarding() {
  void openDesktop({ name: 'ProjectResourceOnboarding', params: { projectCode: props.workspace.projectCode },
    query: { expandModule: props.page.moduleKey || undefined } })
}
</script>

<template>
  <AppDrawer :model-value="true" :title="page.name || page.pageKey" :description="[page.pageKey, page.routePattern].filter(Boolean).join(' · ')"
    size="min(760px, 97vw)" @update:model-value="emit('close')">
    <section class="page-drawer">
      <LiquidGlassTabs v-model="panel" presentation="underline" aria-label="页面详情">
        <el-tab-pane v-for="(name, key) in panels" :key="key" :label="name" :name="key" />
      </LiquidGlassTabs>
      <template v-if="panel === 'overview'">
        <header>
          <strong>{{ resourceStatus(row, page) }} · {{ sourceLabels[page.sourceType] || page.sourceType }}</strong>
          <div class="actions">
            <LiquidGlassButton link type="primary" @click="panel = 'diagnostics'">接入诊断</LiquidGlassButton>
            <LiquidGlassButton v-if="url" tag="a" :href="url" target="_blank" rel="noopener noreferrer" :icon="TopRight">打开业务页面</LiquidGlassButton>
          </div>
        </header>
        <p v-if="!url">尚未配置可合成访问链接的业务系统页面地址。</p>
        <p v-if="page.description">{{ page.description }}</p>
        <dl>
          <dt>主归属</dt><dd>{{ moduleName(workspace, row.primaryModuleKey) }}</dd>
          <dt>跨模块引用</dt><dd>{{ row.referenceModuleKeys.map(key => moduleName(workspace, key)).join('、') || '无' }}</dd>
          <dt>代码声明分组</dt><dd>{{ row.legacyModuleName || row.legacyModuleKey || '未声明' }}</dd>
          <dt>入口组件</dt><dd>{{ page.componentPath || '未登记' }}</dd>
          <dt>最近发现</dt><dd>{{ page.lastDiscoveredAt || '无记录' }}</dd>
          <dt>最近验证</dt><dd>{{ page.lastVerifiedAt || '无记录' }}</dd>
        </dl>
        <slot name="relations" />
        <PageWorkbenchActionPanel :page="page" :can-manage="workspace.canManage" :selected-action="action"
          @select="actionKey = $event" @edit="emit('manual')" @debug="localTool = 'debug'"
          @reviewed="emit('reviewed')">
          <template #links><LiquidGlassButton @click="panel = 'references'">查看引用</LiquidGlassButton></template>
        </PageWorkbenchActionPanel>
        <LiquidGlassNotice title="动作效果以当前版本审核为准" description="员工访问权限、页面连接会话和真实执行验证分别独立核对。" />
      </template>
      <template v-else-if="panel === 'diagnostics'">
        <LiquidGlassNotice v-if="error" type="warning" :title="error" />
        <PageWorkbenchDiagnosticsPanel :page="page" :readiness="readiness" :readiness-loading="loading" @check="diagnose" />
        <div class="actions">
          <LiquidGlassButton v-if="action" @click="localTool = 'debug'">真实页面调试</LiquidGlassButton>
          <LiquidGlassButton @click="openRetrofit">{{ linkLabel('AI 改造记录') }}</LiquidGlassButton>
        </div>
      </template>
      <ResourceUsage v-else-if="panel === 'references'" :project-code="workspace.projectCode" :row="row" :page="page" :initial-action="actionKey" />
      <template v-else>
        <article>
          <strong>页面定义与手动动作</strong><p>SDK 与扫描来源由业务项目代码同步；此处可补充手动动作或查看页面依赖的代码资源。</p>
          <div class="actions">
            <LiquidGlassButton v-if="workspace.canManage" @click="emit('manual')">编辑页面与手动动作</LiquidGlassButton>
            <LiquidGlassButton @click="localTool = 'resources'">查看代码实现资源</LiquidGlassButton>
          </div>
        </article>
        <article><strong>接入与改造对账</strong><p>首次或按模块批量接入可在「业务资源接入」选择范围。日常 AI 编程改造在 AI 改造记录中实时对账。</p>
          <div class="actions">
            <LiquidGlassButton @click="openRetrofit">{{ linkLabel('AI 改造记录') }}</LiquidGlassButton>
            <LiquidGlassButton v-if="!workspace.projectKind || workspace.projectKind === 'REGISTERED' || workspace.projectKind === 'HYBRID'" @click="openOnboarding">{{ linkLabel('业务资源接入') }}</LiquidGlassButton>
          </div>
        </article>
        <ResourceHostReport v-if="page.lifecycleStatus !== 'ARCHIVED'" :page="page" :project-business-page-url="workspace.businessPageUrl"
          :can-manage="workspace.canManage" @origin="hostOrigin = $event" @deleted="emit('deleted')" />
      </template>
    </section>
    <template #footer>
      <div class="actions">
        <LiquidGlassButton v-if="workspace.canManage" :icon="Setting" @click="emit('assign')">调整归属</LiquidGlassButton>
        <LiquidGlassButton :icon="MagicStick" @click="emit('handoff')">交给我的 AI</LiquidGlassButton>
      </div>
    </template>
  </AppDrawer>
  <AppDialog v-if="localTool" :model-value="true" :title="(localTool === 'debug' ? '真实页面调试' : '代码实现资源') + ' · ' + page.name"
    width="min(1040px, 96vw)" :close-on-click-modal="false" @update:model-value="localTool = undefined; emit('reviewed')">
    <PageWorkbenchResourcePanel v-if="localTool === 'resources'" :page="page" />
    <PageWorkbenchDebugPanel v-else-if="action" :page="page" :initial-action-id="action.id"
      @actions="localTool = undefined; panel = 'overview'" @diagnostics="localTool = undefined; panel = 'diagnostics'"
      @success="emit('reviewed')" />
  </AppDialog>
</template>

<style scoped>
.page-drawer { display: grid; grid-template-columns: minmax(0, 1fr); gap: 16px; overflow-wrap: anywhere; }
header, .actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
header { justify-content: space-between; }
article, dl { padding: 15px; background: var(--surface-glass-inset); border-radius: var(--radius-lg); }
dl { display: grid; grid-template-columns: 98px minmax(0, 1fr); margin: 0; gap: 12px; font-size: 13px; line-height: 1.6; }
dd, p { margin: 0; }
dt, p { color: var(--text-secondary); }
p { font-size: 13px; line-height: 1.65; }
article p { margin-block: 8px; }
</style>
